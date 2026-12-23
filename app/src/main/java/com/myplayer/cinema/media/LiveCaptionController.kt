package com.myplayer.cinema.media

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.myplayer.cinema.data.CaptionSettings
import com.myplayer.cinema.data.MediaRepository
import com.myplayer.cinema.data.VideoItem
import com.myplayer.cinema.data.captionMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max

/**
 * The player-side owner of a live caption session. It mirrors the old web
 * controller: it starts/restarts the engine as the viewer plays or seeks,
 * feeds cues into [SubtitleTrack], and exposes the state the player sheet
 * shows. All public state is updated on the main thread.
 */
class LiveCaptionController(
    private val engine: CaptionEngine,
    private val repo: MediaRepository,
    private val scope: CoroutineScope,
    private val getConfig: () -> CaptionSettings,
    private val getStatus: () -> CaptionStatus?,
) {
    var phase by mutableStateOf("off")
        private set
    var message by mutableStateOf("")
        private set
    var position by mutableStateOf(0.0)
        private set
    var runFrom by mutableStateOf(0.0)
        private set
    var reached by mutableStateOf(0.0)
        private set

    private val main = Handler(Looper.getMainLooper())
    private var track: SubtitleTrack? = null
    private var onTrackChanged: () -> Unit = {}
    private var item: VideoItem? = null
    private var session: Int? = null
    private var generation = 0
    private var seekJob: Job? = null
    private var lastTick = 0L

    private val listener = object : CaptionEngine.Listener {
        override fun onCues(sessionId: Int, cues: List<Cue>) {
            main.post {
                if (sessionId != session) return@post
                if (cues.isEmpty()) return@post
                track?.merge(cues)
                for (cue in cues) {
                    if (cue.start <= reached + 30.0) reached = max(reached, cue.end)
                }
                onTrackChanged()
            }
        }

        override fun onState(sessionId: Int, state: String, statePosition: Double?, stateMessage: String?) {
            main.post {
                if (sessionId != session) return@post
                if (statePosition != null && statePosition.isFinite()) {
                    reached = max(reached, statePosition)
                    position = statePosition
                }
                phase = if (state == "error") "error" else state
                message = stateMessage ?: ""
            }
        }
    }

    fun start(
        item: VideoItem,
        position: Double,
        fresh: Boolean,
        track: SubtitleTrack,
        onTrackChanged: () -> Unit,
    ) {
        cancelSeek()
        val config = getConfig()
        val mode = captionMode(config.mode)
        this.track = track
        this.onTrackChanged = onTrackChanged
        if (mode.value == "off") {
            stop()
            return
        }
        this.item = item
        session = null
        generation++
        engine.stop(false)

        val status = getStatus()
        if (status == null || !status.available) {
            if (fresh) {
                track.beginLive("Live captions")
                onTrackChanged()
            }
            phase = "error"
            message = status?.reason ?: "Live captions are unavailable"
            this.position = 0.0
            runFrom = 0.0
            reached = 0.0
            return
        }
        val info = status.models.firstOrNull { it.id == config.model }
            ?: CaptionModels.find(config.model)?.let { model ->
                CaptionModelInfo(
                    id = model.id,
                    label = model.label,
                    note = model.note,
                    approxMb = model.approxMb,
                    installed = engine.isModelInstalled(model.id),
                )
            }
        if (info == null || !info.installed) {
            if (fresh) {
                track.beginLive("Live captions")
                onTrackChanged()
            }
            phase = "needs-model"
            message = ""
            this.position = 0.0
            runFrom = 0.0
            reached = 0.0
            return
        }

        if (fresh) {
            track.beginLive("Live captions")
            onTrackChanged()
        }
        phase = "loading"
        message = ""
        this.position = position
        runFrom = position
        reached = position

        val gen = ++generation
        scope.launch {
            val path = repo.resolveLocalFile(item)
            if (gen != generation) return@launch
            if (path == null) {
                phase = "error"
                message = "Could not read the audio in this video"
                return@launch
            }
            val cfg = getConfig()
            val m = captionMode(cfg.mode)
            if (m.value == "off") {
                stop()
                return@launch
            }
            session = engine.start(
                CaptionEngine.Params(
                    path = path,
                    videoKey = "${item.path.ifBlank { item.uri }}|${item.size}|${item.modified}",
                    modelId = cfg.model,
                    language = m.language,
                    task = m.task,
                    from = position,
                    trackHint = null,
                    sendCached = fresh,
                ),
                listener,
            )
        }
    }

    fun stop(release: Boolean = false) {
        generation++
        cancelSeek()
        session = null
        item = null
        if (track?.source == "live") {
            track?.unload()
            onTrackChanged()
        }
        phase = "off"
        message = ""
        position = 0.0
        runFrom = 0.0
        reached = 0.0
        engine.stop(release)
    }

    /** Call from every playback tick; reports the playhead about once a second. */
    fun tick(time: Double) {
        if (phase == "off" || session == null) return
        val now = System.currentTimeMillis()
        if (now - lastTick < 1000L) return
        lastTick = now
        engine.updatePlayhead(time)
    }

    /** Call after a seek; restarts only when the target isn't already captioned. */
    fun seeked(time: Double) {
        val current = item ?: return
        if (captionMode(getConfig().mode).value == "off") return
        seekJob?.cancel()
        seekJob = scope.launch {
            delay(400)
            val covered = time >= runFrom - 0.25 && time <= reached + 0.25
            if (covered && phase != "error") {
                tick(time)
            } else {
                val t = track ?: return@launch
                start(current, time, fresh = false, track = t, onTrackChanged = onTrackChanged)
            }
        }
    }

    private fun cancelSeek() {
        seekJob?.cancel()
        seekJob = null
    }

    /** Stops everything without touching UI state; safe to call from onDispose. */
    fun dispose() {
        generation++
        cancelSeek()
        session = null
        item = null
        engine.stop(false)
        main.removeCallbacksAndMessages(null)
    }
}
