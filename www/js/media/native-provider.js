// Native media source — talks to the MyCinemaMedia Capacitor plugin.
//
// The plugin enumerates the device's video library through Android MediaStore
// and returns playable stream URLs. Folders are optional: if the plugin does
// not expose them, everything is treated as one library.

import { baseName, folderName } from '../core/format.js';
import { getFolders, setFolders } from '../core/store.js';
import { convertFileSrc } from '../core/platform.js';

function normalise(raw) {
  const path = raw.path || raw.uri || raw.folder || '';
  const filename = raw.filename || raw.name || (path ? String(path).split(/[\\/]/).pop() : '');
  return {
    id: raw.id != null ? `n${raw.id}` : `p${path}`,
    nativeId: raw.id ?? null,
    title: raw.title || (filename ? baseName(filename) : 'Video'),
    filename: filename || 'Video',
    folder: raw.folder || (path ? folderName(String(path).replace(/[\\/][^\\/]*$/, '')) : 'Videos'),
    folderId: raw.folderId ?? null,
    path,
    uri: raw.uri || null,
    streamUrl: raw.streamUrl || raw.uri || '',
    thumbUrl: raw.thumbUrl || '',
    duration: Number(raw.duration) || 0,
    size: Number(raw.size) || 0,
    width: Number(raw.width) || 0,
    height: Number(raw.height) || 0
  };
}

export class NativeProvider {
  kind = 'native';
  supportsFolders = true;

  #api;
  #folders = [];
  #items = [];

  constructor(api) {
    this.#api = api;
    this.#folders = getFolders();
  }

  get folders() {
    return this.#folders;
  }

  async init() {
    // Ask once, up front: the prompt reads much better before the library
    // renders than after an empty scan.
    if (typeof this.#api.requestAccess === 'function') {
      try {
        await this.#api.requestAccess();
      } catch {
        /* the list call will surface a permission error if it matters */
      }
    }

    if (typeof this.#api.listFolders === 'function') {
      try {
        const result = await this.#api.listFolders();
        if (Array.isArray(result?.folders)) {
          this.#folders = result.folders;
          setFolders(this.#folders);
        }
      } catch {
        /* fall back to cached folders */
      }
    }
    return this;
  }

  async list() {
    const folderIds = this.#folders.map((folder) => folder.id ?? folder.uri ?? folder.path);
    let result;
    try {
      result = await this.#api.listVideos({ folderIds });
    } catch (error) {
      // A permission prompt that was dismissed should surface as an empty
      // library rather than a crash.
      if (String(error?.message || '').toLowerCase().includes('permission')) {
        throw new Error('MyCinema needs permission to read videos on this device.');
      }
      throw error;
    }

    const videos = Array.isArray(result?.videos) ? result.videos : [];
    this.#items = videos
      .map(normalise)
      .sort((a, b) => a.title.localeCompare(b.title, undefined, { numeric: true, sensitivity: 'base' }));

    return this.#items;
  }

  async refresh() {
    return this.list();
  }

  async chooseFolders() {
    if (typeof this.#api.chooseFolders !== 'function') return this.#folders;
    const result = await this.#api.chooseFolders();
    if (Array.isArray(result?.folders)) {
      this.#folders = result.folders;
      setFolders(this.#folders);
    }
    return this.#folders;
  }

  async removeFolder(folderId) {
    if (typeof this.#api.removeFolder === 'function') {
      try {
        await this.#api.removeFolder({ folderId });
      } catch {
        /* keep the local view consistent anyway */
      }
    }
    this.#folders = this.#folders.filter((folder) => (folder.id ?? folder.uri ?? folder.path) !== folderId);
    setFolders(this.#folders);
    return this.#folders;
  }

  streamUrl(item) {
    return item?.localUrl || item?.streamUrl || '';
  }

  /**
   * Resolve a URL the Android WebView can actually play.
   *
   * MediaStore hands out `content://` URIs, which <video> cannot load. The
   * plugin turns them into either a Capacitor local-server URL or a cached
   * copy, depending on its `streamMode`. Resolved URLs are remembered on the
   * item so repeated plays do not re-copy the file.
   */
  async streamUrlFor(item) {
    if (!item) return '';
    if (item.localUrl) return item.localUrl;
    if (typeof this.#api.prepareStream === 'function') {
      try {
        const result = await this.#api.prepareStream({
          id: item.nativeId ?? item.id,
          uri: item.uri,
          path: item.path
        });
        const url = result?.url || convertFileSrc(result?.path);
        if (url) {
          item.localUrl = url;
          // The real file behind the stream URL. Audio-track inspection reads
          // the container directly, so it needs the path, not the http URL.
          if (result?.path) item.localPath = result.path;
          return url;
        }
      } catch {
        /* fall through to the raw URI */
      }
    }
    return item.streamUrl || '';
  }

  /** MediaStore thumbnails, straight to a JPEG data URL. */
  async thumbnailFor(item) {
    if (!item || typeof this.#api.getThumbnail !== 'function') return null;
    if (!item.uri) return null;
    try {
      const result = await this.#api.getThumbnail({ id: item.nativeId ?? item.id, uri: item.uri });
      return result?.dataUrl || null;
    } catch {
      return null;
    }
  }

  /** Send the selected content:// URIs to Android's share sheet. */
  async share(items) {
    const uris = (items || []).map((item) => item.uri).filter(Boolean);
    if (!uris.length) throw new Error('These videos cannot be shared.');
    if (typeof this.#api.shareVideos !== 'function') {
      throw new Error('Sharing needs an updated MyCinema build.');
    }
    await this.#api.shareVideos({ uris });
    return { shared: uris.length };
  }

  /** Delete selected videos from the device (Android 11+ asks for confirmation). */
  async delete(items) {
    const targets = (items || []).filter((item) => item.uri);
    if (!targets.length) throw new Error('These videos cannot be deleted.');
    if (typeof this.#api.deleteVideos !== 'function') {
      throw new Error('Deleting needs an updated MyCinema build.');
    }
    const result = await this.#api.deleteVideos({ uris: targets.map((item) => item.uri) });
    if (result?.cancelled) return { deletedIds: [], cancelled: true };
    const deletedUris = new Set(Array.isArray(result?.deleted) ? result.deleted : []);
    const deletedIds = targets
      .filter((item) => deletedUris.has(item.uri))
      .map((item) => item.id);
    return { deletedIds, cancelled: false };
  }

  posterUrl(item) {
    // Only a real thumbnail URL is usable in an <img>. `streamUrl` for native
    // items is a `content://` URI (or an unresolved stream), which the WebView
    // cannot render; returning it made every missing thumbnail fall back to a
    // doomed video decode. `thumbnailFor` handles the native path instead.
    return item?.thumbUrl || '';
  }

  release() {
    /* nothing to release */
  }
}

export { normalise };
