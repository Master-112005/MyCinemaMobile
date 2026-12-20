// Player view.
//
// A touch-first rebuild of the desktop CinemaPlayer control layer:
// auto-hiding chrome, double-tap seeking, resume, speed, fit, sidecar
// subtitles, and next/previous inside the current shelf.

import { $, el, on } from './core/dom.js';
import { icon } from './core/icons.js';
import { clamp, timeText } from './core/format.js';
import {
  clearResume,
  getResume,
  getSettings,
  patchSettings,
  saveResume
} from './core/store.js';
import { haptic, keepAwake, lockOrientation, setStatusBarHidden, unlockOrientation } from './core/platform.js';
import { parseSubtitles, SubtitleTrack, SUBTITLE_POSITIONS, SUBTITLE_SIZES } from './media/subtitles.js';
import { CAPTION_MODES, LiveCaptions, captionSettingsFrom, describeCaptionState } from './media/captions.js';
import { AlternateAudio, listAudioTracks, prepareAudioTrack } from './media/audio-tracks.js';
import { getPoster } from './media/poster.js';
import { mediaSource } from './media/index.js';
import { clearStatus } from './core/toast.js';

const SPEEDS = [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2];

const HIDE_DELAY = 3200;
const TAP_WINDOW = 250;
// Writing the resume map means serialising the whole map to localStorage.
// Once every 3.5 s was enough to make flings and seeks hitch on Android; 8 s
// is still far more precise than anyone needs when returning to a video.
const SAVE_INTERVAL = 8000;

export function createPlayerView({ onRequestClose }) {
  const dom = {
    view: $('#playerView'),
    element: $('#player'),
    video: $('#video'),
    stage: $('#stage'),
    title: $('#playerTitle'),
    kicker: $('#playerKicker'),
    back: $('#backButton'),
    more: $('#moreButton'),
    transport: $('#transport'),
    toggle: $('#togglePlay'),
    skipBack: $('#skipBack'),
    skipForward: $('#skipForward'),
    seek: $('#seek'),
    seekBuffer: $('#seekBuffer'),
    seekFill: $('#seekFill'),
    seekKnob: $('#seekKnob'),
    seekHint: $('#seekHint'),
    currentTime: $('#currentTime'),
    remainingTime: $('#remainingTime'),
    prev: $('#prevVideo'),
    next: $('#nextVideo'),
    subtitlesButton: $('#subtitlesButton'),
    audioButton: $('#audioButton'),
    speedButton: $('#speedButton'),
    speedBadge: $('#speedBadge'),
    muteButton: $('#muteButton'),
    topVolume: $('#topVolume'),
    volumeGroup: $('#volumeGroup'),
    volumeSlider: $('#volumeSlider'),
    volumeValue: $('#volumeValue'),
    volumeState: $('#volumeState'),
    volumeBoostToggle: $('#volumeBoostToggle'),
    fitButton: $('#fitButton'),
    rotateQuick: $('#rotateQuick'),
    resumePill: $('#resumePill'),
    status: $('#playerStatus'),
    error: $('#playerError'),
    subtitleLayer: $('#subtitleLayer'),
    flashLeft: $('#tapFlashLeft'),
    flashRight: $('#tapFlashRight'),
    fastSeek: $('#fastSeek'),
    fastSeekIcon: $('#fastSeekIcon'),
    fastSeekTime: $('#fastSeekTime'),
    fastSeekTotal: $('#fastSeekTotal'),
    gestureHud: $('#gestureHud'),
    gestureHudIcon: $('#gestureHudIcon'),
    gestureHudFill: $('#gestureHudFill'),
    gestureHudValue: $('#gestureHudValue'),
    sheet: $('#playerSheet'),
    sheetTitle: $('#playerSheetTitle'),
    sheetBackdrop: $('#playerSheetBackdrop'),
    sheetClose: $('#playerSheetClose'),
    speedOptions: $('#speedOptions'),
    audioTrackOptions: $('#audioTrackOptions'),
    audioTrackState: $('#audioTrackState'),
    audioTrackHint: $('#audioTrackHint'),
    subtitlePositionOptions: $('#subtitlePositionOptions'),
    subtitleSizeOptions: $('#subtitleSizeOptions'),
    subtitleState: $('#subtitleState'),
    loadSubtitle: $('#loadSubtitle'),
    subtitleInput: $('#subtitleInput'),
    captionState: $('#captionState'),
    captionModeOptions: $('#captionModeOptions'),
    captionModelOptions: $('#captionModelOptions'),
    captionHint: $('#captionHint'),
    captionDownloadRow: $('#captionDownloadRow'),
    captionDownloadText: $('#captionDownloadText'),
    captionDownload: $('#captionDownload'),
    captionProgress: $('#captionProgress')
  };

  const subtitles = new SubtitleTrack(dom.subtitleLayer);
  const liveCaptions = new LiveCaptions({
    subtitles,
    getConfig: captionConfig,
    onChange: () => {
      updateSubtitleState();
      renderCaptionStatus();
    }
  });
  // <video> can only ever play the container's first audio track. An alternate
  // one is carried by a hidden <audio> element kept in step with the picture.
  const altAudio = new AlternateAudio(dom.video, {
    getVolume: () => (muted ? 0 : volumeLevel),
    // Until the whole track is ready only a window of it is loaded; seeking or
    // playing past that window asks for the part around the playhead.
    onNeedAudio: (time) => void fetchAudioSegment(time),
    onError: () => {
      // A live alternate track failed (audio focus loss, transient error, or a
      // source that vanished). Fall back to the container's default audio
      // instead of leaving the picture silent, and move captions with it.
      selectedAudioTrack = null;
      applyVolume();
      renderAudioChips();
      updateAudioState();
      setStatus('Audio track failed · switched back to default', 2800);
      void startLiveCaptions({ fresh: true });
    }
  });

  let settings = getSettings();
  let queue = { items: [], index: 0 };
  let item = null;
  let open = false;
  let hideTimer = 0;
  let statusTimer = 0;
  let tapTimer = 0;
  let lastSave = 0;
  let seeking = false;
  let wasPlayingBeforeScrub = false;
  let scrubTime = -1; // pending horizontal-scrub position, -1 when not scrubbing
  let releaseWakeLock = null;
  let resumeTarget = null;
  let landscapeLocked = false;
  let sheetOpen = false;
  let sheetMode = 'all';
  const MAX_VOLUME = 150;
  const BASE_VOLUME = 100;
  let volumeLevel = clamp(Number(settings.volume) || 100, 0, MAX_VOLUME);
  let lastAudible = volumeLevel || 100;
  let muted = false;
  // Web Audio is only created when the user asks for more than 100%. Until
  // then the element's own volume stays in charge, which avoids the autoplay
  // and routing quirks of an audio graph on Android.
  let audioGraph = null;
  let boostGain = null;
  let audioGraphFailed = false;
  // Incremented on every open/close. Async stream resolution is slow for SAF
  // documents (the file may be copied), so a stale answer must not clobber the
  // video the user opened afterwards.
  let openToken = 0;
  let wakeRequest = null;
  // Audio-track picker state. The list is read once per video (the native
  // plugin probes the container), and `audioLoadedFor` remembers which item it
  // belongs to so reopening the sheet does not re-scan.
  let audioTracks = [];
  let audioTrackReason = '';
  let audioBusy = false;
  let audioReadToken = 0;
  let audioSwitchToken = 0;
  // Starting a track prepares ~90 s around the playhead first (about a second)
  // so the sound changes at once; the whole track is finished in the background.
  const AUDIO_WINDOW_SECONDS = 90;
  let audioFull = false;
  let segmentBusy = false;
  let segmentFailures = 0;
  let audioLoadedFor = '';
  let selectedAudioTrack = null;

  // ---------- helpers ----------

  function currentItem() {
    return queue.items[queue.index] || null;
  }

  function setStatus(message, hold = 1400) {
    clearTimeout(statusTimer);
    dom.status.textContent = message;
    dom.status.classList.add('is-visible');
    statusTimer = setTimeout(() => dom.status.classList.remove('is-visible'), hold);
  }

  function showError(message) {
    dom.error.textContent = message;
    dom.error.hidden = false;
  }

  function clearError() {
    dom.error.hidden = true;
    dom.error.textContent = '';
  }

  function controlsVisible() {
    return !dom.element.classList.contains('controls-hidden');
  }

  function showControls(persist = false) {
    dom.element.classList.remove('controls-hidden');
    clearTimeout(hideTimer);
    if (!persist && !videoPaused()) scheduleHide();
  }

  function hideControls() {
    dom.element.classList.add('controls-hidden');
    closeSheet();
  }

  function scheduleHide() {
    clearTimeout(hideTimer);
    if (videoPaused() || sheetOpen) return;
    hideTimer = setTimeout(hideControls, HIDE_DELAY);
  }

  function videoPaused() {
    return dom.video.paused;
  }

  // ---------- resume ----------

  function persistPosition(force = false) {
    if (!item) return;
    const now = Date.now();
    if (!force && now - lastSave < SAVE_INTERVAL) return;
    lastSave = now;
    const duration = dom.video.duration;
    if (!Number.isFinite(duration) || duration <= 0) return;
    saveResume(item.id, dom.video.currentTime, duration);
  }

  // ---------- playback ----------

  async function openItem(nextItem, { autoplay = true, resume = true } = {}) {
    const token = ++openToken;
    item = nextItem;
    clearError();
    dom.error.hidden = true;
    dom.element.classList.add('is-loading');
    dom.resumePill.hidden = true;
    resumeTarget = null;
    dom.video.removeAttribute('poster');
    void liveCaptions.stop();
    subtitles.unload();
    updateSubtitleState();
    resetAudioTrack();

    dom.title.textContent = item.title;
    dom.kicker.textContent = item.folder || 'Now playing';
    document.title = `${item.title} · MyCinema`;

    const source = mediaSource();
    let url = '';
    try {
      url = (await source?.streamUrlFor?.(item)) || source?.streamUrl?.(item) || item.url || '';
    } catch {
      url = '';
    }
    // The user opened another video (or closed the player) while the stream was
    // being resolved. That request now owns the element.
    if (token !== openToken) return;

    if (!url) {
      dom.element.classList.remove('is-loading');
      showError('This video is no longer available. Re-import it to continue.');
      return;
    }

    dom.video.src = url;
    dom.video.playbackRate = Number(settings.speed) || 1;
    updateSpeedBadge();
    updateNavButtons();
    resetTimeline();

    // Try a cached/native thumbnail as a first frame so the screen is never blank.
    void getPoster(item.id, {
      url,
      thumb: source?.thumbnailFor ? () => source.thumbnailFor(item) : null
    }).then((poster) => {
      if (token !== openToken) return;
      if (poster && item?.id === nextItem.id && !dom.video.videoWidth) {
        dom.video.poster = poster;
      }
    });

    if (resume) {
      const saved = getResume(item.id);
      if (saved) resumeTarget = saved;
    }

    if (autoplay) {
      try {
        await dom.video.play();
      } catch {
        // Autoplay is allowed for muted content; if the browser still blocks
        // it we simply leave the big play button visible.
        dom.toggle.dataset.state = 'paused';
      }
    }
  }

  function resetTimeline() {
    dom.currentTime.textContent = '0:00';
    dom.remainingTime.textContent = '-0:00';
    dom.seekFill.style.width = '0%';
    dom.seekBuffer.style.width = '0%';
    dom.seekKnob.style.left = '0%';
  }

  function updateNavButtons() {
    dom.prev.disabled = queue.index <= 0;
    dom.next.disabled = queue.index >= queue.items.length - 1;
    dom.prev.style.opacity = dom.prev.disabled ? '0.35' : '';
    dom.next.style.opacity = dom.next.disabled ? '0.35' : '';
  }

  function updateSpeedBadge() {
    if (!dom.speedBadge) return;
    const speed = Number(settings.speed) || 1;
    dom.speedBadge.textContent = speed === 1 ? '1×' : `${speed}×`;
    dom.speedBadge.style.display = speed === 1 ? 'none' : '';
  }

  function updateMuteIcon() {
    if (!dom.muteButton) return;
    dom.muteButton.innerHTML = icon(muted ? 'mute' : 'volume');
    dom.muteButton.setAttribute('aria-label', muted ? 'Unmute' : 'Mute');
  }

  // ---------- volume ----------

  function boostEnabled() {
    return settings.volumeBoost === true;
  }

  function maxVolume() {
    // The slider mirrors the desktop player: it only reaches past 100% while
    // the "Volume above 100%" switch is on.
    return boostEnabled() ? MAX_VOLUME : BASE_VOLUME;
  }

  function ensureBoostGraph() {
    if (audioGraph || audioGraphFailed) return audioGraph;
    const Ctx = window.AudioContext || window.webkitAudioContext;
    if (!Ctx) {
      audioGraphFailed = true;
      return null;
    }
    try {
      audioGraph = new Ctx();
      const source = audioGraph.createMediaElementSource(dom.video);
      boostGain = audioGraph.createGain();
      boostGain.gain.value = 1;
      source.connect(boostGain).connect(audioGraph.destination);
    } catch {
      // Some WebViews refuse to route the media element. Staying at normal
      // loudness is better than silence.
      audioGraphFailed = true;
      try {
        audioGraph?.close();
      } catch {
        /* ignore */
      }
      audioGraph = null;
      boostGain = null;
    }
    return audioGraph;
  }

  function applyVolume() {
    const percent = muted ? 0 : volumeLevel;
    if (percent > 100) {
      const graph = ensureBoostGraph();
      if (graph && boostGain) {
        if (graph.state === 'suspended') void graph.resume();
        boostGain.gain.value = percent / 100;
        dom.video.volume = 1;
      } else {
        // No amplification path available: cap at the element's maximum.
        dom.video.volume = 1;
      }
    } else {
      if (boostGain) {
        boostGain.gain.value = 1;
        resumeAudioGraph();
      }
      dom.video.volume = percent / 100;
    }
    // A swapped-in audio track lives on its own element and has to follow the
    // same level (and the same above-100% boost) as the picture.
    altAudio.applyVolume();
  }

  function updateVolumeUI() {
    const percent = Math.round(volumeLevel);
    if (dom.volumeSlider) {
      dom.volumeSlider.max = String(maxVolume());
      dom.volumeSlider.value = String(percent);
    }
    if (dom.volumeValue) dom.volumeValue.textContent = `${percent}%`;
    if (dom.volumeBoostToggle) dom.volumeBoostToggle.checked = boostEnabled();
    if (dom.volumeState) {
      const mode = percent > 100 ? 'boosted' : boostEnabled() ? 'boost on' : 'boost off';
      dom.volumeState.textContent = `Volume ${percent}% · ${mode}`;
    }
    dom.topVolume?.classList.toggle('is-boosted', percent > 100);
  }

  function setVolume(percent, { feedback = false, persist = true } = {}) {
    volumeLevel = clamp(Math.round(Number(percent) || 0), 0, maxVolume());
    if (volumeLevel > 0) {
      lastAudible = volumeLevel;
      muted = false;
    } else {
      muted = true;
    }
    if (persist) settings = patchSettings({ volume: volumeLevel });
    applyVolume();
    updateMuteIcon();
    updateVolumeUI();
    if (feedback) setStatus(`${volumeLevel}%`);
  }

  // The switch in the sheet only decides whether the top-right slider may go
  // past 100%. Turning it off pulls the level back to normal loudness.
  function setVolumeBoost(enabled) {
    settings = patchSettings({ volumeBoost: enabled });
    if (!enabled && volumeLevel > BASE_VOLUME) {
      volumeLevel = BASE_VOLUME;
      lastAudible = BASE_VOLUME;
      settings = patchSettings({ volume: volumeLevel });
    }
    applyVolume();
    updateVolumeUI();
  }

  function resumeAudioGraph() {
    if (audioGraph?.state === 'suspended') void audioGraph.resume();
  }

  async function play() {
    try {
      await dom.video.play();
    } catch {
      /* ignore */
    }
  }

  function pause() {
    dom.video.pause();
  }

  function togglePlay() {
    if (dom.video.paused) void play();
    else pause();
    showControls();
  }

  function seekBy(seconds, { feedback = true } = {}) {
    const duration = dom.video.duration;
    if (!Number.isFinite(duration) || duration <= 0) return;
    const lastFrame = Math.max(0, duration - 0.25);
    const next = clamp(dom.video.currentTime + seconds, 0, lastFrame);
    dom.video.currentTime = next;
    if (feedback) setStatus(seconds > 0 ? `+${seconds}s` : `${seconds}s`);
    showControls();
    updateTimeline();
  }

  function goTo(index) {
    if (index < 0 || index >= queue.items.length) return;
    persistPosition(true);
    queue.index = index;
    void openItem(queue.items[index], { autoplay: true, resume: true });
    showControls();
  }

  function next() {
    if (queue.index < queue.items.length - 1) goTo(queue.index + 1);
    else setStatus('End of shelf');
  }

  function prev() {
    // Match the usual media convention: restart the video first.
    if (dom.video.currentTime > 4) {
      dom.video.currentTime = 0;
      setStatus('Restarted');
      return;
    }
    if (queue.index > 0) goTo(queue.index - 1);
  }

  // ---------- timeline ----------

  function updateTimeline() {
    const duration = Number(dom.video.duration) || 0;
    const current = Number(dom.video.currentTime) || 0;

    if (!seeking && scrubTime < 0) {
      dom.currentTime.textContent = timeText(current);
      dom.remainingTime.textContent = `-${timeText(Math.max(0, duration - current))}`;
      const percent = duration ? (current / duration) * 100 : 0;
      dom.seekFill.style.width = `${percent}%`;
      dom.seekKnob.style.left = `${percent}%`;
    }

    const buffered = dom.video.buffered;
    if (buffered?.length && duration) {
      dom.seekBuffer.style.width = `${(buffered.end(buffered.length - 1) / duration) * 100}%`;
    }

    subtitles.update(current);
    liveCaptions.tick(current);
  }

  function seekFromPointer(event) {
    const rect = dom.seek.getBoundingClientRect();
    const ratio = clamp((event.clientX - rect.left) / rect.width, 0, 1);
    const duration = Number(dom.video.duration) || 0;
    if (!duration) return 0;
    const target = ratio * duration;
    dom.seekFill.style.width = `${ratio * 100}%`;
    dom.seekKnob.style.left = `${ratio * 100}%`;
    dom.currentTime.textContent = timeText(target);
    dom.remainingTime.textContent = `-${timeText(Math.max(0, duration - target))}`;
    dom.seekHint.textContent = timeText(target);
    return target;
  }

  let pendingSeek = -1;
  on(dom.seek, 'pointerdown', (event) => {
    if (!Number.isFinite(dom.video.duration)) return;
    seeking = true;
    wasPlayingBeforeScrub = !dom.video.paused;
    dom.seek.classList.add('is-scrubbing');
    try {
      dom.seek.setPointerCapture?.(event.pointerId);
    } catch {
      /* synthetic pointers and some WebViews cannot capture; dragging still works */
    }
    seekFromPointer(event);
  });

  on(dom.seek, 'pointermove', (event) => {
    if (!seeking) return;
    pendingSeek = seekFromPointer(event);
    showControls(true);
  });

  function finishSeek() {
    if (!seeking) return;
    seeking = false;
    dom.seek.classList.remove('is-scrubbing');
    if (Number.isFinite(pendingSeek) && pendingSeek >= 0) dom.video.currentTime = pendingSeek;
    pendingSeek = -1;
    updateTimeline();
    if (wasPlayingBeforeScrub) void play();
    scheduleHide();
  }

  on(dom.seek, 'pointerup', finishSeek);
  on(dom.seek, 'pointercancel', finishSeek);
  on(dom.seek, 'lostpointercapture', finishSeek);

  // ---------- tap, double-tap, swipe and press & hold ----------
  //
  //   tap                         → show/hide the controls (or play/pause, per settings)
  //   double tap                  → ±10 s, on the half that was tapped
  //   horizontal drag anywhere    → scrub proportionally through the timeline;
  //                                 the selected position applies on release
  //   swipe up / down, far left   → brighter / dimmer picture
  //   swipe up / down, far right  → louder / quieter
  //   press & hold right          → keep playing, but at 2× until the finger lifts
  //                                 (YouTube-style fast-forward: no pause, no seek jump)
  //   press & hold left           → rewind the picture at 2× while the finger stays down,
  //                                 then continue from the new position on release

  const HOLD_DELAY = 300; // ms a press must last before it becomes a hold
  const HOLD_RATE = 2; // playback multiplier while holding
  const HOLD_SLOP = 16; // px of movement tolerated before the hold starts
  const HOLD_ABORT = 64; // vertical px that cancels an active hold
  const HOLD_STEP = 0.2; // smallest rewind seek applied, in seconds
  const HOLD_PAINT = 100; // ms between timeline refreshes while holding

  const SWIPE_SLOP = 14; // px a drag travels before it is classified
  const EDGE_RATIO = 0.16; // far-left / far-right share of the stage that is an edge strip
  const EDGE_TRAVEL = 0.6; // fraction of the stage height for a full edge sweep
  const BRIGHTNESS_MIN = 0.3;
  const BRIGHTNESS_MAX = 2;
  const HUD_LINGER = 650; // ms the gesture readout lingers after the finger lifts

  let hold = null;
  // Single finger tracked from touchdown; decides between proportional timeline
  // scrubbing, an edge brightness/volume drag and the press & hold above.
  let swipe = null;
  let brightness = 1;
  let suppressTapUntil = 0;
  let tapCount = 0;
  let gestureHudTimer = 0;

  function stageSide(event) {
    const rect = dom.stage.getBoundingClientRect();
    return event.clientX < rect.left + rect.width / 2 ? -1 : 1;
  }

  /** Which edge strip a touch starts in: 'brightness' (far left), 'volume' (far right) or 'center'. */
  function stageZone(event) {
    const rect = dom.stage.getBoundingClientRect();
    if (!rect.width) return 'center';
    const ratio = (event.clientX - rect.left) / rect.width;
    if (ratio <= EDGE_RATIO) return 'brightness';
    if (ratio >= 1 - EDGE_RATIO) return 'volume';
    return 'center';
  }

  function applyBrightness() {
    // The WebView cannot reach the panel backlight, so brightness is a filter
    // on the picture itself — controls and subtitles stay fully readable.
    dom.video.style.filter = brightness === 1 ? '' : `brightness(${brightness.toFixed(2)})`;
  }

  function paintGestureHud(kind) {
    if (!dom.gestureHud) return;
    clearTimeout(gestureHudTimer);
    const isBrightness = kind === 'brightness';
    const fill = isBrightness
      ? (brightness - BRIGHTNESS_MIN) / (BRIGHTNESS_MAX - BRIGHTNESS_MIN)
      : volumeLevel / Math.max(1, maxVolume());
    dom.gestureHud.hidden = false;
    dom.gestureHud.dataset.kind = kind;
    dom.gestureHudIcon.innerHTML = icon(
      isBrightness ? 'brightness' : muted || volumeLevel <= 0 ? 'mute' : 'volume'
    );
    dom.gestureHudFill.style.width = `${clamp(fill, 0, 1) * 100}%`;
    dom.gestureHudValue.textContent = `${Math.round(isBrightness ? brightness * 100 : volumeLevel)}%`;
  }

  function hideGestureHud(linger = HUD_LINGER) {
    clearTimeout(gestureHudTimer);
    gestureHudTimer = setTimeout(() => {
      if (dom.gestureHud) dom.gestureHud.hidden = true;
    }, linger);
  }

  /**
   * Live readout while dragging horizontally across the stage. The playhead
   * itself is left alone until the finger lifts, so the preview stays smooth.
   */
  function paintScrubPreview(seconds, dx) {
    const duration = Number(dom.video.duration) || 0;
    const percent = duration ? clamp(seconds / duration, 0, 1) * 100 : 0;
    dom.seekFill.style.width = `${percent}%`;
    dom.seekKnob.style.left = `${percent}%`;
    dom.currentTime.textContent = timeText(seconds);
    dom.remainingTime.textContent = `-${timeText(Math.max(0, duration - seconds))}`;

    dom.fastSeek.hidden = false;
    dom.fastSeek.classList.add('is-scrub');
    dom.fastSeek.dataset.dir = dx < 0 ? 'back' : 'forward';
    dom.fastSeekIcon.innerHTML = icon(dx < 0 ? 'rewind' : 'fastForward');
    dom.fastSeekTime.textContent = timeText(seconds);
    dom.fastSeekTotal.textContent = `/ ${timeText(duration)}`;
  }

  function scrubTo(clientX) {
    if (!swipe) return;
    const duration = Number(dom.video.duration) || 0;
    if (!duration) return;
    // A full stage-width drag covers the whole timeline, so the reached
    // position is proportional to finger movement in both directions.
    const dx = clientX - swipe.startX;
    const target = clamp(swipe.startTime + (dx / swipe.stageWidth) * duration, 0, duration);
    swipe.targetTime = target;
    scrubTime = target;
    paintScrubPreview(target, dx);
  }

  function clearScrubPreview() {
    scrubTime = -1;
    dom.fastSeek.hidden = true;
    dom.fastSeek.classList.remove('is-scrub');
    dom.fastSeekTotal.textContent = '';
  }

  function dragEdgeTo(clientY) {
    if (!swipe) return;
    // Upward drag increases, downward decreases. A full sweep is EDGE_TRAVEL
    // of the stage height, so the same finger travel means the same change on
    // every screen size.
    const travel = Math.max(120, swipe.rectHeight * EDGE_TRAVEL);
    const ratio = clamp((swipe.startY - clientY) / travel, -1, 1);
    if (swipe.zone === 'brightness') {
      brightness = clamp(
        swipe.startBrightness + ratio * (BRIGHTNESS_MAX - BRIGHTNESS_MIN),
        BRIGHTNESS_MIN,
        BRIGHTNESS_MAX
      );
      applyBrightness();
      paintGestureHud('brightness');
    } else {
      const max = maxVolume();
      setVolume(clamp(swipe.startVolume + ratio * max, 0, max), { persist: false });
      paintGestureHud('volume');
    }
  }

  function beginHold() {
    if (!hold) return;
    const duration = Number(dom.video.duration) || 0;
    const current = Number(dom.video.currentTime) || 0;
    if (!duration) {
      hold = null;
      return;
    }

    hold.active = true;
    if (swipe) swipe.mode = 'hold';
    hold.base = current;
    hold.applied = current;
    hold.startedAt = performance.now();
    hold.lastPaint = 0;
    hold.wasPlaying = !dom.video.paused;
    // The only branch that advances by playing is "hold right while playing".
    hold.playing = hold.direction > 0 && hold.wasPlaying;

    clearTimeout(hideTimer);
    dom.element.classList.remove('controls-hidden');
    dom.element.classList.add('is-holding');
    clearTimeout(statusTimer);
    dom.status.classList.remove('is-visible');
    dom.fastSeek.classList.remove('is-scrub');
    dom.fastSeekTotal.textContent = '';
    dom.fastSeek.hidden = false;
    dom.fastSeek.dataset.dir = hold.direction < 0 ? 'back' : 'forward';
    dom.fastSeekIcon.innerHTML = icon(hold.direction < 0 ? 'rewind' : 'fastForward');
    paintHoldTime(current);
    haptic('medium');

    if (hold.playing) {
      // Fast-forward in place: the media element keeps decoding and playing,
      // we only raise its rate. Release restores the user's chosen speed.
      dom.video.playbackRate = HOLD_RATE;
    } else if (hold.wasPlaying) {
      // The element cannot play backwards, so the rewind preview pauses and
      // moves the playhead. Release resumes from the frame under the pill.
      dom.video.pause();
    }
    // Holding right on a paused video advances the picture frame by frame
    // without starting playback; tickHold handles that case.

    hold.raf = requestAnimationFrame(tickHold);
  }

  function tickHold(now) {
    if (!hold?.active) return;

    if (hold.playing) {
      // Playback advances on its own. Refresh the readout at a human rate
      // instead of touching the DOM on every display frame.
      if (now - hold.lastPaint >= HOLD_PAINT) {
        hold.lastPaint = now;
        paintHoldTime(Number(dom.video.currentTime) || 0);
      }
    } else {
      const duration = Number(dom.video.duration) || 0;
      const elapsed = (now - hold.startedAt) / 1000;
      const target = clamp(
        hold.base + hold.direction * HOLD_RATE * elapsed,
        0,
        Math.max(0, duration - 0.1)
      );

      // Seeking is expensive on a phone: only touch the element when the
      // playhead actually moved enough to matter.
      if (Math.abs(target - hold.applied) >= HOLD_STEP) {
        hold.applied = target;
        dom.video.currentTime = target;
      }
      if (now - hold.lastPaint >= HOLD_PAINT) {
        hold.lastPaint = now;
        paintHoldTime(target);
      }
    }
    hold.raf = requestAnimationFrame(tickHold);
  }

  function paintHoldTime(seconds) {
    const duration = Number(dom.video.duration) || 0;
    const percent = duration ? (seconds / duration) * 100 : 0;
    dom.seekFill.style.width = `${percent}%`;
    dom.seekKnob.style.left = `${percent}%`;
    dom.currentTime.textContent = timeText(seconds);
    dom.remainingTime.textContent = `-${timeText(Math.max(0, duration - seconds))}`;
    dom.fastSeekTime.textContent = timeText(seconds);
  }

  function endHold({ resume = true } = {}) {
    if (!hold?.active) return;
    const { direction, wasPlaying } = hold;
    hold.active = false;
    cancelAnimationFrame(hold.raf);
    hold = null;
    dom.element.classList.remove('is-holding');
    dom.fastSeek.hidden = true;

    if (direction > 0) {
      // Only the playing branch raised the rate; a paused forward scrub did
      // not, so this restore is a no-op there.
      dom.video.playbackRate = Number(settings.speed) || 1;
      updateSpeedBadge();
    } else if (resume && wasPlaying) {
      // The rewind branch paused the element to move the playhead; put it back.
      void play();
    }
    updateTimeline();
    showControls();
  }

  /** Drop whatever gesture is in flight (pointer cancelled, app hidden, view closed). */
  function abandonGesture() {
    if (hold) {
      clearTimeout(hold.timer);
      if (hold.active) endHold({ resume: false });
      hold = null;
    }
    if (!swipe) return;
    const { mode } = swipe;
    swipe = null;
    if (mode === 'volume') settings = patchSettings({ volume: volumeLevel });
    if (mode === 'brightness' || mode === 'volume') hideGestureHud(0);
    if (mode === 'scrub') {
      // Cancelled mid-drag: drop the preview and keep the original playhead.
      clearScrubPreview();
      updateTimeline();
    }
  }

  on(dom.stage, 'pointerdown', (event) => {
    if (event.pointerType === 'mouse' && event.button !== 0) return;
    if (hold || swipe) return;

    const rect = dom.stage.getBoundingClientRect();
    swipe = {
      pointerId: event.pointerId,
      startX: event.clientX,
      startY: event.clientY,
      stageWidth: rect.width || 1,
      rectHeight: rect.height || 1,
      zone: stageZone(event),
      // null until classified: 'scrub' | 'brightness' | 'volume' | 'hold' | 'dead'
      mode: null,
      startBrightness: brightness,
      startVolume: volumeLevel,
      startTime: Number(dom.video.currentTime) || 0,
      targetTime: Number(dom.video.currentTime) || 0
    };
    try {
      dom.stage.setPointerCapture(event.pointerId);
    } catch {
      /* capture is a nicety, not a requirement */
    }

    // Press & hold needs a seekable video; swipes also work on a finished one.
    if (Number.isFinite(dom.video.duration) && !dom.video.ended) {
      hold = {
        active: false,
        direction: stageSide(event),
        startX: event.clientX,
        startY: event.clientY,
        pointerId: event.pointerId,
        timer: 0,
        raf: 0,
        base: 0,
        applied: 0,
        startedAt: 0,
        lastPaint: 0,
        wasPlaying: false,
        playing: false
      };
      hold.timer = setTimeout(beginHold, HOLD_DELAY);
    }
  });

  on(dom.stage, 'pointermove', (event) => {
    if (!swipe || event.pointerId !== swipe.pointerId) return;
    const dx = event.clientX - swipe.startX;
    const dy = event.clientY - swipe.startY;
    const adx = Math.abs(dx);
    const ady = Math.abs(dy);

    if (hold?.active) {
      // An active hold owns the finger until release, unless it wanders away.
      if (ady > HOLD_ABORT) {
        swipe.mode = 'dead';
        endHold();
      }
      return;
    }

    if (swipe.mode === 'brightness' || swipe.mode === 'volume') {
      dragEdgeTo(event.clientY);
      return;
    }
    if (swipe.mode === 'scrub') {
      scrubTo(event.clientX);
      return;
    }
    if (swipe.mode) return; // 'hold' pending or 'dead'

    if (adx <= SWIPE_SLOP && ady <= SWIPE_SLOP) return;

    // Movement before the hold timer fires turns the press into a swipe.
    if (hold) {
      clearTimeout(hold.timer);
      hold = null;
    }

    if (swipe.zone !== 'center' && ady >= adx) {
      swipe.mode = swipe.zone;
      dragEdgeTo(event.clientY);
    } else if (adx > ady) {
      const duration = Number(dom.video.duration) || 0;
      if (duration > 0) {
        swipe.mode = 'scrub';
        scrubTo(event.clientX);
      } else {
        swipe.mode = 'dead';
      }
    } else {
      swipe.mode = 'dead';
    }
  });

  on(dom.stage, 'pointerup', (event) => {
    if (!swipe || event.pointerId !== swipe.pointerId) return;
    const sw = swipe;
    swipe = null;

    if (hold) {
      clearTimeout(hold.timer);
      if (hold.active) {
        // Swallow the click that a held press still generates.
        suppressTapUntil = performance.now() + 700;
        endHold();
        return;
      }
      hold = null;
    }

    if (sw.mode === 'scrub') {
      // Any real drag is not a tap. Apply the chosen position only now.
      suppressTapUntil = performance.now() + 500;
      const target = sw.targetTime;
      const duration = Number(dom.video.duration) || 0;
      clearScrubPreview();
      if (duration > 0) {
        dom.video.currentTime = clamp(target, 0, duration);
        haptic('light');
      }
      updateTimeline();
      return;
    }

    if (sw.mode === 'brightness' || sw.mode === 'volume') {
      suppressTapUntil = performance.now() + 500;
      if (sw.mode === 'volume') settings = patchSettings({ volume: volumeLevel });
      hideGestureHud();
      return;
    }

    if (sw.mode === 'dead') {
      suppressTapUntil = performance.now() + 500;
    }
    // No movement worth acting on: let the click become a tap/double-tap.
  });

  on(dom.stage, 'pointercancel', abandonGesture);
  on(dom.stage, 'lostpointercapture', abandonGesture);
  on(dom.stage, 'contextmenu', (event) => event.preventDefault());
  on(dom.stage, 'dragstart', (event) => event.preventDefault());

  on(dom.stage, 'click', (event) => {
    if (performance.now() < suppressTapUntil) {
      clearTimeout(tapTimer);
      tapCount = 0;
      return;
    }

    tapCount += 1;
    if (tapCount === 1) {
      tapTimer = setTimeout(() => {
        tapCount = 0;
        if (settings.tapToToggle) {
          togglePlay();
        } else if (controlsVisible()) {
          hideControls();
        } else {
          showControls();
        }
      }, TAP_WINDOW);
    } else {
      clearTimeout(tapTimer);
      tapCount = 0;
      haptic('light');
      if (stageSide(event) < 0) {
        flash(dom.flashLeft);
        seekBy(-10, { feedback: false });
      } else {
        flash(dom.flashRight);
        seekBy(10, { feedback: false });
      }
    }
  });

  function flash(node) {
    node.classList.remove('is-on');
    // Force a reflow so the animation can restart on rapid taps.
    void node.offsetWidth;
    node.classList.add('is-on');
    setTimeout(() => node.classList.remove('is-on'), 560);
  }

  // ---------- subtitle layer ----------

  function applySubtitleStyle() {
    const sub = settings.subtitleSettings || { position: 'bottom', size: '1' };
    dom.subtitleLayer.classList.toggle('is-top', sub.position === 'top');
    dom.subtitleLayer.style.setProperty('--sub-size', String(sub.size || '1'));
  }

  function updateSubtitleState() {
    if (subtitles.loaded && subtitles.source !== 'live') {
      dom.subtitleState.textContent = `${subtitles.name} · ${subtitles.cues.length} lines`;
    } else {
      dom.subtitleState.textContent = 'None loaded';
    }
    dom.subtitlesButton.classList.toggle('is-active', subtitles.loaded || liveCaptions.active);
  }

  async function loadSubtitleFile(file) {
    if (!file) return;
    try {
      const text = await file.text();
      const cues = parseSubtitles(text);
      if (!cues.length) {
        setStatus('That file has no readable subtitles', 2400);
        return;
      }
      // A subtitle file replaces generated captions rather than mixing with them.
      if (liveCaptions.active) {
        settings = patchSettings({ captionSettings: { ...captionConfig(), mode: 'off' } });
        await liveCaptions.stop();
        renderCaptionOptions();
      }
      subtitles.load(file.name.replace(/\.[^.]+$/, ''), cues);
      updateSubtitleState();
      subtitles.update(dom.video.currentTime);
      setStatus(`Subtitles: ${cues.length} lines`, 2000);
    } catch {
      setStatus('Could not read that subtitle file', 2400);
    }
  }

  on(dom.subtitleInput, 'change', (event) => {
    const file = event.target.files?.[0];
    dom.subtitleInput.value = '';
    void loadSubtitleFile(file);
  });

  // ---------- live captions ----------

  function captionConfig() {
    return captionSettingsFrom(settings);
  }

  function patchCaptions(patch) {
    settings = patchSettings({ captionSettings: { ...captionConfig(), ...patch } });
  }

  function currentAudioIndex() {
    return altAudio.active && selectedAudioTrack ? selectedAudioTrack.index : null;
  }

  /** (Re)start captioning at the playhead; a no-op while captions are off. */
  function startLiveCaptions({ fresh = true } = {}) {
    if (!item || captionConfig().mode === 'off') return Promise.resolve(false);
    return liveCaptions.start(item, dom.video.currentTime || 0, { audioTrack: currentAudioIndex(), fresh });
  }

  function formatMegabytes(bytes) {
    return `${Math.max(1, Math.round(bytes / (1024 * 1024)))} MB`;
  }

  function renderCaptionStatus() {
    if (!dom.captionState) return;
    const config = captionConfig();
    dom.captionState.textContent = describeCaptionState(liveCaptions, config);

    const status = liveCaptions.status;
    const model = liveCaptions.modelInfo(config.model);
    const download = liveCaptions.download;
    // Keep the model Download row visible whenever the selected model is
    // missing, so it can be pre-downloaded even while captions are Off or the
    // native engine reports that it is unavailable.
    const needsModel = liveCaptions.supported && model && !model.installed;

    // Hint line: why captions cannot run, or what the first start costs.
    let hint = '';
    if (!liveCaptions.supported) hint = 'Live captions run in the Android app, not in the browser.';
    else if (status && !status.available) hint = status.reason || '';
    else if (config.mode === 'ja' || config.mode === 'ko') {
      hint = 'Tip: the Accurate model is much better at Japanese and Korean.';
    }
    dom.captionHint.textContent = hint;
    dom.captionHint.hidden = !hint;

    dom.captionDownloadRow.hidden = !(needsModel || download);
    if (download) {
      const percent = download.total > 0 ? Math.min(100, (download.received / download.total) * 100) : 0;
      dom.captionDownloadText.textContent = download.total
        ? `Downloading ${formatMegabytes(download.received)} of ${formatMegabytes(download.total)}`
        : 'Downloading…';
      dom.captionProgress.style.width = `${percent}%`;
      dom.captionDownload.textContent = 'Cancel';
    } else if (needsModel) {
      dom.captionDownloadText.textContent = `One-time download of about ${model.approxMb} MB. Captions then work offline.`;
      dom.captionProgress.style.width = '0%';
      dom.captionDownload.textContent = 'Download';
    }
    dom.captionProgress.parentElement.hidden = !download;
  }

  function renderCaptionOptions() {
    if (!dom.captionModeOptions) return;
    const config = captionConfig();
    dom.captionModeOptions.replaceChildren(
      ...chips(
        CAPTION_MODES.map(({ value, label }) => ({ value, label })),
        config.mode,
        async (value) => {
          patchCaptions({ mode: value });
          if (value === 'off') {
            await liveCaptions.stop();
          } else {
            if (!liveCaptions.status) await liveCaptions.refresh();
            const started = await startLiveCaptions();
            if (started) setStatus('Preparing captions…', 2000);
          }
          renderCaptionStatus();
        }
      )
    );

    const models = liveCaptions.status?.models || [];
    dom.captionModelOptions.hidden = models.length === 0;
    dom.captionModelOptions.replaceChildren(
      ...chips(
        models.map((model) => ({ value: model.id, label: `${model.label}${model.installed ? ' ✓' : ''}` })),
        config.model,
        async (value) => {
          patchCaptions({ model: value });
          if (captionConfig().mode !== 'off') await startLiveCaptions();
          renderCaptionStatus();
        }
      )
    );
    renderCaptionStatus();
  }

  on(dom.captionDownload, 'click', async () => {
    if (liveCaptions.download) {
      void liveCaptions.cancelDownload();
      return;
    }
    const config = captionConfig();
    const ok = await liveCaptions.downloadModel(config.model);
    renderCaptionOptions();
    if (ok) {
      setStatus('Model ready · starting captions', 2000);
      await startLiveCaptions();
    } else if (liveCaptions.state.message) {
      setStatus(liveCaptions.state.message, 3200);
    }
  });

  // ---------- audio tracks ----------
  //
  // Mirrors the subtitle picker: the quick button opens the "Audio track"
  // section, which lists what the native plugin found inside the container.
  // The first track is what <video> plays on its own; any other one is remuxed
  // into the cache and played beside the muted picture.

  function updateAudioHint() {
    if (!dom.audioTrackHint) return;
    let message = '';
    if (audioTrackReason) message = audioTrackReason;
    else if (audioTracks.length === 1) message = 'This video has a single audio track.';
    dom.audioTrackHint.textContent = message;
    dom.audioTrackHint.hidden = !message;
  }

  function updateAudioState() {
    if (dom.audioTrackState) {
      if (altAudio.active) {
        dom.audioTrackState.textContent = `${altAudio.track?.label || 'Alternative track'} · swapped`;
      } else if (audioTracks.length > 1) {
        dom.audioTrackState.textContent = `${audioTracks[0].label} · ${audioTracks.length} tracks`;
      } else if (audioTracks.length === 1) {
        dom.audioTrackState.textContent = `${audioTracks[0].label} · single track`;
      } else {
        dom.audioTrackState.textContent = audioBusy ? 'Reading tracks…' : 'Default audio';
      }
    }
    dom.audioButton?.classList.toggle('is-active', altAudio.active);
    updateAudioHint();
  }

  function resetAudioTrack({ keepList = false } = {}) {
    altAudio.release();
    selectedAudioTrack = null;
    audioFull = false;
    segmentBusy = false;
    segmentFailures = 0;
    if (!keepList) {
      audioTracks = [];
      audioTrackReason = '';
      audioBusy = false;
      audioReadToken += 1;
      audioSwitchToken += 1;
      audioLoadedFor = '';
      renderAudioChips();
    }
    applyVolume();
    updateAudioState();
  }

  async function readAudioTracks() {
    if (!item || audioBusy) return;
    const target = item;
    const token = ++audioReadToken;
    audioBusy = true;
    audioTrackReason = '';
    renderAudioChips();
    updateAudioState();
    try {
      const result = await listAudioTracks(target);
      if (token !== audioReadToken || item !== target) return;
      audioTracks = result.tracks;
      audioTrackReason = result.reason;
      // A failed probe (the file was not ready yet, a transient native error)
      // must not be remembered as "done", or the picker would stay empty for
      // the rest of this video. Leaving it unset retries on the next open.
      audioLoadedFor = result.failed ? '' : target.id;
    } catch {
      if (token !== audioReadToken) return;
      audioTracks = [];
      audioTrackReason = 'Could not read the audio tracks in this video.';
    } finally {
      if (token === audioReadToken) {
        audioBusy = false;
        renderAudioChips();
        updateAudioState();
      }
    }
  }

  function renderAudioChips() {
    if (!dom.audioTrackOptions) return;
    const primary = audioTracks[0] || null;
    // The first audio track is the one the picture already plays, so it is the
    // "original" choice rather than a separate switch.
    const options = [
      { value: 'original', label: primary ? `${primary.label} (default)` : 'Default' }
    ];
    for (const track of audioTracks) {
      if (track === primary || track.default) continue;
      options.push({
        value: String(track.index),
        label: track.switchable === false ? `${track.label} · unsupported` : track.label
      });
    }
    const current = altAudio.active ? String(selectedAudioTrack?.index ?? '') : 'original';
    dom.audioTrackOptions.replaceChildren(
      ...chips(options, current, (value) => void chooseAudioTrack(value))
    );
    if (audioBusy) {
      for (const button of dom.audioTrackOptions.children) button.disabled = true;
    }
    updateAudioHint();
  }

  async function chooseAudioTrack(value) {
    if (audioBusy) return;
    if (value === 'original' || !item) {
      resetAudioTrack({ keepList: true });
      renderAudioChips();
      setStatus('Default audio');
      void startLiveCaptions({ fresh: true });
      return;
    }
    const track = audioTracks.find((candidate) => String(candidate.index) === String(value));
    if (!track) {
      renderAudioChips();
      return;
    }
    if (track.switchable === false) {
      // `chips()` moves the highlight optimistically; snap it back because this
      // track cannot actually be selected.
      renderAudioChips();
      setStatus("This track can't be separated on this device", 2800);
      return;
    }

    audioBusy = true;
    renderAudioChips();
    updateAudioState();
    const target = item;
    const token = ++audioSwitchToken;
    setStatus(`Preparing ${track.label}…`, 8000);
    try {
      // Quick window first. If a device cannot do windows, fall back to
      // preparing the whole track as before.
      const startAt = Number(dom.video.currentTime) || 0;
      let prepared;
      try {
        prepared = await prepareAudioTrack(target, track.index, {
          startSec: startAt,
          windowSec: AUDIO_WINDOW_SECONDS
        });
      } catch {
        if (token !== audioSwitchToken || item !== target) return;
        prepared = await prepareAudioTrack(target, track.index);
      }
      // The user may have moved to another video while the track was being
      // extracted; that new video owns the sound now.
      if (token !== audioSwitchToken || item !== target) return;
      await altAudio.load(prepared.url, track, {
        offset: prepared.startSec,
        end: prepared.endSec
      });
      if (token !== audioSwitchToken || item !== target) return;
      selectedAudioTrack = track;
      audioFull = !prepared.partial;
      segmentFailures = 0;
      setStatus(`Audio: ${track.label}`, 2200);
      void startLiveCaptions({ fresh: true });
      if (prepared.partial) void finishAudioTrack(target, track, token);
    } catch (error) {
      // A stale switch must not touch the new video's audio state.
      if (token !== audioSwitchToken || item !== target) return;
      if (altAudio.active) {
        // AlternateAudio restored the previous working track on failure; keep
        // it active instead of dropping all the way back to default audio.
        selectedAudioTrack = altAudio.track;
        applyVolume();
      } else {
        selectedAudioTrack = null;
        resetAudioTrack({ keepList: true });
      }
      setStatus(error?.message || 'Could not switch the audio track', 3200);
    } finally {
      if (token === audioSwitchToken) {
        audioBusy = false;
        renderAudioChips();
        updateAudioState();
      }
    }
  }

  // Prepare the whole track behind the quick window, then swap it in.
  async function finishAudioTrack(target, track, token) {
    try {
      const full = await prepareAudioTrack(target, track.index);
      if (token !== audioSwitchToken || item !== target || selectedAudioTrack !== track) return;
      await altAudio.load(full.url, track, { offset: full.startSec, end: full.endSec });
      if (token === audioSwitchToken && item === target) audioFull = true;
    } catch {
      // The window keeps playing and more windows are fetched as needed.
      if (token === audioSwitchToken && item === target && selectedAudioTrack === track && !altAudio.active) {
        resetAudioTrack({ keepList: true });
        renderAudioChips();
        setStatus('Audio track failed · switched back to default', 2800);
      }
    }
  }

  // The playhead left the loaded window (a seek, or playback ran past it).
  async function fetchAudioSegment(time) {
    const track = selectedAudioTrack;
    const target = item;
    const token = audioSwitchToken;
    if (!track || !target || audioFull || segmentBusy || segmentFailures >= 3) return;
    segmentBusy = true;
    try {
      const seg = await prepareAudioTrack(target, track.index, {
        startSec: Math.max(0, (Number(time) || 0) - 2),
        windowSec: AUDIO_WINDOW_SECONDS
      });
      if (token !== audioSwitchToken || item !== target || selectedAudioTrack !== track || audioFull) return;
      await altAudio.load(seg.url, track, { offset: seg.startSec, end: seg.endSec });
      segmentFailures = 0;
    } catch {
      segmentFailures += 1;
    } finally {
      segmentBusy = false;
    }
  }

  // ---------- options sheet ----------

  function chips(values, current, onPick) {
    return values.map((option) =>
      el('button', {
        class: `option-chip${String(option.value) === String(current) ? ' is-selected' : ''}`,
        type: 'button',
        text: option.label,
        onclick: (event) => {
          haptic('light');
          onPick(option.value);
          for (const sibling of event.currentTarget.parentElement.children) {
            sibling.classList.toggle('is-selected', sibling === event.currentTarget);
          }
        }
      })
    );
  }

  function renderOptions() {
    const speed = Number(settings.speed) || 1;
    dom.speedOptions.replaceChildren(
      ...chips(
        SPEEDS.map((value) => ({ value, label: value === 1 ? 'Normal' : `${value}×` })),
        speed,
        (value) => {
          dom.video.playbackRate = Number(value);
          settings = patchSettings({ speed: Number(value) });
          updateSpeedBadge();
          setStatus(`Speed ${value}×`);
        }
      )
    );

    const sub = settings.subtitleSettings || { position: 'bottom', size: '1' };
    // Read the current values inside each callback: picking position then size
    // must not undo the first choice with a stale closure.
    const patchSubtitles = (patch) => {
      const current = getSettings().subtitleSettings || { position: 'bottom', size: '1' };
      settings = patchSettings({ subtitleSettings: { ...current, ...patch } });
      applySubtitleStyle();
    };
    dom.subtitlePositionOptions.replaceChildren(
      ...chips(SUBTITLE_POSITIONS, sub.position, (value) => patchSubtitles({ position: value }))
    );
    dom.subtitleSizeOptions.replaceChildren(
      ...chips(SUBTITLE_SIZES, sub.size, (value) => patchSubtitles({ size: value }))
    );

    renderCaptionOptions();
    void liveCaptions.refresh().then(renderCaptionOptions);
    renderAudioChips();
    // The track list comes from a native probe of the container, so it is read
    // on demand — once per video, when the sheet is first opened.
    if (item && !audioBusy && audioLoadedFor !== item.id) void readAudioTracks();

    updateVolumeUI();
  }

  const SHEET_TITLES = { all: 'Playback', speed: 'Playback speed', audio: 'Audio track', subtitles: 'Subtitles' };

  function setSheetMode(mode) {
    sheetMode = SHEET_TITLES[mode] ? mode : 'all';
    dom.sheetTitle.textContent = SHEET_TITLES[sheetMode];
    // The audio, subtitle and speed buttons each open their own section; only
    // the three-dot button shows the full sheet.
    for (const group of dom.sheet.querySelectorAll('.setting-group')) {
      group.hidden = sheetMode !== 'all' && group.dataset.section !== sheetMode;
    }
  }

  function openSheet(mode = 'all') {
    // A second shortcut while the sheet is already open just switches section
    // instead of ignoring the tap.
    if (sheetOpen) {
      setSheetMode(mode);
      showControls(true);
      return;
    }
    sheetOpen = true;
    clearTimeout(hideTimer);
    renderOptions();
    setSheetMode(mode);
    dom.sheet.hidden = false;
    dom.sheetBackdrop.hidden = false;
    requestAnimationFrame(() => {
      dom.sheet.classList.add('is-open');
      dom.sheetBackdrop.classList.add('is-open');
    });
    showControls(true);
  }

  function closeSheet() {
    if (!sheetOpen) return;
    sheetOpen = false;
    dom.sheet.classList.remove('is-open');
    dom.sheetBackdrop.classList.remove('is-open');
    const finish = () => {
      if (sheetOpen) return;
      dom.sheet.hidden = true;
      dom.sheetBackdrop.hidden = true;
    };
    if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) finish();
    else setTimeout(finish, 300);
    scheduleHide();
  }

  on(dom.more, 'click', () => openSheet('all'));
  on(dom.sheetClose, 'click', closeSheet);
  on(dom.sheetBackdrop, 'click', closeSheet);
  on(dom.loadSubtitle, 'click', () => {
    dom.subtitleInput.value = '';
    dom.subtitleInput.click();
  });

  // ---------- media events ----------

  on(dom.video, 'loadedmetadata', () => {
    dom.element.classList.remove('is-loading');
    applyVolume();
    const resume = resumeTarget;
    resumeTarget = null;
    if (resume && Number.isFinite(resume.position)) {
      const target = clamp(resume.position, 0, Math.max(0, dom.video.duration - 1));
      dom.video.currentTime = target;
      // The "Start over" pill is the visible cue; no extra status line here.
      dom.resumePill.hidden = false;
      dom.resumePill.textContent = 'Start over';
    }
    updateTimeline();
    void startLiveCaptions();
  });

  on(dom.video, 'seeked', () => liveCaptions.seeked(dom.video.currentTime));

  function requestWakeLock() {
    if (releaseWakeLock || wakeRequest) return;
    wakeRequest = keepAwake().then((release) => {
      wakeRequest = null;
      if (open) releaseWakeLock = release;
      else void release();
    });
  }

  on(dom.video, 'play', () => {
    dom.toggle.dataset.state = 'playing';
    dom.element.classList.add('is-playing');
    scheduleHide();
    requestWakeLock();
    resumeAudioGraph();
  });

  on(dom.video, 'pause', () => {
    dom.toggle.dataset.state = 'paused';
    dom.element.classList.remove('is-playing');
    clearTimeout(hideTimer);
    showControls(true);
    persistPosition(true);
  });

  on(dom.video, 'timeupdate', () => {
    updateTimeline();
    persistPosition();
  });

  on(dom.video, 'progress', () => {
    const buffered = dom.video.buffered;
    const duration = Number(dom.video.duration) || 0;
    if (buffered?.length && duration) {
      dom.seekBuffer.style.width = `${(buffered.end(buffered.length - 1) / duration) * 100}%`;
    }
  });

  on(dom.video, 'ended', () => {
    if (hold?.active) endHold({ resume: false });
    persistPosition(true);
    if (item) clearResume(item.id);
    if (queue.index < queue.items.length - 1) {
      goTo(queue.index + 1);
    } else {
      setStatus('Finished', 2200);
      showControls(true);
    }
  });

  on(dom.video, 'error', () => {
    dom.element.classList.remove('is-loading');
    const code = dom.video.error?.code;
    const message =
      code === 4
        ? 'This video format is not supported by the device player. Try an MP4 (H.264) copy.'
        : 'Could not play this video. The file may have moved or be unreadable.';
    showError(message);
    showControls(true);
  });

  // Do not hide the video on every buffer stall — that reads as a flicker on
  // Android. `is-loading` is only for the initial open, cleared on metadata.
  on(dom.video, 'canplay', () => {
    dom.element.classList.remove('is-loading');
  });

  // ---------- controls ----------

  on(dom.toggle, 'click', togglePlay);
  on(dom.skipBack, 'click', () => {
    flash(dom.flashLeft);
    seekBy(-10, { feedback: false });
  });
  on(dom.skipForward, 'click', () => {
    flash(dom.flashRight);
    seekBy(10, { feedback: false });
  });
  on(dom.prev, 'click', prev);
  on(dom.next, 'click', next);
  on(dom.back, 'click', () => void closeSelf());
  on(dom.subtitlesButton, 'click', () => {
    openSheet('subtitles');
    applySubtitleStyle();
  });
  on(dom.audioButton, 'click', () => openSheet('audio'));
  on(dom.muteButton, 'click', () => {
    toggleMute();
    showControls();
  });
  on(dom.volumeSlider, 'input', () => {
    // Dragging must feel immediate, so only the release writes to storage.
    setVolume(Number(dom.volumeSlider.value), { persist: false });
    showControls(true);
  });
  on(dom.volumeSlider, 'change', () => {
    settings = patchSettings({ volume: volumeLevel });
  });
  on(dom.volumeBoostToggle, 'change', () => {
    const enabled = dom.volumeBoostToggle.checked;
    setVolumeBoost(enabled);
    setStatus(enabled ? 'Boost up to 150%' : 'Volume capped at 100%');
  });
  on(dom.speedButton, 'click', () => openSheet('speed'));
  on(dom.fitButton, 'click', () => {
    const next = settings.fitMode === 'cover' ? 'contain' : 'cover';
    settings = patchSettings({ fitMode: next });
    dom.element.classList.toggle('fit-cover', next === 'cover');
    setStatus(next === 'cover' ? 'Fill screen' : 'Fit to screen');
  });

  let landscape = false;

  function syncOrientationButtons() {
    if (!dom.rotateQuick) return;
    dom.rotateQuick.classList.toggle('is-active', landscape);
    dom.rotateQuick.setAttribute(
      'aria-label',
      landscape ? 'Unlock rotation' : 'Lock landscape'
    );
  }

  async function toggleOrientation() {
    landscape = !landscape;
    if (landscape) {
      landscapeLocked = await lockOrientation('landscape');
    } else {
      await unlockOrientation();
      landscapeLocked = false;
    }
    // Rotating can make Android reveal the status bar again.
    if (open) void setStatusBarHidden(true);
    syncOrientationButtons();
  }

  on(dom.rotateQuick, 'click', () => {
    showControls();
    void toggleOrientation();
  });

  on(dom.resumePill, 'click', () => {
    if (!item) return;
    dom.video.currentTime = 0;
    clearResume(item.id);
    dom.resumePill.hidden = true;
    setStatus('Starting over');
    void play();
  });

  // Re-show controls when the pointer moves over the player (desktop/web).
  on(dom.element, 'pointermove', (event) => {
    if (event.pointerType === 'mouse' && !controlsVisible()) showControls();
  });

  on(document, 'keydown', (event) => {
    if (!open) return;
    if (dom.video.contains(event.target)) return;
    const tag = event.target?.tagName;
    if (tag === 'INPUT' || tag === 'TEXTAREA') return;

    switch (event.code) {
      case 'Space':
        event.preventDefault();
        togglePlay();
        break;
      case 'ArrowLeft':
        event.preventDefault();
        seekBy(event.shiftKey ? -60 : -10);
        break;
      case 'ArrowRight':
        event.preventDefault();
        seekBy(event.shiftKey ? 60 : 10);
        break;
      case 'ArrowUp':
        event.preventDefault();
        setVolume(volumeLevel + 5, { feedback: true });
        break;
      case 'ArrowDown':
        event.preventDefault();
        setVolume(volumeLevel - 5, { feedback: true });
        break;
      case 'Escape':
        if (sheetOpen) closeSheet();
        else void closeSelf();
        break;
      case 'KeyM':
        toggleMute();
        break;
      case 'KeyA':
        openSheet('audio');
        break;
      case 'KeyF':
        dom.fitButton.click();
        break;
      default:
        break;
    }
  });

  function toggleMute() {
    if (muted || volumeLevel === 0) {
      muted = false;
      if (volumeLevel === 0) volumeLevel = lastAudible || 100;
      setStatus(`${Math.round(volumeLevel)}%`);
    } else {
      muted = true;
      setStatus('Muted');
    }
    applyVolume();
    updateMuteIcon();
    updateVolumeUI();
  }

  on(document, 'visibilitychange', () => {
    if (document.hidden) {
      abandonGesture();
      persistPosition(true);
    } else if (open) {
      // Coming back from the home screen or the installer: restore immersive
      // playback instead of leaving the clock and battery icons on top.
      void setStatusBarHidden(true);
    }
  });

  // Rotating or resizing can make Android reveal the status bar again, so the
  // player re-applies immersive mode whenever the viewport changes.
  const rehideStatusBar = () => {
    if (open) void setStatusBarHidden(true);
  };
  on(window, 'resize', rehideStatusBar);
  on(window, 'orientationchange', rehideStatusBar);

  // ---------- lifecycle ----------

  async function open_(nextItem, nextQueue) {
    if (!nextItem) return;
    settings = getSettings();
    // The library settings sheet can download or delete caption models while
    // the player is closed, so refresh the native status before the first
    // loadedmetadata starts a captions session.
    if (captionConfig().mode !== 'off') await liveCaptions.refresh();
    queue = nextQueue || { items: [nextItem], index: 0 };
    if (!queue.items.includes(nextItem)) {
      queue = { items: [nextItem], index: 0 };
    } else {
      queue.index = queue.items.indexOf(nextItem);
    }

    open = true;
    dom.view.hidden = false;
    document.body.classList.add('player-open');
    // Drop any library toast ("Added 1 video.") so it cannot float over the
    // player controls like a stray log line.
    clearStatus();
    void setStatusBarHidden(true);
    // Android sometimes re-shows the clock/battery while the player view is
    // animating in, so re-apply immersive mode once the layout settles.
    setTimeout(() => {
      if (open) void setStatusBarHidden(true);
    }, 400);
    dom.element.classList.remove('controls-hidden');
    dom.element.classList.toggle('fit-cover', settings.fitMode === 'cover');
    applySubtitleStyle();
    volumeLevel = clamp(Number(settings.volume) || 100, 0, maxVolume());
    if (volumeLevel !== Number(settings.volume)) settings = patchSettings({ volume: volumeLevel });
    updateVolumeUI();
    // Setting the element's volume here (inside the opening tap) also lets the
    // audio graph resume while the page still has fresh gesture activation.
    applyVolume();

    await openItem(nextItem, { autoplay: true, resume: true });
    showControls();
  }

  async function closeSelf() {
    if (!open) return;
    openToken += 1;
    abandonGesture();
    clearTimeout(tapTimer);
    tapCount = 0;
    persistPosition(true);
    open = false;
    dom.video.pause();
    dom.video.removeAttribute('src');
    try {
      dom.video.load();
    } catch {
      /* ignore */
    }
    void liveCaptions.stop({ release: true });
    subtitles.unload();
    updateSubtitleState();
    resetAudioTrack();
    clearTimeout(hideTimer);
    closeSheet();
    document.body.classList.remove('player-open');
    dom.view.hidden = true;
    void setStatusBarHidden(false);
    if (releaseWakeLock) {
      void releaseWakeLock();
      releaseWakeLock = null;
    }
    if (landscapeLocked) {
      await unlockOrientation();
    }
    landscapeLocked = false;
    landscape = false;
    syncOrientationButtons();
    dom.error.hidden = true;
    document.title = 'MyCinema';
    onRequestClose?.();
  }

  return {
    open: open_,
    close: closeSelf,
    isOpen() {
      return open;
    },
    isSheetOpen() {
      return sheetOpen;
    },
    closeSheet,
    currentItem() {
      return item;
    }
  };
}
