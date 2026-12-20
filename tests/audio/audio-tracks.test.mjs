// Behaviour tests for the audio-track switcher (www/js/media/audio-tracks.js).
// Runs in plain Node with tiny fakes for the DOM media elements.
import assert from 'node:assert/strict';

class Emitter {
  #h = {};
  addEventListener(t, f) { (this.#h[t] ||= []).push(f); }
  removeEventListener(t, f) { this.#h[t] = (this.#h[t] || []).filter((x) => x !== f); }
  emit(t) { for (const f of [...(this.#h[t] || [])]) f({ type: t }); }
}
class FakeAudio extends Emitter {
  constructor() { super(); this.readyState = 0; this.paused = true; this.currentTime = 0; this.duration = 10000;
    this.volume = 1; this.playbackRate = 1; this.attrs = {}; this.failSrc = new Set(); this.plays = 0; }
  setAttribute(k, v) { this.attrs[k] = v; }
  getAttribute(k) { return this.attrs[k] ?? null; }
  removeAttribute(k) { delete this.attrs[k]; }
  set src(v) { this.attrs.src = v; this.readyState = 0;
    queueMicrotask(() => { if (this.failSrc.has(v)) this.emit('error'); else { this.readyState = 4; this.emit('canplay'); } }); }
  load() { const v = this.attrs.src; if (v) this.src = v; }
  async play() { this.plays++; this.paused = false; }
  pause() { this.paused = true; }
}
class FakeVideo extends Emitter {
  constructor() { super(); this.currentTime = 12; this.paused = true; this.ended = false; this.muted = false; this.playbackRate = 1; }
}

const audioEl = new FakeAudio();
globalThis.document = { createElement: () => audioEl, body: { appendChild() {} } };
const calls = [];
globalThis.window = {
  setInterval, Capacitor: {
    isNativePlatform: () => true, getPlatform: () => 'android',
    convertFileSrc: (p) => `https://localhost/_capacitor_file_${p}`,
    Plugins: { MyCinemaMedia: {
      listAudioTracks: async (a) => { calls.push(['list', a]); if (globalThis.listFails) throw new Error('x');
        return { tracks: [{ index: 1, mime: 'audio/ac3' }, { index: 2, mime: 'audio/mp4a-latm' }, { index: -1 }] }; },
      prepareAudioTrack: async (a) => { calls.push(['prep', a]);
        if (a.startSec != null) return { path: `/cache/w_${a.trackIndex}.m4a`, startSec: a.startSec - 1.5, endSec: a.startSec + a.windowSec, partial: true };
        return { path: `/cache/a_${a.trackIndex}.m4a`, startSec: 0, partial: false }; }
    } }
  }
};
const { AlternateAudio, listAudioTracks, prepareAudioTrack } = await import('../../www/js/media/audio-tracks.js');

let n = 0;
const test = async (name, fn) => { await fn(); n++; console.log('ok -', name); };

await test('listAudioTracks stringifies id, filters bad tracks, not failed', async () => {
  const r = await listAudioTracks({ id: 42, uri: 'content://x' });
  assert.equal(calls[0][1].id, '42');
  assert.equal(r.tracks.length, 2);
  assert.equal(r.failed, false);
});

await test('listAudioTracks marks a native error as failed (so the UI retries)', async () => {
  globalThis.listFails = true;
  const r = await listAudioTracks({ id: 1, uri: 'content://x' });
  globalThis.listFails = false;
  assert.equal(r.failed, true);
  assert.equal(r.tracks.length, 0);
});

await test('prepareAudioTrack returns a capacitor file url', async () => {
  const r = await prepareAudioTrack({ id: 1, uri: 'content://x' }, 2);
  assert.equal(r.url, 'https://localhost/_capacitor_file_/cache/a_2.m4a');
  assert.equal(r.startSec, 0);
  assert.equal(r.endSec, Infinity);
  assert.equal(r.partial, false);
  assert.equal(calls.at(-1)[1].startSec, undefined);
});

await test('a window request sends startSec/windowSec and reports its span', async () => {
  const r = await prepareAudioTrack({ id: 1, uri: 'content://x' }, 2, { startSec: 100, windowSec: 90 });
  assert.equal(calls.at(-1)[1].startSec, 100);
  assert.equal(calls.at(-1)[1].windowSec, 90);
  assert.equal(r.partial, true);
  assert.equal(r.startSec, 98.5);
  assert.equal(r.endSec, 190);
});

await test('switching while playing mutes the picture and plays the track', async () => {
  const video = new FakeVideo(); video.paused = false;
  const alt = new AlternateAudio(video, { getVolume: () => 60 });
  await alt.load('https://localhost/a.m4a', { index: 2, label: 'Hindi' });
  assert.equal(alt.active, true);
  assert.equal(video.muted, true);
  assert.equal(audioEl.paused, false);
  assert.equal(audioEl.currentTime, 12);
  assert.equal(audioEl.volume, 0.6);
  video.emit('pause'); assert.equal(audioEl.paused, true);
  alt.release();
});

await test('a failed switch with no previous track falls back to the original audio', async () => {
  const video = new FakeVideo(); video.paused = false;
  const alt = new AlternateAudio(video, {});
  audioEl.failSrc.add('bad.m4a');
  await assert.rejects(alt.load('bad.m4a', { index: 3 }));
  assert.equal(alt.active, false);
  assert.equal(video.muted, false);
});

await test('a failed switch keeps the previously working track', async () => {
  const video = new FakeVideo(); video.paused = false;
  const alt = new AlternateAudio(video, {});
  await alt.load('good.m4a', { index: 2 });
  await assert.rejects(alt.load('bad.m4a', { index: 3 }));
  assert.equal(alt.active, true);
  assert.equal(alt.track.index, 2);
  assert.equal(video.muted, true);
  alt.release();
});

await test('release restores the container audio', async () => {
  const video = new FakeVideo(); video.paused = false;
  const alt = new AlternateAudio(video, {});
  await alt.load('good.m4a', { index: 2 });
  alt.release();
  assert.equal(video.muted, false);
  assert.equal(alt.active, false);
});

await test('a window loaded mid-video plays at the right file position', async () => {
  const video = new FakeVideo(); video.paused = false; video.currentTime = 120;
  const alt = new AlternateAudio(video, {});
  await alt.load('w.m4a', { index: 2 }, { offset: 100, end: 190 });
  assert.equal(audioEl.currentTime, 20);
  assert.equal(audioEl.paused, false);
  assert.equal(alt.covers(150), true);
  assert.equal(alt.covers(300), false);
  assert.equal(video.muted, true);
  alt.release();
});

await test('seeking outside the window silences the track and asks for another', async () => {
  const video = new FakeVideo(); video.paused = false; video.currentTime = 120;
  const asked = [];
  const alt = new AlternateAudio(video, { onNeedAudio: (t) => asked.push(t) });
  await alt.load('w.m4a', { index: 2 }, { offset: 100, end: 190 });
  video.currentTime = 400; video.emit('seeking');
  assert.equal(audioEl.paused, true);
  assert.deepEqual(asked, [400]);
  video.emit('seeked');           // throttled: no second request right away
  assert.equal(asked.length, 1);
  // the new window arrives and takes over
  await alt.load('w2.m4a', { index: 2 }, { offset: 398, end: 488 });
  assert.equal(audioEl.currentTime, 2);
  assert.equal(audioEl.paused, false);
  alt.release();
});

await test('seeking inside the window just moves the audio', async () => {
  const video = new FakeVideo(); video.paused = false; video.currentTime = 120;
  const asked = [];
  const alt = new AlternateAudio(video, { onNeedAudio: (t) => asked.push(t) });
  await alt.load('w.m4a', { index: 2 }, { offset: 100, end: 190 });
  video.currentTime = 150; video.emit('seeking');
  assert.equal(audioEl.currentTime, 50);
  assert.equal(asked.length, 0);
  alt.release();
});

await test('swapping in the full track keeps the position', async () => {
  const video = new FakeVideo(); video.paused = false; video.currentTime = 130;
  const alt = new AlternateAudio(video, {});
  await alt.load('w.m4a', { index: 2 }, { offset: 100, end: 190 });
  await alt.load('full.m4a', { index: 2 }, { offset: 0, end: Infinity });
  assert.equal(audioEl.currentTime, 130);
  assert.equal(alt.covers(5000), true);
  assert.equal(video.muted, true);
  alt.release();
});

console.log(`\n${n} audio-track tests passed`);
process.exit(0);
