// Downloads the sherpa-onnx native libraries (arm64-v8a) used by live captions
// and unpacks them into the plugin's jniLibs folder. Run once after cloning:
//
//   npm run captions:setup
//
// The Kotlin API sources are already vendored in the plugin; only the .so files
// are fetched, because they are ~40 MB and do not belong in git.
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, copyFileSync, rmSync, createWriteStream } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { pipeline } from 'node:stream/promises';

const VERSION = '1.12.33'; // keep in step with the vendored Kotlin API
const ABIS = (process.env.CAPTION_ABIS || 'arm64-v8a').split(',');
const FILES = ['libonnxruntime.so', 'libsherpa-onnx-jni.so'];

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const target = join(root, 'plugins/mycinema-media/android/src/main/jniLibs');

if (ABIS.every((abi) => FILES.every((f) => existsSync(join(target, abi, f)))) && !process.env.FORCE) {
  console.log('sherpa-onnx libraries already present (FORCE=1 to refetch).');
  process.exit(0);
}

const url = `https://github.com/k2-fsa/sherpa-onnx/releases/download/v${VERSION}/sherpa-onnx-v${VERSION}-android.tar.bz2`;
const work = mkdtempSync(join(tmpdir(), 'sherpa-'));
const archive = join(work, 'android.tar.bz2');

try {
  console.log(`Downloading ${url}`);
  const response = await fetch(url, { redirect: 'follow' });
  if (!response.ok) throw new Error(`download failed: HTTP ${response.status}`);
  await pipeline(response.body, createWriteStream(archive));

  execFileSync('tar', ['xjf', archive, '-C', work], { stdio: 'inherit' });
  for (const abi of ABIS) {
    mkdirSync(join(target, abi), { recursive: true });
    for (const file of FILES) {
      copyFileSync(join(work, 'jniLibs', abi, file), join(target, abi, file));
    }
    console.log(`Installed ${abi}`);
  }
} finally {
  rmSync(work, { recursive: true, force: true });
}
