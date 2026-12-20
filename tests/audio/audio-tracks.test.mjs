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
  constructor() { super(); this.readyState = 0; this.paused = true; this.currentTime = 0; this.duration = 100;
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
      prepareAudioTrack: async (a) => { calls.push(['prep', a]); return { path: `/cache/a_${a.trackIndex}.m4a` }; }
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
  const url = await prepareAudioTrack({ id: 1, uri: 'content://x' }, 2);
  assert.equal(url, 'https://localhost/_capacitor_file_/cache/a_2.m4a');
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

console.log(`\n${n} audio-track tests passed`);
process.exit(0);
