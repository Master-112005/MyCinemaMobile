# Building MyCinema for Android

The app ships as a Capacitor shell around `www/`. Everything you need is in this
repository: `android/` is already generated, themed, and wired to the local
`mycinema-media` plugin.

---

## 1. Prerequisites

| Tool | Version | Why |
| --- | --- | --- |
| Node.js | 20 or newer | Capacitor CLI and the dev server |
| JDK | **21** | Capacitor 7's Gradle/AGP combination does not accept newer JDKs |
| Android SDK | platform 35, build-tools 35.0.0 | compile/target SDK used by the project |

> A newer JDK (22, 23, 24…) fails with `Unsupported class file major version`.
> If you have Android Studio installed, its bundled runtime is usually JDK 21:
> `C:\Program Files\Android\Android Studio\jbr`.

### Install the SDK without Android Studio

1. Download *Command line tools only* from
   <https://developer.android.com/studio#command-line-tools-only> and unzip it to
   `%LOCALAPPDATA%\Android\Sdk\cmdline-tools\latest`.
2. Install the pieces the build needs:

   ```powershell
   sdkmanager "platform-tools" "platforms;android-35" "build-tools;35.0.0"
   sdkmanager --licenses     # accept everything
   ```

3. Point the environment at it:

   ```powershell
   setx ANDROID_HOME "%LOCALAPPDATA%\Android\Sdk"
   setx ANDROID_SDK_ROOT "%LOCALAPPDATA%\Android\Sdk"
   setx JAVA_HOME "C:\Program Files\Android\Android Studio\jbr"   # or any JDK 21
   ```

   Open a new terminal afterwards so the variables are visible.

## 2. Build and install

```bash
npm install
npm run captions:setup          # one-time: speech-engine libraries for live captions
npx cap sync android            # copy www/ into the Android project
```

`captions:setup` downloads about 40 MB of sherpa-onnx native libraries (arm64) into
the plugin's `jniLibs/` folder, which is git-ignored. Skipping it still produces a
working app; live captions then report that the engine is not installed.

Then either build from the command line:

```bash
cd android
./gradlew assembleDebug         # Windows: gradlew.bat assembleDebug
```

or open the project in Android Studio and press Run:

```bash
npx cap open android
```

The debug APK is written to
`android/app/build/outputs/apk/debug/app-debug.apk` and can be installed with:

```bash
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

Run `npx cap sync android` again after changing anything in `www/` — the Android
project serves a copy of it from `android/app/src/main/assets/public`.

### Building in CI instead of locally

`.github/workflows/android.yml` does the whole thing on GitHub's runners, so no
local SDK is required: every push runs the checks and builds
`MyCinema-<version>.apk` (plus `update.json` and checksums), and pushes to
`master` publish a GitHub release with those files attached (only when
`v<version>` does not exist yet). See the README for the details; the only input
is the `version` field in `package.json`, which `npm run version:sync` copies
into `APP_VERSION` in `www/js/core/config.js`, the labels in `www/index.html`,
the root version in `package-lock.json` and Gradle's
`versionCode`/`versionName`. The verify job runs that script, so
the copies can never drift from `package.json`.

## 3. What is already configured

- **App identity** — `com.myplayer.cinema`, label *MyCinema*
  (`capacitor.config.json`, `android/app/src/main/res/values/strings.xml`).
- **Icons and splash** — built from the official MyCinema artwork
  (`MyPlayer/assets/mycinema-icon.png`) into `www/assets/icon-*.png`, every
  mipmap density and adaptive-icon foreground; launch screen is `#0A0B0D` with
  the same clapper mark. There is no default Capacitor artwork left.
- **Theme** — dark `AppTheme` with a transparent status bar, so nothing flashes
  white between the splash and the first frame.
- **Plugin** — `mycinema-media` is a `file:` dependency and is registered in
  `android/app/capacitor.build.gradle` automatically by `cap sync`. Its manifest
  adds `REQUEST_INSTALL_PACKAGES`; the APK itself is shared with the installer
  through the app's existing `FileProvider`.
- **Updates** — `www/js/core/updates.js` checks the public GitHub release feed
  and compares it with `APP_VERSION`; see section 6.

## 4. Media access

Android does not let a WebView play `content://` URIs, so the plugin resolves
every item to something playable:

1. If MediaStore gave us a real file path and it is readable, that path is
   returned and the WebView loads it through Capacitor's local server
   (`https://localhost/_capacitor_file_/…`). No copy, instant seeking.
2. Otherwise the document is copied once into
   `cacheDir/mycinema-streams/` and served from there.

Library listing uses one of two sources:

- **No folders added** → every video MediaStore knows about, grouped by the
  folder Android assigned it. Needs `READ_MEDIA_VIDEO` (Android 13+) or
  `READ_EXTERNAL_STORAGE` (12L and older); the app asks on first launch.
- **Folders added** → the system folder picker (`ACTION_OPEN_DOCUMENT_TREE`).
  The grant is persisted, so it survives reboots and needs no permission prompt.

Remove the copy cache at any time by clearing the app's cache in system
settings; nothing else is stored outside `localStorage`. Downloaded update APKs
live in the same cache under `mycinema-updates/` and are cleared on the next
download.

## 5. Release build and signing

```bash
keytool -genkey -v -keystore mycinema-release.jks -keyalg RSA -keysize 2048 \
        -validity 10000 -alias mycinema
```

`android/app/build.gradle` picks the key up from the environment, so nothing has
to be edited (and no keystore ever lands in git):

```powershell
$env:MYCINEMA_KEYSTORE           = "D:\keys\mycinema-release.jks"
$env:MYCINEMA_KEYSTORE_PASSWORD  = "..."
$env:MYCINEMA_KEY_ALIAS          = "mycinema"
$env:MYCINEMA_KEY_PASSWORD       = "..."
```

Then:

```bash
cd android
./gradlew bundleRelease     # .aab for Play
./gradlew assembleRelease   # .apk for sideloading
```

Without those variables the release build is simply unsigned (and CI builds a
debug APK instead), so a fresh clone still compiles.

### Signing in CI (needed for in-app updates)

Four repository secrets are configured: `ANDROID_KEYSTORE_BASE64` (the `.jks`,
base64-encoded), `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS` and
`ANDROID_KEY_PASSWORD`. The workflow decodes the keystore, checks that it can be
read, exports `MYCINEMA_KEYSTORE`, builds `assembleRelease`, and verifies with
`apksigner` that the APK carries the `CN=MyCinema` certificate. A `master` push
without the key now **fails** rather than publishing a debug APK; pull-request
builds may still use the debug key for testing.

The key itself is deliberately not in git. It lives in
`D:\PROJECTS\MyPlayer\.signing\` together with `credentials.txt`. Keep a backup
of that folder: losing it means future APKs can no longer update the installed
app.

Builds published before 1.1.1 were debug-signed on ephemeral CI runners, so
Android cannot install a current release over them. Uninstall the old MyCinema
once, install the current APK (1.1.6) manually, and from then on **Install
update** works in place.

**Keep the key.** Android will only install an update over an app signed with the
same certificate. Debug builds from different CI runs have different debug keys,
so they cannot update each other.

## 6. In-app updates

On launch (and when asked from **Settings → App updates**) the app reads the
latest GitHub release:

```
https://api.github.com/repos/Master-112005/MyPlayerMobile/releases/latest
```

The repository and its releases must be public for anonymous reads. If the tag
is newer than `APP_VERSION`, a bar appears under the header and **Update** opens
a sheet with the release notes. **Install update** calls the plugin's
`installUpdate`:

1. the APK is downloaded to `cacheDir/mycinema-updates/` with progress events
   (`updateProgress` → `{ percent }`);
2. the file is shared with the installer through the app's `FileProvider` (see
   below);
3. an `ACTION_VIEW` intent with the `application/vnd.android.package-archive`
   MIME type opens the system installer.

The APK is shared through the `FileProvider` already declared in
`android/app/src/main/AndroidManifest.xml`
(`${applicationId}.fileprovider`, whose `file_paths.xml` exposes the cache
directory). The plugin manifest only adds `REQUEST_INSTALL_PACKAGES`.

The manifest requests `REQUEST_INSTALL_PACKAGES`. If *Install unknown apps* is
off, `installUpdate` opens that settings screen for MyCinema and the app asks the
user to tap **Install update** again instead of downloading an APK Android will
refuse. Before launching the installer it compares the APK's `versionCode` and
SHA-256 signing certificate with the installed app; a different key (or an older
build) is reported in the sheet with instructions instead of the generic
*App not installed* dialog. After that confirmation the update installs in place
and the app keeps its data (library folders, resume positions).

In a browser there is no plugin, so the same button opens the APK URL as a
download.

## 7. Troubleshooting

| Symptom | Fix |
| --- | --- |
| `Unsupported class file major version 68` | JAVA_HOME points at JDK 22–24; use JDK 21 |
| `SDK location not found` | `ANDROID_HOME`/`ANDROID_SDK_ROOT` missing, or no `local.properties` |
| `Failed to find target with hash string 'android-35'` | `sdkmanager "platforms;android-35"` |
| Videos list is empty on device | Media permission was denied — Settings → Apps → MyCinema → Permissions |
| A video shows "format not supported" | The device decoder cannot read that codec; remux to MP4/H.264 |
| Plugin methods are undefined | `npx cap sync android` was not run after adding the plugin |
| White flash when the app opens | The launch theme was edited; keep `AppTheme.NoActionBarLaunch` |
| "Update available" never appears | Repo/releases are private, or no release was published; run **Settings → App updates → Check** |
| Installer says "App not installed" | The new APK is signed with a different key — see *Signing in CI* |
| Installer says "blocked by Play Protect" | Sideloaded builds trigger this once; choose *Install anyway* |
| Update downloads but nothing opens | Allow *Install unknown apps* for MyCinema in system settings |
| `mycinema.updateDismissed` keeps hiding it | Dismiss only silences that release; the next version shows again |

## 8. Verifying without a device

`npm start` runs the same web layer the APK loads, minus the native provider.
Anything you can test in the browser (library, shelves, search, player, gestures,
subtitles, resume) behaves identically in the shell; only media listing and
`content://` resolution differ, and those live entirely in the plugin.
