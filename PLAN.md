# Plan

Status (2026-12-01, later): **Repo redone into two apps; not yet committed or released.** Voice Studio
1.1.0 (black theme, hold-to-play pitch pipe with volume meter, self-update) and Reed Pipe 1.0.0 (new)
are built and tested here; web pitch pipe has hold mode. Before that: **1.0.0 released.** Signed APK on the GitHub release `v1.0.0` (built by CI from
commit `8014de6`), web app live at https://flyboy-byte.github.io/Voicestudio/ and checked there
with a simulated mic. The Android app has still not been tried on a real phone.

Next: test on a phone with earbuds, then fix what shows up as 1.0.1.

## Open questions

| Question | Current default |
|---|---|
| Does the app work on a phone: record, timing, pitch pipe, MP3, share? | Not confirmed |
| Does the pitch pipe layout match the one the owner uses? | C to C only (F to F dropped 2026-12-01, owner: not needed) |
| Licence for the project's own code | None chosen |

## Decisions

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
- No licence file.
- The app ID is not registered under Android developer verification.
