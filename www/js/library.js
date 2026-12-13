// Library screen: shelves grouped by folder, search, settings sheet.

import { $, clear, el, on, svg } from './core/dom.js';
import { icon } from './core/icons.js';
import { timeText } from './core/format.js';
import { getResume, getResumeMap, getSettings, patchSettings, getScroll, setScroll } from './core/store.js';
import { APP_VERSION } from './core/config.js';
import { haptic } from './core/platform.js';
import { status } from './core/toast.js';
import { getPoster } from './media/poster.js';
import { isNativeSource, mediaSource } from './media/index.js';

const POSTER_ROOT_MARGIN = '320px 0px';

export function createLibraryView({ onPlay }) {
  const dom = {
    scroll: $('#library'),
    shelves: $('#shelves'),
    empty: $('#empty'),
    topbar: $('#topbar'),
    searchbar: $('#searchbar'),
    searchInput: $('#searchInput'),
    searchClose: $('#searchClose'),
    searchButton: $('#searchButton'),
    settingsButton: $('#settingsButton'),
    sheet: $('#settingsSheet'),
    backdrop: $('#sheetBackdrop'),
    sheetClose: $('#sheetClose'),
    addVideos: $('#addVideos'),
    addVideosLabel: $('#addVideosLabel'),
    refresh: $('#refreshLibrary'),
    tapToggle: $('#tapToggle'),
    resumeToggle: $('#resumeToggle'),
    folderList: $('#folderList'),
    videoInput: $('#videoInput'),
    version: $('#versionLabel'),
    sheetBody: $('#sheetBody')
  };

  let items = [];
  let searchTerm = '';
  let settings = getSettings();
  let observer = null;
  let sheetOpen = false;
  let restoringScroll = 0;

  // ---------- poster observer ----------

  function ensureObserver() {
    if (observer) return observer;
    observer = new IntersectionObserver(
      (entries) => {
        for (const entry of entries) {
          if (!entry.isIntersecting) continue;
          observer.unobserve(entry.target);
          const id = entry.target.dataset.id;
          if (id) loadPoster(entry.target, id);
        }
      },
      { root: dom.scroll, rootMargin: POSTER_ROOT_MARGIN }
    );
    return observer;
  }

  function requestPoster(img, id, source) {
    if (!id || (!source?.url && !source?.thumb)) return;
    img.dataset.id = id;
    img.dataset.url = source?.url || '';
    if (source?.thumb) img.dataset.thumb = '1';
    ensureObserver().observe(img);
  }

  async function loadPoster(img, id) {
    const source = mediaSource();
    const item = items.find((entry) => entry.id === id);
    const url = img.dataset.url || (item ? source?.streamUrl?.(item) || item.url || '' : '');
    const dataUrl = await getPoster(id, {
      url,
      thumb: item && source?.thumbnailFor ? () => source.thumbnailFor(item) : null
    });
    if (!dataUrl || !img.isConnected) return;
    img.src = dataUrl;
    img.closest('.card')?.classList.add('has-thumb');
  }

  // ---------- rendering ----------

  function normalisedQuery() {
    return searchTerm.trim().toLocaleLowerCase();
  }

  function matches(item, query) {
    if (!query) return true;
    return (
      item.title.toLocaleLowerCase().includes(query) ||
      (item.folder || '').toLocaleLowerCase().includes(query) ||
      (item.filename || '').toLocaleLowerCase().includes(query)
    );
  }

  function visibleItems() {
    const query = normalisedQuery();
    return items.filter((item) => matches(item, query));
  }

  function groupByFolder(list) {
    const groups = new Map();
    for (const item of list) {
      const folder = item.folder || 'Videos';
      if (!groups.has(folder)) groups.set(folder, []);
      groups.get(folder).push(item);
    }
    return [...groups].sort(([a], [b]) =>
      a.localeCompare(b, undefined, { numeric: true, sensitivity: 'base' })
    );
  }

  // A folder may be a bare name ("Dune") or a full path
  // ("D:\\Movies\\Dune"). Show the tail as the heading and keep the full path
  // as the secondary line only when it adds information.
  function folderLabel(folder) {
    const parts = String(folder).split(/[\\/]/).filter(Boolean);
    const name = parts.at(-1) || String(folder);
    return { name, path: parts.length > 1 ? String(folder) : '' };
  }

  function buildQueue(shelfItems, item) {
    return { items: shelfItems, index: Math.max(0, shelfItems.indexOf(item)) };
  }

  function createCard(item, options = {}) {
    const resume = getResume(item.id);
    const card = el('button', {
      class: `card${resume ? ' is-continue' : ''}`,
      type: 'button',
      'aria-label': `Play ${item.title}`
    });

    const poster = el('div', { class: 'card-poster' });
    const img = el('img', { alt: '', decoding: 'async', loading: 'lazy' });
    poster.append(img);

    const glyph = el('span', { class: 'card-glyph', html: icon('play') });
    const scrim = el('div', { class: 'card-scrim' });

    const meta = el(
      'div',
      { class: 'card-meta' },
      el('strong', { text: item.title }),
      el('small', { text: item.filename || '' })
    );

    card.append(poster, scrim, glyph, meta);

    if (item.duration) {
      card.append(el('span', { class: 'card-time', text: timeText(item.duration) }));
    }

    if (resume) {
      const percent = Math.max(2, Math.min(100, (resume.position / resume.duration) * 100));
      const bar = el('div', { class: 'card-progress' }, el('span', { style: { width: `${percent}%` } }));
      card.append(bar);
      meta.querySelector('small').textContent = `${timeText(Math.max(0, resume.duration - resume.position))} left`;
    }

    const source = mediaSource();
    const posterUrl = options.posterUrl ?? source?.posterUrl?.(item) ?? item.url ?? '';
    const hasThumb = Boolean(source?.thumbnailFor);
    if (posterUrl || hasThumb) requestPoster(img, item.id, { url: posterUrl, thumb: hasThumb });
    else if (options.poster) {
      img.src = options.poster;
      card.classList.add('has-thumb');
    }

    card.addEventListener('click', () => {
      haptic('light');
      onPlay(item, buildQueue(options.queue || [item], item));
    });

    card.dataset.itemId = item.id;
    return card;
  }

  function createShelf({ title, subtitle, count, cards, className = '' }) {
    const rail = el('div', { class: 'rail' });
    const row = el('div', { class: 'row', 'aria-label': title });
    for (const card of cards) row.append(card);

    row.addEventListener(
      'scroll',
      () => {
        rail.classList.toggle('fade-left', row.scrollLeft > 2);
        rail.classList.toggle('fade-right', row.scrollLeft + row.clientWidth < row.scrollWidth - 2);
      },
      { passive: true }
    );
    rail.append(row);

    const shelf = el(
      'section',
      { class: `shelf ${className}`.trim() },
      el(
        'div',
        { class: 'shelf-head' },
        el(
          'div',
          { class: 'shelf-copy' },
          el('h2', { text: title }),
          subtitle ? el('p', { text: subtitle }) : null
        ),
        count != null ? el('span', { class: 'shelf-count', text: count }) : null
      ),
      rail
    );

    requestAnimationFrame(() => {
      rail.classList.toggle('fade-right', row.scrollLeft + row.clientWidth < row.scrollWidth - 2);
    });

    return shelf;
  }

  function continueShelf(list) {
    const map = getResumeMap();
    const byId = new Map(list.map((item) => [item.id, item]));
    const entries = Object.entries(map)
      .filter(([id, entry]) => byId.has(id) && entry.position > 10 && entry.position < entry.duration - 10)
      .sort((a, b) => (b[1].updatedAt || 0) - (a[1].updatedAt || 0))
      .slice(0, 12);

    if (!entries.length) return null;

    const queue = entries.map(([id]) => byId.get(id));
    const cards = entries.map(([id]) => createCard(byId.get(id), { queue }));
    return createShelf({
      title: 'Continue watching',
      subtitle: 'Pick up where you stopped',
      count: `${cards.length}`,
      cards,
      className: 'shelf-continue'
    });
  }

  function renderEmpty() {
    const native = isNativeSource();
    const searching = Boolean(normalisedQuery());

    clear(dom.empty);
    dom.empty.hidden = false;

    if (searching) {
      dom.empty.append(
        el('div', { class: 'empty-mark', html: icon('search') }),
        el('strong', { text: 'No videos match your search' }),
        el('p', { text: 'Try a different title or folder name.' })
      );
      return;
    }

    if (!items.length) {
      dom.empty.append(
        el('div', { class: 'empty-mark', html: icon('clapper') }),
        el('strong', { text: 'Your movie library starts here' }),
        el('p', {
          text: native
            ? 'Allow MyCinema to read videos on this device, then add folders to build your library.'
            : 'Choose video files from this device to start watching. Nothing is uploaded — playback happens on your phone.'
        }),
        el(
          'button',
          { class: 'primary-action', type: 'button', onclick: () => dom.addVideos.click() },
          svg(icon('folderPlus')),
          native ? 'Add folders' : 'Choose videos'
        )
      );
      return;
    }

    dom.empty.append(
      el('div', { class: 'empty-mark', html: icon('clapper') }),
      el('strong', { text: 'Nothing here yet' }),
      el('p', { text: 'Add another folder from Settings to grow your library.' })
    );
  }

  function render() {
    const list = visibleItems();
    const query = normalisedQuery();

    clear(dom.shelves);

    const resume = query ? null : continueShelf(items);
    if (resume) dom.shelves.append(resume);

    const groups = groupByFolder(list);
    for (const [folder, shelfItems] of groups) {
      const label = folderLabel(folder);
      const cards = shelfItems.map((item) => createCard(item, { queue: shelfItems }));
      dom.shelves.append(
        createShelf({
          title: label.name,
          subtitle: label.path,
          count: `${shelfItems.length} ${shelfItems.length === 1 ? 'VIDEO' : 'VIDEOS'}`,
          cards
        })
      );
    }

    const hasResults = list.length > 0;
    dom.empty.hidden = hasResults;
    if (!hasResults) renderEmpty();

    if (query) {
      status(`${list.length} ${list.length === 1 ? 'result' : 'results'} for “${searchTerm.trim()}”`, 1800);
    }
  }

  // ---------- data ----------

  async function load({ initial = false } = {}) {
    const source = mediaSource();
    if (!source) return;

    status(source.kind === 'native' ? 'Scanning your video library…' : 'Loading videos…');
    try {
      items = await source.list();
    } catch (error) {
      items = [];
      status(error.message || 'Could not read the video library.', 4200);
    }
    render();
    syncSettingsControls();
    renderFolders();

    if (initial) {
      if (items.length) status(`${items.length} videos in ${new Set(items.map((i) => i.folder)).size} folders`, 2200);
      else status('');
      restoreScroll();
    }
  }

  async function refresh() {
    const source = mediaSource();
    if (!source) return;
    status('Refreshing library…');
    try {
      items = await source.refresh();
      render();
      renderFolders();
      status(`${items.length} ${items.length === 1 ? 'video' : 'videos'}`, 2000);
    } catch (error) {
      status(error.message || 'Refresh failed.', 3600);
    }
  }

  // ---------- search ----------

  function openSearch() {
    dom.searchbar.hidden = false;
    dom.searchInput.value = searchTerm;
    requestAnimationFrame(() => dom.searchInput.focus());
  }

  function closeSearch() {
    dom.searchbar.hidden = true;
    if (searchTerm) {
      searchTerm = '';
      dom.searchInput.value = '';
      render();
    }
    dom.searchInput.blur();
  }

  // ---------- scroll ----------

  let scrollSaveTimer = 0;
  function trackScroll() {
    dom.topbar.classList.toggle('is-scrolled', dom.scroll.scrollTop > 6);
    clearTimeout(scrollSaveTimer);
    scrollSaveTimer = setTimeout(() => setScroll(dom.scroll.scrollTop), 220);
  }

  function restoreScroll() {
    restoringScroll = getScroll();
    if (restoringScroll > 0) {
      requestAnimationFrame(() => {
        dom.scroll.scrollTop = restoringScroll;
      });
    }
  }

  // ---------- settings sheet ----------

  function syncSettingsControls() {
    dom.tapToggle.checked = Boolean(settings.tapToToggle);
    dom.resumeToggle.checked = Boolean(settings.resumePlayback);
    const native = isNativeSource();
    dom.addVideosLabel.textContent = native ? 'Add folder' : 'Choose videos';
    dom.version.textContent = `Version ${APP_VERSION}`;
  }

  function renderFolders() {
    const source = mediaSource();
    const folders = source?.folders || [];
    clear(dom.folderList);
    dom.folderList.hidden = folders.length === 0;
    if (!folders.length) return;

    for (const folder of folders) {
      const id = folder.id ?? folder.uri ?? folder.path;
      const row = el(
        'div',
        { class: 'folder-row' },
        el('span', { class: 'folder-path', text: folder.path || folder.name || String(id), title: folder.path || '' }),
        el('button', {
          class: 'folder-remove',
          type: 'button',
          text: 'Remove',
          onclick: async () => {
            if (!source.removeFolder) return;
            haptic('medium');
            await source.removeFolder(id);
            items = await source.list();
            render();
            renderFolders();
            status('Folder removed.', 1800);
          }
        })
      );
      dom.folderList.append(row);
    }
  }

  function openSheet() {
    if (sheetOpen) return;
    sheetOpen = true;
    haptic('light');
    dom.sheet.hidden = false;
    dom.backdrop.hidden = false;
    requestAnimationFrame(() => {
      dom.sheet.classList.add('is-open');
      dom.backdrop.classList.add('is-open');
    });
    syncSettingsControls();
    renderFolders();
  }

  function closeSheet() {
    if (!sheetOpen) return;
    sheetOpen = false;
    dom.sheet.classList.remove('is-open');
    dom.backdrop.classList.remove('is-open');
    const finish = () => {
      if (sheetOpen) return;
      dom.sheet.hidden = true;
      dom.backdrop.hidden = true;
    };
    if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) finish();
    else setTimeout(finish, 300);
  }

  async function addVideos() {
    const source = mediaSource();
    if (!source) return;
    if (source.kind === 'native') {
      closeSheet();
      status('Choose folders to include…');
      try {
        const folders = await source.chooseFolders();
        items = await source.list();
        render();
        renderFolders();
        status(folders.length ? 'Library updated.' : 'No folders added.', 2000);
      } catch (error) {
        status(error.message || 'Could not add folders.', 3600);
      }
      return;
    }
    dom.videoInput.value = '';
    dom.videoInput.click();
  }

  async function handleFiles(files) {
    const source = mediaSource();
    if (!source?.importVideos) return;
    status('Importing videos…', 8000);
    try {
      const added = await source.importVideos(files);
      if (!added.length) {
        status('Those files are not videos.', 2600);
        return;
      }
      items = await source.list();
      render();
      closeSheet();
      status(`Added ${added.length} ${added.length === 1 ? 'video' : 'videos'}.`, 2400);
    } catch (error) {
      status(error.message || 'Import failed.', 3600);
    }
  }

  // ---------- events ----------

  on(dom.scroll, 'scroll', trackScroll, { passive: true });
  on(dom.searchButton, 'click', openSearch);
  on(dom.searchClose, 'click', closeSearch);
  on(dom.searchInput, 'input', () => {
    searchTerm = dom.searchInput.value;
    render();
  });
  on(dom.searchInput, 'keydown', (event) => {
    if (event.key === 'Escape') closeSearch();
  });
  on(dom.settingsButton, 'click', openSheet);
  on(dom.sheetClose, 'click', closeSheet);
  on(dom.backdrop, 'click', closeSheet);
  on(dom.addVideos, 'click', addVideos);
  on(dom.refresh, 'click', refresh);
  on(dom.videoInput, 'change', (event) => handleFiles(event.target.files));
  on(dom.tapToggle, 'change', () => {
    settings = patchSettings({ tapToToggle: dom.tapToggle.checked });
    status(settings.tapToToggle ? 'Tap video to play or pause.' : 'Tap video to show controls.', 2000);
  });
  on(dom.resumeToggle, 'change', () => {
    settings = patchSettings({ resumePlayback: dom.resumeToggle.checked });
    status(settings.resumePlayback ? 'Playback position remembered.' : 'Resume turned off.', 2000);
  });

  on(document, 'keydown', (event) => {
    if (event.key === 'Escape' && sheetOpen) closeSheet();
  });

  // ---------- public ----------

  return {
    async mount() {
      syncSettingsControls();
      renderFolders();
      await load({ initial: true });
    },
    async reload(options) {
      await load(options);
    },
    refreshSettings() {
      settings = getSettings();
      syncSettingsControls();
    },
    /** Replace the rendered library (used by cached/native refresh paths). */
    applyItems(nextItems) {
      items = Array.isArray(nextItems) ? nextItems : [];
      render();
    },
    isSheetOpen() {
      return sheetOpen;
    },
    closeSheet,
    get items() {
      return items;
    },
    render
  };
}
