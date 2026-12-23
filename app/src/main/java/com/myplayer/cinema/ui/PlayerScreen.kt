package com.myplayer.cinema.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.media.audiofx.LoudnessEnhancer
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.myplayer.cinema.CinemaViewModel
import com.myplayer.cinema.PlaybackSession
import com.myplayer.cinema.data.CAPTION_MODES
import com.myplayer.cinema.data.VideoItem
import com.myplayer.cinema.data.captionMode
import com.myplayer.cinema.media.LiveCaptionController
import com.myplayer.cinema.media.SubtitleParser
import com.myplayer.cinema.media.SubtitleTrack
import com.myplayer.cinema.util.folderLabel
import com.myplayer.cinema.util.timeText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt

@Composable
fun PlayerScreen(vm: CinemaViewModel, session: PlaybackSession) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val settings = vm.settings

    val queue = session.queue
    val initialIndex = remember(session) {
        queue.indexOfFirst { it.id == session.item.id }.let { if (it >= 0) it else 0 }
    }
    var currentIndex by remember(session) { mutableStateOf(initialIndex) }
    val currentItem = queue.getOrElse(currentIndex) { session.item }
    val currentRef = rememberUpdatedState(currentItem)

    val player = remember { ExoPlayer.Builder(context).build() }
    val track = remember { SubtitleTrack() }
    val controller = remember {
        LiveCaptionController(
            engine = vm.captions.engine,
            repo = vm.repo,
            scope = scope,
            getConfig = { vm.settings.captionSettings },
            getStatus = { vm.captions.status },
        )
    }

    var positionMs by remember { mutableStateOf(0L) }
    var durationMs by remember { mutableStateOf(0L) }
    var bufferedMs by remember { mutableStateOf(0L) }
    var isPlaying by remember { mutableStateOf(false) }
    var subtitleLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var trackVersion by remember { mutableStateOf(0) }
    var controlsVisible by remember { mutableStateOf(true) }
    var interaction by remember { mutableStateOf(0) }
    var sheet by remember { mutableStateOf<String?>(null) }
    var scrubMs by remember { mutableStateOf<Long?>(null) }
    var showStartOver by remember { mutableStateOf(false) }
    var audioOptions by remember { mutableStateOf<List<AudioOption>>(emptyList()) }
    var audioSessionId by remember { mutableStateOf(player.audioSessionId) }
    var enhancer by remember { mutableStateOf<LoudnessEnhancer?>(null) }
    var brightness by remember { mutableStateOf(1f) }
    var dragHint by remember { mutableStateOf("") }
    var flash by remember { mutableStateOf("") }
    var flashLeft by remember { mutableStateOf(false) }
    var landscapeLocked by remember { mutableStateOf(false) }

    fun poke() {
        controlsVisible = true
        interaction += 1
    }

    fun saveProgress() {
        val dur = player.duration
        if (dur > 0L) {
            val pos = player.currentPosition.coerceAtLeast(0L)
            vm.store.saveResume(currentRef.value.id, pos / 1000.0, dur / 1000.0)
            vm.notifyResumeChanged()
        }
    }

    fun closePlayer() {
        saveProgress()
        controller.dispose()
        vm.closePlayer()
    }

    fun togglePlayback() {
        poke()
        when {
            player.playbackState == Player.STATE_ENDED -> {
                player.seekTo(0L)
                showStartOver = false
                controller.seeked(0.0)
                player.play()
            }
            player.isPlaying -> player.pause()
            else -> player.play()
        }
    }

    fun seekBy(deltaMs: Long) {
        val dur = player.duration.takeIf { it > 0L } ?: return
        val target = (player.currentPosition + deltaMs).coerceIn(0L, dur)
        player.seekTo(target)
        controller.seeked(target / 1000.0)
        poke()
    }

    fun finishScrub(target: Long?) {
        scrubMs = null
        dragHint = ""
        if (target != null) {
            val dur = player.duration.takeIf { it > 0L }
            val safe = if (dur != null) target.coerceIn(0L, dur) else target.coerceAtLeast(0L)
            player.seekTo(safe)
            controller.seeked(safe / 1000.0)
        }
        poke()
    }

    fun refreshAudioOptions() {
        val list = ArrayList<AudioOption>()
        var globalIndex = 0
        for (group in player.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                val format = group.getTrackFormat(i)
                val language = format.language
                    ?.takeIf { it.isNotBlank() && it != "und" }
                    ?.let { Locale.forLanguageTag(it).displayLanguage.ifBlank { it } }
                val channels = format.channelCount.takeIf { it > 0 }?.let {
                    when (it) {
                        1 -> "Mono"
                        2 -> "Stereo"
                        else -> "$it channels"
                    }
                }
                val label = format.label?.takeIf { it.isNotBlank() }
                    ?: listOfNotNull(language, channels).joinToString(" ").ifBlank { "Audio ${globalIndex + 1}" }
                list.add(AudioOption(globalIndex, label, group.isSelected && i == 0))
                globalIndex++
            }
        }
        audioOptions = list
    }

    fun selectAudio(option: AudioOption) {
        var counter = 0
        for (group in player.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                if (counter == option.index) {
                    val params = player.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                        .build()
                    player.trackSelectionParameters = params
                    vm.showStatus("Audio: ${option.label}")
                    if (track.source != "file" && vm.settings.captionSettings.mode != "off") {
                        controller.start(
                            item = currentRef.value,
                            position = player.currentPosition.coerceAtLeast(0L) / 1000.0,
                            fresh = true,
                            track = track,
                            onTrackChanged = { trackVersion++ },
                        )
                    }
                    return
                }
                counter++
            }
        }
    }

    fun selectSpeed(value: Float) {
        player.setPlaybackSpeed(value)
        vm.updateSettings { it.copy(speed = value) }
        vm.showStatus(if (value == 1f) "Normal speed" else "Speed ${speedLabel(value)}")
        poke()
    }

    fun toggleFit() {
        val next = if (vm.settings.fitMode == "cover") "contain" else "cover"
        vm.updateSettings { it.copy(fitMode = next) }
        vm.showStatus(if (next == "cover") "Fill screen" else "Fit screen")
        poke()
    }

    fun toggleRotation() {
        val act = activity ?: return
        landscapeLocked = !landscapeLocked
        act.requestedOrientation = if (landscapeLocked) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        vm.showStatus(if (landscapeLocked) "Landscape locked" else "Rotation unlocked")
        poke()
    }

    fun toggleMute() {
        val current = vm.settings.volume
        if (current == 0) {
            vm.updateSettings { it.copy(volume = 100) }
            vm.showStatus("Unmuted")
        } else {
            vm.updateSettings { it.copy(volume = 0) }
            vm.showStatus("Muted")
        }
        poke()
    }

    val subtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val text = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    }.getOrNull()
                }
                val parsed = SubtitleParser.parse(text)
                if (parsed.isEmpty()) {
                    vm.showStatus("That file has no subtitle cues.")
                } else {
                    controller.stop()
                    val name = com.myplayer.cinema.data.MediaRepository.displayNameOf(context, uri) ?: "Subtitles"
                    track.load(name, parsed)
                    subtitleLines = emptyList()
                    trackVersion++
                    vm.showStatus("Subtitles: ${parsed.size} lines")
                }
            }
        }
    }

    // -------------------------------------------------------------- effects

    LaunchedEffect(currentIndex) {
        val item = queue.getOrElse(currentIndex) { session.item }
        val resume = vm.store.getResume(item.id)
        val startMs = resume?.position?.let { (it * 1000.0).toLong().coerceAtLeast(0L) } ?: 0L
        showStartOver = startMs >= 10_000L
        scrubMs = null
        dragHint = ""
        subtitleLines = emptyList()
        controller.stop(false)
        track.unload()
        trackVersion++
        player.setMediaItem(MediaItem.fromUri(item.uri), startMs)
        player.prepare()
        player.setPlaybackSpeed(vm.settings.speed)
        player.playWhenReady = true
        if (vm.settings.captionSettings.mode != "off") {
            controller.start(
                item = item,
                position = startMs / 1000.0,
                fresh = true,
                track = track,
                onTrackChanged = { trackVersion++ },
            )
        }
    }

    val captionConfig = vm.settings.captionSettings
    var lastCaptionConfig by remember { mutableStateOf(captionConfig) }
    LaunchedEffect(captionConfig) {
        if (captionConfig != lastCaptionConfig) {
            lastCaptionConfig = captionConfig
            if (track.source != "file") {
                val sec = player.currentPosition.coerceAtLeast(0L) / 1000.0
                if (captionConfig.mode == "off") {
                    controller.stop()
                    track.unload()
                    subtitleLines = emptyList()
                    trackVersion++
                } else {
                    controller.start(
                        item = currentRef.value,
                        position = sec,
                        fresh = true,
                        track = track,
                        onTrackChanged = { trackVersion++ },
                    )
                }
            }
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) refreshAudioOptions()
                if (state == Player.STATE_ENDED) {
                    val item = currentRef.value
                    vm.store.clearResume(item.id)
                    vm.notifyResumeChanged()
                    if (currentIndex < queue.lastIndex) {
                        currentIndex += 1
                    } else {
                        vm.showStatus("Finished")
                        poke()
                    }
                }
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                refreshAudioOptions()
            }

            override fun onAudioSessionIdChanged(sessionId: Int) {
                audioSessionId = sessionId
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            saveProgress()
            controller.dispose()
            player.release()
        }
    }

    LaunchedEffect(player) {
        var lastResumeSave = 0L
        var lastDuration = 0.0
        while (true) {
            val pos = player.currentPosition.coerceAtLeast(0L)
            val dur = player.duration.let { if (it > 0L) it else 0L }
            positionMs = pos
            durationMs = dur
            bufferedMs = player.bufferedPosition.coerceAtLeast(0L)
            val sec = pos / 1000.0
            if (track.source.isNotEmpty()) {
                val lines = track.update(sec)
                if (lines != subtitleLines) subtitleLines = lines
            } else if (subtitleLines.isNotEmpty()) {
                subtitleLines = emptyList()
            }
            controller.tick(sec)
            if (dur > 0L) {
                val durSec = dur / 1000.0
                if (abs(durSec - lastDuration) >= 1.0) {
                    lastDuration = durSec
                    vm.recordDuration(currentRef.value, durSec)
                }
                val now = SystemClock.elapsedRealtime()
                if (player.isPlaying && now - lastResumeSave > 8000L) {
                    vm.store.saveResume(currentRef.value.id, sec, durSec)
                    vm.notifyResumeChanged()
                    lastResumeSave = now
                }
            }
            delay(200)
        }
    }

    DisposableEffect(lifecycleOwner, player) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                saveProgress()
                player.pause()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(settings.volume, settings.volumeBoost) {
        val max = if (settings.volumeBoost) 150 else 100
        if (settings.volume > max) {
            vm.updateSettings { it.copy(volume = max) }
        }
        player.volume = settings.volume.coerceIn(0, max) / 100f
    }

    DisposableEffect(audioSessionId) {
        val effect = if (audioSessionId != 0) {
            runCatching { LoudnessEnhancer(audioSessionId) }.getOrNull()
        } else {
            null
        }
        enhancer = effect
        onDispose {
            runCatching { effect?.release() }
            if (enhancer === effect) enhancer = null
        }
    }

    LaunchedEffect(enhancer, settings.volume, settings.volumeBoost) {
        val effect = enhancer ?: return@LaunchedEffect
        val ratio = settings.volume / 100.0
        val gain = if (settings.volumeBoost && ratio > 1.0) {
            (2000.0 * log10(ratio)).toInt().coerceIn(0, 600)
        } else {
            0
        }
        runCatching {
            effect.setTargetGain(gain)
            effect.enabled = gain > 0
        }
    }

    DisposableEffect(activity) {
        val window = activity?.window
        val bars = if (window != null) WindowCompat.getInsetsController(window, window.decorView) else null
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            bars?.show(WindowInsetsCompat.Type.systemBars())
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    LaunchedEffect(controlsVisible, interaction, isPlaying, sheet, scrubMs, dragHint) {
        if (controlsVisible && isPlaying && sheet == null && scrubMs == null && dragHint.isBlank()) {
            delay(3200)
            controlsVisible = false
        }
    }

    LaunchedEffect(flash) {
        if (flash.isNotBlank()) {
            delay(650)
            flash = ""
        }
    }

    LaunchedEffect(vm.statusKey) {
        val key = vm.statusKey
        if (key > 0) {
            delay(2400)
            vm.clearStatus(key)
        }
    }

    BackHandler {
        if (sheet != null) {
            sheet = null
        } else {
            closePlayer()
        }
    }

    // --------------------------------------------------------------- layout

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).also { view ->
                    view.useController = false
                    view.player = player
                }
            },
            update = { view ->
                view.player = player
                view.resizeMode = if (vm.settings.fitMode == "cover") {
                    AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                } else {
                    AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (brightness < 1f) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = ((1f - brightness) * 0.85f).coerceIn(0f, 0.72f))),
            )
        }

        if (subtitleLines.isNotEmpty()) {
            val subtitleSettings = settings.subtitleSettings
            val top = subtitleSettings.position == "top"
            val size = (16f * (subtitleSettings.size.toFloatOrNull() ?: 1f))
            Column(
                modifier = Modifier
                    .align(if (top) Alignment.TopCenter else Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(
                        start = 24.dp,
                        end = 24.dp,
                        top = if (top) 76.dp else 0.dp,
                        bottom = if (top) 0.dp else 136.dp,
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (line in subtitleLines) {
                    Text(
                        text = line,
                        color = Color.White,
                        fontSize = size.sp,
                        lineHeight = (size * 1.25f).sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                            .background(Color.Black.copy(alpha = 0.62f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }

        // Touch layer for taps, double taps, long holds, scrubbing and edge swipes.
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(currentItem.id, settings.tapToToggle, durationMs) {
                    val width = size.width.toFloat().coerceAtLeast(1f)
                    val height = size.height.toFloat().coerceAtLeast(1f)
                    var longPressHandled = false
                    var leftHoldWasPlaying = false
                    detectTapGestures(
                        onPress = { offset ->
                            longPressHandled = false
                            val right = offset.x > width / 2f
                            leftHoldWasPlaying = false
                            val holdJob = scope.launch {
                                delay(420)
                                longPressHandled = true
                                if (right) {
                                    player.setPlaybackSpeed(2f)
                                    dragHint = "2\u00D7 speed"
                                } else {
                                    leftHoldWasPlaying = player.isPlaying
                                    if (player.isPlaying) player.pause()
                                    dragHint = "Rewind 2\u00D7"
                                    while (true) {
                                        val target = (player.currentPosition - 200L).coerceAtLeast(0L)
                                        player.seekTo(target)
                                        delay(100)
                                    }
                                }
                            }
                            try {
                                tryAwaitRelease()
                            } finally {
                                holdJob.cancel()
                                if (longPressHandled) {
                                    player.setPlaybackSpeed(vm.settings.speed)
                                    dragHint = ""
                                    if (!right && leftHoldWasPlaying) player.play()
                                    leftHoldWasPlaying = false
                                }
                            }
                        },
                        onTap = {
                            if (!longPressHandled) {
                                if (vm.settings.tapToToggle) {
                                    togglePlayback()
                                } else {
                                    controlsVisible = !controlsVisible
                                    if (controlsVisible) interaction += 1
                                }
                            }
                        },
                        onDoubleTap = { offset ->
                            val delta = if (offset.x < width / 2f) -10_000L else 10_000L
                            val dur = player.duration.takeIf { it > 0L }
                            val raw = player.currentPosition + delta
                            val target = if (dur != null) raw.coerceIn(0L, dur) else raw.coerceAtLeast(0L)
                            player.seekTo(target)
                            controller.seeked(target / 1000.0)
                            flashLeft = delta < 0
                            flash = if (delta < 0) "-10s" else "+10s"
                            poke()
                        },
                    )
                }
                .pointerInput(currentItem.id, durationMs) {
                    val width = size.width.toFloat().coerceAtLeast(1f)
                    val height = size.height.toFloat().coerceAtLeast(1f)
                    var mode = 0
                    var startX = 0f
                    var totalDx = 0f
                    var totalDy = 0f
                    var basePos = 0L
                    var baseBrightness = 1f
                    var baseVolume = 100
                    detectDragGestures(
                        onDragStart = { offset ->
                            startX = offset.x
                            totalDx = 0f
                            totalDy = 0f
                            mode = 0
                            basePos = player.currentPosition.coerceAtLeast(0L)
                            baseBrightness = brightness
                            baseVolume = vm.settings.volume
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            totalDx += dragAmount.x
                            totalDy += dragAmount.y
                            if (mode == 0) {
                                if (abs(totalDx) + abs(totalDy) >= 10f) {
                                    mode = when {
                                        abs(totalDx) > abs(totalDy) -> 1
                                        startX < width * 0.16f -> 2
                                        startX > width * 0.84f -> 3
                                        else -> 4
                                    }
                                }
                            }
                            when (mode) {
                                1 -> {
                                    val dur = durationMs
                                    if (dur > 0L) {
                                        val target = (basePos + (totalDx / width * dur).toLong()).coerceIn(0L, dur)
                                        scrubMs = target
                                        dragHint = "${timeText(target / 1000.0)} / ${timeText(dur / 1000.0)}"
                                        controlsVisible = true
                                    }
                                }
                                2 -> {
                                    val next = (baseBrightness + (-totalDy / height) * 0.9f).coerceIn(0.35f, 1f)
                                    brightness = next
                                    dragHint = "Brightness ${(next * 100).roundToInt()}%"
                                }
                                3 -> {
                                    val max = if (vm.settings.volumeBoost) 150 else 100
                                    val next = (baseVolume + (-totalDy / height) * max).roundToInt().coerceIn(0, max)
                                    if (next != vm.settings.volume) {
                                        vm.updateSettings { it.copy(volume = next) }
                                    }
                                    dragHint = "Volume $next%"
                                }
                                else -> {}
                            }
                        },
                        onDragEnd = {
                            if (mode == 1) {
                                finishScrub(scrubMs)
                            } else {
                                scrubMs = null
                                dragHint = ""
                                poke()
                            }
                        },
                        onDragCancel = {
                            scrubMs = null
                            dragHint = ""
                        },
                    )
                },
        )

        if (controlsVisible) {
            val maxVolume = if (settings.volumeBoost) 150 else 100
            // Top bar
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.78f), Color.Black.copy(alpha = 0.35f), Color.Transparent),
                        ),
                    )
                    .padding(horizontal = 12.dp)
                    .padding(top = 8.dp, bottom = 18.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBtn(Icons.Rounded.ArrowBack, "Close player", { closePlayer() })
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = folderLabel(currentItem.folder).uppercase(),
                            color = CinemaColors.Muted,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.9.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = currentItem.title,
                            color = CinemaColors.Ink,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconBtn(
                        icon = if (settings.volume == 0) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                        contentDescription = if (settings.volume == 0) "Unmute" else "Mute",
                        onClick = { toggleMute() },
                    )
                    Spacer(Modifier.width(6.dp))
                    IconBtn(
                        icon = Icons.Rounded.MoreVert,
                        contentDescription = "Playback options",
                        onClick = {
                            sheet = "all"
                            poke()
                        },
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Slider(
                        value = settings.volume.coerceIn(0, maxVolume).toFloat(),
                        onValueChange = { value ->
                            vm.updateSettings { it.copy(volume = value.roundToInt().coerceIn(0, maxVolume)) }
                            poke()
                        },
                        valueRange = 0f..maxVolume.toFloat(),
                        colors = SliderDefaults.colors(
                            thumbColor = CinemaColors.Ink,
                            activeTrackColor = CinemaColors.Accent,
                            inactiveTrackColor = Color.White.copy(alpha = 0.24f),
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${settings.volume.coerceIn(0, maxVolume)}%",
                        color = CinemaColors.InkDim,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.width(42.dp),
                    )
                }
            }

            // Centre transport
            Column(
                modifier = Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(30.dp),
                ) {
                    RoundControl(
                        icon = Icons.Rounded.FastRewind,
                        description = "Back 10 seconds",
                        size = 58.dp,
                        iconSize = 30.dp,
                        onClick = { seekBy(-10_000L) },
                    )
                    RoundControl(
                        icon = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        description = if (isPlaying) "Pause" else "Play",
                        size = 78.dp,
                        iconSize = 42.dp,
                        onClick = { togglePlayback() },
                    )
                    RoundControl(
                        icon = Icons.Rounded.FastForward,
                        description = "Forward 10 seconds",
                        size = 58.dp,
                        iconSize = 30.dp,
                        onClick = { seekBy(10_000L) },
                    )
                }
                if (showStartOver) {
                    Spacer(Modifier.height(16.dp))
                    PillButton(
                        text = "Start over",
                        onClick = {
                            player.seekTo(0L)
                            controller.seeked(0.0)
                            showStartOver = false
                            player.play()
                            vm.showStatus("Starting over")
                            poke()
                        },
                    )
                }
            }

            // Bottom controls
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f), Color.Black.copy(alpha = 0.9f)),
                        ),
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(top = 34.dp, bottom = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PillButton(
                        text = "Subtitles",
                        onClick = {
                            sheet = "subtitles"
                            poke()
                        },
                        icon = Icons.Rounded.Subtitles,
                    )
                    Spacer(Modifier.width(8.dp))
                    PillButton(
                        text = "Audio",
                        onClick = {
                            sheet = "audio"
                            poke()
                        },
                        icon = Icons.Rounded.MusicNote,
                    )
                    Spacer(Modifier.width(8.dp))
                    IconBtn(
                        icon = Icons.Rounded.ScreenRotation,
                        contentDescription = "Lock landscape",
                        onClick = { toggleRotation() },
                        active = landscapeLocked,
                    )
                }
                Spacer(Modifier.height(4.dp))
                TimelineBar(
                    positionMs = positionMs,
                    durationMs = durationMs,
                    bufferedMs = bufferedMs,
                    scrubMs = scrubMs,
                    onScrubStart = {
                        controlsVisible = true
                        interaction += 1
                    },
                    onScrubPreview = { value ->
                        scrubMs = value
                        dragHint = "${timeText(value / 1000.0)} / ${timeText(durationMs / 1000.0)}"
                    },
                    onScrubEnd = { target -> finishScrub(target) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconBtn(
                        icon = Icons.Rounded.SkipPrevious,
                        contentDescription = "Previous video",
                        enabled = currentIndex > 0,
                        onClick = {
                            if (currentIndex > 0) {
                                saveProgress()
                                currentIndex -= 1
                                poke()
                            }
                        },
                    )
                    Spacer(Modifier.weight(1f))
                    PillButton(
                        text = speedLabel(settings.speed),
                        onClick = {
                            sheet = "speed"
                            poke()
                        },
                        icon = Icons.Rounded.Speed,
                    )
                    Spacer(Modifier.width(8.dp))
                    IconBtn(
                        icon = Icons.Rounded.AspectRatio,
                        contentDescription = "Fit mode",
                        onClick = { toggleFit() },
                        active = settings.fitMode == "cover",
                    )
                    Spacer(Modifier.weight(1f))
                    IconBtn(
                        icon = Icons.Rounded.SkipNext,
                        contentDescription = "Next video",
                        enabled = currentIndex < queue.lastIndex,
                        onClick = {
                            if (currentIndex < queue.lastIndex) {
                                saveProgress()
                                currentIndex += 1
                                poke()
                            }
                        },
                    )
                }
            }
        }

        if (flash.isNotBlank()) {
            Box(
                modifier = Modifier
                    .align(if (flashLeft) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 28.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 16.dp, vertical = 20.dp),
            ) {
                Text(flash, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        if (dragHint.isNotBlank() && scrubMs == null) {
            Box(Modifier.align(Alignment.TopCenter).padding(top = 118.dp)) {
                StatusPill(dragHint)
            }
        }

        if (vm.status.isNotBlank()) {
            Box(Modifier.align(Alignment.TopCenter).padding(top = 118.dp)) {
                StatusPill(vm.status)
            }
        }
    }

    fun liveCaptionState(): String {
        val mode = captionMode(vm.settings.captionSettings.mode)
        if (mode.value == "off") return "Off"
        val status = vm.captions.status
        if (status != null && !status.available) return status.reason ?: "Unavailable right now"
        val info = vm.captions.modelInfo(vm.settings.captionSettings.model)
        if (info != null && !info.installed) return "${mode.label} \u00B7 model needs download"
        // Reading trackVersion and track.count here recomposes the sheet as live cues arrive.
        trackVersion
        return when (controller.phase) {
            "loading" -> "Loading the speech model\u2026"
            "running" -> if (track.count > 0) "Captioning \u00B7 ${track.count} lines" else "Listening\u2026"
            "ahead" -> "Captions are ahead of playback"
            "done" -> "Complete \u00B7 ${track.count} lines"
            "error" -> controller.message.ifBlank { "Live captions stopped." }
            else -> "${mode.label} \u00B7 starts with videos"
        }
    }

    val openSheet = sheet
    if (openSheet != null) {
        PlaybackSheet(
            vm = vm,
            mode = openSheet,
            onDismiss = { sheet = null },
            onSelectSpeed = { value -> selectSpeed(value) },
            audioOptions = audioOptions,
            onSelectAudio = { option -> selectAudio(option) },
            onPickSubtitle = { subtitlePicker.launch(arrayOf("*/*")) },
            onClearSubtitle = {
                track.unload()
                subtitleLines = emptyList()
                trackVersion++
                if (vm.settings.captionSettings.mode != "off") {
                    controller.start(
                        item = currentRef.value,
                        position = player.currentPosition.coerceAtLeast(0L) / 1000.0,
                        fresh = true,
                        track = track,
                        onTrackChanged = { trackVersion++ },
                    )
                }
                vm.showStatus("Subtitles off")
            },
            hasFileSubtitle = track.source == "file",
            subtitleName = track.name,
            subtitleCount = track.count,
            captionStateText = liveCaptionState(),
        )
    }
}

@Composable
private fun RoundControl(
    icon: ImageVector,
    description: String,
    size: androidx.compose.ui.unit.Dp,
    iconSize: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.45f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = Color.White,
            modifier = Modifier.size(iconSize),
        )
    }
}

