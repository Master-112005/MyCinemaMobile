// Keep every version number in the project derived from package.json.
//
// `package.json` is the single source of truth (the release tag and the update
// check are built from it). The WebView and Gradle cannot read it, so the
// version is copied into three places:
//
//   www/js/core/config.js   APP_VERSION — what the running app compares with
//                           the release tag on GitHub
//   www/index.html          the static "Version x.y.z" labels, shown before
//                           the JavaScript boots
//   package-lock.json       the root version npm records for the package
//   android/app/build.gradle  versionCode/versionName for local Gradle builds
//                           (CI re-applies these for real releases)
//
// Run `npm run version:sync` after editing package.json — `npm start` and
// `npm run sync` do it for you, and the GitHub workflow runs it before
// building, so a version bump only ever has to happen in package.json.

import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const pkg = JSON.parse(readFileSync(join(root, 'package.json'), 'utf8'));
const version = String(pkg.version ?? '').trim();

if (!/^\d+\.\d+\.\d+$/.test(version)) {
  console.error(`package.json needs a "version" like 1.2.3 (found "${version}").`);
  process.exit(1);
}

const [major, minor, build] = version.split('.').map(Number);
// Same formula the workflow uses for the Android versionCode.
const versionCode = major * 10000 + minor * 100 + build;

const updated = [];

/** Rewrite one file; a null result means the expected version text was missing. */
function patch(relativePath, transform) {
  const file = join(root, relativePath);
  const before = readFileSync(file, 'utf8');
  const after = transform(before);
  if (after == null) {
    console.error(`Could not find a version to update in ${relativePath}.`);
    process.exitCode = 1;
    return;
  }
  if (after !== before) {
    writeFileSync(file, after);
    updated.push(relativePath);
  }
}

patch('www/js/core/config.js', (source) =>
  source.replace(/(APP_VERSION\s*=\s*')([^']*)(')/, `$1${version}$3`)
);

patch('www/index.html', (source) => {
  const next = source.replace(/Version \d+\.\d+\.\d+/g, `Version ${version}`);
  return next.includes(`Version ${version}`) ? next : null;
});

patch('package-lock.json', (source) => {
  // Only the root package carries the app version; dependency entries have
  // their own `version` fields and must not be touched.
  const root = /^(\{\s*\n\s*"name":\s*"[^"]*",\s*\n\s*"version":\s*")[^"]*(")/.exec(source);
  const pkg = /\n(\s*"":\s*\{\s*\n\s*"name":\s*"[^"]*",\s*\n\s*"version":\s*")[^"]*(")/.exec(source);
  if (!root || !pkg) return null;
  return source
    .replace(root[0], `${root[1]}${version}${root[2]}`)
    .replace(pkg[0], `\n${pkg[1]}${version}${pkg[2]}`);
});

patch('android/app/build.gradle', (source) => {
  const next = source
    .replace(/\bversionCode \d+/, `versionCode ${versionCode}`)
    .replace(/\bversionName "[^"]*"/, `versionName "${version}"`);
  const ok = /\bversionCode \d+/.test(next) && next.includes(`versionName "${version}"`);
  return ok ? next : null;
});

console.log(
  updated.length
    ? `Version ${version} (${versionCode}): updated ${updated.join(', ')}`
    : `Version ${version} (${versionCode}): already in sync`
);
