// Library screen: shelves grouped by folder, search, settings sheet.

import { $, clear, el, on, svg } from './core/dom.js';
import { icon } from './core/icons.js';
import { clamp, timeText } from './core/format.js';
import { clearResume, getResume, getResumeMap, getSettings, patchSettings, getScroll, setScroll } from './core/store.js';
import { APP_VERSION } from './core/config.js';
import {
  cachedRelease,
  checkForUpdates,
  currentVersion,
  dismissRelease,
  installRelease,
  isDismissed,
  isNewer
} from './core/updates.js';
import { haptic } from './core/platform.js';
import { status } from './core/toast.js';
import { getPoster } from './media/poster.js';
import { isNativeSource, mediaSource } from './media/index.js';
import { CAPTION_MODES, LiveCaptions, captionSettingsFrom } from './media/captions.js';
import { SUBTITLE_POSITIONS, SUBTITLE_SIZES } from './media/subtitles.js';

const POSTER_ROOT_MARGIN = '320px 0px';
const LONG_PRESS_MS = 480;
const LONG_PRESS_SLOP = 10;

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
    selectionBar: $('#selectionBar'),
    selectionClose: $('#selectionClose'),
    selectionCount: $('#selectionCount'),
    selectionShare: $('#selectionShare'),
    selectionDelete: $('#selectionDelete'),
    sheet: $('#settingsSheet'),
    backdrop: $('#sheetBackdrop'),
    sheetClose: $('#sheetClose'),
    confirmSheet: $('#confirmSheet'),
    confirmTitle: $('#confirmTitle'),
    confirmNote: $('#confirmNote'),
    confirmClose: $('#confirmClose'),
    confirmCancel: $('#confirmCancel'),
    confirmDelete: $('#confirmDelete'),
    confirmDeleteLabel: $('#confirmDeleteLabel'),
    addVideos: $('#addVideos'),
    addVideosLabel: $('#addVideosLabel'),
    refresh: $('#refreshLibrary'),
    tapToggle: $('#tapToggle'),
    subtitleState: $('#settingsSubtitleState'),
    subtitlePositionOptions: $('#settingsSubtitlePositionOptions'),
    subtitleSizeOptions: $('#settingsSubtitleSizeOptions'),
    captionState: $('#settingsCaptionState'),
    captionModeOptions: $('#settingsCaptionModeOptions'),
    captionModelOptions: $('#settingsCaptionModelOptions'),
    captionHint: $('#settingsCaptionHint'),
    captionDownloadRow: $('#settingsCaptionDownloadRow'),
    captionDownloadText: $('#settingsCaptionDownloadText'),
    captionDownload: $('#settingsCaptionDownload'),
    captionProgress: $('#settingsCaptionProgress'),
    folderList: $('#folderList'),
    videoInput: $('#videoInput'),
    version: $('#versionLabel'),
    sheetBody: $('#sheetBody'),
    updateBar: $('#updateBar'),
    updateBarTitle: $('#updateBarTitle'),
    updateBarNote: $('#updateBarNote'),
    updateBarAction: $('#updateBarAction'),
    updateBarDismiss: $('#updateBarDismiss'),
    updateStatus: $('#updateStatus'),
    checkUpdates: $('#checkUpdates'),
    autoUpdateToggle: $('#autoUpdateToggle'),
    updateSheet: $('#updateSheet'),
    updateSheetClose: $('#updateSheetClose'),
    updateVersion: $('#updateVersion'),
    updateMeta: $('#updateMeta'),
    updateNotes: $('#updateNotes'),
    updateProgress: $('#updateProgress'),
    updateProgressFill: $('#updateProgressFill'),
    updateProgressLabel: $('#updateProgressLabel'),
    updateInstall: $('#updateInstall'),
    updateInstallLabel: $('#updateInstallLabel'),
    updateLater: $('#updateLater')
  };

  let items = [];
  let searchTerm = '';
  let settings = getSettings();
  let observer = null;
  let sheetOpen = false;
  let restoringScroll = 0;
  let updateRelease = null;
  let updateError = null;
  let updateChecked = false;
  let checkingUpdate = false;
  let installingUpdate = false;
  let updateSheetOpen = false;
  let confirmOpen = false;
  let pendingDelete = null;
  let busyAction = '';
  const selectedIds = new Set();

  // The library only manages caption settings (mode, model download); playback
  // owns its own LiveCaptions session. A tiny no-op subtitle track keeps the
  // shared controller happy because this instance never starts a session.
  const liveCaptions = new LiveCaptions({
    subtitles: {
      source: '',
      cues: [],
      beginLive() {},
      unload() {},
      merge() {}
    },
    getConfig: captionConfig,
    onChange: () => renderCaptionStatusSettings()
  });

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
    // `dataset.url` is empty for native items: their playable URL is a
    // `content://` URI (or requires a full copy), which an <img> cannot decode.
    // Native posters come from `thumbnailFor` instead.
    const url = img.dataset.url || '';
    const dataUrl = await getPoster(id, {
      url,
      thumb: item && source?.thumbnailFor ? () => source.thumbnailFor(item) : null
    });
    if (!dataUrl || !img.isConnected) return;
    img.src = dataUrl;
    img.closest('.card')?.classList.add('has-thumb');
  }

  // ---------- selection ----------

  function selectedItems() {
    return items.filter((item) => selectedIds.has(item.id));
  }

  function pruneSelection() {
    if (!selectedIds.size) return;
    const known = new Set(items.map((item) => item.id));
    for (const id of [...selectedIds]) {
      if (!known.has(id)) selectedIds.delete(id);
    }
    if (!selectedIds.size) busyAction = '';
  }

  function applySelectionToCard(card) {
    const id = card.dataset.itemId;
    const active = selectedIds.size > 0;
    const selected = selectedIds.has(id);
    const title = card.dataset.title || 'video';
    card.classList.toggle('is-selected', selected);
    if (active) {
      card.setAttribute('aria-pressed', String(selected));
      card.setAttribute('aria-label', `${selected ? 'Deselect' : 'Select'} ${title}`);
    } else {
      card.removeAttribute('aria-pressed');
      card.setAttribute('aria-label', `Play ${title}`);
    }
  }

  function updateSelectionUi() {
    const active = selectedIds.size > 0;
    dom.topbar.classList.toggle('is-selecting', active);
    dom.shelves.classList.toggle('is-selecting', active);
    dom.selectionBar.hidden = !active;
    if (active) {
      dom.selectionCount.textContent = `${selectedIds.size} selected`;
      dom.selectionShare.disabled = Boolean(busyAction);
      dom.selectionDelete.disabled = Boolean(busyAction);
    }
    for (const card of dom.shelves.querySelectorAll('.card[data-item-id]')) {
      applySelectionToCard(card);
    }
  }

  function clearSelection() {
    selectedIds.clear();
    busyAction = '';
    pendingDelete = null;
    updateSelectionUi();
  }

  function enterSelection(id) {
    if (!id || !items.some((item) => item.id === id)) return;
    selectedIds.add(id);
    haptic('medium');
    updateSelectionUi();
  }

  function toggleSelection(id) {
    if (!id) return;
    if (selectedIds.has(id)) selectedIds.delete(id);
    else selectedIds.add(id);
    updateSelectionUi();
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
    const check = el('span', { class: 'card-check', 'aria-hidden': 'true', html: icon('check') });

    const meta = el(
      'div',
      { class: 'card-meta' },
      el('strong', { text: item.title }),
      el('small', { text: item.filename || '' })
    );

    card.append(poster, scrim, glyph, meta, check);

    if (item.duration) {
      card.append(el('span', { class: 'card-time', text: timeText(item.duration) }));
    }

    if (resume) {
      const percent =
        resume.duration > 0
          ? Math.max(2, Math.min(100, (resume.position / resume.duration) * 100))
          : 0;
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

    let pressTimer = 0;
    let pressX = 0;
    let pressY = 0;
    let suppressClick = false;
    const cancelPress = () => {
      if (!pressTimer) return;
      clearTimeout(pressTimer);
      pressTimer = 0;
    };

    card.addEventListener('pointerdown', (event) => {
      suppressClick = false;
      if (event.pointerType === 'mouse' && event.button !== 0) return;
      if (selectedIds.size > 0) return;
      pressX = event.clientX;
      pressY = event.clientY;
      cancelPress();
      // The library is built from real buttons, so wait out a scroll or tap
      // before claiming the press as a selection gesture.
      pressTimer = setTimeout(() => {
        pressTimer = 0;
        suppressClick = true;
        enterSelection(item.id);
      }, LONG_PRESS_MS);
    });
    card.addEventListener('pointermove', (event) => {
      if (!pressTimer) return;
      if (Math.hypot(event.clientX - pressX, event.clientY - pressY) > LONG_PRESS_SLOP) {
        cancelPress();
      }
    });
    card.addEventListener('pointerup', cancelPress);
    card.addEventListener('pointercancel', cancelPress);
    card.addEventListener('pointerleave', cancelPress);
    card.addEventListener('contextmenu', (event) => event.preventDefault());

    card.addEventListener('click', (event) => {
      if (suppressClick) {
        suppressClick = false;
        event.preventDefault();
        return;
      }
      haptic('light');
      if (selectedIds.size > 0) {
        toggleSelection(item.id);
        return;
      }
      onPlay(item, buildQueue(options.queue || [item], item));
    });

    card.dataset.itemId = item.id;
    card.dataset.title = item.title;
    if (selectedIds.has(item.id)) card.classList.add('is-selected');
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
    pruneSelection();
    const list = visibleItems();
    const query = normalisedQuery();

    // The cards from the previous render are about to be detached. Stop
    // observing them first: an IntersectionObserver otherwise keeps every
    // replaced <img> alive, so a few searches on a large library leak memory.
    observer?.disconnect();

    // Build the whole library off-DOM, then swap it in with one paint. Appending
    // shelf by shelf forces a layout for every shelf on large libraries.
    const fragment = document.createDocumentFragment();

    const resume = query ? null : continueShelf(items);
    if (resume) fragment.append(resume);

    const groups = groupByFolder(list);
    for (const [folder, shelfItems] of groups) {
      const label = folderLabel(folder);
      const cards = shelfItems.map((item) => createCard(item, { queue: shelfItems }));
      fragment.append(
        createShelf({
          title: label.name,
          subtitle: label.path,
          count: `${shelfItems.length} ${shelfItems.length === 1 ? 'VIDEO' : 'VIDEOS'}`,
          cards
        })
      );
    }

    dom.shelves.replaceChildren(fragment);

    const hasResults = list.length > 0;
    dom.empty.hidden = hasResults;
    if (!hasResults) renderEmpty();

    if (query) {
      status(`${list.length} ${list.length === 1 ? 'result' : 'results'} for “${searchTerm.trim()}”`, 1800);
    }
    updateSelectionUi();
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
    clearTimeout(searchTimer);
    if (searchTerm) {
      searchTerm = '';
      dom.searchInput.value = '';
      render();
    }
    dom.searchInput.blur();
  }

  // ---------- scroll ----------

  let scrollSaveTimer = 0;
  let scrollFrame = 0;
  function trackScroll() {
    // Class work is coalesced to one update per frame; scroll events fire much
    // faster than that during a fling.
    if (!scrollFrame) {
      scrollFrame = requestAnimationFrame(() => {
        scrollFrame = 0;
        dom.topbar.classList.toggle('is-scrolled', dom.scroll.scrollTop > 6);
      });
    }
    clearTimeout(scrollSaveTimer);
    scrollSaveTimer = setTimeout(() => setScroll(dom.scroll.scrollTop), 240);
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
    settings = getSettings();
    dom.tapToggle.checked = Boolean(settings.tapToToggle);
    dom.autoUpdateToggle.checked = settings.checkUpdates !== false;
    const native = isNativeSource();
    dom.addVideosLabel.textContent = native ? 'Add folder' : 'Choose videos';
    dom.version.textContent = `Version ${APP_VERSION}`;
    renderUpdateStatus();
    renderSubtitleSettings();
    renderCaptionSettings();
  }

  // ---------- captions settings ----------

  function optionChips(values, current, onPick) {
    return values.map((option) =>
      el('button', {
        class: `option-chip${String(option.value) === String(current) ? ' is-selected' : ''}`,
        type: 'button',
        text: option.label,
        onclick: (event) => {
          haptic('light');
          const button = event.currentTarget;
          const parent = button.parentElement;
          if (parent) {
            for (const sibling of parent.children) {
              sibling.classList.toggle('is-selected', sibling === button);
            }
          }
          onPick(option.value);
        }
      })
    );
  }

  function labelOf(options, value, fallback) {
    return options.find((option) => String(option.value) === String(value))?.label || fallback;
  }

  function patchSubtitleSettings(patch) {
    const current = getSettings().subtitleSettings || { position: 'bottom', size: '1' };
    settings = patchSettings({ subtitleSettings: { ...current, ...patch } });
  }

  function renderSubtitleSettings() {
    if (!dom.subtitlePositionOptions) return;
    const sub = getSettings().subtitleSettings || { position: 'bottom', size: '1' };
    if (dom.subtitleState) {
      const position = labelOf(SUBTITLE_POSITIONS, sub.position, 'Bottom');
      const size = labelOf(SUBTITLE_SIZES, sub.size, 'Medium');
      dom.subtitleState.textContent = `${position} · ${size}`;
    }
    dom.subtitlePositionOptions.replaceChildren(
      ...optionChips(SUBTITLE_POSITIONS, sub.position, (value) => {
        patchSubtitleSettings({ position: value });
        renderSubtitleSettings();
      })
    );
    dom.subtitleSizeOptions.replaceChildren(
      ...optionChips(SUBTITLE_SIZES, sub.size, (value) => {
        patchSubtitleSettings({ size: value });
        renderSubtitleSettings();
      })
    );
  }

  function captionConfig() {
    return captionSettingsFrom(getSettings());
  }

  function patchCaptions(patch) {
    settings = patchSettings({ captionSettings: { ...captionConfig(), ...patch } });
  }

  function formatMegabytes(bytes) {
    return `${Math.max(1, Math.round(bytes / (1024 * 1024)))} MB`;
  }

  function captionStateText() {
    const config = captionConfig();
    if (config.mode === 'off') return 'Off';
    if (!liveCaptions.supported) return 'Android app only';
    const info = liveCaptions.status;
    if (!info) return 'Checking…';
    if (!info.available) return info.reason || 'Unavailable right now';
    const mode = labelOf(CAPTION_MODES, config.mode, 'On');
    const model = liveCaptions.modelInfo(config.model);
    if (model && !model.installed) return `${mode} · model needs download`;
    return `${mode} · starts with videos`;
  }

  function renderCaptionStatusSettings() {
    if (!dom.captionState) return;
    const config = captionConfig();
    dom.captionState.textContent = captionStateText();

    const info = liveCaptions.status;
    const model = liveCaptions.modelInfo(config.model);
    const download = liveCaptions.download;
    // The model can be downloaded before a mode is selected; only the engine
    // itself has to be available. Without this the Download row never appears
    // while the mode is still Off or the native speech library is missing.
    const needsModel = liveCaptions.supported && model && !model.installed;

    let hint = '';
    if (!liveCaptions.supported) hint = 'Live captions run in the Android app, not in the browser.';
    else if (info && !info.available) hint = info.reason || '';
    else if (config.mode === 'ja' || config.mode === 'ko') {
      hint = 'Tip: the Accurate model is much better at Japanese and Korean.';
    }
    dom.captionHint.textContent = hint;
    dom.captionHint.hidden = !hint;

    dom.captionDownloadRow.hidden = !(needsModel || download);
    if (download) {
      const percent = download.total > 0 ? Math.min(100, (download.received / download.total) * 100) : 0;
      dom.captionDownloadText.textContent = download.total
        ? `Downloading ${formatMegabytes(download.received)} of ${formatMegabytes(download.total)}`
        : 'Downloading…';
      dom.captionProgress.style.width = `${percent}%`;
      dom.captionDownload.textContent = 'Cancel';
    } else if (needsModel) {
      dom.captionDownloadText.textContent = `One-time download of about ${model.approxMb} MB. Captions then work offline.`;
      dom.captionProgress.style.width = '0%';
      dom.captionDownload.textContent = 'Download';
    }
    dom.captionProgress.parentElement.hidden = !download;
  }

  function renderCaptionSettings() {
    if (!dom.captionModeOptions) return;
    const config = captionConfig();

    dom.captionModeOptions.replaceChildren(
      ...optionChips(
        CAPTION_MODES.map(({ value, label }) => ({ value, label })),
        config.mode,
        (value) => {
          patchCaptions({ mode: value });
          renderCaptionSettings();
          if (value !== 'off' && !liveCaptions.status) {
            void liveCaptions.refresh().then(() => renderCaptionSettings());
          }
        }
      )
    );

    const models = liveCaptions.status?.models || [];
    dom.captionModelOptions.hidden = models.length === 0;
    dom.captionModelOptions.replaceChildren(
      ...optionChips(
        models.map((model) => ({ value: model.id, label: `${model.label}${model.installed ? ' ✓' : ''}` })),
        config.model,
        (value) => {
          patchCaptions({ model: value });
          renderCaptionSettings();
        }
      )
    );
    renderCaptionStatusSettings();
  }

  // ---------- updates ----------

  function notesText(notes) {
    return String(notes || '')
      .replace(/\r\n/g, '\n')
      .replace(/^#{1,6}\s*/gm, '')
      .replace(/\[([^\]]+)\]\([^)]+\)/g, '$1')
      .replace(/\*\*([^*]+)\*\*/g, '$1')
      .replace(/^\s*[-*]\s+/gm, '• ')
      .trim();
  }

  function setUpdateProgress(percent, visible) {
    dom.updateProgress.hidden = !visible;
    dom.updateProgressLabel.hidden = !visible;
    dom.updateProgressLabel.classList.remove('is-note');
    if (!visible) {
      dom.updateProgressFill.style.width = '0%';
      return;
    }
    const value = clamp(Number(percent) || 0, 0, 100);
    dom.updateProgressFill.style.width = `${value}%`;
    dom.updateProgressLabel.textContent =
      value >= 100 ? 'Opening the installer…' : `Downloading… ${Math.round(value)}%`;
  }

  /** Leave a readable explanation in the sheet when Android refuses the APK. */
  function showUpdateNote(text) {
    dom.updateProgress.hidden = true;
    dom.updateProgressLabel.hidden = false;
    dom.updateProgressLabel.textContent = text;
    dom.updateProgressLabel.classList.add('is-note');
  }

  function renderUpdateStatus() {
    if (!dom.updateStatus) return;
    const base = `Version ${currentVersion()}`;
    dom.checkUpdates.textContent = 'Check';

    if (checkingUpdate) {
      dom.updateStatus.textContent = 'Checking for updates…';
      return;
    }
    if (updateRelease && isNewer(updateRelease.version)) {
      dom.updateStatus.textContent = `${base} · ${updateRelease.version} available`;
      dom.checkUpdates.textContent = 'Update';
      return;
    }
    if (updateError) {
      dom.updateStatus.textContent = `${base} · ${updateError}`;
      return;
    }
    dom.updateStatus.textContent = updateChecked ? `${base} · up to date` : base;
  }

  function renderUpdateBar() {
    const show =
      Boolean(updateRelease) && isNewer(updateRelease.version) && !isDismissed(updateRelease.version);
    dom.updateBar.hidden = !show;
    if (!show) return;
    dom.updateBarTitle.textContent = 'Update available';
    dom.updateBarNote.textContent = updateRelease.apkUrl
      ? `MyCinema ${updateRelease.version} · tap to install`
      : `MyCinema ${updateRelease.version} · open the release page`;
  }

  function renderUpdateSheet() {
    if (!updateRelease) return;
    dom.updateVersion.textContent = `MyCinema ${updateRelease.version}`;
    const bits = [];
    if (updateRelease.publishedAt) {
      const date = new Date(updateRelease.publishedAt);
      if (!Number.isNaN(date.getTime())) {
        bits.push(
          date.toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' })
        );
      }
    }
    bits.push(`you have ${currentVersion()}`);
    dom.updateMeta.textContent = bits.join(' · ');
    dom.updateNotes.textContent = notesText(updateRelease.notes);
    dom.updateInstallLabel.textContent = 'Install update';
    dom.updateInstall.disabled = false;
    setUpdateProgress(0, false);
  }

  async function checkUpdates({ auto = false } = {}) {
    if (checkingUpdate) return;
    if (auto && settings.checkUpdates === false) return;

    checkingUpdate = true;
    renderUpdateStatus();
    try {
      const result = await checkForUpdates({ force: !auto });
      updateChecked = true;
      updateRelease = result.release;
      updateError = result.ok ? null : result.error;
    } catch {
      updateChecked = true;
      updateError = 'could not check';
    } finally {
      checkingUpdate = false;
    }

    renderUpdateBar();
    renderUpdateStatus();

    if (auto) return;
    if (updateRelease && isNewer(updateRelease.version)) {
      openUpdateSheet();
      return;
    }
    status(updateError || 'MyCinema is up to date.', updateError ? 3200 : 2000);
  }

  function openUpdateSheet() {
    if (!updateRelease || updateSheetOpen || confirmOpen) return;
    if (sheetOpen) {
      // The two sheets share one backdrop, so hand it over instead of stacking.
      sheetOpen = false;
      dom.sheet.classList.remove('is-open');
      dom.sheet.hidden = true;
    }
    updateSheetOpen = true;
    haptic('light');
    renderUpdateSheet();
    dom.updateSheet.hidden = false;
    dom.backdrop.hidden = false;
    requestAnimationFrame(() => {
      dom.updateSheet.classList.add('is-open');
      dom.backdrop.classList.add('is-open');
    });
  }

  function closeUpdateSheet() {
    if (!updateSheetOpen) return;
    updateSheetOpen = false;
    dom.updateSheet.classList.remove('is-open');
    dom.backdrop.classList.remove('is-open');
    setUpdateProgress(0, false);
    const finish = () => {
      if (updateSheetOpen) return;
      dom.updateSheet.hidden = true;
      // The settings sheet shares this backdrop; do not pull it out from under
      // a sheet the user opened during the 300 ms close animation.
      if (!sheetOpen && !confirmOpen) dom.backdrop.hidden = true;
    };
    if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) finish();
    else setTimeout(finish, 300);
  }

  function dismissUpdate() {
    if (!updateRelease) return;
    dismissRelease(updateRelease.version);
    dom.updateBar.hidden = true;
    haptic('light');
  }

  async function installUpdate() {
    if (installingUpdate || !updateRelease) return;
    installingUpdate = true;
    dom.updateInstall.disabled = true;
    setUpdateProgress(0, true);

    try {
      const result = await installRelease(updateRelease, {
        onProgress: (percent) => setUpdateProgress(percent, true)
      });

      if (result.mode === 'permission' || result.mode === 'blocked') {
        setUpdateProgress(0, false);
        showUpdateNote(result.error);
        status(result.error, 8000);
        return;
      }

      if (result.mode === 'native' && result.started) {
        setUpdateProgress(100, true);
        status('Downloaded. Confirm the install prompt.', 4200);
        return;
      }

      if (result.started) {
        closeUpdateSheet();
        status(
          result.error
            ? 'Automatic install failed. The download opened in your browser.'
            : 'Download started in your browser.',
          3800
        );
        return;
      }

      status(result.error || 'Could not start the download.', 3800);
    } finally {
      installingUpdate = false;
      dom.updateInstall.disabled = false;
    }
  }

  function anySheetOpen() {
    return sheetOpen || updateSheetOpen || confirmOpen;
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
    if (sheetOpen || confirmOpen) return;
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
    if (!liveCaptions.download) void liveCaptions.refresh().then(() => renderCaptionSettings());
  }

  function closeSheet() {
    if (confirmOpen) {
      closeConfirmSheet();
      return;
    }
    if (updateSheetOpen) {
      closeUpdateSheet();
      return;
    }
    if (!sheetOpen) return;
    sheetOpen = false;
    dom.sheet.classList.remove('is-open');
    dom.backdrop.classList.remove('is-open');
    const finish = () => {
      if (sheetOpen) return;
      dom.sheet.hidden = true;
      if (!updateSheetOpen && !confirmOpen) dom.backdrop.hidden = true;
    };
    if (window.matchMedia('(prefers-reduced-motion: reduce)').matches) finish();
    else setTimeout(finish, 300);
  }

  // ---------- share / delete selected ----------

  async function shareSelection() {
    if (busyAction) return;
    const chosen = selectedItems();
    if (!chosen.length) {
      clearSelection();
      return;
    }
    const source = mediaSource();
    if (typeof source?.share !== 'function') {
      status('Sharing is not available on this device.', 3000);
      return;
    }
    busyAction = 'share';
    updateSelectionUi();
    try {
      await source.share(chosen);
      busyAction = '';
      haptic('light');
      clearSelection();
    } catch (error) {
      busyAction = '';
      updateSelectionUi();
      const name = String(error?.name || '');
      const message = String(error?.message || '');
      if (name === 'AbortError' || /cancel/i.test(message)) return;
      status(message || 'Could not share the selected videos.', 3600);
    }
  }

  function openDeleteConfirm() {
    if (busyAction || confirmOpen || sheetOpen || updateSheetOpen) return;
    const chosen = selectedItems();
    if (!chosen.length) {
      clearSelection();
      return;
    }
    pendingDelete = chosen;
    const count = chosen.length;
    dom.confirmTitle.textContent = `Delete ${count} ${count === 1 ? 'video' : 'videos'}?`;
    const where = isNativeSource() ? 'from this device' : 'from this library';
    dom.confirmNote.textContent =
      count === 1
        ? `“${chosen[0].title}” will be removed ${where}. This cannot be undone.`
        : `These ${count} videos will be removed ${where}. This cannot be undone.`;
    dom.confirmDelete.disabled = false;
    dom.confirmDeleteLabel.textContent = 'Delete';
    haptic('light');
    confirmOpen = true;
    dom.confirmSheet.hidden = false;
    dom.backdrop.hidden = false;
    requestAnimationFrame(() => {
      dom.confirmSheet.classList.add('is-open');
      dom.backdrop.classList.add('is-open');
    });
  }

  function closeConfirmSheet({ immediate = false } = {}) {
    if (!confirmOpen) return;
    if (busyAction === 'delete') return;
    confirmOpen = false;
    pendingDelete = null;
    dom.confirmSheet.classList.remove('is-open');
    if (!sheetOpen && !updateSheetOpen) dom.backdrop.classList.remove('is-open');
    const finish = () => {
      if (confirmOpen) return;
      dom.confirmSheet.hidden = true;
      if (!sheetOpen && !updateSheetOpen && !confirmOpen) dom.backdrop.hidden = true;
    };
    if (immediate || window.matchMedia('(prefers-reduced-motion: reduce)').matches) finish();
    else setTimeout(finish, 300);
  }

  async function deleteSelection() {
    if (busyAction) return;
    const chosen = pendingDelete || selectedItems();
    if (!chosen.length) {
      closeConfirmSheet();
      return;
    }
    const source = mediaSource();
    if (typeof source?.delete !== 'function') {
      busyAction = '';
      closeConfirmSheet({ immediate: true });
      status('Deleting is not available here.', 3000);
      return;
    }
    busyAction = 'delete';
    dom.confirmDelete.disabled = true;
    dom.confirmDeleteLabel.textContent = 'Deleting…';
    updateSelectionUi();
    try {
      const result = await source.delete(chosen);
      busyAction = '';
      if (result?.cancelled) {
        dom.confirmDelete.disabled = false;
        dom.confirmDeleteLabel.textContent = 'Delete';
        closeConfirmSheet();
        updateSelectionUi();
        return;
      }
      const deletedIds = Array.isArray(result?.deletedIds) ? result.deletedIds : [];
      for (const id of deletedIds) clearResume(id);
      closeConfirmSheet({ immediate: true });
      selectedIds.clear();
      try {
        items = await source.list();
      } catch {
        const gone = new Set(deletedIds);
        items = items.filter((item) => !gone.has(item.id));
      }
      render();
      renderFolders();
      const total = chosen.length;
      const deleted = deletedIds.length;
      if (deleted === 0) status('Could not delete the selected videos.', 3600);
      else if (deleted < total) status(`Deleted ${deleted} of ${total} videos.`, 3600);
      else status(`Deleted ${deleted} ${deleted === 1 ? 'video' : 'videos'}.`, 2400);
    } catch (error) {
      busyAction = '';
      dom.confirmDelete.disabled = false;
      dom.confirmDeleteLabel.textContent = 'Delete';
      closeConfirmSheet({ immediate: true });
      updateSelectionUi();
      status(error?.message || 'Could not delete the selected videos.', 4000);
    }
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
  let searchTimer = 0;
  on(dom.searchInput, 'input', () => {
    searchTerm = dom.searchInput.value;
    // Rebuilding hundreds of cards for every keystroke is the main typing lag;
    // wait for a short pause instead.
    clearTimeout(searchTimer);
    searchTimer = setTimeout(render, 110);
  });
  on(dom.searchInput, 'keydown', (event) => {
    if (event.key === 'Escape') closeSearch();
  });
  on(dom.settingsButton, 'click', openSheet);
  on(dom.sheetClose, 'click', closeSheet);
  on(dom.backdrop, 'click', closeSheet);
  on(dom.selectionClose, 'click', () => {
    if (busyAction) return;
    haptic('light');
    clearSelection();
  });
  on(dom.selectionShare, 'click', () => void shareSelection());
  on(dom.selectionDelete, 'click', openDeleteConfirm);
  on(dom.confirmClose, 'click', () => closeConfirmSheet());
  on(dom.confirmCancel, 'click', () => closeConfirmSheet());
  on(dom.confirmDelete, 'click', () => void deleteSelection());
  on(dom.addVideos, 'click', addVideos);
  on(dom.refresh, 'click', refresh);
  on(dom.videoInput, 'change', (event) => handleFiles(event.target.files));
  on(dom.tapToggle, 'change', () => {
    settings = patchSettings({ tapToToggle: dom.tapToggle.checked });
    status(settings.tapToToggle ? 'Tap video to play or pause.' : 'Tap video to show controls.', 2000);
  });

  on(dom.captionDownload, 'click', async () => {
    if (liveCaptions.download) {
      void liveCaptions.cancelDownload();
      return;
    }
    const model = captionConfig().model;
    const ok = await liveCaptions.downloadModel(model);
    renderCaptionSettings();
    if (ok) status('Caption model ready.', 2200);
    else if (liveCaptions.state.message) status(liveCaptions.state.message, 3600);
  });

  on(dom.updateBarAction, 'click', openUpdateSheet);
  on(dom.updateBarDismiss, 'click', dismissUpdate);
  on(dom.updateSheetClose, 'click', closeUpdateSheet);
  on(dom.updateLater, 'click', closeUpdateSheet);
  on(dom.updateInstall, 'click', () => void installUpdate());
  on(dom.checkUpdates, 'click', () => {
    if (updateRelease && isNewer(updateRelease.version)) {
      openUpdateSheet();
      return;
    }
    void checkUpdates();
  });
  on(dom.autoUpdateToggle, 'change', () => {
    settings = patchSettings({ checkUpdates: dom.autoUpdateToggle.checked });
    status(settings.checkUpdates ? 'Update checks on.' : 'Update checks off.', 2000);
    if (settings.checkUpdates) void checkUpdates({ auto: true });
  });

  on(document, 'keydown', (event) => {
    if (event.key !== 'Escape') return;
    if (anySheetOpen()) closeSheet();
    else if (selectedIds.size > 0 && !busyAction) clearSelection();
  });

  // ---------- public ----------

  return {
    async mount() {
      syncSettingsControls();
      renderFolders();
      await load({ initial: true });

      // Show the last known result immediately (usually cached from the
      // previous launch), then confirm with the network a moment later.
      const cached = cachedRelease();
      if (cached && isNewer(cached.version)) {
        updateRelease = cached;
        updateChecked = true;
        renderUpdateBar();
        renderUpdateStatus();
      }
      if (getSettings().checkUpdates !== false) {
        setTimeout(() => void checkUpdates({ auto: true }), 1400);
      }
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
      return anySheetOpen();
    },
    isSelecting() {
      return selectedIds.size > 0;
    },
    closeSelection() {
      if (confirmOpen) {
        closeConfirmSheet();
        return;
      }
      clearSelection();
    },
    closeSheet,
    checkUpdates,
    openUpdateSheet,
    get items() {
      return items;
    },
    render
  };
}
