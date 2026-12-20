// Audio-track selection.
//
// The Android WebView gives JavaScript no handle on the audio tracks muxed
// inside a container: <video> always plays the first one, and neither Chrome
// nor the WebView implements the `audioTracks` API. MyCinema gets around that
// the same way it handles sidecar subtitles — outside the media element:
//
//  1. The native plugin reads the container with MediaExtractor and reports
//     every audio track (language, codec, channel layout).
//  2. When the user picks a track other than the first, the plugin copies just
//     that track into a small cache file (no re-encode) and the web layer plays
//     it through a hidden <audio> element while the <video> is muted.
//
// `AlternateAudio` keeps the two elements in step: play/pause, speed, seeking
// and a lightweight drift check that only runs while the picture is playing.

import { convertFileSrc, plugin } from '../core/platform.js';

const SYNC_INTERVAL = 500; // ms between drift checks
const MAX_DRIFT = 0.3; // seconds of slip tolerated before the audio is re-aligned
const LOAD_TIMEOUT = 12000; // ms <audio> gets to buffer a prepared track
const PLAY_RETRY_INTERVAL = 2000; // ms between recovery attempts if audio paused unexpectedly

function nativeAudioSource(target) {
  const api = plugin('MyCinemaMedia');
  if (!api?.listAudioTracks) return null;
  // The bridge only decodes string arguments as strings: MediaStore ids are
  // numbers in JS, so stringify once here or the native side sees null.
  const id = String(target?.nativeId ?? target?.id ?? '');
  return {
    api,
    id,
    uri: target?.uri || '',
    path: target?.localPath || target?.path || ''
  };
}

/**
 * Describe the audio tracks in one item.
 * Always resolves: `{ tracks, reason, failed }`, where `reason` explains an
 * empty list and `failed` marks a probe that errored (worth retrying later),
 * as opposed to a video that genuinely has no audio tracks.
 */
export async function listAudioTracks(target) {
  const source = nativeAudioSource(target);
  if (!source) {
    return { tracks: [], reason: 'Audio track selection is available in the Android app.', failed: false };
  }
  if (!source.uri && !source.path) {
    return { tracks: [], reason: 'This video has no readable file to inspect.', failed: true };
  }
  try {
    const result = await source.api.listAudioTracks({
      id: source.id,
      uri: source.uri,
      path: source.path
    });
    const tracks = Array.isArray(result?.tracks)
      ? result.tracks.filter((track) => {
          if (!track) return false;
          const index = Number(track.index);
          return Number.isInteger(index) && index >= 0;
        })
      : [];
    return {
      tracks,
      reason: tracks.length ? '' : 'No audio tracks were found in this video.',
      failed: false
    };
  } catch {
    return { tracks: [], reason: 'Could not read the audio tracks in this video.', failed: true };
  }
}

/**
 * Copy `trackIndex` out of the container and return a URL the WebView can play.
 * Rejects with a human-readable message when the codec cannot be separated.
 */
export async function prepareAudioTrack(target, trackIndex) {
  const source = nativeAudioSource(target);
  if (!source) throw new Error('Audio track selection is available in the Android app.');
  if (!source.uri && !source.path) {
    throw new Error('This video has no readable file to inspect.');
  }
  const result = await source.api.prepareAudioTrack({
    id: source.id,
    uri: source.uri,
    path: source.path,
    trackIndex
  });
  const url = result?.url || convertFileSrc(result?.path);
  if (!url) throw new Error('Could not open that audio track');
  return url;
}

/**
 * The hidden <audio> that carries a non-default track.
 *
 * Created once per player view and reused, so a Web Audio gain node (for the
 * above-100% boost) only has to be attached a single time.
 */
export class AlternateAudio {
  #video;
  #audio;
  #getVolume;
  #onError;
  #ctx = null;
  #gain = null;
  #graphFailed = false;
  #track = null;
  #url = '';
  #timer = 0;
  #loading = false;
  #loadToken = 0;
  #cancelWait = null;
  #lastPlayAttempt = 0;
  #stalled = false;

  constructor(video, { getVolume, onError } = {}) {
    this.#video = video;
    this.#getVolume = typeof getVolume === 'function' ? getVolume : () => 100;
    this.#onError = typeof onError === 'function' ? onError : () => {};

    const audio = document.createElement('audio');
    audio.preload = 'auto';
    audio.setAttribute('playsinline', '');
    audio.hidden = true;
    audio.addEventListener('error', () => {
      // A source error while loading is reported through #waitReady. Once a
      // track is live, recover to the container's own audio instead of silence.
      if (!this.#track || this.#loading) return;
      this.release();
      this.#onError();
    });
    document.body.appendChild(audio);
    this.#audio = audio;

    // Mirror everything that changes the playhead or the rate.
    video.addEventListener('play', () => this.#onPlay());
    video.addEventListener('pause', () => this.#pause());
    video.addEventListener('ended', () => this.#pause());
    video.addEventListener('ratechange', () => this.#applyRate());
    video.addEventListener('seeking', () => this.#follow());
    video.addEventListener('seeked', () => this.#follow());
    video.addEventListener('volumechange', () => this.applyVolume());
    // While the picture is buffering the track must not run ahead of it, or
    // the sound ends up seconds early once the picture catches up.
    video.addEventListener('waiting', () => this.#onStall());
    video.addEventListener('playing', () => this.#onResume());
  }

  /** True while a non-default track owns the sound. */
  get active() {
    return Boolean(this.#track);
  }

  get track() {
    return this.#track;
  }

  /** Point the hidden element at a prepared track and start following. */
  async load(url, track) {
    if (!url) throw new Error('Could not open that audio track');
    const audio = this.#audio;
    const token = ++this.#loadToken;
    this.#cancelWait?.();
    this.#loading = true;
    // Keep the current track's identity so a failed switch can restore it.
    const previous = this.#track ? { track: this.#track, url: this.#url } : null;

    try {
      try {
        audio.pause();
      } catch {
        /* ignore */
      }
      this.#setSource(url);
      await this.#waitReady();
      if (token !== this.#loadToken) throw new Error('cancelled');

      this.#track = track || { url };
      this.#url = url;
      this.#seekAudio(Number(this.#video.currentTime) || 0);
      this.#applyRate();
      this.#stalled = false;
      this.applyVolume();

      if (!this.#video.paused && !this.#video.ended) {
        try {
          await audio.play();
        } catch {
          // A pause while the promise settles is harmless; a real refusal is not.
          if (!this.#video.paused && !this.#video.ended) {
            throw new Error('Could not start this audio track');
          }
        }
        if (token !== this.#loadToken) return;
        // Silence the picture only after the replacement is really playing, so
        // the switch leaves neither a silent gap nor a doubled sound.
        this.#video.muted = true;
        this.#loading = false;
        if (!this.#video.paused && !this.#video.ended) {
          this.#sync(true);
          this.#startTimer();
        }
      } else {
        this.#video.muted = true;
        this.#loading = false;
        this.#stopTimer();
      }
    } catch (error) {
      if (token !== this.#loadToken) throw error;
      this.#loading = false;
      if (previous) {
        const restored = await this.#restore(previous, token);
        if (token !== this.#loadToken) throw error;
        if (restored) throw error;
      }
      this.release();
      throw error;
    }
  }

  /** Back to the container's own audio. */
  release() {
    this.#loadToken += 1;
    this.#cancelWait?.();
    this.#loading = false;
    this.#stalled = false;
    this.#stopTimer();
    const audio = this.#audio;
    this.#track = null;
    this.#url = '';
    try {
      audio.pause();
    } catch {
      /* ignore */
    }
    audio.removeAttribute('src');
    try {
      audio.load();
    } catch {
      /* ignore */
    }
    this.#video.muted = false;
  }

  /** Mirror the player's volume (and its above-100% boost) onto the track. */
  applyVolume() {
    if (!this.#track) return;
    const percent = Math.max(0, Number(this.#getVolume()) || 0);
    const audio = this.#audio;

    if (percent > 100) {
      const gain = this.#ensureGain();
      if (gain) {
        if (this.#ctx?.state === 'suspended') this.#resumeContext();
        gain.gain.value = percent / 100;
        audio.volume = 1;
        return;
      }
      // No amplification path: the element's own ceiling is the best we have.
      audio.volume = 1;
      return;
    }

    if (this.#gain) {
      this.#gain.gain.value = 1;
      if (this.#ctx?.state === 'suspended') this.#resumeContext();
    }
    audio.volume = Math.min(percent, 100) / 100;
  }

  #ensureGain() {
    if (this.#gain || this.#graphFailed) return this.#gain;
    const Ctx = window.AudioContext || window.webkitAudioContext;
    if (!Ctx) {
      this.#graphFailed = true;
      return null;
    }
    try {
      const ctx = new Ctx();
      const source = ctx.createMediaElementSource(this.#audio);
      const gain = ctx.createGain();
      gain.gain.value = 1;
      source.connect(gain).connect(ctx.destination);
      this.#ctx = ctx;
      this.#gain = gain;
    } catch {
      // Some WebViews refuse to route a detached element; normal loudness is
      // better than silence.
      this.#graphFailed = true;
      try {
        this.#ctx?.close?.();
      } catch {
        /* ignore */
      }
      this.#ctx = null;
      this.#gain = null;
    }
    return this.#gain;
  }

  #resumeContext() {
    try {
      const pending = this.#ctx?.resume?.();
      pending?.catch?.(() => {});
    } catch {
      /* ignore */
    }
  }

  #setSource(url) {
    const audio = this.#audio;
    try {
      if (audio.getAttribute('src') === url) {
        audio.load();
      } else {
        audio.src = url;
      }
    } catch {
      /* the ready wait reports a real failure */
    }
  }

  #waitReady() {
    const audio = this.#audio;
    if (audio.readyState >= 3) return Promise.resolve();
    return new Promise((resolve, reject) => {
      let timer = 0;
      const cleanup = () => {
        clearTimeout(timer);
        audio.removeEventListener('canplay', ready);
        audio.removeEventListener('error', failed);
        if (this.#cancelWait === cancel) this.#cancelWait = null;
      };
      const ready = () => {
        cleanup();
        resolve();
      };
      const failed = () => {
        cleanup();
        reject(new Error('This audio track could not be played'));
      };
      const cancel = () => {
        cleanup();
        reject(new Error('cancelled'));
      };
      this.#cancelWait = cancel;
      timer = setTimeout(() => {
        cleanup();
        reject(new Error('This audio track took too long to open'));
      }, LOAD_TIMEOUT);
      audio.addEventListener('canplay', ready);
      audio.addEventListener('error', failed);
    });
  }

  async #restore(previous, token) {
    const audio = this.#audio;
    this.#loading = true;
    try {
      try {
        audio.pause();
      } catch {
        /* ignore */
      }
      this.#setSource(previous.url);
      await this.#waitReady();
      if (token !== this.#loadToken) return false;
      this.#track = previous.track;
      this.#url = previous.url;
      this.#seekAudio(Number(this.#video.currentTime) || 0);
      this.#applyRate();
      this.#video.muted = true;
      this.applyVolume();
      if (!this.#video.paused && !this.#video.ended) {
        try {
          await audio.play();
        } catch {
          if (token === this.#loadToken) this.#loading = false;
          return false;
        }
        if (token !== this.#loadToken) return false;
        this.#sync(true);
        this.#startTimer();
      }
      if (token === this.#loadToken) this.#loading = false;
      return true;
    } catch {
      if (token === this.#loadToken) this.#loading = false;
      return false;
    }
  }

  #startTimer() {
    if (this.#timer) return;
    this.#timer = window.setInterval(() => this.#sync(), SYNC_INTERVAL);
  }

  #stopTimer() {
    if (!this.#timer) return;
    clearInterval(this.#timer);
    this.#timer = 0;
  }

  #seekAudio(seconds) {
    const value = Math.max(0, Number(seconds) || 0);
    try {
      const duration = Number(this.#audio.duration);
      this.#audio.currentTime =
        Number.isFinite(duration) && duration > 0 ? Math.min(value, duration) : value;
    } catch {
      /* ignore a not-yet-seekable element */
    }
  }

  #onPlay() {
    this.#stalled = false;
    if (!this.#track || this.#loading) return;
    this.#sync(true);
    this.#startTimer();
  }

  #tryPlay() {
    if (!this.#track || this.#loading) return;
    const audio = this.#audio;
    this.#lastPlayAttempt = performance.now();
    try {
      const pending = audio.play();
      pending?.catch?.(() => {
        if (this.#video.paused || this.#video.ended || !this.#track || this.#loading) return;
        this.release();
        this.#onError();
      });
    } catch {
      if (this.#video.paused || this.#video.ended) return;
      this.release();
      this.#onError();
    }
  }

  #onStall() {
    if (!this.#track || this.#loading) return;
    if (this.#video.paused || this.#video.ended) return;
    this.#stalled = true;
    try {
      this.#audio.pause();
    } catch {
      /* ignore */
    }
  }

  #onResume() {
    this.#stalled = false;
    if (!this.#track || this.#loading) return;
    this.#sync(true);
    this.#startTimer();
  }

  #pause() {
    this.#stopTimer();
    if (!this.#track) return;
    try {
      this.#audio.pause();
    } catch {
      /* ignore */
    }
  }

  #applyRate() {
    if (!this.#track) return;
    try {
      this.#audio.playbackRate = Number(this.#video.playbackRate) || 1;
    } catch {
      /* ignore */
    }
  }

  /** Re-align immediately after a seek (scrubbing included). */
  #follow() {
    if (!this.#track || this.#loading) return;
    this.#seekAudio(Number(this.#video.currentTime) || 0);
  }

  #sync(force = false) {
    if (!this.#track || this.#loading || this.#stalled) return;
    const video = this.#video;
    if (video.paused || video.ended) return;
    const audio = this.#audio;
    // Re-seeking a track that is still buffering only makes it stall longer.
    if (audio.readyState < 2 && !force) return;
    const target = Number(video.currentTime) || 0;
    const drift = Math.abs((audio.currentTime || 0) - target);
    if (force || drift > MAX_DRIFT) this.#seekAudio(target);

    const duration = Number(audio.duration);
    const pastTrackEnd = Number.isFinite(duration) && duration > 0 && target >= duration - 0.05;
    if ((audio.paused || audio.ended) && !pastTrackEnd) {
      // The system can pause a background element (audio focus changes, a
      // transient error). Bring it back, but never more than once every 2 s
      // unless this is an explicit play/resume sync.
      if (force || performance.now() - this.#lastPlayAttempt >= PLAY_RETRY_INTERVAL) {
        this.#tryPlay();
      }
    }
  }
}
