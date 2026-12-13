// A single transient status line, matching the desktop `cinemaStatus` element.

let hideTimer = 0;
let node = null;

export function bindStatus(element) {
  node = element;
}

export function status(message, hold = 2600) {
  if (!node || !message) return;
  clearTimeout(hideTimer);
  node.textContent = message;
  node.classList.add('is-visible');
  hideTimer = setTimeout(() => node.classList.remove('is-visible'), hold);
}

export function statusNow(message) {
  if (!node) return;
  clearTimeout(hideTimer);
  node.textContent = message;
  node.classList.add('is-visible');
}

export function clearStatus() {
  clearTimeout(hideTimer);
  node?.classList.remove('is-visible');
}
