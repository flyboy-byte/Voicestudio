// Web Audio: playback, recording, sync, pitch pipe. Knows nothing about the page.
const Engine = (() => {
  const ctx = new (window.AudioContext || window.webkitAudioContext)({ latencyHint: 'interactive' });
  const rate = ctx.sampleRate;
  const MAX_SECONDS = 600;

  // ---------- Output chain ----------
  const bus = ctx.createGain();
  bus.gain.value = DSP.MASTER;
  const clip = ctx.createWaveShaper();
  clip.curve = Float32Array.from({ length: 4097 }, (_, i) => DSP.softClip(i / 2048 - 1));
  bus.connect(clip).connect(ctx.destination);
  const wet = ctx.createGain();
  wet.connect(bus);
  let convolver = null;
  function room() {
    if (!convolver) {
      convolver = ctx.createConvolver();
      convolver.normalize = false;
      const ir = DSP.reverbImpulse(rate);
      const buf = ctx.createBuffer(2, ir[0].length, rate);
      ir.forEach((d, c) => buf.copyToChannel(d, c));
      convolver.buffer = buf;
      convolver.connect(wet);
    }
    return convolver;
  }

  let channels = [];     // one { gain, pan } per voice
  function channel(i) {
    while (channels.length <= i) {
      const gain = ctx.createGain(), pan = ctx.createStereoPanner();
      gain.connect(pan).connect(bus);
      gain.connect(room());
      channels.push({ gain, pan });
    }
    return channels[i];
  }

  // Volume, mute, solo, pan and reverb change live.
  function applyMix(song) {
    const on = DSP.audible(song.tracks);
    song.tracks.forEach((t, i) => {
      const c = channel(i);
      c.gain.gain.setTargetAtTime(on[i] ? t.volume : 0, ctx.currentTime, 0.015);
      c.pan.pan.setTargetAtTime(t.pan, ctx.currentTime, 0.015);
    });
    wet.gain.setTargetAtTime(song.reverb * DSP.REVERB_WET, ctx.currentTime, 0.015);
  }

  // ---------- Prepared audio (effects + speed), cached per take ----------
  const cache = new WeakMap();
  function prepared(raw, t, speed) {
    const fxKey = [t.lowCut, t.gate, t.bassDb, t.trebleDb].join();
    let c = cache.get(raw);
    if (!c || c.fxKey !== fxKey) { c = { fxKey, fx: DSP.applyEffects(raw, rate, t), speeds: new Map() }; cache.set(raw, c); }
    if (!c.speeds.has(speed)) c.speeds.set(speed, DSP.timeStretch(c.fx, speed, rate));
    return c.speeds.get(speed);
  }

  // ---------- Playback ----------
  let sources = [];
  let play = null;   // { startedAt, from, speed, loop }

  function source(data, dest, when, offset, loop) {
    const buf = ctx.createBuffer(1, Math.max(1, data.length), rate);
    buf.copyToChannel(data, 0);
    const s = ctx.createBufferSource();
    s.buffer = buf; s.loop = !!loop; s.connect(dest);
    s.start(when, offset);
    sources.push(s);
    return s;
  }

  function stop() {
    sources.forEach((s) => { try { s.stop(); } catch (e) { /* already stopped */ } s.disconnect(); });
    sources = [];
    play = null;
  }

  // takes[i] is the raw audio of voice i, or null.
  function start(song, takes, { from = 0, speed = 1, loop = null, exclude = -1, when = null } = {}) {
    stop();
    applyMix(song);
    if (loop && (from < loop.a || from >= loop.b)) from = loop.a;
    const items = [];
    song.tracks.forEach((t, i) => {
      if (takes[i] && i !== exclude) items.push({ i, data: prepared(takes[i], t, speed), nudge: t.nudgeMs / 1000 });
    });
    const clicks = song.click ? DSP.clickBar(rate, song.bpm * speed, song.beats) : null;
    // read the clock after the slow preparation above
    const at = when === null ? ctx.currentTime + 0.08 : when;
    if (loop) {
      const length = Math.max(1, Math.round((loop.b - loop.a) / speed * rate));
      for (const it of items) {
        const seg = new Float32Array(length);
        const skip = Math.round((loop.a - it.nudge) / speed * rate);
        for (let k = Math.max(0, -skip); k < length && k + skip < it.data.length; k++) seg[k] = it.data[k + skip];
        source(seg, channel(it.i).gain, at, (from - loop.a) / speed, true);
      }
      if (clicks) {
        const seg = new Float32Array(length);
        const skip = Math.round(loop.a / speed * rate);
        for (let k = 0; k < length; k++) seg[k] = clicks[(k + skip) % clicks.length];
        source(seg, ctx.destination, at, (from - loop.a) / speed, true);
      }
    } else {
      for (const it of items) {
        const into = (from - it.nudge) / speed;
        if (into >= it.data.length / rate) continue;
        source(it.data, channel(it.i).gain, at + Math.max(0, -into), Math.max(0, into));
      }
      if (clicks) source(clicks, ctx.destination, at, (from / speed) % (clicks.length / rate), true);
    }
    play = { startedAt: at, from, speed, loop };
  }

  function position() {
    if (!play) return null;
    const p = play.from + Math.max(0, ctx.currentTime - play.startedAt) * play.speed;
    const l = play.loop;
    return l ? l.a + ((p - l.a) % (l.b - l.a)) : p;
  }

  // ---------- Devices and sync ----------
  let micId = '', outId = '';
  const syncKey = () => 'vs.sync.' + micId + '|' + outId;
  const read = (k) => { try { return localStorage.getItem(k); } catch (e) { return null; } };
  const write = (k, v) => { try { v === null ? localStorage.removeItem(k) : localStorage.setItem(k, v); } catch (e) { /* private window */ } };
  micId = read('vs.mic') || '';
  outId = read('vs.out') || '';
  let inputLatency = 0.01;
  let syncOverride = read(syncKey());

  const estimateMs = () => Math.round(((ctx.outputLatency || 0) + (ctx.baseLatency || 0) + inputLatency) * 1000);
  const syncMs = () => (syncOverride === null ? estimateMs() : Number(syncOverride));
  function setSync(ms) {
    syncOverride = ms === null ? null : String(Math.round(ms));
    write(syncKey(), syncOverride);
  }

  async function setDevices(mic, out) {
    micId = mic; outId = out;
    write('vs.mic', mic || null); write('vs.out', out || null);
    syncOverride = read(syncKey());
    await applyOutput();
  }
  async function applyOutput() {
    if (!ctx.setSinkId) return;
    try { await ctx.setSinkId(outId); } catch (e) { /* the default output is used */ }
  }

  // ---------- Microphone capture ----------
  const WORKLET = `
    class Capture extends AudioWorkletProcessor {
      constructor() { super(); this.buf = new Float32Array(1024); this.n = 0; this.at = 0; }
      process(inputs) {
        const c = inputs[0] && inputs[0][0];
        if (!c) return true;
        if (this.n === 0) this.at = currentFrame;
        this.buf.set(c, this.n); this.n += c.length;
        if (this.n >= this.buf.length) { this.port.postMessage({ frame: this.at, data: this.buf.slice(0, this.n) }); this.n = 0; }
        return true;
      }
    }
    registerProcessor('vs-capture', Capture);`;
  let workletReady = null;

  async function openMic(onBlock) {
    if (!navigator.mediaDevices || !ctx.audioWorklet) throw new Error('insecure');
    if (!workletReady) {
      const url = URL.createObjectURL(new Blob([WORKLET], { type: 'text/javascript' }));
      workletReady = ctx.audioWorklet.addModule(url).catch((e) => { workletReady = null; throw e; });
    }
    await workletReady;
    const audio = { echoCancellation: false, noiseSuppression: false, autoGainControl: false, channelCount: 1 };
    let stream;
    try {
      stream = await navigator.mediaDevices.getUserMedia({ audio: micId ? { ...audio, deviceId: { exact: micId } } : audio });
    } catch (e) {
      if (!micId || e.name === 'NotAllowedError') throw e;
      stream = await navigator.mediaDevices.getUserMedia({ audio });   // saved mic is gone
    }
    const settings = stream.getAudioTracks()[0].getSettings();
    if (settings.latency) inputLatency = settings.latency;
    const src = ctx.createMediaStreamSource(stream);
    const node = new AudioWorkletNode(ctx, 'vs-capture');
    const sink = ctx.createGain();
    sink.gain.value = 0;
    src.connect(node).connect(sink).connect(ctx.destination);
    node.port.onmessage = (e) => onBlock(e.data.frame, e.data.data);
    return () => {
      node.port.onmessage = null;
      src.disconnect(); node.disconnect(); sink.disconnect();
      stream.getTracks().forEach((t) => t.stop());
    };
  }

  // Collects capture blocks from a given audio-clock frame onwards.
  function collector(first) {
    const blocks = [];
    let length = 0;
    return {
      add(frame, data) {
        let at = frame - first;
        if (at + data.length <= 0) return;
        if (at < 0) { data = data.subarray(-at); at = 0; }
        blocks.push({ at, data });
        length = Math.max(length, at + data.length);
      },
      get length() { return length; },
      join() {
        const out = new Float32Array(length);
        for (const b of blocks) out.set(b.data, b.at);
        return out;
      },
    };
  }

  // ---------- Recording ----------
  // Starts a take of voice `index` at song position `from`. Resolves to a controller.
  async function record(song, takes, index, from, onLimit) {
    await ctx.resume();
    await applyOutput();
    const recent = new Float32Array(4096);
    let level = 0, got = null, done = false;
    const close = await openMic((frame, data) => {
      recent.copyWithin(0, data.length);
      recent.set(data, recent.length - data.length);
      let peak = 0;
      for (let i = 0; i < data.length; i++) peak = Math.max(peak, Math.abs(data[i]));
      level = Math.max(peak, level * 0.85);
      if (got) {
        got.add(frame, data);
        if (!done && got.length > MAX_SECONDS * rate) { done = true; onLimit(); }
      }
    });
    try {
      const pre = Math.min(3, from);
      const beat = 60 / song.bpm;
      const countBeats = song.countIn && pre < 1 ? song.beats : 0;
      // render backing first so its preparation time does not eat into the count-in
      song.tracks.forEach((t, i) => { if (takes[i] && i !== index) prepared(takes[i], t, 1); });
      const t0 = ctx.currentTime + 0.25;
      const backingAt = t0 + countBeats * beat;
      const punchAt = backingAt + pre;
      start(song, takes, { from: from - pre, exclude: index, when: backingAt });
      for (let b = 0; b < countBeats; b++) source(DSP.clickSound(rate, b === 0), ctx.destination, t0 + b * beat, 0);
      got = collector(Math.round((punchAt + syncMs() / 1000) * rate));
      return {
        // what the screen should show right now
        status() {
          const now = ctx.currentTime;
          if (now < backingAt) return { phase: 'count', left: Math.min(countBeats, Math.ceil((backingAt - now) / beat)), pos: from - pre };
          if (now < punchAt) return { phase: 'ready', left: Math.ceil(punchAt - now), pos: from - pre + (now - backingAt) };
          return { phase: 'sing', pos: from + (now - punchAt) };
        },
        live: () => ({ level, midi: DSP.detectPitch(recent, rate) }),
        syncSeconds: syncMs() / 1000,
        async finish() {
          await new Promise((r) => setTimeout(r, 150));   // let the last blocks arrive
          close(); stop();
          return got.join();
        },
        cancel() { close(); stop(); },
      };
    } catch (e) {
      close();
      throw e;
    }
  }

  // Plays clicks, listens for them, and returns the measured delay in ms (or null).
  async function calibrate() {
    await ctx.resume();
    await applyOutput();
    stop();
    let got = null;
    const close = await openMic((frame, data) => { if (got) got.add(frame, data); });
    try {
      await new Promise((r) => setTimeout(r, 300));
      const signal = DSP.calibrationSignal(rate);
      const at = ctx.currentTime + 0.2;
      got = collector(Math.round(at * rate));
      source(signal, ctx.destination, at, 0);
      await new Promise((r) => setTimeout(r, (signal.length / rate + 1.3) * 1000));
      const found = DSP.findDelay(got.join(), rate, 0, 900);
      if (found) setSync(found.delayMs);
      return found ? Math.round(found.delayMs) : null;
    } finally {
      close(); stop();
    }
  }

  // ---------- Pitch pipe ----------
  let tone = null;
  let toneToken = 0;   // a stop that arrives while the tone is still starting cancels it
  function stopTone() {
    toneToken++;
    if (!tone) return;
    const { src, gain } = tone;
    gain.gain.setTargetAtTime(0, ctx.currentTime, 0.05);
    src.stop(ctx.currentTime + 0.4);
    tone = null;
  }
  async function playTone(midi, hold) {
    stopTone();
    const mine = toneToken;
    await ctx.resume();
    if (mine !== toneToken) return;
    const data = DSP.toneLoop(rate, midi);
    const buf = ctx.createBuffer(1, data.length, rate);
    buf.copyToChannel(data, 0);
    const src = ctx.createBufferSource(), gain = ctx.createGain();
    src.buffer = buf; src.loop = true;
    gain.gain.value = 0;
    gain.gain.setTargetAtTime(1, ctx.currentTime, 0.03);
    src.connect(gain).connect(ctx.destination);
    src.start();
    tone = { src, gain };
    if (!hold) {
      gain.gain.setTargetAtTime(0, ctx.currentTime + 1.6, 0.12);
      src.stop(ctx.currentTime + 2.4);
    }
  }

  return {
    ctx, rate, start, stop, position, applyMix, record, calibrate, playTone, stopTone,
    syncMs, setSync, isMeasured: () => syncOverride !== null,
    devices: () => ({ mic: micId, out: outId }), setDevices,
  };
})();
