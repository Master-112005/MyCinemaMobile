# Live captions

Captions for videos that have no subtitle file, generated on the phone while you
watch.

| Mode | What it does |
| --- | --- |
| **English** | Speech in English → English captions (same-language subtitles) |
| **Japanese → English** | Japanese speech → English captions |
| **Korean → English** | Korean speech → English captions |
| **Auto-detect → English** | Whisper picks the language; anything not English is translated |

Open **Settings → Live captions** in the library, or the subtitles button in the
player while watching, and choose a mode under **Live captions**. The same
settings sheet also offers subtitle position and text size under **Captions**.
The first time, download a model (one tap, once). After that everything runs
offline.

## How it works

```
video file ──MediaExtractor/MediaCodec──▶ 16 kHz mono PCM
          ──energy VAD (SpeechSegmenter)──▶ speech segments (≤ 25 s)
          ──Whisper via sherpa-onnx──▶ text (transcribe, or translate to English)
          ──CaptionText──▶ cleaned, wrapped, timed cues
          ──"captionCues" events──▶ SubtitleTrack ──▶ the existing subtitle overlay
```

The app plays local files, so the engine decodes the audio straight from the file
rather than listening to playback. Timing is therefore exact, no microphone or
screen-capture permission is needed, and captioning can run faster than real time
to stay about a minute ahead of the playhead.

* **Cache.** Cues and the stretches already captioned are stored per video, model
  and mode in the app cache (`mycinema-captions/`). Replaying or seeking back shows
  captions instantly; only uncaptioned stretches are processed. Clearing the app
  cache removes them.
* **Seeking.** A seek outside the captioned range restarts the engine at the new
  position (debounced). A seek inside it just moves on.
* **Audio tracks.** If you switch to another audio track in the player, captions
  restart on that track.

## Models

Downloaded on demand into the app's private storage from the sherpa-onnx
Hugging Face mirrors (`csukuangfj/sherpa-onnx-whisper-base`, `…-small`, int8).
The catalogue is `CaptionModels` in `CaptionModels.kt`.

| Choice | Model | Size (approx.) | Notes |
| --- | --- | --- | --- |
| Fast | Whisper base | 150 MB | Good for clear English; rough for Japanese/Korean |
| Accurate | Whisper small | 370 MB | Noticeably better for Japanese/Korean; needs a fast phone |

This is the only network traffic captions cause. If you want the model files
bundled or side-loaded instead, drop them in
`<app files>/caption-models/<model id>/` with the names in `CaptionModel`.

## Building

```bash
npm install
npm run captions:setup      # downloads the arm64 sherpa-onnx native libraries
npx cap sync android
```

The sherpa-onnx Kotlin API (Apache-2.0, version in `scripts/fetch-sherpa.mjs`) is
vendored under `plugins/mycinema-media/android/src/main/java/com/k2fsa/sherpa/onnx/`.
Only the `.so` files are fetched, because they are large. If they are missing, the
app still builds and captions report that the engine is not installed. CI runs
`npm run captions:setup` automatically.

## Native API (`MyCinemaMedia` plugin)

| Method | Purpose |
| --- | --- |
| `captionStatus()` | `{ available, reason?, models: [{ id, label, note, approxMb, installed }] }` |
| `downloadCaptionModel({ model })` | Download; progress arrives as `captionModelProgress` |
| `cancelCaptionDownload()` / `deleteCaptionModel({ model })` | |
| `startCaptions({ id, uri, path, model, language, task, from, audioTrack?, sendCached? })` | Resolves `{ session }`; cues follow as events |
| `updateCaptionPlayhead({ position })` | Lets the engine stay about 60 s ahead |
| `stopCaptions({ release? })` | `release: true` also frees the model's memory |

Events: `captionCues { session, cues[] }`, `captionState { session, state, position?, message? }`
(`loading`, `running`, `ahead`, `done`, `error`), `captionModelProgress`.

## Tests

```bash
npm test                    # JS side, with a mocked plugin (no dependencies)
```

The pure Kotlin logic (`CaptionLogic.kt`: speech segmenter, resampler, text cleanup,
coverage) has a plain-JVM test in `tests/captions/CaptionLogicTest.kt`:

```bash
kotlinc plugins/mycinema-media/android/src/main/java/com/myplayer/cinema/media/CaptionLogic.kt \
        tests/captions/CaptionLogicTest.kt -include-runtime -d /tmp/caption-test.jar
java -jar /tmp/caption-test.jar
```

## Known limits

* **Not yet run on a phone.** The Android code was type-checked against stubs and
  the logic unit-tested, but there was no Android SDK or device here. Expect a
  first-build fix or two, and check the model file names in `CaptionModels.kt`
  against the Hugging Face repos.
* arm64-v8a only (the 32-bit libraries are not fetched; set `CAPTION_ABIS` in
  `scripts/fetch-sherpa.mjs` to add more).
* Only audio the device can decode works. AC-3, E-AC-3 and DTS tracks often cannot.
* Whisper is tuned for speech. Music and loud noise can yield stray or invented
  lines; the cleaner drops the obvious ones (♪, `[Music]`, repeated loops).
* Speed depends on the phone. On a slow one, captions may trail the video for the
  first minute until the look-ahead builds up.
* English-only audio with a Japanese or Korean mode selected will not caption well:
  the language is forced. Use Auto-detect if a file mixes languages.
