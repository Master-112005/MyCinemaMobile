# Live captions

On-device captions for videos that have no subtitle file, generated while you
watch.

| Mode | What it does |
| --- | --- |
| **Off** | No live captions |
| **English** | Speech in English → English captions |
| **Japanese → English** | Japanese speech → English captions |
| **Korean → English** | Korean speech → English captions |
| **Auto-detect → English** | Whisper picks the language; non-English speech is translated |

Choose the mode and model under **Settings → Live captions** in the library, or
from the captions button in the player's menu sheet. Subtitle position and text
size are under **Settings → Subtitle appearance** and the player's subtitle
section.

## How it works

```
video file ──MediaExtractor/MediaCodec──▶ 16 kHz mono PCM      (PcmDecoder)
          ──energy VAD (SpeechSegmenter)──▶ speech segments     (CaptionLogic)
          ──Whisper via sherpa-onnx──▶ text                     (CaptionEngine)
          ──CaptionText──▶ cleaned, wrapped, timed cues         (CaptionLogic)
          ──onCues listener──▶ SubtitleTrack ──▶ subtitle overlay
```

The engine (`media/CaptionEngine.kt`) decodes audio straight from the video
file, so timing is exact and no microphone or screen-capture permission is
needed. It runs on a single background thread below UI priority and captions up
to about 60 seconds ahead of the playhead (`LOOKAHEAD_SEC`), then waits.

- **Cache.** Cues and covered ranges are stored per video, audio track, model
  and mode in `cacheDir/mycinema-captions`. Replaying or seeking back shows
  captions immediately; only uncaptioned stretches are processed. Clearing app
  cache removes them.
- **Controller.** `media/LiveCaptionController.kt` owns a player session: it
  starts the engine when a video plays, restarts after a seek outside the
  covered range (debounced 400 ms), sends playhead updates about once a second,
  and exposes phases `off`, `needs-model`, `loading`, `running`, `ahead`,
  `done`, `error`.
- **Seeking.** A seek inside the covered range just moves on. A seek outside it
  restarts the engine at the new position.
- **Audio tracks.** Switching the audio track in the player stops and restarts
  captions for that track.
- **Model manager.** `CaptionManager` is the app-wide Compose-state holder for
  engine status, model downloads (with progress/cancel) and the last error. It
  outlives the player, so a download started in Settings keeps running.

## Models

Models are downloaded on demand from the sherpa-onnx Hugging Face mirrors
(`csukuangfj/sherpa-onnx-whisper-base`, `…-small`; int8 encoder/decoder +
`tokens.txt`) into the app's private files directory. The catalogue lives in
`CaptionModels.kt`.

| Choice | Model | Size (approx.) | Notes |
| --- | --- | --- | --- |
| Fast | Whisper base | 150 MB | Good for clear English; rough for Japanese/Korean |
| Accurate | Whisper small | 370 MB | Noticeably better for Japanese/Korean; needs a fast phone |

The model download is the only network traffic live captions cause. The engine
checks that all three files are present before reporting a model as installed.
If the engine's `.so` libraries are missing from the build, captions are
reported as unavailable and everything else in the app keeps working.

## Building the native part

The sherpa-onnx Kotlin API (Apache-2.0, v1.12.33) is vendored under
`app/src/main/java/com/k2fsa/sherpa/onnx/`. Only the arm64-v8a native libraries
are fetched, because they are large and git-ignored:

```bash
curl -fL -o /tmp/sherpa.tar.bz2 \
  https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.12.33/sherpa-onnx-v1.12.33-android.tar.bz2
mkdir -p /tmp/sherpa app/src/main/jniLibs/arm64-v8a
tar -xjf /tmp/sherpa.tar.bz2 -C /tmp/sherpa
cp /tmp/sherpa/jniLibs/arm64-v8a/{libonnxruntime.so,libsherpa-onnx-jni.so} app/src/main/jniLibs/arm64-v8a/
```

The full Windows/PowerShell steps are in
[`docs/BUILD_ANDROID.md`](BUILD_ANDROID.md). The CI workflow performs the same
download in both jobs. Without the `.so` files the app still builds.

## Tests

The pure Kotlin logic (`CaptionLogic.kt`: resampler, speech segmenter, text
cleanup/wrapping, coverage tracking) is covered by JVM unit tests under
`app/src/test/`. Run:

```bash
./gradlew testDebugUnitTest
```

## Known limits

- **Not yet run on a phone.** The pure logic is unit-tested and the app
  compiles, but Whisper on real audio still needs an on-device smoke test.
  Check the model file names against the Hugging Face repos if a download
  succeeds but the engine refuses the model.
- arm64-v8a only (no 32-bit or x86 libraries are bundled).
- Only audio the device can decode works. AC-3, E-AC-3 and DTS tracks often
  cannot be decoded on phones.
- Whisper is tuned for speech. Music and loud noise can produce stray or
  invented lines; the cleaner drops the obvious ones (`♪`, `[Music]`, repeated
  loops).
- Speed depends on the phone. On a slow device captions may trail playback for
  the first minute until the look-ahead builds up.
- Selecting Japanese or Korean forces that language; English-only audio in those
  modes will not caption well. Use Auto-detect for mixed-language files.
