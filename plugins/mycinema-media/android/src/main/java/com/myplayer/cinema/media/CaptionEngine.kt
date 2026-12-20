package com.myplayer.cinema.media

import android.content.Context
import android.os.Build
import android.os.Process
import com.getcapacitor.JSArray
import com.getcapacitor.JSObject
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Live captions: decodes a video's audio a little ahead of the playhead, runs
 * Whisper on each stretch of speech, and streams cues to the web layer.
 *
 * Everything is cached per video, so a second viewing (or a seek back) shows
 * captions instantly and only uncaptioned stretches are processed.
 *
 * Events sent to JS (all carry `session`):
 *   captionCues  { cues: [{start, end, text}] }
 *   captionState { state: loading | running | ahead | done | error, position?, message? }
 *   captionModelProgress { model, received, total }
 */
class CaptionEngine(
    private val context: Context,
    private val emit: (String, JSObject) -> Unit,
    private val log: (String, Throwable?) -> Unit = { _, _ -> }
) {
    companion object {
        private const val LOOKAHEAD_SEC = 60.0
        private const val SAVE_EVERY_MS = 8000L
        private val LANGUAGES = setOf("", "en", "ja", "ko", "zh", "es", "fr", "de", "hi")
        private val TASKS = setOf("transcribe", "translate")
    }

    class Params(
        val path: String,
        val videoKey: String,
        val modelId: String,
        val language: String,
        val task: String,
        val from: Double,
        val trackHint: Int?,
        val sendCached: Boolean = true
    )

    private val store = ModelStore(context)
    private val cacheDir = File(context.cacheDir, "mycinema-captions").apply { mkdirs() }

    // One session at a time: a new start cancels the old one and waits its turn.
    private val sessionRunner = Executors.newSingleThreadExecutor { r ->
        Thread({
            Process.setThreadPriority(5) // a little below the UI so playback never stutters
            r.run()
        }, "mycinema-captions").apply { isDaemon = true }
    }
    private val downloadRunner = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mycinema-caption-download").apply { isDaemon = true }
    }

    private val sessionCounter = AtomicInteger(0)
    @Volatile private var current: Session? = null
    @Volatile private var downloadCancelled = false

    private var recognizer: OfflineRecognizer? = null
    private var recognizerKey = ""

    // ------------------------------------------------------------- status

    /** Null when the native speech library is usable, otherwise why not. */
    private val engineProblem: String? by lazy {
        try {
            System.loadLibrary("sherpa-onnx-jni")
            null
        } catch (error: UnsatisfiedLinkError) {
            if (Build.SUPPORTED_ABIS.none { it == "arm64-v8a" }) {
                "Live captions need a 64-bit ARM phone."
            } else {
                "The speech engine is not installed in this build (run npm run captions:setup, then rebuild)."
            }
        } catch (error: Throwable) {
            "The speech engine could not start."
        }
    }

    fun status(): JSObject {
        val models = JSArray()
        for (model in CaptionModels.all) {
            models.put(
                JSObject()
                    .put("id", model.id)
                    .put("label", model.label)
                    .put("note", model.note)
                    .put("approxMb", model.approxMb)
                    .put("installed", store.isInstalled(model))
            )
        }
        val out = JSObject().put("available", engineProblem == null).put("models", models)
        engineProblem?.let { out.put("reason", it) }
        return out
    }

    // ----------------------------------------------------------- models

    fun downloadModel(modelId: String, onDone: (Throwable?) -> Unit) {
        val model = CaptionModels.find(modelId)
        if (model == null) {
            onDone(CaptionModelError("Unknown model"))
            return
        }
        downloadCancelled = false
        downloadRunner.execute {
            try {
                store.download(model, { downloadCancelled }) { received, total ->
                    emit(
                        "captionModelProgress",
                        JSObject().put("model", model.id).put("received", received).put("total", total)
                    )
                }
                onDone(null)
            } catch (error: Throwable) {
                onDone(error)
            }
        }
    }

    fun cancelDownload() {
        downloadCancelled = true
    }

    fun deleteModel(modelId: String) {
        val model = CaptionModels.find(modelId) ?: return
        // The recognizer belongs to the session thread; free it there.
        if (recognizerKey.startsWith("${model.id}|")) sessionRunner.execute { releaseRecognizer() }
        store.delete(model)
    }

    // --------------------------------------------------------- sessions

    fun start(params: Params): Int {
        require(params.language in LANGUAGES) { "unsupported language" }
        require(params.task in TASKS) { "unsupported task" }
        current?.cancel()
        val session = Session(sessionCounter.incrementAndGet(), params)
        current = session
        sessionRunner.execute(session)
        return session.id
    }

    fun updatePlayhead(seconds: Double) {
        current?.playhead = seconds
    }

    /** Stops captioning. [release] also frees the model's memory. */
    fun stop(release: Boolean) {
        current?.cancel()
        current = null
        if (release) sessionRunner.execute { releaseRecognizer() }
    }

    fun shutdown() {
        current?.cancel()
        downloadCancelled = true
        sessionRunner.execute { releaseRecognizer() }
        sessionRunner.shutdown()
        downloadRunner.shutdownNow()
    }

    private fun releaseRecognizer() {
        runCatching { recognizer?.release() }
        recognizer = null
        recognizerKey = ""
    }

    private fun recognizerFor(model: CaptionModel, language: String, task: String): OfflineRecognizer {
        val key = "${model.id}|$language|$task"
        recognizer?.let { if (key == recognizerKey) return it }
        releaseRecognizer()

        val cores = Runtime.getRuntime().availableProcessors()
        val whisper = OfflineWhisperModelConfig(
            encoder = store.file(model, model.encoder).absolutePath,
            decoder = store.file(model, model.decoder).absolutePath,
            language = language, // "" lets Whisper detect it
            task = task,
            tailPaddings = 1000
        )
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = CaptionAudio.RATE, featureDim = 80),
            modelConfig = OfflineModelConfig(
                whisper = whisper,
                tokens = store.file(model, model.tokens).absolutePath,
                numThreads = (cores - 2).coerceIn(2, 4),
                provider = "cpu",
                modelType = "whisper"
            )
        )
        val created = try {
            OfflineRecognizer(null, config)
        } catch (error: Throwable) {
            log("recognizer init failed", error)
            throw CaptionException("The speech model could not be loaded. Try deleting and re-downloading it.")
        }
        recognizer = created
        recognizerKey = key
        return created
    }

    // ------------------------------------------------------------ cache

    private class Cache(val file: File) {
        val cues = ArrayList<Cue>()
        val coverage = Coverage()
        private var dirty = false

        init {
            runCatching {
                if (file.isFile) {
                    val root = JSONObject(file.readText())
                    val c = root.getJSONArray("cues")
                    for (i in 0 until c.length()) {
                        val o = c.getJSONObject(i)
                        cues.add(Cue(o.getDouble("s"), o.getDouble("e"), o.getString("t")))
                    }
                    val v = root.getJSONArray("covered")
                    for (i in 0 until v.length()) {
                        val o = v.getJSONArray(i)
                        coverage.add(o.getDouble(0), o.getDouble(1))
                    }
                }
            }.onFailure {
                cues.clear()
                file.delete()
            }
        }

        fun add(cue: Cue) {
            cues.add(cue)
            dirty = true
        }

        fun cover(from: Double, to: Double) {
            coverage.add(from, to)
            dirty = true
        }

        fun save() {
            if (!dirty) return
            runCatching {
                val root = JSONObject()
                val c = JSONArray()
                for (cue in cues) c.put(JSONObject().put("s", cue.start).put("e", cue.end).put("t", cue.text))
                val v = JSONArray()
                for (span in coverage.all()) v.put(JSONArray().put(span[0]).put(span[1]))
                root.put("cues", c).put("covered", v)
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(root.toString())
                if (!tmp.renameTo(file)) {
                    tmp.copyTo(file, overwrite = true)
                    tmp.delete()
                }
                dirty = false
            }
        }
    }

    private fun cacheFor(params: Params, trackIndex: Int): Cache {
        val raw = "${params.videoKey}|$trackIndex|${params.modelId}|${params.language}|${params.task}"
        val hash = MessageDigest.getInstance("SHA-1").digest(raw.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return Cache(File(cacheDir, "$hash.json"))
    }

    // ---------------------------------------------------------- session

    private inner class Session(val id: Int, val params: Params) : Runnable {
        @Volatile var cancelled = false
        @Volatile var playhead = params.from

        fun cancel() {
            cancelled = true
        }

        private fun send(name: String, build: JSObject.() -> Unit) {
            if (cancelled) return
            emit(name, JSObject().put("session", id).apply(build))
        }

        private fun state(state: String, position: Double? = null, message: String? = null) = send("captionState") {
            put("state", state)
            position?.let { put("position", it) }
            message?.let { put("message", it) }
        }

        override fun run() {
            if (cancelled) return
            var opened: Cache? = null
            try {
                if (engineProblem != null) throw CaptionException(engineProblem!!)
                val model = CaptionModels.find(params.modelId) ?: throw CaptionException("Unknown caption model")
                if (!store.isInstalled(model)) throw CaptionException("Download the caption model first")

                state("loading")
                val probe = PcmDecoder.probe(params.path, params.trackHint)
                val cache = cacheFor(params, probe.trackIndex)
                opened = cache

                if (params.sendCached && cache.cues.isNotEmpty()) {
                    val batch = JSArray()
                    for (cue in cache.cues) batch.put(cueJson(cue))
                    send("captionCues") { put("cues", batch) }
                }

                val duration = if (probe.durationSec > 0.0) probe.durationSec else Double.POSITIVE_INFINITY
                // Loaded on first use: a video that is already fully captioned
                // never pays for the model.
                val rec = lazy { recognizerFor(model, params.language, params.task) }

                var from = params.from.coerceAtLeast(0.0)
                state("running", from)
                while (!cancelled) {
                    val start = cache.coverage.firstUncovered(from)
                    if (start >= duration - 0.5) break
                    val stop = cache.coverage.nextCoveredStart(start, duration)
                    decodeRange(rec, cache, probe.trackIndex, start, stop)
                    if (stop.isInfinite()) break
                    from = stop
                }
                state("done")
            } catch (error: CaptionException) {
                state("error", message = error.message)
            } catch (error: Throwable) {
                log("caption session failed", error)
                state("error", message = "Captions stopped unexpectedly.")
            } finally {
                runCatching { opened?.save() }
            }
        }

        private fun decodeRange(rec: Lazy<OfflineRecognizer>, cache: Cache, track: Int, start: Double, stop: Double) {
            var lastSave = System.currentTimeMillis()
            var lastReport = 0L
            var lastText = ""
            var coveredFrom = start

            val segmenter = SpeechSegmenter { segStart, samples ->
                if (cancelled) return@SpeechSegmenter
                val text = recognize(rec.value, samples)?.let { CaptionText.clean(it) } ?: return@SpeechSegmenter
                if (text == lastText) return@SpeechSegmenter
                lastText = text
                val segEnd = segStart + samples.size.toDouble() / CaptionAudio.RATE
                val cues = CaptionText.toCues(text, segStart + 0.1, segEnd - 0.1)
                val batch = JSArray()
                for (cue in cues) {
                    cache.add(cue)
                    batch.put(cueJson(cue))
                }
                if (cues.isNotEmpty()) send("captionCues") { put("cues", batch) }
            }
            segmenter.reset(start)

            PcmDecoder.decode(params.path, track, start, stop, { cancelled }) { samples, chunkStart ->
                // Stay within reach of the playhead; no point captioning an hour ahead.
                var waited = false
                while (!cancelled && chunkStart > playhead + LOOKAHEAD_SEC) {
                    if (!waited) {
                        waited = true
                        state("ahead", playhead)
                    }
                    Thread.sleep(250)
                }
                if (cancelled) return@decode false
                if (waited) {
                    lastReport = 0L // say "running" again right away
                }

                segmenter.push(samples)

                val now = System.currentTimeMillis()
                val safe = segmenter.processedUntil
                if (safe > coveredFrom) {
                    cache.cover(coveredFrom, safe)
                    coveredFrom = safe
                }
                if (now - lastSave > SAVE_EVERY_MS) {
                    lastSave = now
                    cache.save()
                }
                if (now - lastReport > 2000) {
                    lastReport = now
                    state("running", safe)
                }
                true
            }

            if (!cancelled) {
                segmenter.flush()
                val end = if (stop.isInfinite()) segmenter.processedUntil else stop
                if (end > coveredFrom) cache.cover(coveredFrom, end)
            } else if (segmenter.processedUntil > coveredFrom) {
                cache.cover(coveredFrom, segmenter.processedUntil)
            }
        }

        private fun recognize(rec: OfflineRecognizer, samples: FloatArray): String? {
            val stream = rec.createStream()
            return try {
                stream.acceptWaveform(samples, CaptionAudio.RATE)
                rec.decode(stream)
                rec.getResult(stream).text
            } finally {
                stream.release()
            }
        }

        private fun cueJson(cue: Cue) = JSObject()
            .put("start", cue.start)
            .put("end", cue.end)
            .put("text", cue.text)
    }
}
