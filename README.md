# MyCinema Mobile

The MyCinema feature from the desktop MyPlayer app, rebuilt as a standalone
phone app: a local video library, a touch-first player, and nothing else. No
accounts, no network calls, no telemetry — the videos are read on the device and
played on the device.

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
    library.js           shelves, search, settings sheet
    player.js            playback, gestures, resume, subtitles
    core/                format, store, dom, icons, platform, toast, config
    media/               provider selection, posters, subtitles, IndexedDB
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

## Gestures

| Gesture | Result |
| --- | --- |
| Tap | Show or hide the controls (or play/pause, if *Tap to play or pause* is on) |
| Double tap left / right | −10 s / +10 s |
| **Press and hold left / right** | Rewind / fast-forward at **2×** while the finger stays down |
| Drag the timeline | Scrub, frame-accurate preview |
| Drag down on the video | Nothing — the player does not page away |

The hold gesture pauses playback while the finger is down, moves the playhead at
2× wall-clock speed, shows the target time in the centre, and resumes exactly
where it left off on release. A hold never registers as a tap or a double tap.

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

## What is stored, and where

All state is on the device in `localStorage`, namespaced `mycinema.*`:

| Key | Contents |
| --- | --- |
| `mycinema.settings` | tap-to-toggle, resume, fit mode, subtitle position/size |
| `mycinema.resume` | `{ [itemId]: { position, duration, updatedAt } }`, capped at 400 |
| `mycinema.folders` | folder descriptors added in native mode |
| `mycinema.scroll` | last library scroll offset |

Resume positions follow the desktop rule: a position is only kept when it is at
least 10 seconds in and more than 10 seconds from the end.

Posters live in IndexedDB (`mycinema` → `posters`), keyed by the same item id, so
a poster is generated once per video.

## Player details

The player is a rebuild of the desktop `CinemaPlayer` control layer for touch:
auto-hiding chrome (3.2 s), a scrubbable timeline with buffer/fill/knob, ±10 s
transport, double-tap zones, next/previous inside the current shelf, playback
rate (0.5×–2×), fit/fill, orientation lock, wake lock, sidecar subtitles and a
resume pill that jumps back to the start.

On Android, `content://` URIs are not playable in a WebView, so the plugin
resolves an item to a file path served through Capacitor's local server
(`https://localhost/_capacitor_file_/…`); when the item only exists as a
document URI it is copied into the app cache once and served from there. This is
described in `docs/BUILD_ANDROID.md` under *Media access*.

## Known limits

- The native plugin is Android-only and has not been compiled in this
  environment (no Android SDK installed here). The web layer is fully exercised;
  the Kotlin module needs a first build on a machine with the SDK.
- Formats are whatever the device's WebView/MediaCodec supports. MP4 (H.264/AAC)
  is the safe bet; MKV/AV1 support varies by device.
- Browser mode cannot remember imported files between sessions — only their
  resume positions.

## Credits

Design and behaviour ported from the MyCinema surface of MyPlayer
(`src/MyCinema/` in that project): `cinema.js`, `CinemaPlayer.js`,
`CinemaPlayer.css`, and the cinema handlers in `main.cjs`.
