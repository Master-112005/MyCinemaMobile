// Browser / web-app media source.
//
// Without a native shell there is no filesystem access, so the user imports
// videos through the system file picker. Files stay in memory for the session
// (object URLs); resume points are keyed by a stable content id so progress
// survives a re-import in a later session.

import { baseName, itemId } from '../core/format.js';
import { probeMedia } from './poster.js';

const VIDEO_PATTERN =
  /\.(mp4|m4v|mkv|webm|mov|avi|wmv|flv|ts|m2ts|mpg|mpeg|3gp|ogv|ogm|divx|vob|f4v|rmvb|asf|mts)$/i;

const PROBE_CONCURRENCY = 3;

export class FileProvider {
  kind = 'file';
  supportsFolders = false;

  #items = [];
  #urls = [];
  #counter = 0;

  get folders() {
    return [];
  }

  async list() {
    return this.#items;
  }

  async refresh() {
    return this.#items;
  }

  streamUrl(item) {
    return item?.url || '';
  }

  /** Async form used by the player; identical for local files. */
  async streamUrlFor(item) {
    return this.streamUrl(item);
  }

  /** No native thumbnails in web mode — poster.js captures a frame instead. */
  async thumbnailFor() {
    return null;
  }

  posterUrl(item) {
    return item?.url || '';
  }

  /** Import a FileList / File[] from the picker. */
  async importVideos(fileList) {
    const files = [...(fileList || [])].filter(
      (file) => file && (VIDEO_PATTERN.test(file.name) || (file.type || '').startsWith('video/'))
    );
    if (!files.length) return [];

    const added = [];
    const seen = new Set(this.#items.map((item) => item.id));
    for (const file of files) {
      const id = itemId(file.name, file.size, file.lastModified);
      // Re-importing a file should not leak a second object URL for it.
      if (seen.has(id)) continue;
      seen.add(id);
      const url = URL.createObjectURL(file);
      this.#urls.push(url);
      this.#counter += 1;
      added.push({
        id,
        title: baseName(file.name),
        filename: file.name,
        folder: 'Imported',
        path: file.name,
        size: file.size,
        duration: 0,
        width: 0,
        height: 0,
        url,
        objectUrl: true,
        file,
        order: this.#counter
      });
    }
    if (!added.length) return [];

    await this.#probeAll(added);

    this.#items.push(...added);
    this.#items.sort((a, b) =>
      a.title.localeCompare(b.title, undefined, { numeric: true, sensitivity: 'base' })
    );

    return added;
  }

  remove(id) {
    this.#items = this.#items.filter((item) => item.id !== id);
  }

  /** Share imported files through the system share sheet when the browser supports it. */
  async share(items) {
    const picked = (items || []).filter((item) => item?.file instanceof File);
    if (!picked.length) throw new Error('These videos cannot be shared.');
    if (typeof navigator.share !== 'function') {
      throw new Error('Sharing is not available in this browser.');
    }
    const files = picked.map((item) => {
      const name = item.filename || item.file.name || 'video.mp4';
      try {
        return new File([item.file], name, { type: item.file.type || 'video/mp4' });
      } catch {
        return item.file;
      }
    });
    if (typeof navigator.canShare === 'function' && !navigator.canShare({ files })) {
      throw new Error('This browser cannot share video files.');
    }
    await navigator.share({
      files,
      title: picked.length === 1 ? picked[0].title : `${picked.length} videos`
    });
    return { shared: files.length };
  }

  /** Remove imported items from this session; the original file on disk is untouched. */
  async delete(items) {
    const ids = new Set((items || []).map((item) => item.id));
    const removed = this.#items.filter((item) => ids.has(item.id));
    this.#items = this.#items.filter((item) => !ids.has(item.id));
    for (const item of removed) {
      if (!item.url) continue;
      if (item.objectUrl) {
        try {
          URL.revokeObjectURL(item.url);
        } catch {
          /* ignore */
        }
      }
      this.#urls = this.#urls.filter((url) => url !== item.url);
    }
    return { deletedIds: removed.map((item) => item.id), cancelled: false };
  }

  clear() {
    for (const url of this.#urls) {
      try {
        URL.revokeObjectURL(url);
      } catch {
        /* ignore */
      }
    }
    this.#urls = [];
    this.#items = [];
  }

  release() {
    this.clear();
  }

  async #probeAll(items) {
    let index = 0;
    const workers = Array.from({ length: Math.min(PROBE_CONCURRENCY, items.length) }, async () => {
      while (index < items.length) {
        const current = items[index];
        index += 1;
        const info = await probeMedia(current.url);
        if (info) {
          current.duration = info.duration || 0;
          current.width = info.width || 0;
          current.height = info.height || 0;
        }
      }
    });
    await Promise.all(workers);
  }
}
