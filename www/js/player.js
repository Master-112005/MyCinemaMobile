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
import { parseSubtitles, SubtitleTrack } from './media/subtitles.js';
import { getPoster } from './media/poster.js';
import { mediaSource } from './media/index.js';
import { clearStatus } from './core/toast.js';

const SPEEDS = [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2];
const SUB_POSITIONS = [
  { value: 'bottom', label: 'Bottom' },
  { value: 'top', label: 'Top' }
];
const SUB_SIZES = [
  { value: '0.75', label: 'Small' },
  { value: '1', label: 'Medium' },
  { value: '1.25', label: 'Large' },
  { value: '1.5', label: 'Extra large' }
];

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
    sheet: $('#playerSheet'),
    sheetTitle: $('#playerSheetTitle'),
    sheetBackdrop: $('#playerSheetBackdrop'),
    sheetClose: $('#playerSheetClose'),
    speedOptions: $('#speedOptions'),
    subtitlePositionOptions: $('#subtitlePositionOptions'),
    subtitleSizeOptions: $('#subtitleSizeOptions'),
    subtitleState: $('#subtitleState'),
    loadSubtitle: $('#loadSubtitle'),
    subtitleInput: $('#subtitleInput')
  };

  const subtitles = new SubtitleTrack(dom.subtitleLayer);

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
    subtitles.unload();
    updateSubtitleState();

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
        return;
      }
      // No amplification path available: cap at the element's maximum.
      dom.video.volume = 1;
      return;
    }
    if (boostGain) {
      boostGain.gain.value = 1;
      resumeAudioGraph();
    }
    dom.video.volume = percent / 100;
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

    if (!seeking) {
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

  let pendingSeek = 0;
  on(dom.seek, 'pointerdown', (event) => {
    if (!Number.isFinite(dom.video.duration)) return;
    seeking = true;
    wasPlayingBeforeScrub = !dom.video.paused;
    dom.seek.classList.add('is-scrubbing');
    dom.seek.setPointerCapture?.(event.pointerId);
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
    if (Number.isFinite(pendingSeek) && pendingSeek > 0) dom.video.currentTime = pendingSeek;
    pendingSeek = 0;
    updateTimeline();
    if (wasPlayingBeforeScrub) void play();
    scheduleHide();
  }

  on(dom.seek, 'pointerup', finishSeek);
  on(dom.seek, 'pointercancel', finishSeek);
  on(dom.seek, 'lostpointercapture', finishSeek);

  // ---------- tap, double-tap, press & hold ----------
  //
  //   tap                → show/hide the controls (or play/pause, per settings)
  //   double tap         → ±10 s, on the half that was tapped
  //   press & hold right → keep playing, but at 2× until the finger lifts
  //                        (YouTube-style fast-forward: no pause, no seek jump)
  //   press & hold left  → rewind the picture at 2× while the finger stays down,
  //                        then continue from the new position on release

  const HOLD_DELAY = 300; // ms a press must last before it becomes a hold
  const HOLD_RATE = 2; // playback multiplier while holding
  const HOLD_SLOP = 16; // px of movement tolerated before the hold starts
  const HOLD_ABORT = 64; // vertical px that cancels an active hold
  const HOLD_STEP = 0.2; // smallest rewind seek applied, in seconds
  const HOLD_PAINT = 100; // ms between timeline refreshes while holding

  let hold = null;
  let suppressTapUntil = 0;
  let tapCount = 0;

  function stageSide(event) {
    const rect = dom.stage.getBoundingClientRect();
    return event.clientX < rect.left + rect.width / 2 ? -1 : 1;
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

  function abandonHold() {
    if (!hold) return;
    clearTimeout(hold.timer);
    if (hold.active) endHold();
    else hold = null;
  }

  on(dom.stage, 'pointerdown', (event) => {
    if (event.pointerType === 'mouse' && event.button !== 0) return;
    if (hold || !Number.isFinite(dom.video.duration) || dom.video.ended) return;

    const direction = stageSide(event);
    hold = {
      active: false,
      direction,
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
    try {
      dom.stage.setPointerCapture(event.pointerId);
    } catch {
      /* capture is a nicety, not a requirement */
    }
    hold.timer = setTimeout(beginHold, HOLD_DELAY);
  });

  on(dom.stage, 'pointermove', (event) => {
    if (!hold || event.pointerId !== hold.pointerId) return;
    const dx = Math.abs(event.clientX - hold.startX);
    const dy = Math.abs(event.clientY - hold.startY);

    if (!hold.active) {
      // A swipe before the timer fires is not a hold.
      if (dx > HOLD_SLOP || dy > HOLD_SLOP) abandonHold();
      return;
    }
    if (dy > HOLD_ABORT) endHold();
  });

  on(dom.stage, 'pointerup', (event) => {
    if (!hold || event.pointerId !== hold.pointerId) return;
    clearTimeout(hold.timer);
    if (hold.active) {
      // Swallow the click that a held press still generates.
      suppressTapUntil = performance.now() + 700;
      endHold();
      return;
    }
    hold = null;
  });

  on(dom.stage, 'pointercancel', abandonHold);
  on(dom.stage, 'lostpointercapture', abandonHold);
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
    if (subtitles.loaded) {
      dom.subtitleState.textContent = `${subtitles.name} · ${subtitles.cues.length} lines`;
      dom.subtitlesButton.classList.add('is-active');
    } else {
      dom.subtitleState.textContent = 'None loaded';
      dom.subtitlesButton.classList.remove('is-active');
    }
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
      ...chips(SUB_POSITIONS, sub.position, (value) => patchSubtitles({ position: value }))
    );
    dom.subtitleSizeOptions.replaceChildren(
      ...chips(SUB_SIZES, sub.size, (value) => patchSubtitles({ size: value }))
    );

    updateVolumeUI();
  }

  const SHEET_TITLES = { all: 'Playback', speed: 'Playback speed', subtitles: 'Subtitles' };

  function setSheetMode(mode) {
    sheetMode = SHEET_TITLES[mode] ? mode : 'all';
    dom.sheetTitle.textContent = SHEET_TITLES[sheetMode];
    // The subtitle and speed buttons each open their own section; only the
    // three-dot button shows the full sheet.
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
  });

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
      abandonHold();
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
    abandonHold();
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
    subtitles.unload();
    updateSubtitleState();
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
