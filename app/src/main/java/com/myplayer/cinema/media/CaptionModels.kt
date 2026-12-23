package com.myplayer.cinema.media

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * A speech model the user can download. Whisper handles all caption modes
 * (same-language, translate-to-English, auto-detect) with one set of files:
 * one encoder, one decoder and one tokens file from the sherpa-onnx mirrors.
 */
data class CaptionModel(
    val id: String,
    val label: String,
    val note: String,
    val approxMb: Int,
    val repo: String,
    val prefix: String,
) {
    val encoder get() = "$prefix-encoder.int8.onnx"
    val decoder get() = "$prefix-decoder.int8.onnx"
    val tokens get() = "$prefix-tokens.txt"
    val files get() = listOf(encoder, decoder, tokens)
    fun url(file: String) = "https://huggingface.co/$repo/resolve/main/$file"
}

object CaptionModels {
    val all = listOf(
        CaptionModel(
            id = "whisper-base",
            label = "Fast",
            note = "Whisper base \u00B7 quickest, fine for clear English speech",
            approxMb = 150,
            repo = "csukuangfj/sherpa-onnx-whisper-base",
            prefix = "base",
        ),
        CaptionModel(
            id = "whisper-small",
            label = "Accurate",
            note = "Whisper small \u00B7 much better for Japanese and Korean, needs a fast phone",
            approxMb = 370,
            repo = "csukuangfj/sherpa-onnx-whisper-small",
            prefix = "small",
        ),
    )

    fun find(id: String?): CaptionModel? = all.firstOrNull { it.id == id }
}

data class CaptionModelInfo(
    val id: String,
    val label: String,
    val note: String,
    val approxMb: Int,
    val installed: Boolean,
)

data class CaptionStatus(
    val available: Boolean,
    val reason: String? = null,
    val models: List<CaptionModelInfo> = emptyList(),
)

class CaptionModelError(message: String) : Exception(message)

class ModelStore(context: Context) {
    private val root = File(context.filesDir, "caption-models")

    fun dir(model: CaptionModel) = File(root, model.id)

    fun file(model: CaptionModel, name: String) = File(dir(model), name)

    fun isInstalled(model: CaptionModel): Boolean =
        model.files.all { name -> file(model, name).let { it.isFile && it.length() > 0L } }

    fun delete(model: CaptionModel) {
        dir(model).deleteRecursively()
    }

    /**
     * Downloads every missing file, resuming a partial `.part` file when the
     * server allows it. Progress is reported across all files together.
     */
    fun download(
        model: CaptionModel,
        isCancelled: () -> Boolean,
        onProgress: (received: Long, total: Long) -> Unit,
    ) {
        val folder = dir(model).apply { mkdirs() }
        val pending = model.files.filter { !file(model, it).let { f -> f.isFile && f.length() > 0L } }

        // Sizes first, so the bar is honest from the start. A failed probe only
        // makes the bar indeterminate (total = 0).
        val sizes = pending.associateWith { probeSize(model.url(it)) }
        val total = if (sizes.values.any { it <= 0L }) 0L else sizes.values.sum()
        var done = 0L

        for (name in pending) {
            if (isCancelled()) throw CaptionException("Download cancelled")
            val target = File(folder, name)
            val part = File(folder, "$name.part")
            done += fetch(model.url(name), part, isCancelled) { received ->
                onProgress(done + received, total)
            }
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
        }
        if (!isInstalled(model)) throw CaptionModelError("The download finished but files are missing")
    }

    private fun probeSize(url: String): Long = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "HEAD"
        c.connectTimeout = 15000
        c.readTimeout = 15000
        c.instanceFollowRedirects = true
        val length = c.contentLengthLong
        c.disconnect()
        length
    } catch (_: Exception) {
        -1L
    }

    /** Returns the size of the finished file. */
    private fun fetch(url: String, part: File, isCancelled: () -> Boolean, onBytes: (Long) -> Unit): Long {
        val existing = if (part.isFile) part.length() else 0L
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20000
        c.readTimeout = 30000
        c.instanceFollowRedirects = true
        if (existing > 0L) c.setRequestProperty("Range", "bytes=$existing-")
        try {
            val code = c.responseCode
            if (code == 416) return part.length() // already complete
            if (code != 200 && code != 206) throw CaptionModelError("Download failed (HTTP $code)")
            val append = code == 206 && existing > 0L
            var received = if (append) existing else 0L
            c.inputStream.use { input ->
                FileOutputStream(part, append).use { out ->
                    val buffer = ByteArray(1 shl 16)
                    var lastReport = 0L
                    while (true) {
                        if (isCancelled()) throw CaptionException("Download cancelled")
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        received += n
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 250) {
                            lastReport = now
                            onBytes(received)
                        }
                    }
                }
            }
            onBytes(received)
            return received
        } finally {
            c.disconnect()
        }
    }
}
