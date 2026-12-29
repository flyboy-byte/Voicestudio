# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

Two apps in one repo, both black ("pitch pipe" look), both small, both updating themselves from
GitHub releases.

- **Voice Recorder** (full name "Simple Multi-Track Voice Recorder"; code still says voicestudio): record tracks over each other and export the mix. Call them tracks, and do not word it as a singing app.
  A web app (plain files at the repo root, no build step) and a native Android app
  (`android/voicestudio`) with the same features and layout.
- **Pitch Pipe**: only a chromatic pitch pipe (`android/pitchpipe`, Android only). Must open fast.
- `android/shared/src` is compiled into both apps: `Updater`, `VolumeMeter`, `PipeWheel`, `Tone`, `Look`.

Read `PLAN.md` for current state, open questions and decisions. It also has the tested/untested status table; keep it
accurate. `README.md` stays short: what the apps are and pictures, no build steps.

## Constraints

- The Android app has no Java or Kotlin libraries (no AndroidX, no Compose) so it stays small.
  CI fails an APK of 20 MB or more; keep it around 1 MB. The only outside code is LAME.
- No accounts or servers. INTERNET is used only by `Updater`, to read this repo's public release
  list and download the APK. Nothing else goes online. Keep it off the main thread and off the open path. The behaviour follows FocusFence (check on open, banner, tap to download, verify, Android confirms): `shared/Updater` holds the process-wide state and `UpdateBanner` shows it. Release text should have a `## What's new` section.
- On-screen wording is plain and non-technical, laid out for phones first.
- Do not install or run an Android emulator on the owner's computer. They test on a real phone:
  send them the APK.

## Commands

Android builds need JDK 21, Android SDK platform 36, NDK 27.1.12297006 and CMake 3.22.1.

```sh
python3 -m http.server 8000                       # web app, then http://localhost:8000
node --test tests/*.test.js                       # web tests (ffmpeg used if present)
node --test --test-name-pattern=MP3 tests/*.test.js   # one web test

cd android   # modules :voicestudio and :pitchpipe
export JAVA_HOME=<path to a JDK 21>
./gradlew testDebugUnitTest lintDebug             # unit tests, screen walk-through, lint
./gradlew testDebugUnitTest --tests '*CoreTest.spliceKeepsSurroundings'
./gradlew assemblePreview                         # small, installable, debug-signed APK
./host-mp3.sh /tmp/mp3 && VOICEMP3_DIR=/tmp/mp3 ./gradlew testDebugUnitTest   # include Mp3Test
```

Optional test inputs: `SCREENSHOT_DIR=<dir>` makes `ScreensTest` save pictures of every screen
(how to check Android layout without a device); `WEB_SONG_FILE` (made by
`node tests/make-song-file.js out.zip`) checks Android opens web song files. Env changes do not
invalidate Gradle's test task, so add `--rerun-tasks` after changing only these.

CI (`.github/workflows/ci.yml`) runs all of the above and uploads the APKs.

## Releasing

The web app is GitHub Pages serving `main` from the root, so merging to `main` publishes it. Bump
the cache name in `sw.js` only if a file is removed or renamed.

For Android, per app: raise `versionCode` and `versionName` in its `build.gradle.kts`, let CI run
on `main` (it signs the release APKs with the owner's release key, kept in GitHub secrets
`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` since 2026-12-28 at their request), take
`<module>-release.apk` from that run, check it with `apksigner verify --print-certs`, and attach it to a full (not
pre-) release tagged `voicestudio-v<versionName>` or `pitchpipe-v<versionName>`, with the APK
named `VoiceRecorder-<versionName>.apk` or `PitchPipe-<versionName>.apk` and a `.sha256` file beside it
(`sha256sum` format). The apps find updates by that tag prefix and the `.apk`/`.sha256` names, so
keep them exact. Old `v1.0.0` (Voice Studio 1.0.0) predates the updater. The key and its passwords never go into the
repo or chat. Ask the owner before releasing.

## Architecture

**Parity is manual.** `dsp.js` and `android/voicestudio/.../Dsp.kt` implement the same audio maths (effects,
time stretch, splice, reverb, pitch detection, click calibration, learning mixes, pitch pipe tone).
Change both, and both test files. A feature added to one app is expected in the other.

**Song format** is shared: `song.json` (`normalizeSong` in `dsp.js`, `Song.kt`) plus one mono
16-bit WAV per take, zipped as `.voicestudio.zip`. Loading clamps every field and accepts only
safe file names, since song files come from outside. Takes keep their own sample rate and are
resampled on load.

**Takes are never edited in place.** A new or spliced take is a new file; the one it replaced is
kept in `track.prev`, and undo swaps them. Pitch analysis and processed-audio caches are keyed on
the identity of the sample array, which this relies on.

**Two kinds of timing.** Device latency is corrected once, when a take is captured. `nudgeMs` is a
non-destructive per-voice offset applied at playback and export. Re-singing from the middle bakes
the nudge into the new take and resets it to 0.

- Android latency: `Dsp.alignedInputFrame` matches AudioTrack and AudioRecord timestamps, falling
  back to a guess if they are implausible; `AudioEngine.syncMs` is extra delay per output device.
- Web latency: the browser's estimate, replaced by the click measurement, stored per mic and output.

**Playback.** Android: `Mixer.kt` renders blocks for both playback and export; gain, pan, nudge and
processed audio change live, while speed, loop and metronome rebuild it. Web: Web Audio nodes for
playback (`engine.js`), `DSP.mixdown` for export; both use `MASTER`, `panGains`, `softClip` and the
same reverb filters, so preview and file should match. The export never includes the metronome.

**Android screen.** `MainActivity` builds views in code and owns a `Session` (main thread only);
`Sheets.kt` holds the bottom sheets as extension functions. DSP runs on the `work` executor, song
files on `disk`. `ScreensTest` finds controls by their text or content description, so renaming a
button means updating it.

**Web screen.** `app.js` re-renders lanes on structural change and only redraws canvases per frame.
`sw.js` lists every file for offline use: add new files there.
