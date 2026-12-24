package com.myplayer.cinema.ui

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import androidx.media3.common.Tracks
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
import com.myplayer.cinema.util.TrackLabels
import com.myplayer.cinema.util.VolumeScale
import com.myplayer.cinema.util.folderLabel
import com.myplayer.cinema.util.timeText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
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
    val audioManager = remember(context) { context.getSystemService(AudioManager::class.java) }
    val streamMin = remember(audioManager) { audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC) }
    val streamMax = remember(audioManager) { audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }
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
    var subtitleOptions by remember { mutableStateOf<List<SubtitleOption>>(emptyList()) }
    var audioSessionId by remember { mutableStateOf(player.audioSessionId) }
    var enhancer by remember { mutableStateOf<LoudnessEnhancer?>(null) }
    // Live device state: media stream volume (boosted above 100% via LoudnessEnhancer)
    // and the real screen brightness, applied to the player window.
    var volumeIndex by remember {
        mutableStateOf(audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(streamMin, streamMax))
    }
    var volumePercent by remember {
        mutableStateOf(VolumeScale.percent(volumeIndex, streamMin, streamMax))
    }
    var lastAudiblePercent by remember {
        mutableStateOf(volumePercent.takeIf { it > 0 } ?: 50)
    }
    var brightnessPercent by remember { mutableStateOf(systemBrightnessPercent(context)) }
    var dragHint by remember { mutableStateOf("") }
    var flash by remember { mutableStateOf("") }
    var flashLeft by remember { mutableStateOf(false) }
    var landscapeLocked by remember { mutableStateOf(false) }

    fun poke() {
        controlsVisible = true
        interaction += 1
    }

    /** Changes the actual screen backlight for this window (restored when the player closes). */
    fun applyWindowBrightness(percent: Int) {
        val window = activity?.window ?: return
        val attrs = window.attributes
        attrs.screenBrightness = percent.coerceIn(1, 100) / 100f
        window.attributes = attrs
    }

    /** Sets the phone's real media volume; above 100% the stream stays at max and the enhancer boosts it. */
    fun setDeviceVolume(percent: Int) {
        val maxPercent = if (vm.settings.volumeBoost) 150 else 100
        val target = percent.coerceIn(0, maxPercent)
        val index = VolumeScale.index(target.coerceAtMost(100), streamMin, streamMax)
        if (index != volumeIndex) {
            val ok = runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0) }.isSuccess
            if (!ok) return
            volumeIndex = index
        }
        volumePercent = if (target > 100) target else VolumeScale.percent(index, streamMin, streamMax)
        if (volumePercent > 0) lastAudiblePercent = volumePercent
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

    fun refreshTrackOptions(tracks: Tracks = player.currentTracks) {
        val audioLabels = ArrayList<String>()
        val audioSelected = ArrayList<Boolean>()
        val textLabels = ArrayList<String>()
        val textSelected = ArrayList<Boolean>()
        var audioCount = 0
        var textCount = 0
        for (group in tracks.groups) {
            when (group.type) {
                C.TRACK_TYPE_AUDIO -> {
                    for (i in 0 until group.length) {
                        val format = group.getTrackFormat(i)
                        audioCount++
                        audioLabels.add(
                            TrackLabels.audio(
                                label = format.label,
                                language = format.language,
                                mime = format.sampleMimeType,
                                channels = format.channelCount,
                                trackNumber = audioCount,
                            ),
                        )
                        audioSelected.add(group.isTrackSelected(i))
                    }
                }
                C.TRACK_TYPE_TEXT -> {
                    for (i in 0 until group.length) {
                        val format = group.getTrackFormat(i)
                        textCount++
                        textLabels.add(
                            TrackLabels.subtitle(
                                label = format.label,
                                language = format.language,
                                mime = format.sampleMimeType,
                                trackNumber = textCount,
                            ),
                        )
                        textSelected.add(group.isTrackSelected(i))
                    }
                }
            }
        }
        val uniqueAudio = TrackLabels.unique(audioLabels)
        val uniqueSubtitles = TrackLabels.unique(textLabels)
        audioOptions = uniqueAudio.mapIndexed { index, label ->
            AudioOption(index, label, audioSelected[index])
        }
        subtitleOptions = uniqueSubtitles.mapIndexed { index, label ->
            SubtitleOption(index, label, textSelected[index])
        }
    }

    fun disableEmbeddedSubtitles() {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
        subtitleOptions = subtitleOptions.map { it.copy(selected = false) }
    }

    fun selectAudio(option: AudioOption) {
        var counter = 0
        for (group in player.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                if (counter == option.index) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                        .build()
                    audioOptions = audioOptions.map { it.copy(selected = it.index == option.index) }
                    vm.showStatus("Audio: ${option.label}")
                    if (track.source != "file" && subtitleOptions.none { it.selected } && vm.settings.captionSettings.mode != "off") {
                        controller.start(
                            item = currentRef.value,
                            position = player.currentPosition.coerceAtLeast(0L) / 1000.0,
                            fresh = true,
                            track = track,
                            onTrackChanged = { trackVersion++ },
                        )
                    }
                    poke()
                    return
                }
                counter++
            }
        }
    }

    fun selectSubtitle(option: SubtitleOption) {
        var counter = 0
        for (group in player.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until group.length) {
                if (counter == option.index) {
                    // Embedded container subtitles replace the sidecar/live overlay.
                    controller.stop()
                    track.unload()
                    subtitleLines = emptyList()
                    trackVersion++
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                        .build()
                    subtitleOptions = subtitleOptions.map { it.copy(selected = it.index == option.index) }
                    vm.showStatus("Subtitles: ${option.label}")
                    poke()
                    return
                }
                counter++
            }
        }
    }

    fun clearSubtitles() {
        disableEmbeddedSubtitles()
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
        } else {
            controller.stop()
        }
        vm.showStatus("Subtitles off")
        poke()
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
        if (volumePercent == 0) {
            setDeviceVolume(lastAudiblePercent.coerceAtLeast(1))
            vm.showStatus("Unmuted")
        } else {
            setDeviceVolume(0)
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
                    disableEmbeddedSubtitles()
                    controller.stop()
                    val name = com.myplayer.cinema.data.MediaRepository.displayNameOf(context, uri) ?: "Subtitles"
                    track.load(name, parsed)
                    subtitleLines = emptyList()
                    trackVersion++
                    vm.showStatus("Subtitles: ${parsed.size} lines")
                    poke()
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
        audioOptions = emptyList()
        subtitleOptions = emptyList()
        controller.stop(false)
        track.unload()
        trackVersion++
        // Container subtitles stay hidden until picked from the Subtitles sheet.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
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
            val embeddedSubtitleActive = subtitleOptions.any { it.selected }
            if (track.source != "file" && !embeddedSubtitleActive) {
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
                if (state == Player.STATE_READY) refreshTrackOptions()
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

            override fun onTracksChanged(tracks: Tracks) {
                refreshTrackOptions(tracks)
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

    // Keep the player UI in sync when the phone's volume buttons or another app
    // change the media volume while the player is open.
    LaunchedEffect(audioManager, streamMin, streamMax) {
        while (true) {
            val actual = runCatching { audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) }
                .getOrNull()
                ?.coerceIn(streamMin, streamMax)
            if (actual != null && actual != volumeIndex) {
                volumeIndex = actual
                volumePercent = VolumeScale.percent(actual, streamMin, streamMax)
                if (volumePercent > 0) lastAudiblePercent = volumePercent
            }
            delay(200)
        }
    }

    // Turning the boost off drops a boosted level back to the device maximum.
    LaunchedEffect(settings.volumeBoost) {
        val maxPercent = if (settings.volumeBoost) 150 else 100
        if (volumePercent > maxPercent) setDeviceVolume(maxPercent)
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

    LaunchedEffect(enhancer, settings.volumeBoost, volumePercent) {
        val effect = enhancer ?: return@LaunchedEffect
        val gain = if (settings.volumeBoost) VolumeScale.boostGainMb(volumePercent) else 0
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
            // Hand brightness back to the phone's system setting.
            if (window != null) {
                val attrs = window.attributes
                attrs.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = attrs
            }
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
                    var baseBrightness = 100
                    var baseVolume = 0
                    detectDragGestures(
                        onDragStart = { offset ->
                            startX = offset.x
                            totalDx = 0f
                            totalDy = 0f
                            mode = 0
                            basePos = player.currentPosition.coerceAtLeast(0L)
                            baseBrightness = brightnessPercent
                            baseVolume = volumePercent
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
                                    val next = (baseBrightness + (-totalDy / height) * 100f)
                                        .roundToInt()
                                        .coerceIn(1, 100)
                                    if (next != brightnessPercent) {
                                        brightnessPercent = next
                                        applyWindowBrightness(next)
                                    }
                                    dragHint = "Brightness $brightnessPercent%"
                                }
                                3 -> {
                                    val max = if (vm.settings.volumeBoost) 150 else 100
                                    val next = (baseVolume + (-totalDy / height) * max)
                                        .roundToInt()
                                        .coerceIn(0, max)
                                    if (next != volumePercent) setDeviceVolume(next)
                                    dragHint = "Volume $volumePercent%"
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
                    .padding(top = 8.dp, bottom = 10.dp),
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
                        icon = if (volumePercent == 0) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                        contentDescription = if (volumePercent == 0) "Unmute" else "Mute",
                        onClick = { toggleMute() },
                    )
                    VolumeSeekBar(
                        percent = volumePercent.coerceIn(0, maxVolume),
                        maxPercent = maxVolume,
                        onPercentChange = { value ->
                            setDeviceVolume(value)
                            poke()
                        },
                        modifier = Modifier.width(84.dp),
                    )
                    Text(
                        text = "${volumePercent.coerceIn(0, maxVolume)}%",
                        color = CinemaColors.InkDim,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.width(30.dp),
                    )
                    IconBtn(
                        icon = Icons.Rounded.MoreVert,
                        contentDescription = "Playback options",
                        onClick = {
                            refreshTrackOptions()
                            sheet = "all"
                            poke()
                        },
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
                    horizontalArrangement = Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PillButton(
                        text = "Subtitles",
                        onClick = {
                            refreshTrackOptions()
                            sheet = "subtitles"
                            poke()
                        },
                        icon = Icons.Rounded.Subtitles,
                    )
                    Spacer(Modifier.width(8.dp))
                    PillButton(
                        text = "Audio",
                        onClick = {
                            refreshTrackOptions()
                            sheet = "audio"
                            poke()
                        },
                        icon = Icons.Rounded.MusicNote,
                    )
                    Spacer(Modifier.weight(1f))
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
            subtitleOptions = subtitleOptions,
            onSelectSubtitle = { option -> selectSubtitle(option) },
            onPickSubtitle = { subtitlePicker.launch(arrayOf("*/*")) },
            onClearSubtitle = { clearSubtitles() },
            hasFileSubtitle = track.source == "file",
            subtitleName = track.name,
            subtitleCount = track.count,
            captionStateText = liveCaptionState(),
        )
    }
}

/** Current system brightness on the standard 0..255 scale, expressed as 1..100%. */
private fun systemBrightnessPercent(context: Context): Int {
    val raw = runCatching {
        AndroidSettings.System.getInt(context.contentResolver, AndroidSettings.System.SCREEN_BRIGHTNESS)
    }.getOrDefault(128)
    return (raw.coerceIn(0, 255) * 100f / 255f).roundToInt().coerceIn(1, 100)
}

/**
 * Compact volume seeker styled like [TimelineBar]: thin rounded rail, white
 * circular thumb and the accent fill. Tap or drag anywhere on the bar.
 */
@Composable
private fun VolumeSeekBar(
    percent: Int,
    maxPercent: Int,
    onPercentChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val limit = maxPercent.coerceAtLeast(1)
    val fraction = (percent.toFloat() / limit.toFloat()).coerceIn(0f, 1f)
    val onChange by rememberUpdatedState(onPercentChange)
    val limitState by rememberUpdatedState(limit)
    var dragging by remember { mutableStateOf(false) }
    val insetPx = with(LocalDensity.current) { 8.dp.toPx() }

    fun percentAt(x: Float, width: Int): Int {
        val usable = (width - insetPx * 2f).coerceAtLeast(1f)
        val f = ((x - insetPx) / usable).coerceIn(0f, 1f)
        return (f * limitState).roundToInt().coerceIn(0, limitState)
    }

    Canvas(
        modifier = modifier
            .height(30.dp)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    if (size.width > 0) onChange(percentAt(offset.x, size.width))
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        dragging = true
                        if (size.width > 0) onChange(percentAt(offset.x, size.width))
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        if (size.width > 0) onChange(percentAt(change.position.x, size.width))
                    },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                )
            },
    ) {
        val centerY = size.height / 2f
        val trackHeight = 4.dp.toPx()
        val corner = CornerRadius(trackHeight / 2f, trackHeight / 2f)
        val railWidth = (size.width - insetPx * 2f).coerceAtLeast(1f)
        drawRoundRect(
            color = Color.White.copy(alpha = 0.2f),
            topLeft = Offset(insetPx, centerY - trackHeight / 2f),
            size = Size(railWidth, trackHeight),
            cornerRadius = corner,
        )
        if (fraction > 0f) {
            drawRoundRect(
                color = CinemaColors.Accent,
                topLeft = Offset(insetPx, centerY - trackHeight / 2f),
                size = Size(railWidth * fraction, trackHeight),
                cornerRadius = corner,
            )
        }
        drawCircle(
            color = Color.White,
            radius = (if (dragging) 7.dp.toPx() else 6.dp.toPx()),
            center = Offset(insetPx + railWidth * fraction, centerY),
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

