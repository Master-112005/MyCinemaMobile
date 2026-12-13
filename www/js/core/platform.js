// Runtime capability checks. The same web layer runs three ways:
//   1. Capacitor native shell (Android/iOS) with the MyCinemaMedia plugin
//   2. A plain mobile browser (file import mode)
//   3. Desktop Chrome/Safari for development

export const capacitor = typeof window !== 'undefined' ? window.Capacitor : undefined;

export const isNative = Boolean(capacitor?.isNativePlatform?.());
export const isAndroid = isNative && capacitor?.getPlatform?.() === 'android';
export const isIOS = isNative && capacitor?.getPlatform?.() === 'ios';

/** Native plugin bridge, or null when running as a plain web app. */
export function plugin(name) {
  return capacitor?.Plugins?.[name] ?? null;
}

export function haptic(pattern = 'light') {
  try {
    if (!('vibrate' in navigator)) return;
    navigator.vibrate(pattern === 'medium' ? 12 : pattern === 'heavy' ? [0, 18, 30, 18] : 8);
  } catch {
    /* ignore */
  }
}

/**
 * Keep the screen awake during playback.
 * Returns a release function; never throws.
 */
export async function keepAwake() {
  let released = false;
  let sentinel = null;
  try {
    if ('wakeLock' in navigator) {
      sentinel = await navigator.wakeLock.request('screen');
      sentinel.addEventListener('release', () => {
        sentinel = null;
      });
    }
  } catch {
    sentinel = null;
  }
  return async () => {
    if (released) return;
    released = true;
    try {
      await sentinel?.release?.();
    } catch {
      /* ignore */
    }
  };
}

/**
 * Lock to landscape while the player is open. Falls back silently when the
 * platform refuses (older iOS Safari, or the user has rotation lock on).
 */
export async function lockOrientation(mode) {
  try {
    const screenOrientation = plugin('ScreenOrientation');
    if (screenOrientation) {
      await screenOrientation.lock({ orientation: mode });
      return true;
    }
    if (screen.orientation?.lock) {
      await screen.orientation.lock(mode);
      return true;
    }
  } catch {
    /* ignore */
  }
  return false;
}

export async function unlockOrientation() {
  try {
    const screenOrientation = plugin('ScreenOrientation');
    if (screenOrientation) {
      await screenOrientation.unlock();
      return;
    }
    screen.orientation?.unlock?.();
  } catch {
    /* ignore */
  }
}

export async function applyStatusBar() {
  const statusBar = plugin('StatusBar');
  if (!statusBar) return;
  try {
    await statusBar.setStyle({ style: 'DARK' });
    await statusBar.setBackgroundColor({ color: '#0a0b0d' });
    await statusBar.setOverlaysWebView({ overlay: true });
  } catch {
    /* ignore */
  }
}

/**
 * Hide the Android/iOS status bar (clock, battery, network icons) while the
 * player is full screen, then bring it back for the library.
 */
export async function setStatusBarHidden(hidden) {
  const statusBar = plugin('StatusBar');
  if (!statusBar) return;
  try {
    await (hidden ? statusBar.hide() : statusBar.show());
  } catch {
    /* ignore */
  }
}

/**
 * Turn a native file path into something the WebView can load.
 *
 * In the Capacitor shell this is `https://localhost/_capacitor_file_/...`,
 * which Capacitor's local server streams (with range support, so seeking
 * works). Outside the shell there is no such server, so we return ''.
 */
export function convertFileSrc(path) {
  if (!path) return '';
  try {
    if (typeof capacitor?.convertFileSrc === 'function') return capacitor.convertFileSrc(path);
  } catch {
    /* fall through */
  }
  if (!isNative) return '';
  const encoded = String(path)
    .split('/')
    .map((part) => encodeURIComponent(part))
    .join('/');
  return `${location.origin}/_capacitor_file_${encoded.startsWith('/') ? '' : '/'}${encoded}`;
}
/** Wire the Android hardware back button if the shell provides one. */
export function onBackButton(handler) {
  const app = plugin('App');
  if (!app?.addListener) return () => {};
  let removed = false;
  const promise = app.addListener('backButton', ({ canGoBack }) => handler({ canGoBack }));
  return () => {
    if (removed) return;
    removed = true;
    promise?.then?.((handle) => handle?.remove?.()).catch(() => {});
  };
}
