// Icon set. Each entry is the *inner* markup of a 24×24 viewBox.
// Stroke icons inherit `stroke: currentColor`; solid ones use `fill`.

const ICONS = {
  search: `<path fill="currentColor" stroke="none" d="M16.1 17.16a8 8 0 1 1 1.06-1.06l4.62 4.62a.75.75 0 1 1-1.06 1.06l-4.62-4.62ZM17.5 11a6.5 6.5 0 1 0-13 0 6.5 6.5 0 0 0 13 0Z"/>`,
  settings: `<path fill="currentColor" stroke="none" d="M12.01 2.25c.74 0 1.47.1 2.18.25.32.07.55.33.59.65l.17 1.53a1.38 1.38 0 0 0 1.92 1.11l1.4-.61c.3-.13.64-.06.85.17a9.8 9.8 0 0 1 2.2 3.8c.1.3 0 .63-.26.82l-1.25.92a1.38 1.38 0 0 0 0 2.22l1.25.92c.26.19.36.52.27.82a9.8 9.8 0 0 1-2.2 3.8.75.75 0 0 1-.85.17l-1.4-.62a1.38 1.38 0 0 0-1.93 1.12l-.17 1.52a.75.75 0 0 1-.58.65 9.52 9.52 0 0 1-4.4 0 .75.75 0 0 1-.57-.65l-.17-1.52a1.38 1.38 0 0 0-1.93-1.11l-1.4.62a.75.75 0 0 1-.85-.18 9.8 9.8 0 0 1-2.2-3.8c-.1-.3 0-.63.26-.82l1.25-.92a1.38 1.38 0 0 0 0-2.22l-1.24-.92a.75.75 0 0 1-.28-.82 9.8 9.8 0 0 1 2.2-3.8c.23-.23.57-.3.86-.17l1.4.62c.4.17.86.15 1.25-.08.38-.22.63-.6.68-1.04l.17-1.53a.75.75 0 0 1 .58-.65c.72-.16 1.45-.24 2.2-.25Zm0 1.5c-.45 0-.9.04-1.35.12l-.11.97a2.89 2.89 0 0 1-4.03 2.33l-.9-.4A8.3 8.3 0 0 0 4.29 9.1l.8.59a2.88 2.88 0 0 1 0 4.64l-.8.59a8.3 8.3 0 0 0 1.35 2.32l.9-.4a2.88 2.88 0 0 1 4.02 2.32l.1.99c.9.15 1.8.15 2.7 0l.1-.99a2.88 2.88 0 0 1 4.02-2.32l.9.4a8.3 8.3 0 0 0 1.35-2.32l-.8-.59a2.88 2.88 0 0 1 0-4.64l.8-.59a8.3 8.3 0 0 0-1.35-2.32l-.9.4a2.88 2.88 0 0 1-4.02-2.32l-.1-.98c-.45-.08-.9-.11-1.34-.12ZM12 8.25a3.75 3.75 0 1 1 0 7.5 3.75 3.75 0 0 1 0-7.5Zm0 1.5a2.25 2.25 0 1 0 0 4.5 2.25 2.25 0 0 0 0-4.5Z"/>`,
  back: `<path fill="currentColor" stroke="none" d="M15.28 4.22a.75.75 0 0 1 0 1.06L8.56 12l6.72 6.72a.75.75 0 1 1-1.06 1.06l-7.25-7.25a.75.75 0 0 1 0-1.06l7.25-7.25a.75.75 0 0 1 1.06 0Z"/>`,
  play: `<path fill="currentColor" stroke="none" d="M5 5.27c0-1.7 1.83-2.79 3.33-1.97l12.36 6.72a2.25 2.25 0 0 1 0 3.96L8.33 20.7A2.25 2.25 0 0 1 5 18.73V5.27Z"/>`,
  pause: `<path fill="currentColor" stroke="none" d="M5.75 3C4.78 3 4 3.78 4 4.75v14.5c0 .97.78 1.75 1.75 1.75h3.5c.96 0 1.75-.78 1.75-1.75V4.75C11 3.78 10.2 3 9.25 3h-3.5Zm9 0C13.78 3 13 3.78 13 4.75v14.5c0 .97.78 1.75 1.75 1.75h3.5c.96 0 1.75-.78 1.75-1.75V4.75C20 3.78 19.2 3 18.25 3h-3.5Z"/>`,
  skipBack: `<path fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" d="M4.5 9.5A8 8 0 0 1 20 12a8 8 0 0 1-8 8 8 8 0 0 1-6.9-3.96"/><path fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" d="M4.5 4.5v5h5"/><text x="12" y="15.4" text-anchor="middle" font-size="6.6" font-weight="700" fill="currentColor" stroke="none">10</text>`,
  skipForward: `<path fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" d="M19.5 9.5A8 8 0 0 0 4 12a8 8 0 0 0 8 8 8 8 0 0 0 6.9-3.96"/><path fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" d="M19.5 4.5v5h-5"/><text x="12" y="15.4" text-anchor="middle" font-size="6.6" font-weight="700" fill="currentColor" stroke="none">10</text>`,
  rewind: `<path fill="currentColor" stroke="none" d="M11.4 6.2v11.6L3.7 12l7.7-5.8Zm8.9 0v11.6L12.6 12l7.7-5.8Z"/>`,
  fastForward: `<path fill="currentColor" stroke="none" d="M12.6 6.2v11.6L20.3 12l-7.7-5.8Zm-8.9 0v11.6L11.4 12 3.7 6.2Z"/>`,
  subtitles: `<path fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" d="M3 8.25A3.25 3.25 0 0 1 6.25 5h11.5A3.25 3.25 0 0 1 21 8.25v7.5A3.25 3.25 0 0 1 17.75 19H6.25A3.25 3.25 0 0 1 3 15.75v-7.5Z"/><path fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" d="M6.5 13.6h5M14 13.6h3.5M6.5 10.4h2.5M11.5 10.4h6"/>`,
  audioTracks: `<path fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" d="M7 9.6H5.6a1.1 1.1 0 0 0-1.1 1.1v2.6a1.1 1.1 0 0 0 1.1 1.1H7l3-2.6V7L7 9.6Z"/><path fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" d="M12.8 8.6a4 4 0 0 1 0 6.8"/><path fill="none" stroke="currentColor" stroke-width="2.1" stroke-linecap="round" d="M16.6 9h3.6M16.6 12h3.6M16.6 15h2.4"/>`,
  speed: `<path fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" d="M12 20a8 8 0 1 1 8-8"/><path fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" d="m12 12 4.5-4.5"/><circle cx="12" cy="12" r="1.4" fill="currentColor" stroke="none"/>`,
  fit: `<path fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" d="M3.75 6.75A1.75 1.75 0 0 1 5.5 5h13c.97 0 1.75.78 1.75 1.75v8.5c0 .97-.78 1.75-1.75 1.75h-13a1.75 1.75 0 0 1-1.75-1.75v-8.5Z"/><path fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" d="M7.5 9.5h-2m2 0v2"/>`,
  brightness: `<circle cx="12" cy="12" r="4.1" fill="none" stroke="currentColor" stroke-width="1.75"/><path fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" d="M12 2.75v2.1M12 19.15v2.1M2.75 12h2.1M19.15 12h2.1M5.46 5.46l1.49 1.49M17.05 17.05l1.49 1.49M18.54 5.46l-1.49 1.49M6.95 17.05l-1.49 1.49"/>`,

  volume: `<path fill="currentColor" stroke="none" d="M14.7 3.44c.2.23.3.51.3.81v15.5a1.25 1.25 0 0 1-2.06.96L7.98 16.5H4.25c-1.24 0-2.25-1-2.25-2.25v-4.5C2 8.51 3 7.5 4.25 7.5h3.73l4.96-4.2a1.25 1.25 0 0 1 1.76.14ZM13.5 4.8 8.52 9H4.25a.75.75 0 0 0-.75.75v4.5c0 .41.34.75.75.75h4.27l4.98 4.21V4.8Zm3.6 3.85a.75.75 0 0 1 1.03.25c.58.94.87 2 .87 3.14 0 1.15-.3 2.2-.87 3.14a.75.75 0 1 1-1.28-.78c.43-.7.65-1.48.65-2.36 0-.88-.22-1.66-.65-2.36a.75.75 0 0 1 .25-1.03Z"/>`,
  mute: `<path fill="currentColor" stroke="none" d="M12.92 3.32c.8-.72 2.08-.15 2.08.93v15.5a1.25 1.25 0 0 1-2.08.93l-4.5-4a.75.75 0 0 0-.49-.18H4.25C3.01 16.5 2 15.49 2 14.25v-4.5C2 8.5 3 7.5 4.25 7.5h3.68c.18 0 .36-.07.5-.2l4.49-3.98Zm.58 1.49L9.42 8.43c-.4.37-.94.57-1.49.57H4.25a.75.75 0 0 0-.75.75v4.5c0 .41.34.75.75.75h3.68c.55 0 1.08.2 1.5.56l4.07 3.63V4.8Zm2.72 4.4c.3-.28.77-.28 1.06 0L19 10.95l1.72-1.72a.75.75 0 1 1 1.06 1.06L20.06 12l1.72 1.72a.75.75 0 0 1-1.06 1.06L19 13.06l-1.72 1.72a.75.75 0 1 1-1.06-1.06L17.94 12l-1.72-1.72a.75.75 0 0 1 0-1.06Z"/>`,
  folderPlus: `<path fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" d="M3.5 6.5A2.5 2.5 0 0 1 6 4h2.38c.4 0 .78.16 1.06.44L11.5 6.5h6.5A2.5 2.5 0 0 1 20.5 9v8.5a2.5 2.5 0 0 1-2.5 2.5H6a2.5 2.5 0 0 1-2.5-2.5V6.5Z"/><path fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" d="M12 11v5m-2.5-2.5h5"/>`,
  refresh: `<path fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" d="M20 12a8 8 0 1 1-2.34-5.66M20 4.5V9h-4.5"/>`,
  info: `<circle cx="12" cy="12" r="9" fill="none" stroke="currentColor" stroke-width="1.7"/><path fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" d="M12 11v5.5"/><circle cx="12" cy="7.9" r="1.1" fill="currentColor" stroke="none"/>`,
  more: `<circle cx="6" cy="12" r="1.6" fill="currentColor" stroke="none"/><circle cx="12" cy="12" r="1.6" fill="currentColor" stroke="none"/><circle cx="18" cy="12" r="1.6" fill="currentColor" stroke="none"/>`,
  close: `<path fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" d="m6 6 12 12M18 6 6 18"/>`,
  rotate: `<path fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" d="M4.5 9.5A8 8 0 0 1 20 12a8 8 0 0 1-8 8 8 8 0 0 1-6.9-3.96"/><path fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" d="M4.5 4.5v5h5"/>`,
  clapper: `<path d="M4.5 9h15v10a1.5 1.5 0 0 1-1.5 1.5H6A1.5 1.5 0 0 1 4.5 19V9Z" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"/><path d="m4.6 8.8 14.6-3.2" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/><path d="m6.6 4.4 2.2 4m2.6-4.9 2.2 4m2.6-4.9 2.2 4" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round"/>`,

  download: `<path fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" d="M12 4.25v10.5m0 0 4.25-4.25M12 14.75 7.75 10.5M4.75 19.5h14.5"/>`,
  check: `<path fill="none" stroke="currentColor" stroke-width="2.1" stroke-linecap="round" stroke-linejoin="round" d="m5 12.5 4.5 4.5L19 7"/>`,
  share: `<path fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" d="M12 15.25V4.75m0 0L8.25 8.5M12 4.75l3.75 3.75M5.5 12.75v4.75A2 2 0 0 0 7.5 19.5h9a2 2 0 0 0 2-2v-4.75"/>`,
  trash: `<path fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" d="M4.75 7h14.5M9.5 7V5.25c0-.55.45-1 1-1h3c.55 0 1 .45 1 1V7m-7.75 0 .75 11.25c.05.7.63 1.25 1.33 1.25h6.34c.7 0 1.28-.55 1.33-1.25L17.25 7M10 10.75v5M14 10.75v5"/>`,
  playCircle: `<circle cx="12" cy="12" r="9.25" fill="none" stroke="currentColor" stroke-width="1.6"/><path d="M10 8.6 16 12l-6 3.4V8.6Z" fill="currentColor" stroke="none"/>`,
  prevTrack: `<path d="M6.5 5.5v13" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"/><path d="M18.5 5.6a.9.9 0 0 0-1.4-.75l-8.4 5.9a1.55 1.55 0 0 0 0 2.5l8.4 5.9a.9.9 0 0 0 1.4-.75V5.6Z" fill="currentColor" stroke="none"/>`,
  nextTrack: `<path d="M17.5 5.5v13" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"/><path d="M5.5 5.6a.9.9 0 0 1 1.4-.75l8.4 5.9a1.55 1.55 0 0 1 0 2.5l-8.4 5.9a.9.9 0 0 1-1.4-.75V5.6Z" fill="currentColor" stroke="none"/>`
};

export function icon(name, extra = '') {
  const body = ICONS[name] || ICONS.info;
  return `<svg viewBox="0 0 24 24" aria-hidden="true" ${extra}>${body}</svg>`;
}

/** Returns a full <svg> string for inline use in template HTML. */
export function iconMarkup(name, extra = '') {
  return icon(name, extra);
}

/** Replace every [data-icon] placeholder in `root` with its SVG. */
export function hydrateIcons(root = document) {
  for (const node of root.querySelectorAll('[data-icon]')) {
    node.innerHTML = icon(node.dataset.icon);
    node.removeAttribute('data-icon');
  }
}
