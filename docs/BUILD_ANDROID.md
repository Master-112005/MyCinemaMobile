# Building MyCinema for Android

MyCinema Mobile is a native Kotlin + Jetpack Compose app. Everything needed to
build it is in this repository; only the sherpa-onnx native speech libraries
are fetched separately because they are large binaries.

---

## 1. Prerequisites

| Tool | Version | Why |
| --- | --- | --- |
| JDK | **21** | Gradle 8.11.1 / AGP 8.7.2 toolchain |
| Android SDK | platform 35, build-tools 35.0.0 | `compileSdk` / `targetSdk` 35 |
| Git, curl, tar | any recent | clone and one-time library fetch |

The wrapper downloads Gradle 8.11.1 itself. `minSdk` is 29 (Android 10).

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

## 2. Fetch the live-caption speech libraries (one time)

The sherpa-onnx Kotlin API is vendored under
`app/src/main/java/com/k2fsa/sherpa/onnx/`. The matching native libraries
(`libonnxruntime.so`, `libsherpa-onnx-jni.so`, arm64-v8a, about 24 MB) are
git-ignored and fetched from the sherpa-onnx v1.12.33 GitHub release.

**Bash / macOS / Linux / Git Bash:**

```bash
curl -fL -o /tmp/sherpa.tar.bz2 \
  https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.12.33/sherpa-onnx-v1.12.33-android.tar.bz2
mkdir -p /tmp/sherpa app/src/main/jniLibs/arm64-v8a
tar -xjf /tmp/sherpa.tar.bz2 -C /tmp/sherpa
cp /tmp/sherpa/jniLibs/arm64-v8a/libonnxruntime.so app/src/main/jniLibs/arm64-v8a/
cp /tmp/sherpa/jniLibs/arm64-v8a/libsherpa-onnx-jni.so app/src/main/jniLibs/arm64-v8a/
```

**Windows PowerShell (run from the repo root):**

```powershell
$work = Join-Path $env:TEMP 'sherpa-setup'
New-Item -ItemType Directory -Force -Path $work, 'app\src\main\jniLibs\arm64-v8a' | Out-Null
$url = 'https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.12.33/sherpa-onnx-v1.12.33-android.tar.bz2'
Invoke-WebRequest -Uri $url -OutFile "$work\sherpa.tar.bz2"
tar -xjf "$work\sherpa.tar.bz2" -C $work
Copy-Item "$work\jniLibs\arm64-v8a\libonnxruntime.so" 'app\src\main\jniLibs\arm64-v8a\'
Copy-Item "$work\jniLibs\arm64-v8a\libsherpa-onnx-jni.so" 'app\src\main\jniLibs\arm64-v8a\'
```

Skipping this step still builds a working app; live captions then report that
the speech engine is not installed. CI runs the same download in both jobs.

## 3. Build and test

```bash
./gradlew testDebugUnitTest assembleDebug
```

Windows:

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```

- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`
- Unit-test report: `app/build/reports/tests/testDebugUnitTest/index.html`
- Install on a connected device: `adb install -r app/build/outputs/apk/debug/app-debug.apk`

Or open the repository root in Android Studio and press Run.

The JVM unit tests cover pure logic only (subtitle parsing, version comparison,
resume rules, natural sorting, update normalisation, caption segmentation and
text cleanup). Playback, gestures, MediaStore/SAF and live captions need a real
device for a smoke test.

## 4. Release build and signing

`app/build.gradle.kts` reads the release key from environment variables:

| Variable | Value |
| --- | --- |
| `MYCINEMA_KEYSTORE` | absolute path to the `.jks` file |
| `MYCINEMA_KEYSTORE_PASSWORD` | keystore password |
| `MYCINEMA_KEY_ALIAS` | key alias |
| `MYCINEMA_KEY_PASSWORD` | key password |

When `MYCINEMA_KEYSTORE` is set, `assembleRelease` signs with that key and writes
`app/build/outputs/apk/release/app-release.apk`. Without it, the release variant
is unsigned and local debug builds still work normally.

```powershell
$env:MYCINEMA_KEYSTORE = 'D:\PROJECTS\MyPlayer\.signing\mycinema-release.jks'
$env:MYCINEMA_KEYSTORE_PASSWORD = '...'
$env:MYCINEMA_KEY_ALIAS = '...'
$env:MYCINEMA_KEY_PASSWORD = '...'
.\gradlew.bat assembleRelease
```

Never put the keystore or passwords in the repository. The real release key is
kept outside git in `D:\PROJECTS\MyPlayer\.signing\` and mirrored into the four
GitHub Actions secrets (`ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`,
`ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`). The workflow decodes the base64
secret into `$RUNNER_TEMP` and maps it to the `MYCINEMA_*` variables above.

## 5. Version bumps

Edit the two values at the top of `app/build.gradle.kts`:

```kotlin
val appVersionName = "1.2.9"
val appVersionCode = 10209
```

The workflow reads both with `sed`, names artifacts `MyCinema-<version>.apk`,
puts the version and code into `update.json`, and publishes the GitHub release
under tag `v<version>`. If a release for that tag already exists it is left
alone.

## 6. Continuous builds

`.github/workflows/android.yml` runs on every push, pull request and manual
dispatch:

1. **Verify** — fetches the sherpa-onnx libraries, checks key files exist and
   runs `testDebugUnitTest assembleDebug`.
2. **Build** — builds a signed release APK when the signing secrets exist, or a
   debug APK on pull requests / non-`master` branches. A `master` push without
   signing secrets fails instead of publishing a debug-signed APK. It verifies
   the signature with `apksigner`, packages the APK + `update.json` +
   `SHA256SUMS.txt`, uploads them as an artifact, and on `master` creates the
   GitHub release when that version has not been released yet.

Do not push secrets or signing material; use repository secrets only.
