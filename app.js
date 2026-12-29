// The page: songs, lanes, transport, sheets. Audio work lives in engine.js and dsp.js.
'use strict';

const COLORS = ['#ffb454', '#58c4ff', '#7ee081', '#d99bff', '#ff8fb1', '#4fe0d0', '#f2e266', '#a8b6ff'];
const ICONS = {
  down: 'M7 10l5 5 5-5z',
  more: 'M6 10a2 2 0 100 4 2 2 0 000-4zm6 0a2 2 0 100 4 2 2 0 000-4zm6 0a2 2 0 100 4 2 2 0 000-4z',
  share: 'M12 2l5 5h-3.500v8h-3V7H7zM5 13h3v2H7v5h10v-5h-1v-2h3v9H5z',
  play: 'M8 5v14l11-7z',
  pause: 'M6 5h4v14H6zm8 0h4v14h-4z',
  start: 'M6 5h3v14H6zm4 7l9-7v14z',
  plus: 'M11 5h2v6h6v2h-6v6h-2v-6H5v-2h6z',
  note: 'M12 3v10.5A4 4 0 1014 17V7h4V3z',
  close: 'M6.4 5L12 10.6 17.6 5 19 6.4 13.4 12l5.600 5.600-1.4 1.4-5.600-5.600L6.400 19 5 17.600 10.600 12 5 6.400z',
};

const $ = (id) => document.getElementById(id);
const icon = (name) => `<svg viewBox="0 0 24 24" aria-hidden="true"><path d="${ICONS[name]}"/></svg>`;
document.querySelectorAll('i[data-icon]').forEach((e) => { e.innerHTML = icon(e.dataset.icon); });

const rate = Engine.rate;
let song = null;
let takes = [];                 // raw audio per voice (Float32Array) or null
const pitches = new WeakMap();  // raw audio -> pitch values
let selected = 0;
let playhead = 0;
let speed = 1;
let loop = { a: null, b: null, on: false };
let view = 'waves';
let aligning = -1;
let rec = null;                 // { ctrl, index, from, trace }
let starting = false;
let lanes = [];                 // DOM handles per voice

const el = (tag, props = {}, ...kids) => {
  const e = Object.assign(document.createElement(tag), props);
  e.append(...kids.filter((k) => k !== null && k !== undefined));
  return e;
};
const fmt = (s) => {
  const t = Math.floor(Math.max(0, s) * 10) / 10;
  const m = Math.floor(t / 60);
  return m + ':' + (t - m * 60).toFixed(1).padStart(4, '0');
};
const pitchClass = (m) => DSP.noteName(m).replace(/-?\d+$/, '');
const newId = () => Date.now().toString(36) + Math.random().toString(36).slice(2, 8);

// ---------- Messages ----------
let toastTimer = 0;
function toast(text, action, fn) {
  const t = $('toast');
  const [span, btn] = t.children;
  span.textContent = text;
  btn.hidden = !action;
  btn.textContent = action || '';
  btn.onclick = () => { t.hidden = true; fn(); };
  // an open dialog is drawn above everything, so the message has to live inside it
  ($('sheet').open ? $('sheet') : document.body).append(t);
  t.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { t.hidden = true; }, action ? 7000 : 3500);
}

// ---------- Saving ----------
let saveTimer = 0;
function save() {
  song.updated = Date.now();
  clearTimeout(saveTimer);
  saveTimer = setTimeout(flush, 300);
}
async function flush() {
  clearTimeout(saveTimer);
  if (!song) return;
  try { await Store.putSong(song); } catch (e) { toast('Could not save. Is this device out of space?'); }
}
addEventListener('pagehide', flush);

// ---------- Songs ----------
async function openSong(meta) {
  if (song) await flush();
  stopPlayback();
  const next = DSP.normalizeSong(meta);
  const audio = await Promise.all(next.tracks.map(async (t) => {
    if (!t.file) return null;
    const got = await Store.getTake(next.id, t.file);
    return got ? DSP.resample(DSP.fromInt16(got.data), got.rate, rate) : null;
  }));
  song = next;
  takes = audio;
  selected = Math.max(0, takes.findIndex((x) => !x));
  playhead = 0; speed = 1; aligning = -1;
  loop = { a: null, b: null, on: false };
  try { localStorage.setItem('vs.song', song.id); } catch (e) { /* private window */ }
  render();
  analyse();
}

async function newSong() {
  const fresh = DSP.normalizeSong({ id: newId(), name: 'My song', updated: Date.now() });
  const names = (await Store.listSongs()).map((s) => s.name);
  for (let n = 2; names.includes(fresh.name); n++) fresh.name = 'My song ' + n;
  await Store.putSong(fresh);
  await openSong(fresh);
}

// The header button: nothing is lost, because the song being left is already saved.
async function startNewSong() {
  if (rec) return;
  if (!takes.some(Boolean) && !song.lyrics) { toast('This song is still empty. Press record.'); return; }
  const last = song.id;
  await newSong();
  toast('New song. The last one is under Songs.', 'Go back', async () => {
    const meta = await Store.getSong(last);
    if (meta) await openSong(meta);
  });
}

// Makes `data` the take of voice i, keeping the one it replaces for undo.
async function setTake(i, data, nudgeMs) {
  const t = song.tracks[i];
  const file = data ? 't' + newId() + '.wav' : null;
  if (data) await Store.putTake(song.id, file, rate, DSP.toInt16(data));
  if (t.prev && t.prev.file) await Store.deleteTake(song.id, t.prev.file);
  t.prev = { file: t.file, nudgeMs: t.nudgeMs };
  t.file = file;
  t.nudgeMs = nudgeMs;
  takes[i] = data;
  await takeChanged();
}

// Swaps the current take with the one before it (so a second undo brings it back).
async function undoTake(i) {
  const t = song.tracks[i];
  if (!t.prev) return;
  const back = t.prev;
  let data = null;
  if (back.file) {
    const got = await Store.getTake(song.id, back.file);
    if (got) data = DSP.resample(DSP.fromInt16(got.data), got.rate, rate);
  }
  t.prev = { file: t.file, nudgeMs: t.nudgeMs };
  t.file = back.file;
  t.nudgeMs = back.nudgeMs;
  takes[i] = data;
  await takeChanged();
}

async function takeChanged() {
  save();
  await flush();
  render();
  analyse();
  restart();
}

// ---------- Pitch analysis (in small steps so the page stays responsive) ----------
let analysing = false;
async function analyse() {
  if (analysing) return;
  analysing = true;
  for (;;) {
    const raw = takes.find((x) => x && !pitches.has(x));
    if (!raw) break;
    let r = DSP.pitchTrack(raw, rate, null, 0, 0);
    for (let k = 0; k < r.values.length; k += 40) {
      r = DSP.pitchTrack(raw, rate, r, k, k + 40);
      await new Promise((done) => setTimeout(done, 0));
    }
    pitches.set(raw, r.values);
    draw();
  }
  analysing = false;
}

// ---------- Timeline ----------
function duration() {
  let d = 0;
  takes.forEach((x, i) => { if (x) d = Math.max(d, x.length / rate + song.tracks[i].nudgeMs / 1000); });
  return d;
}
function span() {
  if (aligning >= 0) return { a: Math.max(-1, playhead - 2), len: 4 };
  let d = Math.max(duration(), 8);
  if (rec) d = Math.max(d, rec.pos + 4);
  return { a: 0, len: d };
}

function fit(canvas) {
  const r = devicePixelRatio || 1;
  const w = canvas.clientWidth, h = canvas.clientHeight;
  if (canvas.width !== Math.round(w * r) || canvas.height !== Math.round(h * r)) {
    canvas.width = Math.round(w * r); canvas.height = Math.round(h * r);
  }
  const g = canvas.getContext('2d');
  g.setTransform(r, 0, 0, r, 0, 0);
  g.clearRect(0, 0, w, h);
  return { g, w, h };
}

function drawRuler() {
  const { g, w, h } = fit($('ruler'));
  const v = span();
  const x = (t) => (t - v.a) / v.len * w;
  if (loop.a !== null && loop.b !== null) {
    g.fillStyle = loop.on ? '#e0b24a55' : '#ffffff18';
    g.fillRect(x(loop.a), 0, x(loop.b) - x(loop.a), h);
  }
  const step = [0.5, 1, 2, 5, 10, 15, 30, 60, 120].find((s) => s / v.len * w >= 52) || 300;
  g.fillStyle = '#9a968d'; g.font = '11px system-ui';
  for (let t = Math.ceil(v.a / step) * step; t < v.a + v.len; t += step) {
    if (t < 0) continue;
    g.fillRect(x(t), h - 8, 1, 8);
    const label = step < 1 ? t.toFixed(1) : Math.floor(t / 60) + ':' + String(Math.round(t % 60)).padStart(2, '0');
    g.fillText(label, Math.min(x(t) + 3, w - 26), 12);
  }
  g.fillStyle = '#fff';
  const p = x(playhead);
  g.beginPath(); g.moveTo(p - 6, h - 9); g.lineTo(p + 6, h - 9); g.lineTo(p, h); g.fill();
}

function drawLane(i) {
  const lane = lanes[i];
  if (!lane) return;
  const { g, w, h } = fit(lane.canvas);
  const v = span();
  const data = takes[i];
  const nudge = song.tracks[i].nudgeMs / 1000;
  g.fillStyle = '#ffffff10';
  g.fillRect(0, h / 2, w, 1);
  if (loop.on && loop.a !== null) {
    g.fillStyle = '#e0b24a14';
    g.fillRect((loop.a - v.a) / v.len * w, 0, (loop.b - loop.a) / v.len * w, h);
  }
  if (rec && rec.index === i) {
    // what is being sung right now, drawn over the take it will replace
    g.fillStyle = COLORS[i];
    for (const p of rec.trace) {
      const bar = Math.max(1.5, Math.min(1, Math.pow(p.level, 0.7)) * (h - 4));
      g.fillRect((p.t - v.a) / v.len * w, (h - bar) / 2, 2, bar);
    }
    return;
  }
  if (!data) {
    g.fillStyle = '#9a968d'; g.font = '13px system-ui'; g.textAlign = 'center';
    g.fillText(i === selected ? 'Press the red button to record' : 'Empty', w / 2, h / 2 - 6);
    g.textAlign = 'left';
    return;
  }
  g.fillStyle = COLORS[i];
  for (let px = 0; px < w; px += 3) {
    const a = Math.floor((v.a + px / w * v.len - nudge) * rate);
    const b = Math.floor((v.a + (px + 3) / w * v.len - nudge) * rate);
    if (b <= 0 || a >= data.length) continue;
    let m = 0;
    const step = Math.max(1, Math.floor((b - a) / 64));
    for (let k = Math.max(0, a); k < b && k < data.length; k += step) m = Math.max(m, Math.abs(data[k]));
    const bar = Math.max(1.5, Math.min(1, Math.pow(m, 0.7)) * (h - 4));
    g.fillRect(px, (h - bar) / 2, 2, bar);
  }
}

function noteAt(i, t) {
  const p = takes[i] && pitches.get(takes[i]);
  if (!p) return 0;
  const k = Math.round((t - song.tracks[i].nudgeMs / 1000) / DSP.PITCH_HOP_S);
  return k >= 0 && k < p.length ? p[k] : 0;
}

// Piano-roll view: every voice's sung pitch on one grid, so you can see the chord.
function drawRoll() {
  const { g, w, h } = fit($('roll'));
  const v = span();
  const on = DSP.audible(song.tracks);
  let lo = 127, hi = 0;
  const scan = (m) => { if (m > 0) { lo = Math.min(lo, m); hi = Math.max(hi, m); } };
  takes.forEach((x) => { if (x && pitches.has(x)) pitches.get(x).forEach(scan); });
  if (rec) rec.trace.forEach((p) => scan(p.m));
  if (hi === 0) { lo = song.keyNote - 8; hi = song.keyNote + 8; }
  lo = Math.floor(lo) - 2; hi = Math.ceil(hi) + 2;
  while (hi - lo < 14) { lo--; hi++; }
  const left = 34;
  const x = (t) => left + (t - v.a) / v.len * (w - left);
  const y = (m) => h - (m - lo + 0.5) / (hi - lo + 1) * h;
  const row = h / (hi - lo + 1);
  g.font = '11px system-ui';
  for (let m = lo; m <= hi; m++) {
    const natural = [0, 2, 4, 5, 7, 9, 11].includes(((m % 12) + 12) % 12);
    if (natural) { g.fillStyle = '#ffffff08'; g.fillRect(left, y(m) - row / 2, w - left, row); }
    const isKey = (m - song.keyNote) % 12 === 0;
    if (isKey) { g.fillStyle = '#e0b24a22'; g.fillRect(left, y(m) - row / 2, w - left, row); }
    if (row >= 11 ? natural : m % 12 === 0) { g.fillStyle = isKey ? '#e0b24a' : '#9a968d'; g.fillText(DSP.noteName(m), 5, y(m) + 4); }
  }
  g.lineCap = g.lineJoin = 'round';
  const line = (points, color, width, alpha) => {
    g.strokeStyle = color; g.lineWidth = width; g.globalAlpha = alpha;
    g.beginPath();
    let last = null;
    for (const p of points) {
      if (!p.m) { last = null; continue; }
      if (last && Math.abs(p.m - last.m) < 1.5 && p.t - last.t < 0.12) g.lineTo(x(p.t), y(p.m));
      else { g.moveTo(x(p.t), y(p.m)); g.lineTo(x(p.t) + 0.1, y(p.m)); }
      last = p;
    }
    g.stroke(); g.globalAlpha = 1;
  };
  g.save(); g.beginPath(); g.rect(left, 0, w - left, h); g.clip();
  const order = takes.map((_, i) => i).sort((a, b) => (a === selected) - (b === selected));   // chosen voice on top
  for (const i of order) {
    const p = takes[i] && pitches.get(takes[i]);
    if (!p || (rec && rec.index === i)) continue;
    const nudge = song.tracks[i].nudgeMs / 1000;
    const points = Array.from(p, (m, k) => ({ m, t: k * DSP.PITCH_HOP_S + nudge }));
    line(points, COLORS[i], i === selected ? 5 : 3.5, on[i] ? 0.95 : 0.25);
  }
  if (rec) line(rec.trace, COLORS[rec.index], 6, 1);
  g.fillStyle = '#fff'; g.fillRect(x(playhead) - 1, 0, 2, h);
  g.restore();
}

function draw() {
  if (!song) return;
  drawRuler();
  if (view === 'waves') lanes.forEach((_, i) => drawLane(i));
  else drawRoll();
  movePlayheads();
}

function movePlayheads() {
  const v = span();
  const pct = (playhead - v.a) / v.len * 100;
  lanes.forEach((l) => { l.head.style.left = pct + '%'; l.head.hidden = pct < 0 || pct > 100; });
  $('curTime').textContent = fmt(playhead);
  $('durTime').textContent = fmt(duration());
  const chord = $('chord');
  const on = DSP.audible(song.tracks);
  const parts = [];
  song.tracks.forEach((t, i) => {
    const m = on[i] && !rec ? noteAt(i, playhead) : 0;
    if (m) parts.push({ m, i });
  });
  parts.sort((a, b) => a.m - b.m);
  const text = parts.map((p) => p.i + DSP.noteName(p.m)).join();
  if (chord.dataset.v !== text) {
    chord.dataset.v = text;
    chord.replaceChildren(...parts.map((p) => {
      const s = el('span', { textContent: pitchClass(p.m), title: song.tracks[p.i].name });
      s.style.color = COLORS[p.i];
      return s;
    }));
  }
}

// ---------- Rendering ----------
function render() {
  $('songName').textContent = song.name;
  document.documentElement.style.setProperty('--voice', COLORS[selected]);
  $('pipeNote').textContent = pitchClass(song.keyNote);
  $('tempoChip').textContent = `${song.bpm} bpm` + (song.countIn ? ' · count-in' : '') + (song.click ? ' · click' : '');
  $('tempoChip').classList.toggle('on', song.click);
  $('reverbChip').textContent = 'Reverb ' + Math.round(song.reverb * 100) + '%';
  $('speedChip').textContent = 'Speed ' + Math.round(speed * 100) + '%';
  $('speedChip').classList.toggle('on', speed !== 1);
  $('loopChip').textContent = loop.on ? `Loop ${fmt(loop.a)}–${fmt(loop.b)}` : 'Loop';
  $('loopChip').classList.toggle('on', loop.on);
  $('addVoice').hidden = song.tracks.length >= DSP.MAX_TRACKS;

  const on = DSP.audible(song.tracks);
  lanes = [];
  const rows = [], legend = [];
  song.tracks.forEach((t, i) => {
    const name = el('button', { className: 'laneName', onclick: () => { select(i); } },
      el('span', { textContent: t.name }), el('small', { textContent: takes[i] ? fmt(takes[i].length / rate) : '' }));
    const toggle = (cls, label, key, title) => {
      const b = el('button', { className: `tog ${cls}` + (t[key] ? ' on' : ''), textContent: label, title });
      b.setAttribute('aria-label', title + ' ' + t.name);
      b.setAttribute('aria-pressed', String(t[key]));
      b.disabled = !!rec;
      b.onclick = () => { t[key] = !t[key]; Engine.applyMix(song); save(); render(); };
      return b;
    };
    const more = el('button', { className: 'tog', innerHTML: `<i data-icon="more">${icon('more')}</i>`, onclick: () => { select(i); voiceSheet(i); } });
    more.setAttribute('aria-label', 'Settings for ' + t.name);
    more.disabled = !!rec;
    const canvas = el('canvas');
    const head = el('div', { className: 'head' });
    const row = el('div', { className: 'lane' + (i === selected ? ' sel' : '') + (on[i] ? '' : ' off') + (aligning === i ? ' aligning' : '') },
      el('div', { className: 'laneHead' }, name, toggle('mute', 'M', 'muted', 'Mute'), toggle('solo', 'S', 'solo', 'Solo'), more),
      el('div', { className: 'wave' }, canvas, head));
    row.style.setProperty('--voice', COLORS[i]);
    pointer(canvas, i);
    rows.push(row);
    lanes.push({ canvas, head });

    const key = el('button', { textContent: t.name, className: (i === selected ? 'sel' : '') + (on[i] ? '' : ' off'), onclick: () => (i === selected ? voiceSheet(i) : select(i)) });
    key.style.setProperty('--voice', COLORS[i]);
    legend.push(key);
  });
  $('lanes').replaceChildren(...rows);
  $('legend').replaceChildren(...legend);
  $('lanes').hidden = view !== 'waves';
  $('notes').hidden = view !== 'notes';
  $('wavesTab').classList.toggle('on', view === 'waves');
  $('notesTab').classList.toggle('on', view === 'notes');

  const banner = $('banner');
  banner.hidden = aligning < 0;
  if (aligning >= 0) {
    banner.replaceChildren(el('span', { textContent: `Drag ${song.tracks[aligning].name} to line it up: ${song.tracks[aligning].nudgeMs} ms` }),
      el('button', { textContent: 'Done', onclick: () => { aligning = -1; render(); } }));
  }
  renderTransport();
  draw();
}

function renderTransport() {
  const playing = Engine.position() !== null;
  $('playBtn').innerHTML = `<i data-icon="play">${icon(playing && !rec ? 'pause' : 'play')}</i>`;
  $('playBtn').setAttribute('aria-label', playing ? 'Pause' : 'Play');
  $('playBtn').disabled = $('startBtn').disabled = !!rec;
  const t = song.tracks[selected];
  const label = rec ? 'Stop' : `${takes[selected] ? 'Redo' : 'Record'} ${t.name}`;
  const from = !rec && playhead > 0.05 ? 'from ' + fmt(playhead) : '';
  const key = label + '|' + from;
  const box = $('recLabel');
  if (box.dataset.v === key) return;
  box.dataset.v = key;
  box.replaceChildren(...[el('em', { textContent: label }), from ? el('small', { textContent: from }) : null].filter(Boolean));
}

function select(i) {
  if (rec) return;
  selected = i;
  render();
}

// Tap a timeline to move there; in align mode, drag the voice instead.
function pointer(canvas, lane) {
  let drag = null;
  const timeAt = (e) => {
    const r = canvas.getBoundingClientRect();
    const left = canvas.id === 'roll' ? 34 : 0;
    const v = span();
    return v.a + Math.max(0, Math.min(1, (e.clientX - r.left - left) / (r.width - left))) * v.len;
  };
  canvas.onpointerdown = (e) => {
    if (rec) return;
    drag = { x: e.clientX, y: e.clientY, moved: false, nudge: lane === null ? 0 : song.tracks[lane].nudgeMs, width: canvas.clientWidth, len: span().len, align: lane !== null && aligning === lane };
    canvas.setPointerCapture(e.pointerId);
    if (canvas.id === 'ruler') seek(timeAt(e));
  };
  canvas.onpointermove = (e) => {
    if (!drag) return;
    if (Math.abs(e.clientX - drag.x) > 4) drag.moved = true;
    if (!drag.moved) return;
    if (drag.align) {
      song.tracks[lane].nudgeMs = Math.round(DSP.clamp(drag.nudge + (e.clientX - drag.x) / drag.width * drag.len * 1000, -10000, 600000));
      $('banner').firstChild.textContent = `Drag ${song.tracks[lane].name} to line it up: ${song.tracks[lane].nudgeMs} ms`;
      draw(); restart();
    } else if (Math.abs(e.clientX - drag.x) > Math.abs(e.clientY - drag.y)) seek(timeAt(e));
  };
  canvas.onpointerup = (e) => {
    if (!drag) return;
    const d = drag;
    drag = null;
    if (d.align) { if (d.moved) save(); return; }
    if (!d.moved) {
      if (lane !== null && lane !== selected) { select(lane); return; }
      if (canvas.id !== 'ruler') seek(timeAt(e));
    }
  };
  canvas.onpointercancel = () => { drag = null; };
}
pointer($('ruler'), null);
pointer($('roll'), null);

// ---------- Transport ----------
const looping = () => (loop.on ? { a: loop.a, b: loop.b } : null);

function startPlayback(from) {
  Engine.start(song, takes, { from, speed, loop: looping() });
}
function stopPlayback() {
  if (rec) return;
  clearTimeout(restartTimer);
  restartTimer = 0;
  const p = Engine.position();
  if (p !== null) playhead = p;
  Engine.stop();
}
// Re-creates playback after a change that cannot be applied live, at most a few times a second.
let restartTimer = 0;
function restart(at) {
  if (rec || Engine.position() === null) return;
  if (at !== undefined) restart.at = at;
  if (restartTimer) return;
  restartTimer = setTimeout(() => {
    restartTimer = 0;
    const p = Engine.position();
    if (p === null) return;
    startPlayback(restart.at !== undefined ? restart.at : p);
    restart.at = undefined;
  }, 140);
}
function seek(t) {
  playhead = DSP.clamp(t, 0, Math.max(duration(), 0));
  if (Engine.position() !== null) restart(playhead);
  renderTransport(); draw();
}
async function togglePlay() {
  if (rec || starting) return;
  if (Engine.position() !== null) { stopPlayback(); renderTransport(); draw(); return; }
  if (!takes.some(Boolean)) { toast('Record something first.'); return; }
  await Engine.ctx.resume();
  Engine.stopTone();
  if (playhead >= duration() - 0.05) playhead = 0;
  startPlayback(playhead);
  renderTransport();
}

// ---------- Recording ----------
let wakeLock = null;
const micMessage = (e) => (e.message === 'insecure'
  ? 'Recording needs https (or localhost) and a current browser.'
  : e.name === 'NotAllowedError' ? 'Allow microphone access, then try again.' : 'Could not open the microphone. Check Sound setup.');

async function toggleRecord() {
  if (starting) return;
  if (rec) { await finishRecording(); return; }
  starting = true;
  stopPlayback();
  Engine.stopTone();
  const index = selected;
  const from = playhead > 0.05 ? playhead : 0;
  try {
    const ctrl = await Engine.record(song, takes, index, from, () => finishRecording());
    rec = { ctrl, index, from, pos: from, trace: [], note: 0 };
  } catch (e) {
    console.error(e);
    toast(micMessage(e));
    return;
  } finally {
    starting = false;
  }
  aligning = -1;
  document.body.classList.add('recording');
  $('recPanel').hidden = false;
  $('recLyrics').textContent = song.lyrics;
  $('recLyrics').scrollTop = 0;
  render();
  scrollTo(0, 0);
  if (navigator.wakeLock) navigator.wakeLock.request('screen').then((l) => { wakeLock = l; }).catch(() => {});
}

function endRecordingScreen() {
  rec = null;
  document.body.classList.remove('recording');
  $('recPanel').hidden = true;
  if (wakeLock) { wakeLock.release().catch(() => {}); wakeLock = null; }
}

function discardRecording() {
  if (!rec || rec.stopping) return;
  const from = rec.from;
  rec.ctrl.cancel();
  endRecordingScreen();
  playhead = from;
  render();
  toast('Take discarded.');
}

async function finishRecording() {
  if (!rec || rec.stopping) return;
  rec.stopping = true;
  const { ctrl, index, from } = rec;
  const sung = await ctrl.finish();
  endRecordingScreen();
  playhead = from;
  if (sung.length < rate * 0.3) { render(); toast('That was too short, so nothing changed.'); return; }
  const wasEmpty = !takes[index];
  let data = sung, nudge = 0;
  if (from > 0) {
    // keep what came before (and after) the phrase that was just sung
    const old = takes[index] ? DSP.shift(takes[index], Math.round(song.tracks[index].nudgeMs / 1000 * rate)) : new Float32Array(0);
    data = DSP.splice(old, sung, Math.round(from * rate), rate);
  }
  try {
    await setTake(index, data, nudge);
  } catch (e) {
    console.error(e);
    toast('Could not store that take. Is this device out of space?');
    return;
  }
  const next = takes.findIndex((x) => !x);
  if (wasEmpty && next >= 0) select(next);
  toast(song.tracks[index].name + ' saved.', 'Undo', () => { selected = index; undoTake(index); });
}

addEventListener('visibilitychange', () => { if (document.hidden && rec) finishRecording(); });

// ---------- Frame loop ----------
let smooth = { midi: 0, miss: 0 };
function tick() {
  requestAnimationFrame(tick);
  if (!song) return;
  if (rec) {
    if (rec.stopping) return;
    const s = rec.ctrl.status();
    const live = rec.ctrl.live();
    rec.pos = s.pos;
    playhead = Math.max(0, s.pos);
    if (live.midi) { smooth.midi = live.midi; smooth.miss = 0; } else if (++smooth.miss > 12) smooth.midi = 0;
    // what is heard now was sung one delay ago
    const t = s.pos - rec.ctrl.syncSeconds;
    if (s.phase === 'sing' && t >= rec.from) rec.trace.push({ t, m: live.midi, level: live.level });
    $('recPhase').textContent = s.phase === 'count' ? `Count in… ${s.left}` : s.phase === 'ready' ? `Get ready… ${s.left}` : `● Recording ${song.tracks[rec.index].name}`;
    const m = smooth.midi;
    $('recNote').textContent = m ? pitchClass(m) : '–';
    $('centsDot').style.left = (m ? 50 + (m - Math.round(m)) * 100 : 50) + '%';
    $('centsDot').style.opacity = m ? 1 : 0.3;
    $('levelBar').style.width = Math.min(100, Math.pow(live.level, 0.5) * 100) + '%';
    $('levelBar').style.background = live.level > 0.97 ? 'var(--rec)' : live.level > 0.7 ? 'var(--warn)' : 'var(--go)';
    if (live.level > 0.98) rec.clipped = performance.now();
    $('levelNote').textContent = rec.clipped && performance.now() - rec.clipped < 1500 ? 'Too loud — back away from the mic a little.' : '';
    renderTransport(); draw();
    return;
  }
  const p = Engine.position();
  if (p === null || restartTimer) return;
  playhead = p;
  if (!loop.on && p >= duration()) {
    Engine.stop();
    playhead = 0;
  }
  renderTransport();
  if (view === 'notes' || aligning >= 0) draw();
  else { drawRuler(); movePlayheads(); }
}

// ---------- Sheets ----------
const sheet = $('sheet');
let onSheetClose = null;
function openSheet(title, ...content) {
  onSheetClose = null;
  $('sheetTitle').textContent = title;
  $('sheetBody').replaceChildren(...content.filter(Boolean));
  if (!sheet.open) sheet.showModal();
  sheet.scrollTop = 0;
}
const closeSheet = () => sheet.close();
sheet.addEventListener('close', () => {
  document.body.append($('toast'));
  if (onSheetClose) onSheetClose();
  onSheetClose = null;
});
$('sheetClose').onclick = closeSheet;
sheet.addEventListener('click', (e) => { if (e.target === sheet) closeSheet(); });

const button = (text, onclick, className = '') => el('button', { textContent: text, onclick, className });
const row = (...kids) => el('div', { className: 'btns' }, ...kids);
const heading = (text) => el('h3', { textContent: text });
const note = (text) => el('p', { textContent: text });

function slider(label, min, max, step, value, show, onInput) {
  const out = el('output', { textContent: show(value) });
  const input = el('input', { type: 'range', min, max, step });
  input.value = value;
  input.oninput = () => { const v = Number(input.value); out.textContent = show(v); onInput(v); };
  return el('label', { className: 'field' }, el('span', { className: 'lab' }, el('span', { textContent: label }), out), input);
}
function check(label, value, onChange) {
  const input = el('input', { type: 'checkbox', checked: value });
  input.onchange = () => onChange(input.checked);
  return el('label', { className: 'check' }, el('span', { textContent: label }), input);
}
function choice(options, value, onPick) {
  const buttons = options.map(([v, label]) => {
    const b = button(label, () => {
      buttons.forEach((x) => x.classList.toggle('on', x === b));
      onPick(v);
    }, v === value ? 'on' : '');
    return b;
  });
  return row(...buttons);
}

// A chromatic pitch pipe: thirteen keys round a circle, low note at the bottom left.
const PIPE_LOW = 60;   // C4 to C5
let pipeMode = 'hold';            // 'hold' sounds while a key is held down, 'keep' until tapped again
try {
  if (localStorage.getItem('vs.pipeMode') === 'keep') pipeMode = 'keep';
} catch (e) { /* private window */ }

// A clockwise arrow inside the keys: going round that way, the notes get higher.
function arrow() {
  const d = document.createElement('div');
  const r = 26.5, start = 118, end = 118 + 292;
  const at = (deg, out = 0) => [50 + (r + out) * Math.cos(deg * Math.PI / 180), 50 + (r + out) * Math.sin(deg * Math.PI / 180)];
  const e = end * Math.PI / 180;
  const tip = [at(end)[0] - 5.5 * Math.sin(e), at(end)[1] + 5.5 * Math.cos(e)];
  d.innerHTML = `<svg class="arrow" viewBox="0 0 100 100" aria-hidden="true"><path class="line" d="M${at(start)}A${r} ${r} 0 1 1 ${at(end)}"/><path d="M${tip}L${at(end, 3)}L${at(end, -3)}z"/></svg>`;
  return d.firstChild;
}

function pitchSheet() {
  const wheel = el('div', { className: 'wheel' });
  let sounding = -1;
  if (song.keyNote < PIPE_LOW || song.keyNote > PIPE_LOW + 12) song.keyNote = PIPE_LOW + (((song.keyNote % 12) + 12) % 12);
  const mark = () => {
    wheel.querySelectorAll('.key').forEach((k) => k.classList.toggle('on', +k.dataset.midi === sounding));
    wheel.querySelectorAll('.key').forEach((k) => k.classList.toggle('chosen', +k.dataset.midi === song.keyNote));
    const hub = wheel.querySelector('.hub');
    if (hub) {
      hub.querySelector('b').textContent = pitchClass(song.keyNote);
      hub.classList.toggle('sounding', sounding >= 0);
    }
  };
  const startNote = (m) => {
    if (pipeMode === 'keep' && sounding === m) { Engine.stopTone(); sounding = -1; mark(); return; }
    Engine.playTone(m, true);
    sounding = m;
    song.keyNote = m;
    mark();
    save(); render();
  };
  const endNote = () => {
    if (pipeMode !== 'hold' || sounding < 0) return;
    Engine.stopTone(); sounding = -1; mark();
  };
  const paint = () => {
    const low = PIPE_LOW;
    const middle = el('div', { className: 'hub' }, el('b', { textContent: pitchClass(song.keyNote) }),
      el('small', { textContent: pipeMode === 'hold' ? 'hold a key' : 'tap a key' }));
    wheel.replaceChildren(arrow(), middle, ...Array.from({ length: 13 }, (_, k) => {
      const m = low + k;
      // pointer events play the moment a finger lands; a click with no pointer is the keyboard
      const key = button(pitchClass(m), (e) => { if (e.detail === 0) { startNote(m); setTimeout(endNote, 1500); } }, 'key');
      key.dataset.midi = m;
      const a = Math.PI / 2 + (k + 0.5) * 2 * Math.PI / 13;
      key.style.left = 50 + 41 * Math.cos(a) + '%';
      key.style.top = 50 + 41 * Math.sin(a) + '%';
      key.setAttribute('aria-label', DSP.noteName(m));
      return key;
    }));
    mark();
  };
  const keyAt = (e) => {
    const t = document.elementFromPoint(e.clientX, e.clientY);
    return t && t.closest ? t.closest('.key') : null;
  };
  let held = null;
  wheel.onpointerdown = (e) => {
    const k = keyAt(e);
    if (!k) return;
    e.preventDefault();
    try { wheel.setPointerCapture(e.pointerId); } catch (err) { /* old browsers */ }
    held = k;
    startNote(+k.dataset.midi);
  };
  wheel.onpointermove = (e) => {
    if (!held) return;
    const k = keyAt(e);
    if (k && k !== held) { held = k; startNote(+k.dataset.midi); }
  };
  wheel.onpointerup = wheel.onpointercancel = () => { held = null; endNote(); };
  paint();
  openSheet('Pitch pipe', wheel,
    choice([['hold', 'Play while I hold'], ['keep', 'Keep sounding']], pipeMode, (v) => {
      pipeMode = v;
      try { localStorage.setItem('vs.pipeMode', v); } catch (e) { /* private window */ }
      Engine.stopTone(); sounding = -1; paint();
    }),
    row(button('Stop the note', () => { Engine.stopTone(); sounding = -1; mark(); })),
    note('The chosen note is marked in the Notes view. A web page cannot see your phone\'s volume, so turn it up before you play.'));
  onSheetClose = () => { Engine.stopTone(); };
}

function tempoSheet() {
  const set = () => { save(); render(); restart(); };
  const tempo = slider('Tempo', 40, 220, 1, song.bpm, (v) => v + ' bpm', (v) => { song.bpm = v; set(); });
  let taps = [];
  const tap = button('Tap the beat', () => {
    const now = performance.now();
    taps = taps.filter((t) => now - t < 3000).concat(now).slice(-6);
    if (taps.length < 3) return;
    song.bpm = Math.round(DSP.clamp(60000 * (taps.length - 1) / (now - taps[0]), 40, 220));
    tempo.querySelector('input').value = song.bpm;
    tempo.querySelector('output').textContent = song.bpm + ' bpm';
    set();
  });
  openSheet('Tempo', tempo, row(tap),
    heading('Beats in a bar'), choice([[2, '2'], [3, '3'], [4, '4'], [6, '6']], song.beats, (v) => { song.beats = v; set(); }),
    check('Count me in before recording', song.countIn, (v) => { song.countIn = v; set(); }),
    check('Metronome while playing and recording', song.click, (v) => { song.click = v; set(); }),
    note('The metronome is only in your ears. It is never part of the export.'));
}

function reverbSheet() {
  openSheet('Reverb', slider('Room', 0, 100, 1, Math.round(song.reverb * 100), (v) => v + '%', (v) => {
    song.reverb = v / 100; Engine.applyMix(song); save(); render();
  }), note('Adds the sound of a hall to the whole mix, in playback and in exports.'));
}

function speedSheet() {
  openSheet('Practice speed', choice([0.5, 0.6, 0.7, 0.8, 0.9, 1].map((v) => [v, Math.round(v * 100) + '%']), speed, (v) => {
    const p = Engine.position();
    speed = v; render();
    if (p !== null) restart(p);
  }), note('Slows playback without changing the pitch. Recording and export always use full speed.'));
}

function loopSheet() {
  const apply = () => {
    const p = Engine.position();
    render(); loopSheet();
    if (p !== null) restart(p);
  };
  const set = (edge) => {
    loop[edge] = playhead;
    const other = edge === 'a' ? 'b' : 'a';
    if (loop[other] === null) loop[other] = edge === 'a' ? duration() : 0;
    if (loop.b - loop.a < 0.5) { loop[other] = edge === 'a' ? Math.max(duration(), playhead + 2) : 0; }
    loop.on = loop.b - loop.a >= 0.5;
    apply();
  };
  openSheet('Loop a section',
    note('Move the playhead to a spot, then mark it. Playback repeats between the two marks.'),
    el('div', { className: 'big', textContent: loop.a === null ? 'No loop yet' : `${fmt(loop.a)} – ${fmt(loop.b)}` }),
    row(button(`Start here (${fmt(playhead)})`, () => set('a')), button(`End here (${fmt(playhead)})`, () => set('b'))),
    loop.a === null ? null : row(
      button(loop.on ? 'Turn loop off' : 'Turn loop on', () => { loop.on = !loop.on; apply(); }, loop.on ? 'on' : ''),
      button('Clear', () => { loop = { a: null, b: null, on: false }; apply(); })));
}

function lyricsSheet() {
  const area = el('textarea', { value: song.lyrics, placeholder: 'Words, breaths, reminders. Shown while you record.' });
  area.oninput = () => { song.lyrics = area.value; save(); };
  openSheet('Lyrics and notes', area);
}

async function setupSheet() {
  if (rec) return;
  stopPlayback(); renderTransport();
  let devices = [];
  const list = async () => {
    try { devices = await navigator.mediaDevices.enumerateDevices(); } catch (e) { devices = []; }
  };
  await list();
  const picker = (kind, current, onPick) => {
    const s = el('select');
    s.append(el('option', { value: '', textContent: 'Default' }));
    devices.filter((d) => d.kind === kind && d.deviceId && d.deviceId !== 'default').forEach((d, n) => {
      s.append(el('option', { value: d.deviceId, textContent: d.label || (kind === 'audioinput' ? 'Microphone ' : 'Output ') + (n + 1) }));
    });
    s.value = [...s.options].some((o) => o.value === current) ? current : '';
    s.onchange = async () => { await onPick(s.value); setupSheet(); };
    return s;
  };
  const named = devices.some((d) => d.kind === 'audioinput' && d.label);
  const cur = Engine.devices();
  const measure = button('Measure with clicks', async () => {
    measure.disabled = true;
    measure.textContent = 'Listening…';
    try {
      const ms = await Engine.calibrate();
      await setupSheet();
      toast(ms === null ? 'Could not hear the clicks. Turn the volume up and hold an earbud to the mic.' : `Measured ${ms} ms. Takes will line up using this.`);
    } catch (e) {
      console.error(e);
      toast(micMessage(e));
      measure.disabled = false; measure.textContent = 'Measure with clicks';
    }
  }, 'primary');
  openSheet('Sound setup',
    heading('Microphone'),
    picker('audioinput', cur.mic, (v) => Engine.setDevices(v, Engine.devices().out)),
    named ? null : row(button('Allow the microphone to see its name', async () => {
      try { (await navigator.mediaDevices.getUserMedia({ audio: true })).getTracks().forEach((t) => t.stop()); setupSheet(); } catch (e) { toast(micMessage(e)); }
    })),
    Engine.ctx.setSinkId ? heading('Play through') : null,
    Engine.ctx.setSinkId ? picker('audiooutput', cur.out, (v) => Engine.setDevices(Engine.devices().mic, v)) : null,
    heading('Sync: lining your recording up with the playback'),
    note('Hold an earbud right against the mic, set the volume high, then measure. Do it again if you change earbuds.'),
    row(measure),
    slider(Engine.isMeasured() ? 'Delay (set)' : 'Delay (estimated)', 0, 900, 1, DSP.clamp(Engine.syncMs(), 0, 900), (v) => v + ' ms', (v) => Engine.setSync(v)),
    row(button('Back to the estimate', () => { Engine.setSync(null); setupSheet(); })),
    note('If new takes sound late, raise the delay; if early, lower it. Bluetooth mics sound thin, so compare a short test.'));
}

function voiceSheet(i) {
  if (rec) return;
  const t = song.tracks[i];
  document.documentElement.style.setProperty('--voice', COLORS[i]);
  const name = el('input', { type: 'text', value: t.name, maxLength: 30 });
  name.setAttribute('aria-label', 'Track name');
  name.onchange = () => { t.name = name.value.trim() || t.name; save(); render(); };
  const live = () => { Engine.applyMix(song); save(); render(); };
  const slow = () => { save(); draw(); restart(); };
  const nudgeOut = el('div', { className: 'big', textContent: t.nudgeMs + ' ms' });
  const nudge = (d) => {
    t.nudgeMs = d === null ? 0 : DSP.clamp(t.nudgeMs + d, -10000, 600000);
    nudgeOut.textContent = t.nudgeMs + ' ms';
    slow();
  };
  const db = (v) => (v > 0 ? '+' : '') + v + ' dB';
  openSheet(t.name, name,
    slider('Volume', 0, 150, 1, Math.round(t.volume * 100), (v) => v + '%', (v) => { t.volume = v / 100; live(); }),
    slider('Left / right', -100, 100, 5, Math.round(t.pan * 100), (v) => (v === 0 ? 'Centre' : v < 0 ? `Left ${-v}` : `Right ${v}`), (v) => { t.pan = v / 100; live(); }),
    heading('Timing (minus is earlier, plus is later)'), nudgeOut,
    row(button('−10', () => nudge(-10)), button('−1', () => nudge(-1)), button('+1', () => nudge(1)), button('+10', () => nudge(10)), button('Reset', () => nudge(null))),
    takes[i] ? row(button('Line up by dragging', () => { aligning = i; view = 'waves'; closeSheet(); render(); })) : null,
    heading('Clean up and tone'),
    check('Cut low rumble', t.lowCut, (v) => { t.lowCut = v; slow(); }),
    check('Hush the gaps (noise gate)', t.gate, (v) => { t.gate = v; slow(); }),
    slider('Bass', -12, 12, 1, t.bassDb, db, (v) => { t.bassDb = v; slow(); }),
    slider('Treble', -12, 12, 1, t.trebleDb, db, (v) => { t.trebleDb = v; slow(); }),
    heading('Take'),
    row(
      button('Import audio', () => { importInto = i; $('audioInput').click(); }),
      t.prev ? button('Undo last change', async () => { await undoTake(i); voiceSheet(i); }) : null,
      takes[i] ? button('Download', () => exportVoice(i)) : null,
      takes[i] ? button('Delete take', async () => { await setTake(i, null, 0); closeSheet(); toast('Take deleted.', 'Undo', () => undoTake(i)); }, 'danger') : null),
    song.tracks.length > 1 ? row(button('Remove this track', () => removeVoice(i), 'danger')) : null);
}

async function removeVoice(i) {
  const t = song.tracks[i];
  if ((t.file || (t.prev && t.prev.file)) && !confirm(`Remove ${t.name} and its recording? This cannot be undone.`)) return;
  stopPlayback();
  for (const f of [t.file, t.prev && t.prev.file]) if (f) await Store.deleteTake(song.id, f);
  song.tracks.splice(i, 1);
  takes.splice(i, 1);
  selected = Math.min(selected, song.tracks.length - 1);
  aligning = -1;
  save(); closeSheet(); render();
}

$('addVoice').onclick = () => {
  if (song.tracks.length >= DSP.MAX_TRACKS || rec) return;
  stopPlayback();
  const used = song.tracks.map((t) => t.name);
  let n = song.tracks.length + 1;
  while (used.includes('Track ' + n)) n++;
  song.tracks.push(DSP.newTrack('Track ' + n));
  takes.push(null);
  selected = song.tracks.length - 1;
  save(); render();
};

// ---------- Import audio ----------
let importInto = 0;
$('audioInput').onchange = async (e) => {
  const file = e.target.files[0];
  e.target.value = '';
  if (!file) return;
  const i = importInto;
  let buf;
  try { buf = await Engine.ctx.decodeAudioData(await file.arrayBuffer()); } catch (err) { toast('That file could not be read as audio.'); return; }
  if (buf.duration > 600) { toast('Please use audio shorter than 10 minutes.'); return; }
  const use = async (pick) => {
    const data = new Float32Array(buf.length);
    const from = pick === 'both' ? Array.from({ length: buf.numberOfChannels }, (_, c) => c) : [pick];
    for (const c of from) {
      const src = buf.getChannelData(c);
      for (let k = 0; k < data.length; k++) data[k] += src[k] / from.length;
    }
    await setTake(i, data, 0);
    closeSheet();
    toast(`Imported into ${song.tracks[i].name}.`, 'Undo', () => undoTake(i));
  };
  if (buf.numberOfChannels < 2) { await use(0); return; }
  openSheet('Which side?', note('Learning tracks often put one part on one side. Choose what to keep.'),
    row(button('Left only', () => use(0)), button('Right only', () => use(1)), button('Both', () => use('both'), 'primary')));
};

// ---------- Export ----------
const fileSafe = (s) => s.replace(/[^\p{L}\p{N} _-]+/gu, '').trim().slice(0, 60) || 'song';

function download(data, name, type) {
  const url = URL.createObjectURL(new Blob([data], { type }));
  const a = el('a', { href: url, download: name });
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 10000);
  toast('Saved ' + name);
}

function renderMix(kind, mine) {
  const on = DSP.audible(song.tracks);
  const learn = kind === 'mix' ? null : DSP.learningParts(song.tracks.length, mine, kind);
  const parts = [];
  song.tracks.forEach((t, i) => {
    const gain = learn ? t.volume * learn[i].gain : on[i] ? t.volume : 0;
    if (!takes[i] || gain <= 0) return;
    parts.push({ data: DSP.applyEffects(takes[i], rate, t), gain, pan: learn ? learn[i].pan : t.pan, offset: Math.round(t.nudgeMs / 1000 * rate) });
  });
  return parts.length ? DSP.mixdown(parts, rate, song.reverb) : null;
}

// The MP3 encoder is only fetched the first time it is needed.
let lameReady = null;
function loadLame() {
  if (!lameReady) {
    lameReady = new Promise((resolve, reject) => {
      const s = el('script', { src: 'vendor/lame.min.js' });
      s.onload = () => resolve(window.lamejs);
      s.onerror = () => { lameReady = null; s.remove(); reject(new Error('no encoder')); };
      document.body.append(s);
    });
  }
  return lameReady;
}

let format = 'mp3';
const MIME = { mp3: 'audio/mpeg', wav: 'audio/wav' };
const encodeAudio = async (channels) => (format === 'wav' ? DSP.encodeWav(channels, rate)
  : DSP.encodeMp3(await loadLame(), channels, rate, 192, () => new Promise((r) => setTimeout(r, 0))));

const voiceAudio = (i) => DSP.shift(DSP.applyEffects(takes[i], rate, song.tracks[i]), Math.round(song.tracks[i].nudgeMs / 1000 * rate));

async function exportVoice(i) {
  toast('Preparing…');
  try {
    const data = await encodeAudio([voiceAudio(i)]);
    download(data, `${fileSafe(song.name)} - ${fileSafe(song.tracks[i].name)}.${format}`, MIME[format]);
  } catch (e) { console.error(e); toast('Could not export that track.'); }
}

function exportSheet() {
  if (rec) return;
  if (!takes.some(Boolean)) { toast('Record something first.'); return; }
  let kind = 'mix', mine = selected;
  const who = el('select');
  who.setAttribute('aria-label', 'Which part is yours');
  song.tracks.forEach((t, i) => who.append(el('option', { value: i, textContent: 'My part: ' + t.name })));
  who.value = mine;
  who.onchange = () => { mine = Number(who.value); };
  who.hidden = true;
  const make = async () => {
    if (kind === 'stems') {
      const files = [];
      for (let i = 0; i < song.tracks.length; i++) {
        if (takes[i]) files.push({ name: `${i + 1} ${fileSafe(song.tracks[i].name)}.${format}`, data: await encodeAudio([voiceAudio(i)]) });
      }
      return { data: DSP.zip(files), name: `${fileSafe(song.name)} - tracks.zip`, type: 'application/zip' };
    }
    const m = renderMix(kind, mine);
    if (!m) return null;
    const part = fileSafe(song.tracks[mine].name);
    const label = { mix: '', split: ` - ${part} left`, loud: ` - ${part} louder`, without: ` - without ${part}` }[kind];
    return { data: await encodeAudio([m.left, m.right]), name: `${fileSafe(song.name)}${label}.${format}`, type: MIME[format] };
  };
  // Sharing needs a fresh tap after the file is ready, so it is offered as a second step.
  const run = async (share) => {
    toast('Preparing…');
    await new Promise((r) => setTimeout(r, 30));
    let out;
    try { out = await make(); } catch (e) { console.error(e); toast('Could not make that file.'); return; }
    if (!out) { toast('Nothing audible to export. Check mute and solo.'); return; }
    if (!share) { download(out.data, out.name, out.type); return; }
    const files = [new File([out.data], out.name, { type: out.type })];
    if (!navigator.canShare || !navigator.canShare({ files })) { download(out.data, out.name, out.type); return; }
    toast(out.name + ' is ready.', 'Share it', () => {
      navigator.share({ files, title: song.name }).catch((e) => { if (e.name !== 'AbortError') download(out.data, out.name, out.type); });
    });
  };
  openSheet('Export',
    choice([['mix', 'Full mix'], ['split', 'My part left'], ['loud', 'My part louder'], ['without', 'Without my part'], ['stems', 'Each track']], kind, (v) => {
      kind = v; who.hidden = v === 'mix' || v === 'stems';
    }),
    who,
    heading('Format'),
    choice([['mp3', 'MP3'], ['wav', 'WAV (lossless)']], format, (v) => { format = v; }),
    note('The full mix follows your volume, pan, mute, solo and reverb. The “my part” choices make practice tracks for learning a part.'),
    row(button('Download', () => run(false), 'primary'), navigator.share ? button('Share', () => run(true)) : null));
}

// ---------- Song files and the song list ----------
async function saveSongFile() {
  await flush();
  const meta = DSP.normalizeSong(song);
  const files = [];
  meta.tracks.forEach((t, i) => {
    t.prev = null;
    t.file = takes[i] ? `voice${i}.wav` : null;
    if (takes[i]) files.push({ name: t.file, data: DSP.encodeWav([takes[i]], rate) });
  });
  files.unshift({ name: 'song.json', data: new TextEncoder().encode(JSON.stringify(meta, null, 1)) });
  download(DSP.zip(files), fileSafe(song.name) + '.voicestudio.zip', 'application/zip');
}

async function inflate(raw) {
  const stream = new Blob([raw]).stream().pipeThrough(new DecompressionStream('deflate-raw'));
  return new Uint8Array(await new Response(stream).arrayBuffer());
}

$('songInput').onchange = async (e) => {
  const file = e.target.files[0];
  e.target.value = '';
  if (!file) return;
  try {
    const entries = await DSP.unzip(new Uint8Array(await file.arrayBuffer()), inflate);
    if (!entries['song.json']) throw new Error('no song.json');
    const meta = DSP.normalizeSong(JSON.parse(new TextDecoder().decode(entries['song.json'])));
    meta.id = newId();
    meta.updated = Date.now();
    for (const t of meta.tracks) {
      t.prev = null;
      if (!t.file || !entries[t.file]) { t.file = null; continue; }
      const wav = DSP.decodeWav(entries[t.file]);
      await Store.putTake(meta.id, t.file, wav.rate, DSP.toInt16(wav.channels[0]));
    }
    await Store.putSong(meta);
    await openSong(meta);
    closeSheet();
    toast('Opened ' + meta.name);
  } catch (err) {
    console.error(err);
    toast('That is not a Voice Recorder song file.');
  }
};

async function songsSheet() {
  if (rec) return;
  await flush();
  const all = await Store.listSongs();
  const name = el('input', { type: 'text', value: song.name, maxLength: 80 });
  name.setAttribute('aria-label', 'Song name');
  name.onchange = async () => { song.name = name.value.trim() || song.name; save(); await flush(); render(); songsSheet(); };
  openSheet('Songs',
    heading('This song’s name'), name,
    row(button('New song', async () => { await newSong(); closeSheet(); }, 'primary'), button('Open song file', () => $('songInput').click()), button('Save song file', saveSongFile)),
    heading('On this device'),
    ...all.map((s) => el('div', { className: 'songRow' },
      button(s.name, async () => { if (s.id !== song.id) await openSong(s); closeSheet(); }, s.id === song.id ? 'on' : ''),
      button('Delete', async () => {
        if (!confirm(`Delete “${s.name}” and its recordings? This cannot be undone.`)) return;
        const current = s.id === song.id;
        if (current) { stopPlayback(); clearTimeout(saveTimer); song = null; }
        await Store.deleteSong(s);
        if (current) {
          const rest = await Store.listSongs();
          if (rest.length) await openSong(rest[0]); else await newSong();
        }
        songsSheet();
      }, 'danger'))),
    note('Songs stay in this browser. A song file moves a song to another device, including the Android app.'));
}

function helpSheet() {
  openSheet('How it works',
    note('1. Put on earbuds. Get your starting note from the pitch pipe.'),
    note('2. Choose a track and press the red button. Record, then press Stop. Your next track plays over the ones you have.'),
    note('3. Move the playhead and press the red button to redo just one section.'),
    note('4. Balance the tracks with M, S and ⋯, then Export.'),
    note('If tracks drift apart, open Sound setup and measure the delay once.'),
    note('Nothing leaves your device. There are no accounts.'),
    note('MP3 export uses the LAME encoder through lamejs (lame.sourceforge.net), under the LGPL.'));
}

function menuSheet() {
  openSheet('Menu',
    row(button('Songs', songsSheet), button('Sound setup', setupSheet), button('How it works', helpSheet)),
    row(button('New song', async () => { await newSong(); closeSheet(); }), button('Save song file', saveSongFile), button('Open song file', () => $('songInput').click())));
}

// ---------- Wiring ----------
$('songBtn').onclick = songsSheet;
$('exportBtn').onclick = exportSheet;
$('menuBtn').onclick = menuSheet;
$('pipeBtn').onclick = pitchSheet;
$('newBtn').onclick = startNewSong;
$('tempoChip').onclick = tempoSheet;
$('reverbChip').onclick = reverbSheet;
$('speedChip').onclick = speedSheet;
$('loopChip').onclick = loopSheet;
$('lyricsChip').onclick = lyricsSheet;
$('syncChip').onclick = setupSheet;
$('playBtn').onclick = togglePlay;
$('startBtn').onclick = () => seek(0);
$('recBtn').onclick = toggleRecord;
$('discardBtn').onclick = discardRecording;
$('wavesTab').onclick = () => { view = 'waves'; render(); };
$('notesTab').onclick = () => { view = 'notes'; aligning = -1; render(); };
addEventListener('resize', draw);

addEventListener('keydown', (e) => {
  if (sheet.open || e.ctrlKey || e.metaKey || e.altKey || /INPUT|SELECT|TEXTAREA/.test(e.target.tagName)) return;
  const key = e.key.toLowerCase();
  if (key === ' ') { e.preventDefault(); rec ? finishRecording() : togglePlay(); }
  else if (key === 'r') toggleRecord();
  else if (key === 'escape') discardRecording();
  else if (rec) return;
  else if (key === 'arrowleft') seek(playhead - (e.shiftKey ? 10 : 2));
  else if (key === 'arrowright') seek(playhead + (e.shiftKey ? 10 : 2));
  else if (key >= '1' && key <= '8' && Number(key) <= song.tracks.length) select(Number(key) - 1);
});

(async function boot() {
  const stored = await Store.open();
  const all = await Store.listSongs();
  let last = null;
  try { last = localStorage.getItem('vs.song'); } catch (e) { /* private window */ }
  const pick = all.find((s) => s.id === last) || all[0];
  if (pick) await openSong(pick); else await newSong();
  if (!stored) toast('This browser is blocking storage, so songs will be lost when you close the page.');
  requestAnimationFrame(tick);
  if ('serviceWorker' in navigator && location.protocol.startsWith('http')) navigator.serviceWorker.register('sw.js').catch(() => {});
})();
