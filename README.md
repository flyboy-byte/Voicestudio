# Voice Studio

Sing every part of a harmony yourself. Record one voice, then sing the next one over it, up to
eight parts, and export the mix. It works as a web page and as a small Android app (under 1 MB),
with no account and nothing sent anywhere.

<table>
  <tr>
    <td><img src="docs/images/lanes.png" alt="Four recorded voices shown as coloured waveforms" width="260"></td>
    <td><img src="docs/images/notes.png" alt="Notes view: the pitch of all four voices on one grid" width="260"></td>
    <td><img src="docs/images/pitch-pipe.png" alt="A round thirteen-key pitch pipe" width="260"></td>
  </tr>
</table>

The pictures are the web version with synthetic test tones. The Android app has the same layout.

## How you use it

1. Put on earbuds and take your note from the pitch pipe.
2. Pick a voice and press the red button. You get a count-in, sing, then press Stop.
3. Pick the next voice and sing it over the first.
4. Fluffed a line? Move the playhead there and record again. Only that phrase is replaced.
5. Balance the parts and press Export.

## What it does

| | |
|---|---|
| Recording | Count-in, metronome, live tuner and level meter, lyrics on screen, undo |
| Timing | Takes are lined up automatically; measure your earbuds' delay with clicks; nudge or drag a part |
| Pitch pipe | Thirteen keys, C to C or F to F, tap or hold |
| Seeing the harmony | Waveforms, or a note grid with every voice's pitch and the chord under the playhead |
| Mixing | Volume, mute, solo, left and right, hall reverb, low cut, noise gate, bass and treble |
| Practising | Loop a section, slow to 50% without changing pitch |
| Export | MP3 and WAV (Android also M4A): full mix, each voice, your part in one ear, your part louder, or without you |
| Songs | Saved as you go; a song file opens in both the web and Android versions |

## What has been tested

| | Part | How far |
|---|---|---|
| ✅ | Web app | Automated run in desktop Chrome with a simulated mic: recording, re-singing, undo, loop, export, song files, reload |
| ✅ | Audio maths and file formats | Unit tests on both versions, including opening a web song file in the Android code |
| ✅ | Android screens | Opened and pressed through by a test on the build machine (Android 8.0 and 15 profiles) |
| 🚧 | Android on a real phone | Recording, playback, timing, pitch pipe sound, sharing and saving have not been tried yet |
| 🚧 | Timing with real earbuds | Needs ears, on both versions. Bluetooth is the likely weak spot |
| 🚧 | iPhone, Safari and Firefox | Not tried |

## Run it

### Web

```sh
git clone https://github.com/flyboy-byte/Voicestudio
cd Voicestudio
python3 -m http.server 8000
```

Open <http://localhost:8000>. Browsers only allow the microphone on `localhost` or over HTTPS, so
to use it from another device, put these files on any HTTPS static host. Once loaded it can be
installed from the browser menu and used offline.

### Android

Needs Android 8.0 or newer. Each CI run attaches the APKs under
**Actions → the run → voice-studio-apk**; install `app-preview.apk`.

> [!WARNING]
> Until a release key is set up, every CI build is signed with a different throwaway key.
> Android will not install it over an older copy, and uninstalling deletes your songs.
> Save a song file first (song name → Save song file).

<details>
<summary><b>Build it yourself</b></summary>

<br>

You need JDK 21 and an Android SDK with platform 36, NDK 27.1.12297006 and CMake 3.22.1.
No emulator is needed.

```sh
cd android
./gradlew assemblePreview
adb install app/build/outputs/apk/preview/app-preview.apk
```

</details>

<details>
<summary><b>Sign releases with your own key</b></summary>

<br>

Add these repository secrets and CI will produce a signed `app-release.apk` that updates in place:

| Secret | Value |
|---|---|
| `KEYSTORE_BASE64` | your keystore file, base64 encoded |
| `KEYSTORE_PASSWORD` | keystore password |
| `KEY_ALIAS` | key alias |
| `KEY_PASSWORD` | key password |

The release build installs beside the preview build, not over it.

</details>

## Tests

```sh
node --test tests/*.test.js             # web audio maths (ffmpeg adds an MP3 decode check)

cd android
./gradlew testDebugUnitTest lintDebug
./host-mp3.sh /tmp/mp3                  # optional: also test the MP3 encoder
VOICEMP3_DIR=/tmp/mp3 ./gradlew testDebugUnitTest
```

## How it fits together

```
web      index.html  app.js      screens
                     engine.js   Web Audio: playback, mic, pitch pipe
                     dsp.js      audio maths   <-- kept in step -->  Dsp.kt
                     store.js    songs in the browser

android  MainActivity, Sheets, Views, Ui     screens (no libraries)
         AudioEngine                         AudioTrack and AudioRecord
         Mixer, Dsp.kt                       playback and export share one mixer
         cpp/                                LAME, for MP3
```

How takes are lined up: on Android the phone reports when each block of sound was played and
captured, and the app matches the two. The browser only estimates its delay, so measuring once
under Sound setup is worth it there.

Similar apps, and what they have that this one does not, are in
[docs/SIMILAR_APPS.md](docs/SIMILAR_APPS.md).

## Third-party code

MP3 files are made with [LAME](https://lame.sourceforge.net) (LGPL):

- web: [lamejs](https://github.com/zhuker/lamejs) 1.2.1, unmodified, in `vendor/`
- Android: LAME 3.100 `libmp3lame`, unmodified, in `android/app/src/main/cpp/lame/`, built as its
  own library

Licence texts sit beside each copy. The Android app uses no Java or Kotlin libraries.
