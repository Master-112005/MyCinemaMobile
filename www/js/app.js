// App bootstrap: wire the two views together, own the history/back behaviour.

import { $ } from './core/dom.js';
import { hydrateIcons } from './core/icons.js';
import { bindStatus, status } from './core/toast.js';
import { applyStatusBar, onBackButton, plugin } from './core/platform.js';
import { APP_VERSION } from './core/config.js';
import { createMediaSource } from './media/index.js';
import { createLibraryView } from './library.js';
import { createPlayerView } from './player.js';

hydrateIcons();
bindStatus($('#status'));

const versionLabel = $('#versionLabel');
if (versionLabel) versionLabel.textContent = `Version ${APP_VERSION}`;

history.replaceState({ view: 'library' }, '');

const media = await createMediaSource();

let player;

const library = createLibraryView({
  onPlay(item, queue) {
    history.pushState({ view: 'player' }, '');
    void player.open(item, queue);
  }
});

player = createPlayerView({
  onRequestClose() {
    // The player has already torn itself down; just keep history honest.
    library.render();
    if (history.state?.view === 'player') history.back();
  }
});

window.addEventListener('popstate', () => {
  if (player.isSheetOpen()) {
    player.closeSheet();
    return;
  }
  if (player.isOpen()) {
    void player.close();
    return;
  }
  if (library.isSheetOpen()) library.closeSheet();
});

onBackButton(() => {
  // The playback sheet sits on top of the player; back should close it first.
  if (player.isSheetOpen()) {
    player.closeSheet();
    return;
  }
  if (player.isOpen()) {
    void player.close();
    return;
  }
  if (library.isSheetOpen()) {
    library.closeSheet();
    return;
  }
  if (library.isSelecting()) {
    library.closeSelection();
    return;
  }
  // At the root there is nothing left to go back to.
  plugin('App')?.exitApp?.();
});

void applyStatusBar();
await library.mount();

// Expose a tiny debug handle; harmless and handy when inspecting on-device.
window.__mycinema = {
  version: APP_VERSION,
  source: media,
  library,
  player
};

if (media.kind === 'file' && library.items.length === 0) {
  status('Open Settings to choose videos and build your library.', 4200);
}
