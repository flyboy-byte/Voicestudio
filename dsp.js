// Pure audio maths: no DOM, no Web Audio. Mirrored in android/.../Dsp.kt.
(function (root) {
'use strict';

const MASTER = 0.8;
const REVERB_WET = 0.35;
const PITCH_HOP_S = 0.025;

const clamp = (v, lo, hi) => Math.max(lo, Math.min(hi, v));

// ---------- Sample formats ----------
function toInt16(f) {
  const out = new Int16Array(f.length);
  for (let i = 0; i < f.length; i++) {
    const s = clamp(f[i], -1, 1);
    out[i] = Math.round(s < 0 ? s * 32768 : s * 32767);
  }
  return out;
}

function fromInt16(a) {
  const out = new Float32Array(a.length);
  for (let i = 0; i < a.length; i++) out[i] = a[i] < 0 ? a[i] / 32768 : a[i] / 32767;
  return out;
}

function resample(x, from, to) {
  if (from === to || !x.length) return x;
  const n = Math.max(1, Math.round(x.length * to / from));
  const out = new Float32Array(n);
  for (let i = 0; i < n; i++) {
    const p = i * from / to;
    const k = Math.floor(p);
    const a = x[Math.min(k, x.length - 1)];
    const b = x[Math.min(k + 1, x.length - 1)];
    out[i] = a + (b - a) * (p - k);
  }
  return out;
}

// ---------- WAV ----------
function encodeWav(channels, rate) {
  const ch = channels.length;
  const n = channels[0].length;
  const bytes = n * ch * 2;
  const view = new DataView(new ArrayBuffer(44 + bytes));
  const text = (o, s) => { for (let i = 0; i < s.length; i++) view.setUint8(o + i, s.charCodeAt(i)); };
  text(0, 'RIFF'); view.setUint32(4, 36 + bytes, true);
  text(8, 'WAVEfmt '); view.setUint32(16, 16, true);
  view.setUint16(20, 1, true); view.setUint16(22, ch, true);
  view.setUint32(24, rate, true); view.setUint32(28, rate * ch * 2, true);
  view.setUint16(32, ch * 2, true); view.setUint16(34, 16, true);
  text(36, 'data'); view.setUint32(40, bytes, true);
  const pcm = channels.map(toInt16);
  let o = 44;
  for (let i = 0; i < n; i++) {
    for (let c = 0; c < ch; c++) { view.setInt16(o, pcm[c][i], true); o += 2; }
  }
  return new Uint8Array(view.buffer);
}

// Reads 16-bit PCM WAV (what both apps write).
function decodeWav(u8) {
  const view = new DataView(u8.buffer, u8.byteOffset, u8.byteLength);
  const tag = (o) => String.fromCharCode(u8[o], u8[o + 1], u8[o + 2], u8[o + 3]);
  if (u8.length < 44 || tag(0) !== 'RIFF' || tag(8) !== 'WAVE') throw new Error('Not a WAV file');
  let o = 12, ch = 0, rate = 0, bits = 0;
  while (o + 8 <= u8.length) {
    const id = tag(o);
    const size = view.getUint32(o + 4, true);
    if (id === 'fmt ') {
      ch = view.getUint16(o + 10, true);
      rate = view.getUint32(o + 12, true);
      bits = view.getUint16(o + 22, true);
    } else if (id === 'data') {
      if (bits !== 16 || !ch || !rate) throw new Error('Unsupported WAV format');
      const n = Math.floor(Math.min(size, u8.length - o - 8) / (2 * ch));
      const channels = [];
      for (let c = 0; c < ch; c++) {
        const f = new Float32Array(n);
        for (let i = 0; i < n; i++) {
          const v = view.getInt16(o + 8 + (i * ch + c) * 2, true);
          f[i] = v < 0 ? v / 32768 : v / 32767;
        }
        channels.push(f);
      }
      return { rate, channels };
    }
    o += 8 + size + (size & 1);
  }
  throw new Error('WAV has no audio data');
}

// ---------- MP3 (LAME, vendored in vendor/) ----------
// lame: the lamejs library. channels: one or two Float32Arrays. pause: awaited now and then.
async function encodeMp3(lame, channels, rate, kbps = 192, pause = null) {
  if (rate > 48000) { channels = channels.map((c) => resample(c, rate, 48000)); rate = 48000; }
  const pcm = channels.map(toInt16);
  const encoder = new lame.Mp3Encoder(pcm.length, rate, kbps);
  const parts = [];
  const keep = (b) => { if (b.length) parts.push(new Uint8Array(b.buffer, b.byteOffset, b.length).slice()); };
  for (let i = 0, n = 0; i < pcm[0].length; i += 1152, n++) {
    const block = pcm.map((c) => c.subarray(i, i + 1152));
    keep(pcm.length > 1 ? encoder.encodeBuffer(block[0], block[1]) : encoder.encodeBuffer(block[0]));
    if (pause && n % 200 === 199) await pause();
  }
  keep(encoder.flush());
  const out = new Uint8Array(parts.reduce((s, p) => s + p.length, 0));
  let o = 0;
  for (const p of parts) { out.set(p, o); o += p.length; }
  return out;
}

// ---------- Filters (RBJ biquads) ----------
function biquad(x, b0, b1, b2, a0, a1, a2) {
  const out = new Float32Array(x.length);
  let x1 = 0, x2 = 0, y1 = 0, y2 = 0;
  for (let i = 0; i < x.length; i++) {
    const v = (b0 * x[i] + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2) / a0;
    x2 = x1; x1 = x[i]; y2 = y1; y1 = v;
    out[i] = v;
  }
  return out;
}

function highPass(x, rate, freq) {
  const w = 2 * Math.PI * freq / rate, c = Math.cos(w), al = Math.sin(w) / Math.SQRT2;
  return biquad(x, (1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al);
}

function shelf(x, rate, freq, db, high) {
  const A = Math.pow(10, db / 40);
  const w = 2 * Math.PI * freq / rate, c = Math.cos(w);
  const k = 2 * Math.sqrt(A) * Math.sin(w) / Math.SQRT2;
  const s = high ? -1 : 1;
  return biquad(x,
    A * ((A + 1) - s * (A - 1) * c + k),
    s * 2 * A * ((A - 1) - s * (A + 1) * c),
    A * ((A + 1) - s * (A - 1) * c - k),
    (A + 1) + s * (A - 1) * c + k,
    -s * 2 * ((A - 1) + s * (A + 1) * c),
    (A + 1) + s * (A - 1) * c - k);
}

// Turns down the gaps between phrases. The threshold follows the take's own noise floor.
function noiseGate(x, rate) {
  const block = Math.max(1, Math.round(rate * 0.02));
  const levels = [];
  for (let s = 0; s + block <= x.length; s += block) {
    let e = 0;
    for (let i = s; i < s + block; i++) e += x[i] * x[i];
    levels.push(Math.sqrt(e / block));
  }
  if (!levels.length) return x.slice();
  const sorted = levels.slice().sort((a, b) => a - b);
  const threshold = clamp(sorted[Math.floor(sorted.length * 0.1)] * 3, 0.004, 0.05);
  const attack = Math.exp(-1 / (rate * 0.005));
  const release = Math.exp(-1 / (rate * 0.12));
  const out = new Float32Array(x.length);
  let env = 0, gain = 0.08;
  for (let i = 0; i < x.length; i++) {
    // look 10 ms ahead so the start of a note is not clipped
    const a = Math.abs(x[Math.min(x.length - 1, i + (block >> 1))]);
    env = a > env ? a : env * release + a * (1 - release);
    const target = env >= threshold ? 1 : 0.08;
    const k = target > gain ? attack : release;
    gain = gain * k + target * (1 - k);
    out[i] = x[i] * gain;
  }
  return out;
}

// Per-voice cleanup, applied to the raw take. Returns the input untouched when nothing is on.
function applyEffects(x, rate, t) {
  let y = x;
  if (t.lowCut) y = highPass(y, rate, 70);
  if (t.gate) y = noiseGate(y, rate);
  if (t.bassDb) y = shelf(y, rate, 250, t.bassDb, false);
  if (t.trebleDb) y = shelf(y, rate, 4000, t.trebleDb, true);
  return y;
}

// ---------- Slow down without changing pitch (WSOLA) ----------
function timeStretch(x, speed, rate) {
  if (Math.abs(speed - 1) < 1e-3 || !x.length) return x;
  const size = Math.max(64, Math.round(rate * 0.043) & ~1);
  const hop = size >> 1;
  const seek = size >> 2;
  const n = Math.round(x.length / speed);
  const out = new Float32Array(n + size);
  const win = new Float32Array(size);
  for (let i = 0; i < size; i++) win[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / size);
  const at = (i) => (i >= 0 && i < x.length ? x[i] : 0);
  let prev = -hop;
  for (let o = 0, k = 0; o < n; o += hop, k++) {
    const ideal = Math.round(k * hop * speed);
    let best = ideal;
    if (k > 0) {
      const want = prev + hop;   // what would continue the last grain seamlessly
      const score = (cand, step) => {
        let dot = 0, e = 1e-9;
        for (let i = 0; i < hop; i += step) {
          const a = at(cand + i);
          dot += a * at(want + i); e += a * a;
        }
        return dot / Math.sqrt(e);
      };
      let top = -Infinity;
      for (let d = -seek; d <= seek; d += 4) {
        const s = score(ideal + d, 4);
        if (s > top) { top = s; best = ideal + d; }
      }
      const coarse = best;
      top = -Infinity;
      for (let d = -3; d <= 3; d++) {
        const s = score(coarse + d, 2);
        if (s > top) { top = s; best = coarse + d; }
      }
    }
    for (let i = 0; i < size; i++) out[o + i] += at(best + i) * (k === 0 && i < hop ? 1 : win[i]);
    prev = best;
  }
  return out.subarray(0, n);
}

// ---------- Take editing ----------
// Moves a take into song time: positive frames = starts later.
function shift(x, frames) {
  if (!frames) return x;
  if (frames < 0) return x.subarray(Math.min(x.length, -frames));
  const out = new Float32Array(x.length + frames);
  out.set(x, frames);
  return out;
}

// Replaces old[start, start+new) with the new audio, keeping everything around it.
function splice(old, fresh, start, rate) {
  const end = start + fresh.length;
  const out = new Float32Array(Math.max(old.length, end));
  out.set(old);
  const fade = Math.round(rate * 0.01);
  for (let i = 0; i < fresh.length; i++) {
    let mix = 1;
    if (i < fade && start > 0) mix = i / fade;
    if (fresh.length - i <= fade && end < old.length) mix = Math.min(mix, (fresh.length - i) / fade);
    out[start + i] = fresh[i] * mix + (start + i < old.length ? old[start + i] * (1 - mix) : 0);
  }
  return out;
}

// ---------- Reverb (Freeverb-style) ----------
const COMBS = [1116, 1188, 1277, 1356, 1422, 1491];
const ALLPASS = [556, 441, 341];

// Stereo impulse response of the room, so the live convolver and the export match.
function reverbImpulse(rate, seconds = 1.8) {
  const n = Math.round(rate * seconds);
  return [0, 23].map((spread) => {
    const out = new Float32Array(n);
    for (const len of COMBS) {
      const d = new Float32Array(Math.round((len + spread) * rate / 44100));
      let p = 0, low = 0;
      for (let i = 0; i < n; i++) {
        const v = d[p];
        low = v * 0.75 + low * 0.25;
        d[p] = (i === 0 ? 1 : 0) + low * 0.82;
        out[i] += v / COMBS.length;
        p = (p + 1) % d.length;
      }
    }
    for (const len of ALLPASS) {
      const d = new Float32Array(Math.round((len + spread) * rate / 44100));
      let p = 0;
      for (let i = 0; i < n; i++) {
        const v = d[p], input = out[i];
        d[p] = input + v * 0.5;
        out[i] = v - input;
        p = (p + 1) % d.length;
      }
    }
    return out;
  });
}

// ---------- Mixing ----------
function panGains(pan) {
  const a = (clamp(pan, -1, 1) + 1) * Math.PI / 4;
  return [Math.cos(a), Math.sin(a)];
}

function softClip(v) {
  const a = Math.abs(v);
  if (a <= 0.9) return v;
  return Math.sign(v) * (0.9 + 0.1 * Math.tanh((a - 0.9) / 0.1));
}

// Which voices are heard: solo wins over mute.
function audible(tracks) {
  const anySolo = tracks.some((t) => t.solo);
  return tracks.map((t) => (anySolo ? !!t.solo : !t.muted));
}

// parts: [{ data, gain, pan, offset (frames, + = later) }]  ->  { left, right }
function mixdown(parts, rate, reverb) {
  let len = 0;
  for (const p of parts) len = Math.max(len, p.data.length + p.offset);
  if (len <= 0) return null;
  const wet = reverb > 0 ? reverb * REVERB_WET : 0;
  const ir = wet ? reverbImpulse(rate) : null;
  if (wet) len += Math.round(rate * 1.2);
  const left = new Float32Array(len), right = new Float32Array(len);
  const send = wet ? new Float32Array(len) : null;
  for (const p of parts) {
    const [l, r] = panGains(p.pan);
    for (let i = Math.max(0, -p.offset); i < p.data.length; i++) {
      const j = i + p.offset;
      const v = p.data[i] * p.gain;
      left[j] += v * l; right[j] += v * r;
      if (send) send[j] += v;
    }
  }
  if (wet) {
    [left, right].forEach((bus, c) => {
      const tail = convolveReverb(send, rate, c ? 23 : 0);
      for (let i = 0; i < len; i++) bus[i] += tail[i] * wet;
    });
  }
  for (let i = 0; i < len; i++) {
    left[i] = softClip(left[i] * MASTER);
    right[i] = softClip(right[i] * MASTER);
  }
  return { left, right };
}

// The same filters as reverbImpulse, run directly over a signal (much faster than convolving).
function convolveReverb(x, rate, spread) {
  const n = x.length;
  const out = new Float32Array(n);
  for (const len of COMBS) {
    const d = new Float32Array(Math.round((len + spread) * rate / 44100));
    let p = 0, low = 0;
    for (let i = 0; i < n; i++) {
      const v = d[p];
      low = v * 0.75 + low * 0.25;
      d[p] = x[i] + low * 0.82;
      out[i] += v / COMBS.length;
      p = (p + 1) % d.length;
    }
  }
  for (const len of ALLPASS) {
    const d = new Float32Array(Math.round((len + spread) * rate / 44100));
    let p = 0;
    for (let i = 0; i < n; i++) {
      const v = d[p], input = out[i];
      d[p] = input + v * 0.5;
      out[i] = v - input;
      p = (p + 1) % d.length;
    }
  }
  return out;
}

// Gains and pans for the practice mixes a singer asks for.
//   'split'  : my part in the left ear, everyone else in the right
//   'loud'   : my part on top, the others quieter
//   'without': everyone but me
function learningParts(count, mine, kind) {
  const out = [];
  for (let i = 0; i < count; i++) {
    const me = i === mine;
    if (kind === 'split') out.push({ gain: me ? 1 : 0.8, pan: me ? -1 : 1 });
    else if (kind === 'loud') out.push({ gain: me ? 1.2 : 0.35, pan: 0 });
    else out.push({ gain: me ? 0 : 1, pan: 0 });
  }
  return out;
}

// ---------- Pitch ----------
function decimate(x, factor) {
  const n = Math.floor(x.length / factor);
  const out = new Float32Array(n);
  for (let i = 0; i < n; i++) {
    let s = 0;
    for (let k = 0; k < factor; k++) s += x[i * factor + k];
    out[i] = s / factor;
  }
  return out;
}

// YIN on one window. Returns Hz, or 0 when there is no clear note.
function yin(x, start, rate) {
  const maxTau = Math.floor(rate / 60), minTau = Math.max(2, Math.floor(rate / 1100));
  const w = maxTau * 2;
  if (start + w + maxTau > x.length) return 0;
  let energy = 0;
  for (let i = start; i < start + w; i++) energy += x[i] * x[i];
  if (Math.sqrt(energy / w) < 0.008) return 0;
  const d = new Float32Array(maxTau + 1);
  d[0] = 1;
  let sum = 0;
  for (let tau = 1; tau <= maxTau; tau++) {
    let s = 0;
    for (let i = start; i < start + w; i++) { const e = x[i] - x[i + tau]; s += e * e; }
    sum += s;
    d[tau] = sum > 0 ? s * tau / sum : 1;
  }
  let tau = -1;
  for (let t = minTau; t <= maxTau; t++) {
    if (d[t] < 0.15) {
      while (t + 1 <= maxTau && d[t + 1] < d[t]) t++;
      tau = t;
      break;
    }
  }
  if (tau < 0) return 0;
  let better = tau;
  if (tau > 1 && tau < maxTau) {
    const a = d[tau - 1], b = d[tau], c = d[tau + 1], den = a - 2 * b + c;
    if (den) better = tau + (a - c) / (2 * den);
  }
  return rate / better;
}

const hzToMidi = (hz) => 69 + 12 * Math.log2(hz / 440);
const midiToHz = (m) => 440 * Math.pow(2, (m - 69) / 12);
const NOTE_NAMES = ['C', 'C♯', 'D', 'E♭', 'E', 'F', 'F♯', 'G', 'A♭', 'A', 'B♭', 'B'];
const noteName = (m) => { const r = Math.round(m); return NOTE_NAMES[((r % 12) + 12) % 12] + (Math.floor(r / 12) - 1); };

// Latest pitch in a short live buffer, as a MIDI number (0 = none).
function detectPitch(x, rate) {
  const f = Math.max(1, Math.floor(rate / 12000));
  const y = decimate(x, f), r = rate / f;
  const need = Math.floor(r / 60) * 3;
  if (y.length < need) return 0;
  const hz = yin(y, y.length - need, r);
  return hz ? hzToMidi(hz) : 0;
}

// One MIDI value per PITCH_HOP_S over a whole take. Call with from/to to work in chunks.
function pitchTrack(x, rate, out, from = 0, to = Infinity) {
  const f = Math.max(1, Math.floor(rate / 12000));
  const y = out && out.small ? out.small : decimate(x, f);
  const r = rate / f;
  if (!out) {
    out = { values: new Float32Array(Math.floor(x.length / rate / PITCH_HOP_S)), small: y };
  }
  for (let k = from; k < Math.min(to, out.values.length); k++) {
    const hz = yin(y, Math.round(k * PITCH_HOP_S * r), r);
    out.values[k] = hz ? hzToMidi(hz) : 0;
  }
  return out;
}

// ---------- Waveform ----------
function peaks(x, buckets) {
  const out = new Float32Array(buckets);
  for (let b = 0; b < buckets; b++) {
    const a = Math.floor(b * x.length / buckets);
    const z = Math.max(a + 1, Math.floor((b + 1) * x.length / buckets));
    let m = 0;
    for (let i = a; i < z && i < x.length; i++) m = Math.max(m, Math.abs(x[i]));
    out[b] = m;
  }
  return out;
}

// ---------- Tones ----------
function clickSound(rate, accent) {
  const n = Math.round(rate * 0.03);
  const out = new Float32Array(n);
  const f = accent ? 1760 : 1175;
  for (let i = 0; i < n; i++) out[i] = Math.sin(2 * Math.PI * f * i / rate) * Math.exp(-i / (rate * 0.006)) * 0.5;
  return out;
}

// One bar of metronome, ready to loop.
function clickBar(rate, bpm, beats) {
  const beat = rate * 60 / bpm;
  const out = new Float32Array(Math.round(beat * beats));
  for (let b = 0; b < beats; b++) {
    const c = clickSound(rate, b === 0), s = Math.round(b * beat);
    out.set(c.subarray(0, Math.min(c.length, out.length - s)), s);
  }
  return out;
}

// A seamless loop for the pitch pipe: a whole number of cycles, mostly the note itself, with just enough overtones to sound like a reed.
const REED = [1, 0.35, 0.16, 0.06, 0.02];
function toneLoop(rate, midi) {
  const hz = midiToHz(midi);
  const cycles = Math.max(1, Math.round(hz));
  const n = Math.round(cycles * rate / hz);
  const out = new Float32Array(n);
  for (let i = 0; i < n; i++) {
    const p = 2 * Math.PI * cycles * i / n;
    for (let h = 0; h < REED.length; h++) out[i] += REED[h] * Math.sin((h + 1) * p);
  }
  let peak = 0;
  for (let i = 0; i < n; i++) peak = Math.max(peak, Math.abs(out[i]));
  for (let i = 0; i < n; i++) out[i] *= 0.65 / peak;
  return out;
}

// ---------- Sync calibration ----------
const CAL_TIMES = [0.25, 0.7, 1.3, 1.75, 2.45];   // uneven, so only one delay lines up
const CAL_CHIRP_S = 0.012;

function chirp(rate) {
  const n = Math.round(rate * CAL_CHIRP_S);
  const out = new Float32Array(n);
  for (let i = 0; i < n; i++) {
    const t = i / rate;
    const phase = 2 * Math.PI * (1000 * t + (3000 / (2 * CAL_CHIRP_S)) * t * t);
    out[i] = Math.sin(phase) * Math.sin(Math.PI * i / n) * 0.8;
  }
  return out;
}

function calibrationSignal(rate) {
  const out = new Float32Array(Math.round(rate * 2.8));
  const c = chirp(rate);
  for (const t of CAL_TIMES) out.set(c, Math.round(t * rate));
  return out;
}

// How late the clicks arrive in a recording that started with the signal.
// Returns { delayMs, score } or null if the clicks were not heard.
function findDelay(rec, rate, minMs, maxMs) {
  const c = chirp(rate);
  let ce = 0;
  for (const v of c) ce += v * v;
  const energy = new Float64Array(rec.length + 1);
  for (let i = 0; i < rec.length; i++) energy[i + 1] = energy[i] + rec[i] * rec[i];
  const score = (lag) => {
    let total = 0;
    for (const t of CAL_TIMES) {
      const s = Math.round(t * rate) + lag;
      if (s < 0 || s + c.length > rec.length) continue;
      const e = energy[s + c.length] - energy[s];
      if (e < 1e-6) continue;
      let dot = 0;
      for (let i = 0; i < c.length; i++) dot += c[i] * rec[s + i];
      total += Math.abs(dot) / Math.sqrt(e * ce);
    }
    return total / CAL_TIMES.length;
  };
  const lo = Math.round(minMs * rate / 1000), hi = Math.round(maxMs * rate / 1000);
  let best = 0, bestLag = 0;
  for (let lag = lo; lag <= hi; lag++) {
    const s = score(lag);
    if (s > best) { best = s; bestLag = lag; }
  }
  if (best < 0.3) return null;
  return { delayMs: bestLag * 1000 / rate, score: best };
}

// ---------- Song model (shared with Android; saved as song.json) ----------
const DEFAULT_NAMES = ['Track 1', 'Track 2', 'Track 3', 'Track 4'];
const MAX_TRACKS = 8;

function newTrack(name) {
  return { name, volume: 1, pan: 0, muted: false, solo: false, nudgeMs: 0,
    lowCut: false, gate: false, bassDb: 0, trebleDb: 0, file: null };
}

// Fills in anything missing and clamps anything out of range, so an opened file cannot break the app.
function normalizeSong(raw) {
  const r = raw && typeof raw === 'object' ? raw : {};
  const num = (v, d, lo, hi) => (typeof v === 'number' && Number.isFinite(v) ? clamp(v, lo, hi) : d);
  const str = (v, d, max) => (typeof v === 'string' && v.trim() ? v.slice(0, max) : d);
  const list = Array.isArray(r.tracks) && r.tracks.length ? r.tracks.slice(0, MAX_TRACKS) : DEFAULT_NAMES.map((n) => ({ name: n }));
  return {
    format: 'voicestudio', version: 1,
    id: str(r.id, '', 60), name: str(r.name, 'My song', 80),
    updated: num(r.updated, 0, 0, 1e15),
    bpm: Math.round(num(r.bpm, 90, 40, 220)), beats: Math.round(num(r.beats, 4, 1, 12)),
    countIn: r.countIn !== false, click: r.click === true,
    keyNote: Math.round(num(r.keyNote, 60, 36, 84)),
    reverb: num(r.reverb, 0.15, 0, 1),
    lyrics: typeof r.lyrics === 'string' ? r.lyrics.slice(0, 20000) : '',
    tracks: list.map((t, i) => {
      const s = t && typeof t === 'object' ? t : {};
      return {
        name: str(s.name, DEFAULT_NAMES[i] || 'Track ' + (i + 1), 30),
        volume: num(s.volume, 1, 0, 1.5), pan: num(s.pan, 0, -1, 1),
        muted: s.muted === true, solo: s.solo === true,
        nudgeMs: Math.round(num(s.nudgeMs, 0, -10000, 600000)),
        lowCut: s.lowCut === true, gate: s.gate === true,
        bassDb: num(s.bassDb, 0, -12, 12), trebleDb: num(s.trebleDb, 0, -12, 12),
        file: typeof s.file === 'string' && /^[\w.-]{1,60}$/.test(s.file) ? s.file : null,
        prev: s.prev && typeof s.prev === 'object' ? {
          file: typeof s.prev.file === 'string' && /^[\w.-]{1,60}$/.test(s.prev.file) ? s.prev.file : null,
          nudgeMs: Math.round(num(s.prev.nudgeMs, 0, -10000, 600000)),
        } : null,
      };
    }),
  };
}

// ---------- ZIP (song files) ----------
const CRC = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    t[n] = c >>> 0;
  }
  return t;
})();

function crc32(u8) {
  let c = 0xffffffff;
  for (let i = 0; i < u8.length; i++) c = CRC[(c ^ u8[i]) & 255] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

// files: [{ name, data: Uint8Array }], stored without compression.
function zip(files) {
  const enc = new TextEncoder();
  const parts = [], central = [];
  let offset = 0;
  for (const f of files) {
    const name = enc.encode(f.name);
    const crc = crc32(f.data);
    const header = (sig, extra) => {
      const v = new DataView(new ArrayBuffer(extra ? 46 : 30));
      v.setUint32(0, sig, true);
      let o = 4;
      if (extra) { v.setUint16(o, 20, true); o += 2; }
      v.setUint16(o, 20, true); v.setUint16(o + 2, 0x0800, true);
      v.setUint32(o + 10, crc, true);
      v.setUint32(o + 14, f.data.length, true); v.setUint32(o + 18, f.data.length, true);
      v.setUint16(o + 22, name.length, true);
      if (extra) v.setUint32(42, offset, true);
      return new Uint8Array(v.buffer);
    };
    const local = header(0x04034b50, false);
    central.push(header(0x02014b50, true), name);
    parts.push(local, name, f.data);
    offset += local.length + name.length + f.data.length;
  }
  const size = central.reduce((n, p) => n + p.length, 0);
  const end = new DataView(new ArrayBuffer(22));
  end.setUint32(0, 0x06054b50, true);
  end.setUint16(8, files.length, true); end.setUint16(10, files.length, true);
  end.setUint32(12, size, true); end.setUint32(16, offset, true);
  const all = parts.concat(central, [new Uint8Array(end.buffer)]);
  const out = new Uint8Array(all.reduce((n, p) => n + p.length, 0));
  let o = 0;
  for (const p of all) { out.set(p, o); o += p.length; }
  return out;
}

// inflate: async (Uint8Array) => Uint8Array, needed only for compressed entries.
async function unzip(u8, inflate, limit = 600 * 1024 * 1024) {
  const v = new DataView(u8.buffer, u8.byteOffset, u8.byteLength);
  let e = u8.length - 22;
  while (e >= 0 && v.getUint32(e, true) !== 0x06054b50) e--;
  if (e < 0) throw new Error('Not a song file');
  const count = v.getUint16(e + 10, true);
  let o = v.getUint32(e + 16, true), total = 0;
  const dec = new TextDecoder();
  const out = {};
  for (let i = 0; i < count; i++) {
    const method = v.getUint16(o + 10, true);
    const csize = v.getUint32(o + 20, true), size = v.getUint32(o + 24, true);
    const nlen = v.getUint16(o + 28, true);
    const skip = nlen + v.getUint16(o + 30, true) + v.getUint16(o + 32, true);
    const local = v.getUint32(o + 42, true);
    const name = dec.decode(u8.subarray(o + 46, o + 46 + nlen));
    total += size;
    if (total > limit) throw new Error('Song file is too large');
    const start = local + 30 + v.getUint16(local + 26, true) + v.getUint16(local + 28, true);
    const raw = u8.subarray(start, start + csize);
    if (method === 0) out[name] = raw;
    else if (method === 8 && inflate) out[name] = await inflate(raw);
    else throw new Error('Unsupported song file');
    o += 46 + skip;
  }
  return out;
}

const api = {
  MASTER, REVERB_WET, PITCH_HOP_S, CAL_TIMES, clamp, toInt16, fromInt16, resample, encodeWav, decodeWav, encodeMp3,
  highPass, shelf, noiseGate, applyEffects, timeStretch, shift, splice, reverbImpulse, convolveReverb,
  panGains, softClip, audible, mixdown, learningParts, detectPitch, pitchTrack, hzToMidi, midiToHz,
  noteName, peaks, clickSound, clickBar, toneLoop, calibrationSignal, findDelay, crc32, zip, unzip,
  DEFAULT_NAMES, MAX_TRACKS, newTrack, normalizeSong,
};
if (typeof module !== 'undefined' && module.exports) module.exports = api;
else root.DSP = api;
})(typeof self !== 'undefined' ? self : this);
