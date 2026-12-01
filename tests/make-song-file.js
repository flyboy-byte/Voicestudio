// Writes a small song file the way the web app does, so the Android tests can open it:
//   node tests/make-song-file.js out.zip
const D = require('../dsp.js');
const fs = require('node:fs');

const rate = 44100;   // a typical browser rate, so Android has to resample
const song = D.normalizeSong({ id: 'sample', name: 'From the web' });
const files = [];
song.tracks.slice(0, 2).forEach((t, i) => {
  t.file = `voice${i}.wav`;
  const x = Float32Array.from({ length: rate }, (_, k) => 0.4 * Math.sin(2 * Math.PI * (220 + 110 * i) * k / rate));
  files.push({ name: t.file, data: D.encodeWav([x], rate) });
});
files.unshift({ name: 'song.json', data: new TextEncoder().encode(JSON.stringify(song)) });
fs.writeFileSync(process.argv[2] || 'song.voicestudio.zip', D.zip(files));
