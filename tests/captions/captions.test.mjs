import assert from 'node:assert/strict';
const listeners = {};
const calls = [];
globalThis.window = globalThis;
globalThis.Capacitor = { isNativePlatform: () => true, Plugins: { MyCinemaMedia: {
  captionStatus: async () => ({ available: true, models: [{ id: 'whisper-base', label: 'Fast', approxMb: 150, installed: true }] }),
  startCaptions: async (a) => { calls.push(['start', a]); return { session: 7 }; },
  stopCaptions: async (a) => { calls.push(['stop', a]); },
  updateCaptionPlayhead: async (a) => { calls.push(['tick', a.position]); },
  addListener: async (n, f) => { listeners[n] = f; return { remove() {} }; }
} } };
const { LiveCaptions, describeCaptionState, captionSettingsFrom } = await import(new URL('../../www/js/media/captions.js', import.meta.url));
const { SubtitleTrack } = await import(new URL('../../www/js/media/subtitles.js', import.meta.url));

const layer = { replaceChildren() {} };
globalThis.document = { createDocumentFragment: () => ({ append() {} }), createElement: () => ({}) };
const track = new SubtitleTrack(layer);
let cfg = { mode: 'ja', model: 'whisper-base' };
const cap = new LiveCaptions({ subtitles: track, getConfig: () => cfg, onChange() {} });
assert.equal(cap.supported, true);
assert.deepEqual(captionSettingsFrom({}), { mode: 'off', model: 'whisper-base' });
assert.deepEqual(captionSettingsFrom({ captionSettings: { mode: 'ja' } }), {
  mode: 'ja',
  model: 'whisper-base'
});
assert.equal(describeCaptionState(cap, cfg), 'Starts when a video plays');

const started = await cap.start({ id: 'v1', uri: 'content://x', path: '/a/b.mp4' }, 12.5, { audioTrack: 2 });
assert.equal(started, true);
const call = calls.find((c) => c[0] === 'start')[1];
assert.deepEqual([call.language, call.task, call.from, call.audioTrack, call.sendCached], ['ja', 'translate', 12.5, 2, true]);

// events from another session are ignored, same session merges and dedupes
listeners.captionCues({ session: 3, cues: [{ start: 1, end: 2, text: 'stale' }] });
listeners.captionCues({ session: 7, cues: [{ start: 5, end: 7, text: 'Hello' }, { start: 1, end: 3, text: 'First' }] });
listeners.captionCues({ session: 7, cues: [{ start: 5, end: 7, text: 'Hello' }] });
assert.deepEqual(track.cues.map((c) => c.text), ['First', 'Hello']);
assert.equal(track.source, 'live');

listeners.captionState({ session: 7, state: 'running', position: 40 });
assert.equal(cap.state.phase, 'running');
assert.match(describeCaptionState(cap, cfg), /Captioning · 2 lines/);

// seek inside covered range => no restart; far seek => restart without cached replay
calls.length = 0;
cap.seeked(30);
await new Promise((r) => setTimeout(r, 500));
assert.equal(calls.filter((c) => c[0] === 'start').length, 0);
cap.seeked(900);
await new Promise((r) => setTimeout(r, 500));
const restart = calls.find((c) => c[0] === 'start')[1];
assert.equal(restart.from, 900); assert.equal(restart.sendCached, false);
assert.equal(track.cues.length, 2); // restart keeps what we have

// model missing => needs-model, nothing started
cap.status.models[0].installed = false; calls.length = 0;
assert.equal(await cap.start({ id: 'v1' }, 0), false);
assert.equal(cap.state.phase, 'needs-model'); assert.equal(calls.length, 0);

// off => stops and clears live cues
cfg = { mode: 'off', model: 'whisper-base' };
cap.status.models[0].installed = true;
await cap.start({ id: 'v1' }, 0);
assert.equal(track.cues.length, 0); assert.equal(cap.state.phase, 'off');

// file subtitles are not wiped by stop()
track.load('movie', [{ start: 0, end: 1, text: 'x' }]);
await cap.stop();
assert.equal(track.cues.length, 1);
console.log('JS tests passed');
process.exit(0);
