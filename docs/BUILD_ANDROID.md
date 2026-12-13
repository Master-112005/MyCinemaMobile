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
npx cap sync android            # copy www/ into the Android project
```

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

## 3. What is already configured

- **App identity** — `com.myplayer.cinema`, label *MyCinema*
  (`capacitor.config.json`, `android/app/src/main/res/values/strings.xml`).
- **Icons and splash** — generated from `www/assets/icon.svg` into every mipmap
  density plus adaptive-icon foregrounds; launch screen is `#0A0B0D` with the
  clapper mark. There is no default Capacitor artwork left.
- **Theme** — dark `AppTheme` with a transparent status bar, so nothing flashes
  white between the splash and the first frame.
- **Plugin** — `mycinema-media` is a `file:` dependency and is registered in
  `android/app/capacitor.build.gradle` automatically by `cap sync`.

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
settings; nothing else is stored outside `localStorage`.

## 5. Release build

```bash
keytool -genkey -v -keystore mycinema.jks -keyalg RSA -keysize 2048 \
        -validity 10000 -alias mycinema
```

Add the signing config to `android/app/build.gradle` (or use Android Studio's
*Generate Signed App Bundle*), then:

```bash
cd android
./gradlew bundleRelease     # .aab for Play
./gradlew assembleRelease   # .apk for sideloading
```

## 6. Troubleshooting

| Symptom | Fix |
| --- | --- |
| `Unsupported class file major version 68` | JAVA_HOME points at JDK 22–24; use JDK 21 |
| `SDK location not found` | `ANDROID_HOME`/`ANDROID_SDK_ROOT` missing, or no `local.properties` |
| `Failed to find target with hash string 'android-35'` | `sdkmanager "platforms;android-35"` |
| Videos list is empty on device | Media permission was denied — Settings → Apps → MyCinema → Permissions |
| A video shows "format not supported" | The device decoder cannot read that codec; remux to MP4/H.264 |
| Plugin methods are undefined | `npx cap sync android` was not run after adding the plugin |
| White flash when the app opens | The launch theme was edited; keep `AppTheme.NoActionBarLaunch` |

## 7. Verifying without a device

`npm start` runs the same web layer the APK loads, minus the native provider.
Anything you can test in the browser (library, shelves, search, player, gestures,
subtitles, resume) behaves identically in the shell; only media listing and
`content://` resolution differ, and those live entirely in the plugin.
