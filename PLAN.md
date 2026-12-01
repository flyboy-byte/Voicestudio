# Plan

Status (2026-12-01): **1.0.0 released.** Signed APK on the GitHub release `v1.0.0` (built by CI from
commit `8014de6`), web app live at https://flyboy-byte.github.io/Voicestudio/ and checked there
with a simulated mic. The Android app has still not been tried on a real phone.

Next: test on a phone with earbuds, then fix what shows up as 1.0.1.

## Open questions

| Question | Current default |
|---|---|
| Does the app work on a phone: record, timing, pitch pipe, MP3, share? | Not confirmed |
| Pitch pipe: C to C or F to F, and does the layout match the one the owner uses? | C to C, switchable |
| Licence for the project's own code | None chosen |

## Decisions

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
