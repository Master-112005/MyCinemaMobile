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
// and a periodic drift check.

import { convertFileSrc, plugin } from '../core/platform.js';

const SYNC_INTERVAL = 500; // ms between drift checks
const MAX_DRIFT = 0.3; // seconds of slip tolerated before the audio is re-aligned
const LOAD_TIMEOUT = 12000; // ms <audio> gets to buffer a prepared track

/** Resolve when `event` fires, reject on `error` or after `timeout`. */
function waitFor(element, event, timeout = LOAD_TIMEOUT) {
  return new Promise((resolve, reject) => {
    const cleanup = () => {
      clearTimeout(timer);
      element.removeEventListener(event, done);
      element.removeEventListener('error', fail);
    };
    const done = () => {
      cleanup();
      resolve();
    };
    const fail = () => {
      cleanup();
      reject(new Error('This audio track could not be played'));
    };
    const timer = setTimeout(() => {
      cleanup();
      reject(new Error('This audio track took too long to open'));
    }, timeout);
    element.addEventListener(event, done);
    element.addEventListener('error', fail);
  });
}

function nativeAudioSource(target) {
  const api = plugin('MyCinemaMedia');
  if (!api?.listAudioTracks) return null;
  return { api, id: target?.nativeId ?? target?.id ?? '', uri: target?.uri || '', path: target?.localPath || target?.path || '' };
}

/**
 * Describe the audio tracks in one item.
 * Always resolves: `{ tracks, reason }`, where `reason` explains an empty list.
 */
export async function listAudioTracks(target) {
  const source = nativeAudioSource(target);
  if (!source) {
    return { tracks: [], reason: 'Audio track selection is available in the Android app.' };
  }
  if (!source.uri && !source.path) {
    return { tracks: [], reason: 'This video has no readable file to inspect.' };
  }
  try {
    const result = await source.api.listAudioTracks({
      id: source.id,
      uri: source.uri,
      path: source.path
    });
    const tracks = Array.isArray(result?.tracks)
      ? result.tracks.filter((track) => track && Number.isInteger(Number(track.index)))
      : [];
    return { tracks, reason: tracks.length ? '' : 'No audio tracks were found in this video.' };
  } catch {
    return { tracks: [], reason: 'Could not read the audio tracks in this video.' };
  }
}

/**
 * Copy `trackIndex` out of the container and return a URL the WebView can play.
 * Rejects with a human-readable message when the codec cannot be separated.
 */
export async function prepareAudioTrack(target, trackIndex) {
  const source = nativeAudioSource(target);
  if (!source) throw new Error('Audio track selection is available in the Android app.');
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
  #ctx = null;
  #gain = null;
  #graphFailed = false;
  #track = null;
  #timer = 0;

  constructor(video, { getVolume } = {}) {
    this.#video = video;
    this.#getVolume = typeof getVolume === 'function' ? getVolume : () => 100;

    const audio = document.createElement('audio');
    audio.preload = 'auto';
    audio.setAttribute('playsinline', '');
    audio.hidden = true;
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
    const audio = this.#audio;
    try {
      audio.pause();
    } catch {
      /* ignore */
    }
    audio.src = url;
    await waitFor(audio, 'canplay');

    this.#track = track || { url };
    audio.currentTime = Number(this.#video.currentTime) || 0;
    this.#applyRate();
    // Only silence the picture once the replacement is actually ready, so the
    // switch never leaves a silent gap.
    this.#video.muted = true;
    this.applyVolume();
    if (!this.#video.paused) {
      try {
        await audio.play();
      } catch {
        // Better to fall back to the container's own audio than to leave the
        // user with a silent picture.
        this.release();
        throw new Error('Could not start this audio track');
      }
      this.#sync(true);
    }

    if (!this.#timer) {
      this.#timer = window.setInterval(() => this.#sync(), SYNC_INTERVAL);
    }
  }

  /** Back to the container's own audio. */
  release() {
    if (this.#timer) {
      clearInterval(this.#timer);
      this.#timer = 0;
    }
    const audio = this.#audio;
    this.#track = null;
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
        if (this.#ctx?.state === 'suspended') void this.#ctx.resume();
        gain.gain.value = percent / 100;
        audio.volume = 1;
        return;
      }
      // No amplification path: the element's own ceiling is the best we have.
      audio.volume = 1;
      return;
    }

    if (this.#gain) this.#gain.gain.value = 1;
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
      this.#ctx = null;
      this.#gain = null;
    }
    return this.#gain;
  }

  #onPlay() {
    if (!this.#track) return;
    this.#sync(true);
    const promise = this.#audio.play();
    promise?.catch?.(() => {});
  }

  #pause() {
    if (!this.#track) return;
    try {
      this.#audio.pause();
    } catch {
      /* ignore */
    }
  }

  #applyRate() {
    if (!this.#track) return;
    this.#audio.playbackRate = Number(this.#video.playbackRate) || 1;
  }

  /** Re-align immediately after a seek (scrubbing included). */
  #follow() {
    if (!this.#track) return;
    try {
      this.#audio.currentTime = Number(this.#video.currentTime) || 0;
    } catch {
      /* ignore */
    }
  }

  #sync(force = false) {
    if (!this.#track) return;
    const video = this.#video;
    if (video.paused || video.ended) return;
    // Re-seeking a track that is still buffering only makes it stall longer.
    if (this.#audio.readyState < 2 && !force) return;
    const drift = Math.abs((this.#audio.currentTime || 0) - (Number(video.currentTime) || 0));
    if (force || drift > MAX_DRIFT) {
      try {
        this.#audio.currentTime = Number(video.currentTime) || 0;
      } catch {
        /* ignore */
      }
    }
  }
}
