# Plan

Status (2026-12-02): **Released: Reed Pipe 1.0.0 (`pitchpipe-v1.0.0`) and Voice Studio 1.1.0
(`voicestudio-v1.1.0`)**, both built by CI from `9e06c8d` and signed on the owner's machine with the
shared key. The web app is live from `main`. Neither Android app has been tried on a real phone, and
the update install has never run. Voice Studio 1.0.0 (`v1.0.0`) has no updater.

Next: test both apps on a phone (pitch pipe sound and start speed, volume meter, an update from 1.1.0 to a later build), then fix what shows up.

## What has been tested

| | Part | How far |
|---|---|---|
| ✅ | Web app | Automated run in desktop Chrome with a simulated mic: recording, redoing a section, undo, loop, export, song files, reload |
| ✅ | Audio maths and file formats | Unit tests on both versions, including opening a web song file in the Android code |
| ✅ | Android screens | Opened and pressed through by a test on the build machine (Android 8.0 and 15 profiles) |
| 🚧 | Android on a real phone | Recording, playback, timing, pitch pipe sound, sharing and saving have not been tried yet |
| 🚧 | Timing with real earbuds | Needs ears, on both versions. Bluetooth is the likely weak spot |
| 🚧 | iPhone, Safari and Firefox | Not tried |
| ✅ | Pitch Pipe: Keys, hold, keep, slide, volume meter | Pressed through by a test on the build machine |
| ✅ | Pitch Pipe: Tone is in tune | Test checks every key's pitch to within 3 cents |
| 🚧 | Pitch Pipe: Sound on a real phone | Loudness, start speed and the fade have not been heard yet |
| 🚧 | Pitch Pipe: Installing an update | Update check, download and install are written and tested without a phone only for the parts that do not need one |

## Open questions

| Question | Current default |
|---|---|
| Does the app work on a phone: record, timing, pitch pipe, MP3, share? | Not confirmed |
| Does the pitch pipe layout match the one the owner uses? | C to C only (F to F dropped 2026-12-01, owner: not needed) |

## Decisions

- 2026-12-29: The project is licensed GPL-3.0 (owner's choice); LAME and lamejs stay LGPL.
- 2026-12-28: The recorder is now "Simple Multi-Track Voice Recorder" (on the phone: "Voice Recorder"),
  a general multi-track recorder, not a singing app. The pitch pipe is "Pitch Pipe". App ids, release
  tags, the song file format and code names keep the old words so updates and old songs still work.
- 2026-12-28: README stays short: what the apps are and pictures. No build steps; the tested/untested
  table lives here.
- 2026-12-01: Two apps, one repo. Reed Pipe is its own Android app (`com.flyboybyte.pitchpipe`,
  name "Reed Pipe" chosen by Claude; label is in `pitchpipe/src/main/res/values/res.xml`).
  Shared code is a source folder compiled into both, not a library.
- 2026-12-01: Self-update from GitHub releases through Android's package installer, tags
  `voicestudio-v…` / `pitchpipe-v…`. This adds INTERNET and REQUEST_INSTALL_PACKAGES; the "no
  internet permission" rule is replaced by "only the updater goes online". Needs the same signing key
  for every release.
- 2026-12-01: Update behaviour copied from FocusFence (its D-029): check when the app opens, at most every
  20 minutes; a banner with what's new, Update and close; download only on tap; check package, newer
  version and signing key before handing to Android. Not copied: background check and notification
  (needs WorkManager, a library). Release notes come from the "## What's new" section of the release text.
- 2026-12-01: Black theme for both apps and the web app, brass for what is sounding.
- 2026-12-01: Pitch pipe modes: play while held (default) or keep sounding. Volume meter reads the
  media volume, so Android only; browsers cannot see it.

- 2026-12-01: Native Android in Kotlin with framework views and no Java or Kotlin libraries, to
  stay small. Asked for: under 20 MB. Preview APK was about 0.6 MB.
- 2026-12-01: The web version stays plain files with no build step, with the same features.
- 2026-12-01: MP3 through LAME (vendored): lamejs on the web, C source built with the NDK on
  Android. LGPL.
- 2026-12-01: APKs are built in CI.
- 2026-12-01: No emulator. Screens are tested with Robolectric; real-device testing is done by
  the owner on a phone.
- 2026-12-01: Full release as 1.0.0, app ID `com.flyboybyte.voicestudio`, released before any
  test on a real phone (owner's choice; the release notes say so).
- 2026-12-01: Releases are signed on the owner's machine with their release key, not in CI.
- 2026-12-01: Web app published with GitHub Pages from `main`.
- 2026-12-01: New takes play over every other voice (the old app played only the earlier ones).
  The old manual "sync offset" became automatic timing plus a measured delay.

## Not done

- Anything needing a real phone or real earbuds (see the README status table).
- Video of each part, pitch correction, a guide voice from a score.
- The app ID is not registered under Android developer verification.
