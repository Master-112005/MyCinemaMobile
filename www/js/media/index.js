// Picks the media source for the current runtime.

import { plugin } from '../core/platform.js';
import { FileProvider } from './file-provider.js';
import { NativeProvider } from './native-provider.js';

let current = null;

export async function createMediaSource() {
  if (current) return current;

  const api = plugin('MyCinemaMedia');
  if (api && typeof api.listVideos === 'function') {
    current = await new NativeProvider(api).init();
  } else {
    current = new FileProvider();
  }
  return current;
}

export function mediaSource() {
  return current;
}

export function isNativeSource() {
  return current?.kind === 'native';
}
