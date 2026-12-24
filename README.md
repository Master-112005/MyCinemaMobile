# MyCinema Mobile

MyCinema is a native Android app (**Kotlin + Jetpack Compose**) for browsing and
playing local videos. It is the phone-sized rebuild of the MyCinema surface
from the desktop MyPlayer project, with no web layer, no WebView and no
Capacitor runtime.

Everything happens on the device: no accounts, no telemetry, and no uploads.
The only network requests are the optional update check against the project's
public GitHub releases and the one-time live-caption model download you start
yourself.

---

## Features

- **Library** — MediaStore scan (Android 13+ scoped `READ_MEDIA_VIDEO`, older
  devices `READ_EXTERNAL_STORAGE`) or folders you pick through the system folder
  picker (SAF). Videos are grouped into horizontal shelves by folder and sorted
  naturally (`Episode 2` before `Episode 10`).
- **Continue watching** — resume positions remembered per video (kept when at
  least 10 s in and 10 s before the end), shown as a first shelf, a progress
  bar on the card and an **X left** badge. Up to 12 recent items.
- **Search** — filters titles, folder names and filenames.
- **Multi-select** — long-press a card to select, then **Share** (system share
  sheet) or **Delete** (system confirmation on Android 11+ for MediaStore
  items; SAF documents are deleted through their tree grant).
- **Player** — Media3 ExoPlayer with a custom touch-first Compose surface:
  auto-hiding controls (3.2 s), resume with a **Start over** pill, 0.5×–2×
  speed, contain/cover fit, orientation lock, wake lock, the phone's real media
  volume (with an optional 150% `LoudnessEnhancer` boost), the phone's real
  screen brightness while the player is open, audio-track switching and
  embedded subtitle tracks from the container (each listed with language,
  codec and channels), SRT/VTT sidecar subtitles with position/size settings,
  and next/previous in the current shelf.
- **Gestures** — tap controls (or play/pause if *Tap to play or pause* is on),
  double-tap ±10 s, horizontal drag to scrub, edge swipes for screen brightness
  and device media volume, long-press right for 2× speed / left for 2× rewind.
  See [Gestures](#gestures).
- **Live captions** — on-device speech-to-text and translation with
  sherpa-onnx Whisper: English, Japanese → English, Korean → English, or
  auto-detect → English. Runs offline after a one-time ~150 MB / ~370 MB model
  download.
- **In-app updates** — checks the latest GitHub release (throttled to 6 h,
  optional on launch), shows release notes, downloads the APK with progress
  and verifies package name, version code and signing certificate before
  opening Android's installer.

## Project layout

```
app/src/main/java/com/myplayer/cinema/
  MainActivity.kt            Compose host, permissions, screen switching
  CinemaViewModel.kt         library, settings, updates, playback session state
  data/                      models, SharedPreferences store, MediaStore/SAF
                             repository, update feed + APK installer, LibraryLogic
  media/                     subtitles, live-caption engine, model store, PCM
                             decoder, caption controller and manager
  ui/                        theme, shared components/sheets, library screen,
                             player screen
  util/                      formatting, version compare, natural sort
app/src/main/java/com/k2fsa/sherpa/onnx/
                             vendored sherpa-onnx Kotlin API (Apache-2.0)
app/src/test/                JVM unit tests for pure logic
docs/                        build and live-caption details
```

## Requirements

| Tool | Version |
| --- | --- |
| JDK | 21 |
| Android SDK | platform 35, build-tools 35.0.0 |
| Gradle | 8.11.1 (wrapper included) |
| AGP / Kotlin | 8.7.2 / 2.0.21 |
| minSdk / targetSdk | 29 / 35 |

## Build locally

```bash
# 1. one-time: fetch the arm64-v8a sherpa-onnx speech libraries (~24 MB)
curl -fL -o /tmp/sherpa.tar.bz2 https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.12.33/sherpa-onnx-v1.12.33-android.tar.bz2
mkdir -p /tmp/sherpa app/src/main/jniLibs/arm64-v8a
tar -xjf /tmp/sherpa.tar.bz2 -C /tmp/sherpa
cp /tmp/sherpa/jniLibs/arm64-v8a/{libonnxruntime.so,libsherpa-onnx-jni.so} app/src/main/jniLibs/arm64-v8a/

# 2. unit tests + debug APK
./gradlew testDebugUnitTest assembleDebug
```

On Windows use `gradlew.bat`; the same steps with PowerShell are in
[`docs/BUILD_ANDROID.md`](docs/BUILD_ANDROID.md). Skipping the `.so` download
still builds a working app, but live captions report that the speech engine is
not installed. The native libraries are git-ignored and are fetched by CI.

Outputs:

- `app/build/outputs/apk/debug/app-debug.apk`
- unit-test report: `app/build/reports/tests/testDebugUnitTest/index.html`

### Release signing

Signing is opt-in through environment variables read by `app/build.gradle.kts`:

| Variable | Value |
| --- | --- |
| `MYCINEMA_KEYSTORE` | absolute path to the `.jks` keystore |
| `MYCINEMA_KEYSTORE_PASSWORD` | keystore password |
| `MYCINEMA_KEY_ALIAS` | key alias |
| `MYCINEMA_KEY_PASSWORD` | key password |

Without these variables `assembleRelease` builds an unsigned release APK. CI
decodes the existing repository secrets (`ANDROID_KEYSTORE_BASE64`,
`ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`) into a
temporary keystore and maps them to `MYCINEMA_*`.

Android only installs an update over an app signed with the **same key**, so
keep the release keystore backed up. MyCinema's key lives outside git in
`D:\PROJECTS\MyPlayer\.signing\` (`mycinema-release.jks` + `credentials.txt`).
Never commit a keystore, password or base64 copy.

## Versioning

The version lives in two lines at the top of `app/build.gradle.kts`:

```kotlin
val appVersionName = "1.3.0"
val appVersionCode = 10300
```

Bump both for every release (`versionCode` must always increase). The workflow
reads them to name the APK, build `update.json` and create the `v<version>`
GitHub release. Nothing else in the repo hardcodes the version; the settings
sheet and update check read `BuildConfig.VERSION_NAME`.

## Continuous builds (GitHub Actions)

[`.github/workflows/android.yml`](.github/workflows/android.yml) has two jobs:

1. **Verify** — every push and pull request. Checks out the repo, sets up JDK
   21 and the Android SDK, fetches the sherpa-onnx libraries, checks the key
   source files exist, then runs `./gradlew testDebugUnitTest assembleDebug`.
2. **Build** — after Verify. Builds a signed release APK when the signing
   secrets are present, otherwise a debug APK for pull requests / non-`master`
   branches. A `master` push without signing secrets fails instead of
   publishing a debug-signed APK that cannot update installed copies. The APK
   signature is checked with `apksigner`, then the workflow packages
   `MyCinema-<version>.apk`, `update.json` and `SHA256SUMS.txt` and uploads
   them as an artifact. On `master`, if no release exists for `v<version>` yet,
   it creates the GitHub release with those files.

Trigger it by hand from **Actions → Verify and release APK → Run workflow**.

## Updates

- Feed: `https://api.github.com/repos/Master-112005/MyCinemaMobile/releases/latest`
  (repo and releases must stay public). `update.json` manifests and self-hosted
  feeds in the old format are also understood by the parser.
- On launch (when *Check on launch* is on) the check runs at most once every
  six hours and caches its result in `SharedPreferences`. **Settings → App
  updates → Check** forces a fresh check.
- A newer version shows an **Update available** bar under the header and opens
  a sheet with cleaned release notes. Dismissing the bar silences that exact
  version; the next release appears again.
- **Install update** asks for *install unknown apps* permission if needed,
  downloads to the app cache with progress, verifies the APK belongs to
  `com.myplayer.cinema`, is not a downgrade and is signed by the same
  certificate, then opens the system installer through a `FileProvider`.
  Mismatches produce a clear message instead of Android's generic *App not
  installed* dialog.

Builds from before the native rewrite used a different debug key and cannot
update in place; install the current APK once by hand. The native rewrite first
ships as `1.2.8` (versionCode `10208`) so installed `1.2.7` copies see it as a
newer release. The app's WebView `localStorage` (resume positions, settings)
is not read by the native app, so those preferences start fresh after the
update; downloaded caption models and caption caches stay in the same private
directories and are reused. Folders added with the old system folder picker are
migrated automatically from the old plugin's preferences.

## Live captions

Generated captions for videos without a subtitle file. See
[`docs/LIVE_CAPTIONS.md`](docs/LIVE_CAPTIONS.md) for the full architecture and
model details.

- **Modes** — Off, English, Japanese → English, Korean → English,
  Auto-detect → English.
- **Models** — `whisper-base` (*Fast*, ~150 MB) and `whisper-small`
  (*Accurate*, ~370 MB), downloaded from Hugging Face on first use and stored
  in the app's private files. Offline after that.
- **Requirements** — a 64-bit ARM (`arm64-v8a`) phone and an audio track the
  device can decode. AC-3/DTS and some other surround codecs often cannot be
  decoded on phones.
- Captions are cached per video, so a second watch (or a seek back) shows them
  immediately. Lookahead is 60 s, which keeps CPU use and battery drain
  bounded. Select or download models under **Settings → Live captions** or
  from the player's captions button.
- If the native `.so` files were not bundled at build time, the UI reports
  that live captions are unavailable and the rest of the app works normally.

## Gestures

| Gesture | Result |
| --- | --- |
| Tap | Show/hide controls (play/pause when *Tap to play or pause* is on) |
| Double-tap left / right | −10 s / +10 s |
| Horizontal drag on the video | Scrub proportionally; applies on release |
| Vertical drag on the far left | Screen brightness (1%–100% of the real backlight, restored on exit) |
| Vertical drag on the far right | Device media volume (0–100%, or up to 150% with boost) |
| Long-press right half | Play at 2× while held |
| Long-press left half | Rewind the picture at 2× while held |
| Drag the bottom timeline | Scrub with buffered-rail preview; seeks on release |
| Vertical drag in the centre | Nothing |

Edge strips are the outer 16% of each side. Speed, fit, audio track, subtitles,
rotation lock and volume boost are in the player's menu sheet.

Brightness is applied to the player window (`screenBrightness`), so it changes
the physical screen while you watch without needing the `WRITE_SETTINGS`
permission and hands control back to the system setting when you leave the
player. Volume changes the system `STREAM_MUSIC` volume directly (the slider,
mute button and hardware volume keys stay in sync); levels above 100% keep the
stream at maximum and add `LoudnessEnhancer` gain on top.

## Selecting videos

Long-press a card (or tap while selection is active). The top bar becomes
**Share** / **Delete**; Back leaves selection mode. Deleting MediaStore items
on Android 11+ delegates to the system delete confirmation
(`MediaStore.createDeleteRequest`); SAF documents are removed with the folder
grant. On Android 10 and below the app deletes MediaStore items directly.

## What is stored, and where

All local state lives in private `SharedPreferences` (`mycinema`) as JSON,
plus cache directories:

| Key | Contents |
| --- | --- |
| `mycinema.settings` | tap-to-toggle, launch update check, speed, volume boost, fit mode, subtitle position/size, caption mode/model |
| `mycinema.resume` | `{ [itemId]: { position, duration, updatedAt } }`, capped at 400 entries |
| `mycinema.folders` | SAF tree URIs added in Settings |
| `mycinema.durations` | durations learned from SAF videos during playback |
| `mycinema.update` | last update-check result and timestamp |
| `mycinema.updateDismissed` | one dismissed release version |

Other on-device files: thumbnails are cached in an in-memory `LruCache`;
SAF videos that cannot be resolved to a real path are copied into
`cacheDir/mycinema-streams`; caption caches live in
`cacheDir/mycinema-captions`; downloaded Whisper models live in the app's
private files directory; downloaded update APKs live in
`cacheDir/mycinema-updates`.

Resume positions follow the MyCinema rule: a position is only kept when it is
at least 10 seconds in and more than 10 seconds from the end.

## Known limits

- No Android device/emulator was available in the environment this port was
  written in, so the JVM unit tests, compile and APK build are verified but
  hardware playback, gestures, SAF/MediaStore flows and live captions still
  need an on-device smoke test.
- Live captions need an `arm64-v8a` device with the native libraries present.
  x86/x86_64 emulators report the engine as unavailable.
- Codec support is whatever the device's Media3/MediaCodec stack supports. MP4
  (H.264/AAC) is the safest choice; MKV/AV1/AC-3 support varies by device.
- In-app updates only work when releases are signed with the same release key.
- The update check and live-caption model download are the only network calls;
  disabling update checks in Settings leaves only the caption download.

## Credits

Design and behaviour ported from the MyCinema surface of the desktop MyPlayer
project. The vendored `com.k2fsa.sherpa.onnx` Kotlin bindings are from
[sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache-2.0).
