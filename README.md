# Voice Studio and Reed Pipe

Two small Android apps and a web app, in one repo. Both apps are black, work offline, keep
everything on the phone, and update themselves from GitHub releases when you let them.

| App | What it is | Size |
|---|---|---|
| **Voice Studio** | Record every part of a harmony yourself and export the mix. Web and Android | under 1 MB |
| **Reed Pipe** | Just a chromatic pitch pipe. Opens at once, shows the phone's volume, plays while you hold a key or keeps sounding. Android | about 30 KB |

## Voice Studio

Sing every part of a harmony yourself. Record one voice, then sing the next one over it, up to
eight parts, and export the mix. It works as a web page and as a small Android app (under 1 MB),
with no account. Your songs never leave the device.

**[Open the web app](https://flyboy-byte.github.io/Voicestudio/)** ·
**[Android downloads](https://github.com/flyboy-byte/Voicestudio/releases)** (releases are named `voicestudio-v…` and `pitchpipe-v…`)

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
| Pitch pipe | Thirteen keys, C to C; plays while you hold a key, or keeps sounding. Android shows the phone volume first |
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

## Reed Pipe

Thirteen round keys on a black disc, low note at the bottom left. Hold a key and it sounds;
slide to another key to change note; let go and it stops. Or switch to "Keep sounding" and tap a
key to start and again to stop. A meter at the top shows where the phone's media volume is before
you play, follows the volume buttons, and can be dragged. Settings: tuning (A = 435 to 447 Hz), keep
the screen on, updates.

| | Part | How far |
|---|---|---|
| ✅ | Keys, hold, keep, slide, volume meter | Pressed through by a test on the build machine |
| ✅ | Tone is in tune | Test checks every key's pitch to within 3 cents |
| 🚧 | Sound on a real phone | Loudness, start speed and the fade have not been heard yet |
| 🚧 | Installing an update | Update check, download and install are written and tested without a phone only for the parts that do not need one |

## Updates

Both Android apps check this repo's public releases each time you open them (at most every 20
minutes) and show a banner at the top: the new version, what's new, **Update** and a close button.
Tap Update and the banner shows the download, checks it is this app, newer, and signed with the
same key as the installed copy, then hands it to Android, which asks you to confirm. Nothing
downloads until you tap. The first time, Android sends you to a screen to allow installs from the
app. Turn the check off in Voice Studio's Menu, Updates, or Reed Pipe's Settings. The list request
is the only thing the apps send. The apps do not check while closed, so there is no update
notification.

## Get it

### Web

Open <https://flyboy-byte.github.io/Voicestudio/>. After the first visit it can be installed from
the browser menu and used offline.

To run your own copy:

```sh
git clone https://github.com/flyboy-byte/Voicestudio
cd Voicestudio
python3 -m http.server 8000
```

Then open <http://localhost:8000>. Browsers only allow the microphone on `localhost` or over HTTPS.

### Android

Needs Android 8.0 or newer. Download the APK of the app you want from the
[releases](https://github.com/flyboy-byte/Voicestudio/releases), open it, and allow your browser to
install apps when Android asks. After that the app updates itself.

<details>
<summary><b>Build it yourself</b></summary>

<br>

You need JDK 21 and an Android SDK with platform 36, NDK 27.1.12297006 and CMake 3.22.1.
No emulator is needed.

```sh
cd android
./gradlew assemblePreview
adb install voicestudio/build/outputs/apk/preview/voicestudio-preview.apk
adb install pitchpipe/build/outputs/apk/preview/pitchpipe-preview.apk
```

The preview build installs beside the released app, under a separate app ID. CI attaches one to
every run, signed with a throwaway key, so a newer one will not install over an older one.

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

shared   android/shared/src                  Updater, volume meter, pitch wheel, tone (both apps)

pitchpipe  MainActivity, Pipe                the whole Reed Pipe app

android  MainActivity, Sheets, Views, Ui     Voice Studio screens (no libraries)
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
- Android: LAME 3.100 `libmp3lame`, unmodified, in `android/voicestudio/src/main/cpp/lame/`, built as its
  own library

Licence texts sit beside each copy. The Android app uses no Java or Kotlin libraries.
