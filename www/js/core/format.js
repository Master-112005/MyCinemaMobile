// Small formatting + timing helpers shared by the library and the player.

export function timeText(seconds) {
  if (!Number.isFinite(seconds) || seconds < 0) return '0:00';
  const total = Math.floor(seconds);
  const hours = Math.floor(total / 3600);
  const minutes = Math.floor(total / 60);
  if (hours) {
    return `${hours}:${String(minutes % 60).padStart(2, '0')}:${String(total % 60).padStart(2, '0')}`;
  }
  return `${minutes}:${String(total % 60).padStart(2, '0')}`;
}

export function clamp(value, min, max) {
  return Math.min(max, Math.max(min, value));
}

export function folderName(path) {
  if (!path) return 'Videos';
  const parts = String(path).split(/[\\/]/).filter(Boolean);
  return parts.at(-1) || String(path);
}

export function baseName(path) {
  const name = String(path || '').split(/[\\/]/).pop() || '';
  return name.replace(/\.[^.]+$/, '');
}

// Stable identity for an imported file so resume points survive a re-import.
export function itemId(name, size, modified) {
  let hash = 2166136261;
  const source = `${name}|${size}|${modified || 0}`;
  for (let index = 0; index < source.length; index += 1) {
    hash ^= source.charCodeAt(index);
    hash = Math.imul(hash, 16777619);
  }
  return `v${(hash >>> 0).toString(36)}`;
}
