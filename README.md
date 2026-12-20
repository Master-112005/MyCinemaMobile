# MyCinema Mobile

The MyCinema feature from the desktop MyPlayer app, rebuilt as a standalone
phone app: a local video library, a touch-first player, and a built-in update
check. No accounts, no telemetry — the videos are read on the device and played
on the device. The only network request is the version check against the
project's public GitHub releases, and it can be switched off.

This is a **separate app** from MyPlayer. The desktop build still owns MyMusic
and MyPhotos; this repository only knows about cinema.

---

## What's here

```
www/                     the whole app — plain ES modules, no bundler
  index.html             library + player markup
  manifest.webmanifest   installable web app metadata
  assets/                SVG icon sources
  css/                   base tokens, library, player
  js/
    app.js               bootstrap, history/back handling
    library.js           shelves, search, selection, settings sheet
    player.js            playback, gestures, resume, subtitles
    core/                format, store, dom, icons, platform, toast, config, updates
    media/               provider selection, posters, subtitles, audio tracks, live captions, IndexedDB
plugins/mycinema-media/  local Capacitor plugin (Android MediaStore bridge)
android/                 generated Capacitor Android project, themed for MyCinema
scripts/dev-server.mjs   zero-dependency static server with range support
docs/BUILD_ANDROID.md    building an APK from scratch
```

The web layer is the app. It runs on its own in a browser and it is what the
Capacitor shell loads on Android — there is no second implementation.

## Run it in a browser

```bash
npm install
npm start          # http://localhost:4173
```

In the browser there is no filesystem access, so you import videos through the
file picker (**Settings → Choose videos**). Files are held in memory as object
URLs for the session; resume positions and settings persist. This is the fastest
way to develop the UI.

## Build the Android app

See [`docs/BUILD_ANDROID.md`](docs/BUILD_ANDROID.md). Short version, with a JDK
21 and the Android SDK installed:

```bash
npm install
npx cap sync android
npx cap open android     # or: cd android && ./gradlew assembleDebug
```

The debug APK lands in `android/app/build/outputs/apk/debug/app-debug.apk`.

## Continuous builds (GitHub Actions)

`.github/workflows/android.yml` mirrors the MyPlayer pipeline — verify, build,
publish — but produces an APK instead of a desktop installer:

1. **Verify** (every push and pull request): checks out the repo, runs `npm ci`,
   confirms the files the build depends on are present, `node --check`s every
   module in `www/` and `scripts/`, copies the version from `package.json` into
   `APP_VERSION`, the HTML labels and Gradle, and validates that
   `capacitor.config.json` still points at `www/` and still depends on the local
   plugin.
2. **Build** (after verify): installs JDK 21 and the Android SDK, runs
   `npx cap sync android`, re-applies the version with `npm run version:sync`,
   builds with Gradle, and uploads `MyCinema-<version>.apk`,
   `update.json` and `SHA256SUMS.txt` as a workflow artifact. With the signing
   secrets below it builds a signed release APK; a `master` push without them
   fails instead of publishing a debug APK that cannot update itself.
   Pull-request runs may still build a debug APK for testing.
3. **Publish**: on `master`, if no release exists for `v<version>` yet, it creates
   one with the APK, `update.json` and checksums attached. Bumping the version
   in `package.json` is therefore all it takes to ship a new build.

You can also trigger it by hand from the **Actions** tab
(*Verify and release APK* → *Run workflow*).

`package.json` is the only version you edit. `scripts/sync-version.mjs` copies it
to `APP_VERSION` in `www/js/core/config.js`, the static labels in `www/index.html`,
the root version in `package-lock.json` and `versionCode`/`versionName` in
`android/app/build.gradle`. It runs
automatically on `npm start`, `npm run dev`, `npm run sync`, and in CI; to apply
it by hand after a bump, run `npm run version:sync`.

### Release signing (required for in-app updates)

Android only installs an update over an app with the **same signing key**. Debug
keys differ per runner, so automatic updates need a stable release key. The
repository has these secrets configured
(*Settings → Secrets and variables → Actions*):

| Secret | Contents |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | your `.jks` file, base64-encoded |
| `ANDROID_KEYSTORE_PASSWORD` | the keystore password |
| `ANDROID_KEY_ALIAS` | the key alias |
| `ANDROID_KEY_PASSWORD` | the key password |

Generate the key once and keep it forever:

```bash
keytool -genkey -v -keystore mycinema-release.jks -keyalg RSA -keysize 2048 \
        -validity 10000 -alias mycinema
base64 -w0 mycinema-release.jks > mycinema-release.jks.base64   # macOS: base64
```

With those secrets set, every release is signed with the same key and the
in-app **Install update** button can replace the installed app.

MyCinema's key was generated on 13 December 2026 and is kept **outside git** in
`D:\PROJECTS\MyPlayer\.signing\` (`mycinema-release.jks` + `credentials.txt`);
the four CI secrets were created from it. Back that folder up: if the key is
lost, no future APK can update an installed copy.

Builds released before 1.1.1 were debug-signed with a key that no longer exists,
so they cannot install a current release over themselves. Install the current
APK (1.1.6) once by hand; uninstall the old MyCinema first if Android says *App
not installed*. Every release after that updates in place and keeps its data.

## Updates

The app mirrors the desktop behaviour: on launch (throttled to once every six
hours) it reads the latest GitHub release, compares the tag with `APP_VERSION`,
and, if it is newer, shows a bar under the header plus a sheet with the release
notes. **Install update** streams the APK with a progress bar and hands it to
the Android installer; in a browser it falls back to a normal download.

Before downloading, the plugin makes sure MyCinema is allowed to install
unknown apps and opens the matching system screen if it is not. After the
download it checks the APK's `versionCode` and signing certificate against the
installed app, so a mismatched build produces a clear message instead of
Android's generic *App not installed* dialog. Once the file is valid, the
installer is launched on the main thread — some OEM builds ignore a launch from
a background thread.

- The check reads `https://api.github.com/repos/Master-112005/MyPlayerMobile/releases/latest`
  (the API is used because GitHub only sends CORS headers on `api.github.com`).
  Both the repo and the releases must stay public.
- Results are cached in `localStorage` for six hours, so launching the app does
  not hammer the API. **Settings → App updates** has a manual **Check** button
  and a switch to turn the launch check off.
- Dismissing the bar silences that one version; the next release shows again.
- Every release also carries `update.json` (version, APK URL, notes). The app
  does not need it — it is there for tooling and self-hosted feeds, which can be
  pointed at with the `mycinema.updateFeed` key.

## Live captions

Generated, on-device captions for videos that have no subtitle file: English to
English, and Japanese or Korean (or any language Whisper detects) translated to
English. Nothing leaves the phone except the one-time model download. Choose the
mode and model under **Settings → Live captions** (or from the subtitles button
in the player), and adjust subtitle placement under **Settings → Captions**. See
[`docs/LIVE_CAPTIONS.md`](docs/LIVE_CAPTIONS.md); after cloning, run
`npm run captions:setup` once to fetch the native speech libraries.

## Selecting videos

Press and hold a video card in the library to start selecting. Tap other cards
to add or remove them; the close button (or Android Back) leaves selection mode.
The top bar swaps to **Share** and **Delete** actions.

- **Share** opens Android's share sheet with the selected videos, or the browser
  share sheet for imported files when the browser supports sharing files.
- **Delete** asks for confirmation, then removes the selected videos. On Android
  11+ the system delete dialog confirms MediaStore items; videos from folders
  added with the folder picker can be deleted when that folder grants write
  access. In browser mode imported cards are removed from the session; the
  original file on disk is untouched.

## Gestures

| Gesture | Result |
| --- | --- |
| Tap | Show or hide the controls (or play/pause, if *Tap to play or pause* is on) |
| Double tap left / right | −10 s / +10 s |
| Drag left / right anywhere on the video | Scrub proportionally: drag right advances, drag left rewinds; applies on release |
| Swipe up / down on the far left | Brighter / dimmer picture |
| Swipe up / down on the far right | Louder / quieter |
| **Press and hold right** | Keep playing at **2×** until the finger lifts |
| **Press and hold left** | Rewind the picture at **2×**, then continue from there |
| Drag the bottom timeline | Scrub: drag right moves forward, drag left moves back |
| Vertical drag in the centre | Nothing — the player does not page away |

The edge strips are the outer 16% of the screen on each side. Brightness is a
filter on the picture itself (30%–200%, per session), since the WebView cannot
reach the panel backlight; controls and subtitles stay fully readable. Volume
follows the normal 0–100% (or 150% with boost on) range and is remembered. A
pill at the top shows the current level while you drag.

Holding the right half is YouTube-style fast-forward: playback never pauses and
never jumps, it simply runs at 2× with sound (and returns to the speed chosen in
*Speed* on release). Holding the left half moves the paused picture backwards
at the same 2× rate. Holding right on an already-paused video scrubs forward
frame by frame without starting playback. Either way the centre pill counts
through the time. A hold never registers as a tap or a double tap.

A horizontal drag across the video is proportional to the timeline: a full
sweep of the stage width covers the whole duration, and the pill previews the
selected position and total length while the finger moves. The seek is applied
only when the finger lifts, clamped to the start and end of the video. Next and
previous videos live on the transport buttons; the horizontal swipe no longer
changes videos.

## Staying smooth

The chrome is deliberately frosted-looking but blur-free: `backdrop-filter` and
`filter: blur()` are not used anywhere, because Android's WebView re-blurs the
whole surface on every scroll frame. Solid translucent panels and radial
gradients read the same at arm's length and cost nothing.

- The library is built in a `DocumentFragment` and swapped in once, search input
  is debounced (~110 ms), and the sticky-header state is coalesced to one
  `requestAnimationFrame`.
- Posters and MediaStore thumbnails run through a three-job queue, so a screenful
  of cards cannot start a dozen decoders at once. Results are cached in memory
  and in IndexedDB.
- The resume map is parsed once and kept in memory; playback no longer
  `JSON.parse`s it several times a second.
- When a video lives in a folder the user added with the system picker,
  `prepareStream` first tries the real file path (one byte probe). Playback
  starts immediately instead of waiting for a full copy into the cache; only
  documents behind a cloud provider are copied.

## Media model

Two providers implement the same small interface (`list`, `refresh`,
`streamUrlFor`, `thumbnailFor`, `folders`):

- **`FileProvider`** — browser/desktop. Videos come from a file input; URLs are
  object URLs. No folders.
- **`NativeProvider`** — Android. Talks to the `MyCinemaMedia` Capacitor plugin,
  which lists the device library through MediaStore (or through folders the user
  added with the system folder picker) and returns playable URLs.

Posters are generated exactly like the desktop app: a detached `<video>` seeks to
`min(30, max(0.1, duration × 0.12))`, the frame is drawn into a 480×270 canvas,
JPEG-encoded at 0.78, and cached in IndexedDB. On Android the plugin can supply
MediaStore thumbnails instead, which is cheaper — the web layer uses them first
and falls back to frame extraction.

Subtitles are sidecar files: `.srt` and `.vtt` are parsed in `media/subtitles.js`
and drawn into an overlay, so top/bottom placement and text size still work.

Audio tracks are read from the container itself. `<video>` in the Android WebView
always plays the first track and exposes no selection API, so the plugin lists
the tracks with `MediaExtractor` (`listAudioTracks`) and, when another one is
picked, remuxes just that track into a cache file (`prepareAudioTrack`). The web
layer plays it through a hidden `<audio>` kept in sync with the muted picture
(`media/audio-tracks.js`). AAC tracks come out as `.m4a`, Opus/Vorbis as `.webm`;
other codecs are listed but marked unsupported, because MediaMuxer cannot carry
them without transcoding.

## What is stored, and where

All state is on the device in `localStorage`, namespaced `mycinema.*`:

| Key | Contents |
| --- | --- |
| `mycinema.settings` | tap-to-toggle, update checks, fit mode, volume and the 150% boost switch, subtitle position/size, live-caption mode and model |
| `mycinema.resume` | `{ [itemId]: { position, duration, updatedAt } }`, capped at 400; always on |
| `mycinema.folders` | folder descriptors added in native mode |
| `mycinema.scroll` | last library scroll offset |
| `mycinema.update` | last update-check result and timestamp |
| `mycinema.updateDismissed` | the one release whose update bar was dismissed |

Resume positions follow the desktop rule: a position is only kept when it is at
least 10 seconds in and more than 10 seconds from the end.

Posters live in IndexedDB (`mycinema` → `posters`), keyed by the same item id, so
a poster is generated once per video.

## Player details

The player is a rebuild of the desktop `CinemaPlayer` control layer for touch:
auto-hiding chrome (3.2 s), a scrubbable timeline with buffer/fill/knob, ±10 s
transport, double-tap zones, next/previous inside the current shelf, playback
rate (0.5×–2×), a top-right volume bar with a mute tap and a "Volume above
100%" switch that unlocks a Web Audio boost up to 150%, fit/fill, orientation
lock, wake lock, sidecar subtitles, an audio-track picker for multi-audio
containers, and a resume pill that jumps back to the start.

On Android, `content://` URIs are not playable in a WebView, so the plugin
resolves an item to a file path served through Capacitor's local server
(`https://localhost/_capacitor_file_/…`); when the item only exists as a
document URI it is copied into the app cache once and served from there. This is
described in `docs/BUILD_ANDROID.md` under *Media access*.

## Known limits

- The native plugin is Android-only and has not been compiled in this
  environment (no Android SDK installed here). The web layer is fully exercised;
  the Kotlin module needs a first build on a machine with the SDK.
- Live captions need a 64-bit ARM phone, a downloaded model and an audio track
  the device can decode (AAC, MP3, Opus, Vorbis, FLAC and so on; AC-3/DTS often
  cannot be). They are written for speech: music and noise can produce stray lines.
- Formats are whatever the device's WebView/MediaCodec supports. MP4 (H.264/AAC)
  is the safe bet; MKV/AV1 support varies by device.
- Browser mode cannot remember imported files between sessions — only their
  resume positions.
- In-app installs only work when releases are signed with the same key
  (see *Release signing*). Updates are not available on iOS.
- Android asks once for permission to install unknown apps from MyCinema; the
  first **Install update** opens that system setting.

## Credits

Design and behaviour ported from the MyCinema surface of MyPlayer
(`src/MyCinema/` in that project): `cinema.js`, `CinemaPlayer.js`,
`CinemaPlayer.css`, and the cinema handlers in `main.cjs`.
