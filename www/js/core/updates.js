// Update checks.
//
// The desktop build lets electron-updater look for a new installer on launch
// and then prompts to download it. Android has no updater service, so this does
// the same job by hand: read the manifest published alongside every GitHub
// release, compare versions, and offer the APK. When the native plugin is
// available the download and the system installer are handled there; otherwise
// the file is handed to the browser.
//
// This is the only network call in the app, it carries no identifiers, and it
// can be switched off in Settings.

import { APP_VERSION, UPDATE_API, UPDATE_FEED, UPDATE_INTERVAL } from './config.js';
import { store } from './store.js';
import { plugin } from './platform.js';

const STATE_KEY = 'update';
const DISMISS_KEY = 'updateDismissed';
const TIMEOUT_MS = 9000;

let inflight = null;

// ---------- versions ----------

function segments(version) {
  return String(version || '')
    .replace(/^v/i, '')
    .split(/[^0-9]+/)
    .filter(Boolean)
    .map((part) => Number(part));
}

/** Numeric, segment-by-segment comparison — `1.10.0` is newer than `1.9.3`. */
export function compareVersions(a, b) {
  const left = segments(a);
  const right = segments(b);
  const length = Math.max(left.length, right.length);
  for (let index = 0; index < length; index += 1) {
    const x = left[index] || 0;
    const y = right[index] || 0;
    if (x !== y) return x > y ? 1 : -1;
  }
  return 0;
}

export function isNewer(version, than = APP_VERSION) {
  return compareVersions(version, than) > 0;
}

export function currentVersion() {
  return APP_VERSION;
}

// ---------- release manifests ----------

function cleanVersion(value) {
  return String(value || '').replace(/^v/i, '').trim();
}

function fileNameFrom(url) {
  return String(url || '').split('?')[0].split('/').pop() || '';
}

function normalise(raw) {
  if (!raw || typeof raw !== 'object') return null;

  // A GitHub release object (api.github.com/repos/.../releases/latest).
  if (raw.tag_name) {
    const apk = (Array.isArray(raw.assets) ? raw.assets : []).find((asset) =>
      /\.apk$/i.test(asset?.name || asset?.browser_download_url || '')
    );
    const version = cleanVersion(raw.tag_name);
    if (!version) return null;
    return {
      version,
      tag: raw.tag_name,
      notes: String(raw.body || '').trim(),
      publishedAt: raw.published_at || '',
      page: raw.html_url || '',
      apkUrl: apk?.browser_download_url || '',
      apkName: apk?.name || '',
      size: Number(apk?.size) || 0,
      source: 'github'
    };
  }

  // update.json, attached to every release by the CI workflow.
  const version = cleanVersion(raw.version || raw.tag);
  if (!version) return null;
  const apkUrl = raw.apkUrl || raw.apk_url || raw.url || '';
  return {
    version,
    tag: raw.tag || `v${version}`,
    notes: String(raw.notes || raw.body || '').trim(),
    publishedAt: raw.publishedAt || raw.published_at || '',
    page: raw.page || '',
    apkUrl,
    apkName: raw.apkName || raw.apk || fileNameFrom(apkUrl),
    size: Number(raw.size) || 0,
    source: 'manifest'
  };
}

// ---------- cache ----------

function readState() {
  const state = store.read(STATE_KEY, null);
  return state && typeof state === 'object' ? state : null;
}

function writeState(state) {
  store.write(STATE_KEY, state);
}

/** The last known result, without touching the network. */
export function cachedRelease() {
  const state = readState();
  return state?.release ? { ...state.release, checkedAt: state.checkedAt } : null;
}

export function dismissRelease(version) {
  store.write(DISMISS_KEY, cleanVersion(version));
}

export function isDismissed(version) {
  const dismissed = cleanVersion(store.read(DISMISS_KEY, ''));
  if (!dismissed) return false;
  // Only that exact release is silenced. The next version shows again, and a
  // manual check still opens the update sheet.
  return compareVersions(version, dismissed) === 0;
}

// ---------- network ----------

function feedUrl() {
  const custom = store.read('updateFeed', '');
  return typeof custom === 'string' && custom.trim() ? custom.trim() : UPDATE_FEED;
}

async function fetchJson(url, accept = 'application/json') {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), TIMEOUT_MS);
  try {
    const response = await fetch(url, {
      headers: { Accept: accept },
      cache: 'no-store',
      signal: controller.signal
    });
    if (response.status === 404) return null;
    if (!response.ok) throw new Error(`HTTP ${response.status}`);
    return await response.json();
  } finally {
    clearTimeout(timer);
  }
}

/**
 * Read the release feed.
 *
 * The GitHub API is the default source: `api.github.com` sends CORS headers, so
 * the WebView can read it, and it carries the APK asset URL. A release *asset*
 * URL (`/releases/latest/download/update.json`) does not send CORS headers, so
 * the manifest is only read when `updateFeed` has been pointed somewhere else —
 * handy for testing or a self-hosted release feed. A 404 from either source
 * simply means nothing has been released yet.
 */
async function readFeed() {
  const custom = feedUrl();
  if (custom !== UPDATE_FEED) {
    const manifest = await fetchJson(custom);
    return manifest ? normalise(manifest) : null;
  }

  const api = await fetchJson(UPDATE_API, 'application/vnd.github+json');
  return api ? normalise(api) : null;
}

// ---------- public check ----------

/**
 * Look for a newer build.
 *
 * Returns `{ ok, release, available, current, error, fromCache }`. Results are
 * cached for UPDATE_INTERVAL so opening the app repeatedly costs one request
 * every six hours at most; `force` skips the cache (the Settings button does).
 */
export async function checkForUpdates({ force = false } = {}) {
  const state = readState();
  const fresh = state?.checkedAt && Date.now() - state.checkedAt < UPDATE_INTERVAL;

  if (!force && fresh) {
    return {
      ok: !state.error,
      release: state.release,
      available: Boolean(state.release && isNewer(state.release.version)),
      current: APP_VERSION,
      error: state.error || null,
      fromCache: true
    };
  }

  if (inflight) {
    // A check is already running. Reuse it — unless the caller asked for a
    // fresh answer, in which case wait for it to finish and look again.
    if (!force) return inflight;
    await inflight.catch(() => {});
  }

  inflight = (async () => {
    try {
      const release = await readFeed();
      writeState({ checkedAt: Date.now(), release, error: null });
      return {
        ok: true,
        release,
        available: Boolean(release && isNewer(release.version)),
        current: APP_VERSION,
        error: null,
        fromCache: false
      };
    } catch (error) {
      const message =
        error?.name === 'AbortError' ? 'The update server took too long to answer.' : 'Could not reach the update server.';
      // Do not start the six-hour window on a failure: an offline launch should
      // not hide a new build until tomorrow. The next launch tries again.
      writeState({ checkedAt: state?.checkedAt || 0, release: state?.release || null, error: message });
      return {
        ok: false,
        release: state?.release || null,
        available: false,
        current: APP_VERSION,
        error: message,
        fromCache: false
      };
    } finally {
      inflight = null;
    }
  })();

  return inflight;
}

// ---------- install ----------

function openInBrowser(url) {
  try {
    const anchor = document.createElement('a');
    anchor.href = url;
    anchor.target = '_blank';
    anchor.rel = 'noopener noreferrer';
    document.body.append(anchor);
    anchor.click();
    anchor.remove();
    return true;
  } catch {
    return false;
  }
}

/**
 * Get the APK onto the device.
 *
 * On Android the plugin downloads it with progress events and opens the system
 * installer. Everywhere else — or if the plugin refuses — the download URL is
 * handed to the browser, which is also what happens when the user has to
 * approve "install unknown apps" for the first time.
 */
export async function installRelease(release, { onProgress } = {}) {
  if (!release?.apkUrl) return { started: false, mode: 'none', error: 'This release has no APK attached.' };

  const api = plugin('MyCinemaMedia');
  if (api?.installUpdate) {
    let handle = null;
    try {
      handle = await api.addListener?.('updateProgress', (event) => {
        const percent = Number(event?.percent);
        if (Number.isFinite(percent)) onProgress?.(Math.max(0, Math.min(100, percent)));
      });
      const result = await api.installUpdate({ url: release.apkUrl, name: release.apkName || '' });
      if (result?.needsPermission) {
        return {
          started: false,
          mode: 'permission',
          error: 'Allow installs from MyCinema in the settings screen, then tap Install update again.'
        };
      }
      if (result?.blocked) {
        return {
          started: false,
          mode: 'blocked',
          error: result.error || 'Android blocked this update.'
        };
      }
      if (result?.started === false) {
        return {
          started: false,
          mode: 'native',
          error: result.error || 'The installer did not start.'
        };
      }
      onProgress?.(100);
      return { started: true, mode: 'native', error: null };
    } catch (error) {
      // Fall through to the browser; a failed download should never be a
      // dead end.
      const started = openInBrowser(release.apkUrl);
      return {
        started,
        mode: 'browser',
        error: error?.message || 'Automatic install failed.'
      };
    } finally {
      try {
        await handle?.remove?.();
      } catch {
        /* ignore */
      }
    }
  }

  return { started: openInBrowser(release.apkUrl), mode: 'browser', error: null };
}
