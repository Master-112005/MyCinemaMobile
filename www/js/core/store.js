// Local persistence. Everything lives on the device. The only network call in
// the app is the update check (core/updates.js), and it can be switched off.
//
// Key naming mirrors the desktop build where it makes sense so a future
// sync/export feature can map fields one-to-one.

const PREFIX = 'mycinema.';

function read(key, fallback) {
  try {
    const raw = localStorage.getItem(PREFIX + key);
    if (raw == null) return fallback;
    return JSON.parse(raw);
  } catch {
    return fallback;
  }
}

function write(key, value) {
  try {
    localStorage.setItem(PREFIX + key, JSON.stringify(value));
    return true;
  } catch {
    // Quota exhaustion should never crash playback.
    return false;
  }
}

export const store = {
  read,
  write,
  remove(key) {
    try {
      localStorage.removeItem(PREFIX + key);
    } catch {
      /* ignore */
    }
  }
};

// ---------- settings ----------

const DEFAULT_SETTINGS = {
  tapToToggle: false,
  checkUpdates: true,
  speed: 1,
  volume: 100,
  volumeBoost: false,
  fitMode: 'contain',
  subtitleSettings: { position: 'bottom', size: '1' },
  captionSettings: { mode: 'off', model: 'whisper-base' }
};

export function getSettings() {
  return { ...DEFAULT_SETTINGS, ...store.read('settings', {}) };
}

export function patchSettings(patch) {
  const next = { ...getSettings(), ...patch };
  store.write('settings', next);
  return next;
}

// ---------- folders (native mode) ----------

export function getFolders() {
  const folders = store.read('folders', []);
  return Array.isArray(folders) ? folders : [];
}

export function setFolders(folders) {
  store.write('folders', Array.isArray(folders) ? folders : []);
}

// ---------- resume positions ----------

const RESUME_LIMIT = 400;

// The resume map is read on every saved tick and every rendered card. Keep the
// parsed object around so playback doesn't JSON.parse localStorage several
// times a second.
let resumeCache = null;

export function getResumeMap() {
  if (!resumeCache) {
    const map = store.read('resume', {});
    resumeCache = map && typeof map === 'object' ? map : {};
  }
  return resumeCache;
}

export function getResume(id) {
  const entry = getResumeMap()[id];
  if (!entry || !Number.isFinite(entry.position) || entry.position <= 0) return null;
  return entry;
}

export function saveResume(id, position, duration) {
  if (!id || !Number.isFinite(position) || !Number.isFinite(duration) || duration <= 0) return;
  // Matches the desktop rule: do not remember the first or last few seconds.
  if (position < 10 || position > duration - 10) {
    clearResume(id);
    return;
  }
  const map = getResumeMap();
  map[id] = { position, duration, updatedAt: Date.now() };
  const entries = Object.entries(map);
  if (entries.length > RESUME_LIMIT) {
    entries
      .sort((a, b) => (b[1]?.updatedAt || 0) - (a[1]?.updatedAt || 0))
      .slice(RESUME_LIMIT)
      .forEach(([key]) => delete map[key]);
  }
  store.write('resume', map);
}

export function clearResume(id) {
  const map = getResumeMap();
  if (!(id in map)) return;
  delete map[id];
  store.write('resume', map);
}

export function recentResumeEntries(limit = 12) {
  return Object.entries(getResumeMap())
    .filter(([, entry]) => entry && entry.position > 10 && entry.position < entry.duration - 10)
    .sort((a, b) => (b[1]?.updatedAt || 0) - (a[1]?.updatedAt || 0))
    .slice(0, limit)
    .map(([id, entry]) => ({ id, ...entry }));
}

// ---------- library cache (native mode metadata) ----------

export function getCachedLibrary() {
  const cached = store.read('library', null);
  return cached && Array.isArray(cached.items) ? cached : null;
}

export function setCachedLibrary(items) {
  store.write('library', { savedAt: Date.now(), items });
}

// ---------- ui state ----------

export function getScroll() {
  return store.read('scroll', 0);
}

export function setScroll(value) {
  store.write('scroll', Number(value) || 0);
}
