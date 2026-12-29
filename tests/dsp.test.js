// Run with: node --test tests/
const test = require('node:test');
const assert = require('node:assert/strict');
const zlib = require('node:zlib');
const D = require('../dsp.js');

const RATE = 48000;
const sine = (hz, seconds, amp = 0.5, rate = RATE) =>
  Float32Array.from({ length: Math.round(rate * seconds) }, (_, i) => amp * Math.sin(2 * Math.PI * hz * i / rate));
const rms = (x) => Math.sqrt(x.reduce((s, v) => s + v * v, 0) / x.length);

test('WAV survives a round trip', () => {
  const a = sine(220, 0.1), b = sine(440, 0.1);
  const got = D.decodeWav(D.encodeWav([a, b], RATE));
  assert.equal(got.rate, RATE);
  assert.equal(got.channels.length, 2);
  assert.ok(Math.abs(got.channels[1][100] - b[100]) < 1e-3);
});

test('pitch detection finds sung notes from bass to soprano', () => {
  for (const midi of [40, 48, 57, 69, 79]) {
    const got = D.detectPitch(sine(D.midiToHz(midi), 0.2), RATE);
    assert.ok(Math.abs(got - midi) < 0.15, `midi ${midi} read as ${got}`);
  }
  assert.equal(D.detectPitch(new Float32Array(RATE / 5), RATE), 0);
  assert.equal(D.noteName(60), 'C4');
});

test('pitch track gives one value per hop, in chunks', () => {
  const x = sine(220, 1);
  let t = D.pitchTrack(x, RATE, null, 0, 10);
  t = D.pitchTrack(x, RATE, t, 10);
  assert.equal(t.values.length, 40);
  assert.ok(Math.abs(t.values[20] - 57) < 0.1);
});

test('slowing down keeps the pitch', () => {
  const y = D.timeStretch(sine(220, 1), 0.5, RATE);
  assert.equal(y.length, RATE * 2);
  assert.ok(Math.abs(D.detectPitch(y.subarray(RATE / 2, RATE), RATE) - 57) < 0.2);
  assert.ok(Math.abs(rms(y.subarray(RATE / 2, RATE)) - rms(sine(220, 0.5))) < 0.06);
});

test('calibration measures a known delay', () => {
  const sig = D.calibrationSignal(RATE);
  const rec = new Float32Array(RATE * 4);
  const delay = Math.round(RATE * 0.1873);
  for (let i = 0; i < sig.length; i++) rec[i + delay] = sig[i] * 0.05 + Math.sin(i * 12.9898) * 0.002;
  const got = D.findDelay(rec, RATE, 0, 600);
  assert.ok(got && Math.abs(got.delayMs - 187.3) < 1, JSON.stringify(got));
  assert.equal(D.findDelay(sine(300, 4), RATE, 0, 600), null);
});

test('shift and splice keep the audio around a re-sung phrase', () => {
  const old = new Float32Array(RATE).fill(0.5);
  const fresh = new Float32Array(RATE / 4).fill(-0.5);
  const y = D.splice(old, fresh, RATE / 2, RATE);
  assert.equal(y.length, RATE);
  assert.equal(y[100], 0.5);
  assert.equal(y[RATE / 2 + 2000], -0.5);
  assert.equal(y[RATE - 1], 0.5);
  assert.equal(D.shift(old, 10).length, RATE + 10);
  assert.equal(D.shift(old, -10).length, RATE - 10);
});

test('mixdown honours pan, offset and the learning split', () => {
  const x = new Float32Array(100).fill(0.5);
  const m = D.mixdown([{ data: x, gain: 1, pan: -1, offset: 10 }], RATE, 0);
  assert.equal(m.left.length, 110);
  assert.equal(m.left[5], 0);
  assert.ok(Math.abs(m.left[50] - 0.4) < 1e-6);
  assert.ok(Math.abs(m.right[50]) < 1e-6);
  assert.deepEqual(D.learningParts(2, 0, 'split').map((p) => p.pan), [-1, 1]);
  assert.deepEqual(D.audible([{ solo: false, muted: false }, { solo: true, muted: true }]), [false, true]);
});

test('reverb adds a tail and matches its impulse response', () => {
  const x = new Float32Array(RATE); x[0] = 1;
  const ir = D.reverbImpulse(RATE, 1);
  assert.deepEqual(D.convolveReverb(x, RATE, 0).slice(0, 5000), ir[0].slice(0, 5000));
  const m = D.mixdown([{ data: x.subarray(0, 100), gain: 1, pan: 0, offset: 0 }], RATE, 1);
  assert.ok(rms(m.left.subarray(2000, 20000)) > 0);
});

test('cleanup effects do their job', () => {
  assert.ok(rms(D.highPass(sine(25, 1), RATE, 70)) < rms(sine(25, 1)) * 0.2);
  assert.ok(rms(D.shelf(sine(8000, 0.5), RATE, 4000, -12, true)) < rms(sine(8000, 0.5)) * 0.4);
  const x = new Float32Array(RATE * 2);
  for (let i = 0; i < x.length; i++) x[i] = (i > RATE ? 0.4 * Math.sin(i * 0.03) : 0) + 0.002 * Math.sin(i * 1.7);
  const g = D.noiseGate(x, RATE);
  assert.ok(rms(g.subarray(1000, RATE / 2)) < rms(x.subarray(1000, RATE / 2)) * 0.3);
  assert.ok(rms(g.subarray(RATE * 1.5)) > rms(x.subarray(RATE * 1.5)) * 0.95);
  assert.equal(D.applyEffects(x, RATE, {}), x);
});

test('song zip reads back, stored or deflated', async () => {
  const data = new TextEncoder().encode('hello '.repeat(50));
  const got = await D.unzip(D.zip([{ name: 'song.json', data }]));
  assert.deepEqual(Buffer.from(got['song.json']), Buffer.from(data));
  assert.equal(D.crc32(data), zlib.crc32(data));
});

test('opened song data is filled in and clamped', () => {
  const s = D.normalizeSong({ bpm: 9999, tracks: [{ file: '../x', volume: 'loud' }] });
  assert.equal(s.bpm, 220);
  assert.equal(s.tracks[0].file, null);
  assert.equal(s.tracks[0].volume, 1);
  assert.equal(D.normalizeSong(null).tracks.length, 4);
  assert.equal(D.normalizeSong({ tracks: new Array(40).fill({}) }).tracks.length, D.MAX_TRACKS);
});

// lame.min.js is a plain browser script that defines a global
const lame = (() => {
  const box = {};
  require('node:vm').runInNewContext(require('node:fs').readFileSync(__dirname + '/../vendor/lame.min.js', 'utf8') + ';this.lib = lamejs;', box);
  return box.lib;
})();

test('MP3 export decodes back to the same note and length', async (t) => {
  const x = sine(220, 2);
  const mp3 = await D.encodeMp3(lame, [x, x], RATE);
  assert.ok(mp3.length > 40000 && mp3.length < 60000, 'size ' + mp3.length);
  const ff = require('node:child_process').spawnSync('ffmpeg', ['-v', 'error', '-i', 'pipe:0', '-f', 's16le', '-ac', '1', 'pipe:1'], { input: mp3, maxBuffer: 1 << 24 });
  if (ff.error) { t.diagnostic('ffmpeg not installed, decode check skipped'); return; }
  assert.equal(ff.status, 0, String(ff.stderr));
  const pcm = D.fromInt16(new Int16Array(new Uint8Array(ff.stdout).buffer));
  assert.ok(Math.abs(pcm.length - RATE * 2) < 4000);
  assert.ok(Math.abs(D.detectPitch(pcm.subarray(RATE / 2, RATE), RATE) - 57) < 0.1);
});

test('pitch pipe tone is at a set level, in tune and loops cleanly', () => {
  for (const midi of [60, 65, 72, 77]) {
    const x = D.toneLoop(RATE, midi);
    const long = new Float32Array(RATE / 5);
    for (let i = 0; i < long.length; i++) long[i] = x[i % x.length];
    assert.ok(Math.abs(D.detectPitch(long, RATE) - midi) < 0.06, 'pitch ' + midi);
    assert.ok(Math.abs(Math.max(...x) - 0.65) < 0.05 || Math.abs(Math.min(...x) + 0.65) < 0.05);
    // the jump where the loop restarts is no bigger than any other step in the wave
    let step = 0;
    for (let i = 1; i < x.length; i++) step = Math.max(step, Math.abs(x[i] - x[i - 1]));
    assert.ok(Math.abs(x[0] - x[x.length - 1]) <= step * 1.05, 'click at the loop point ' + midi);
  }
});
