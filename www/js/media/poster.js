// Poster frames.
//
// Direct port of the desktop approach: load the file into a detached <video>,
// seek a little past the opening titles, draw the frame into a 480×270 canvas
// and keep the JPEG data URL. Results are cached in memory and in IndexedDB so
// a poster is only ever generated once per video.

import { idbGet, idbSet } from './idb.js';

const WIDTH = 480;
const HEIGHT = 270;
const QUALITY = 0.78;
const MEMORY_LIMIT = 80;
const TIMEOUT = 12000;

const memory = new Map(); // id -> dataUrl
const inflight = new Map(); // id -> Promise<string|null>

// Decoding a thumbnail (native) or a video frame (web) is expensive. The
// IntersectionObserver can intersect a whole screen of cards at once, so cap
// the work in flight — otherwise the first seconds after launch are spent
// fighting a dozen decoders on the main/render threads.
const MAX_JOBS = 3;
let activeJobs = 0;
const jobQueue = [];

function acquireJob() {
  if (activeJobs < MAX_JOBS) {
    activeJobs += 1;
    return Promise.resolve();
  }
  return new Promise((resolve) => jobQueue.push(resolve));
}

function releaseJob() {
  const next = jobQueue.shift();
  if (next) next();
  else activeJobs -= 1;
}

async function limited(task) {
  await acquireJob();
  try {
    return await task();
  } finally {
    releaseJob();
  }
}

/**
 * Get (or generate) a poster for a media item.
 *
 * `source` is either a playable URL or `{ url, thumb }`, where `thumb` is an
 * async function returning a data URL (the native provider gets these straight
 * from Android's MediaStore, which is much cheaper than decoding a frame).
 */
export async function getPoster(id, source) {
  const spec = typeof source === 'string' ? { url: source } : source || {};
  if (!id || (!spec.url && !spec.thumb)) return null;
  if (memory.has(id)) return memory.get(id);
  if (inflight.has(id)) return inflight.get(id);

  const pending = (async () => {
    const stored = await idbGet(id);
    if (stored) {
      keep(id, stored);
      return stored;
    }
    let generated = null;
    if (spec.thumb) {
      try {
        generated = await limited(() => spec.thumb());
      } catch {
        generated = null;
      }
    }
    if (!generated && spec.url) generated = await limited(() => generate(spec.url));
    if (generated) {
      keep(id, generated);
      void idbSet(id, generated);
    }
    return generated;
  })();

  inflight.set(id, pending);
  try {
    return await pending;
  } finally {
    inflight.delete(id);
  }
}

function keep(id, dataUrl) {
  memory.delete(id);
  memory.set(id, dataUrl);
  while (memory.size > MEMORY_LIMIT) {
    memory.delete(memory.keys().next().value);
  }
}

function generate(url) {
  return new Promise((resolve) => {
    const video = document.createElement('video');
    const canvas = document.createElement('canvas');
    const context = canvas.getContext('2d', { alpha: false });
    if (!context) {
      resolve(null);
      return;
    }

    let settled = false;
    let seeking = false;

    const finish = (dataUrl) => {
      if (settled) return;
      settled = true;
      clearTimeout(timeout);
      video.removeAttribute('src');
      try {
        video.load();
      } catch {
        /* ignore */
      }
      video.remove();
      resolve(dataUrl);
    };

    const capture = () => {
      if (!video.videoWidth || !video.videoHeight) return;
      if (video.readyState < HTMLMediaElement.HAVE_CURRENT_DATA) return;
      try {
        canvas.width = WIDTH;
        canvas.height = HEIGHT;
        const scale = Math.max(WIDTH / video.videoWidth, HEIGHT / video.videoHeight);
        const sourceWidth = WIDTH / scale;
        const sourceHeight = HEIGHT / scale;
        context.drawImage(
          video,
          (video.videoWidth - sourceWidth) / 2,
          (video.videoHeight - sourceHeight) / 2,
          sourceWidth,
          sourceHeight,
          0,
          0,
          WIDTH,
          HEIGHT
        );
        finish(canvas.toDataURL('image/jpeg', QUALITY));
      } catch {
        finish(null);
      }
    };

    const timeout = setTimeout(() => finish(null), TIMEOUT);

    video.muted = true;
    video.defaultMuted = true;
    video.playsInline = true;
    video.preload = 'metadata';
    video.setAttribute('aria-hidden', 'true');
    video.style.cssText =
      'position:fixed;width:1px;height:1px;left:-10px;top:-10px;opacity:0;pointer-events:none';

    video.addEventListener('error', () => finish(null), { once: true });
    video.addEventListener(
      'loadeddata',
      () => {
        if (!seeking) capture();
      },
      { once: true }
    );
    video.addEventListener(
      'seeked',
      () => {
        seeking = false;
        capture();
      },
      { once: true }
    );
    video.addEventListener(
      'loadedmetadata',
      () => {
        if (Number.isFinite(video.duration) && video.duration > 0) {
          seeking = true;
          try {
            video.currentTime = Math.min(30, Math.max(0.1, video.duration * 0.12));
          } catch {
            seeking = false;
            capture();
          }
        }
      },
      { once: true }
    );

    document.body.append(video);
    video.src = url;
    video.load();
  });
}

/** Read duration + dimensions without keeping the element around. */
export function probeMedia(url) {
  return new Promise((resolve) => {
    const video = document.createElement('video');
    let settled = false;
    const finish = (info) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      video.removeAttribute('src');
      try {
        video.load();
      } catch {
        /* ignore */
      }
      video.remove();
      resolve(info);
    };
    const timer = setTimeout(() => finish(null), 8000);

    video.preload = 'metadata';
    video.muted = true;
    video.playsInline = true;
    video.setAttribute('aria-hidden', 'true');
    video.style.cssText = 'position:fixed;width:1px;height:1px;left:-10px;top:-10px;opacity:0';

    video.addEventListener(
      'loadedmetadata',
      () => {
        finish({
          duration: Number.isFinite(video.duration) ? video.duration : 0,
          width: video.videoWidth || 0,
          height: video.videoHeight || 0
        });
      },
      { once: true }
    );
    video.addEventListener('error', () => finish(null), { once: true });

    document.body.append(video);
    video.src = url;
    video.load();
  });
}
