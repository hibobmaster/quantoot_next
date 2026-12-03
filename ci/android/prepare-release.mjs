import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { copyFile, mkdir, readFile, stat, writeFile } from 'node:fs/promises';
import { basename, join } from 'node:path';
import { versionTag } from './release-notes.mjs';

const version = versionTag.exec(process.env.FORGEJO_REF_NAME ?? '')?.[1];
if (!version || !process.env.ANDROID_HOME) {
  throw new Error('Expected a version tag and an Android SDK');
}

const expectedSigner = '19dbe161f618824b285929b00eda4e6d05d377b962d82a4555dbef0a8f1b413b';
const abis = ['armeabi-v7a', 'arm64-v8a', 'x86', 'x86_64'];
const apkDir = 'androidApp/build/outputs/apk/release';
const releaseDir = 'androidApp/build/ci-release';
const toolsDir = join(process.env.ANDROID_HOME, 'build-tools', '37.0.0');
const tool = (name, ...args) => execFileSync(join(toolsDir, name), args, { encoding: 'utf8' });
const { elements } = JSON.parse(await readFile(join(apkDir, 'output-metadata.json'), 'utf8'));
if (elements.length !== abis.length) {
  throw new Error('Expected exactly four ABI APKs');
}

const apks = [];
for (const [index, abi] of abis.entries()) {
  const apk = elements.find(({ filters }) =>
    filters.length === 1 && filters[0].filterType === 'ABI' && filters[0].value === abi);
  if (!apk || basename(apk.outputFile) !== apk.outputFile || !apk.outputFile.endsWith('.apk')) {
    throw new Error(`Missing or invalid APK output for ${abi}`);
  }
  const source = join(apkDir, apk.outputFile);
  const { size } = await stat(source);
  if (size < 1 || size > 32 * 1024 * 1024) {
    throw new Error(`Unexpected APK size for ${abi}`);
  }
  const badging = tool('aapt2', 'dump', 'badging', source);
  const pkg = /^package: name='com\.quanquan\.quantoot' versionCode='([0-9]+)' versionName='([^']*)'/m.exec(badging);
  const nativeCode = /^native-code: (.+)$/m.exec(badging)?.[1];
  if (!pkg || Number(pkg[1]) !== apk.versionCode || pkg[2] !== version ||
      nativeCode !== `'${abi}'` || /^application-debuggable/m.test(badging)) {
    throw new Error(`Unexpected package, version, or ABI for ${abi}`);
  }
  const baseVersionCode = apk.versionCode - index - 1;
  if (baseVersionCode < 0 || baseVersionCode % 10 !== 0 ||
      (index > 0 && baseVersionCode !== apks[0].baseVersionCode)) {
    throw new Error(`Unexpected ABI version code ${apk.versionCode} for ${abi}`);
  }
  tool('zipalign', '-c', '-P', '16', '4', source);
  const signature = tool('apksigner', 'verify', '--verbose', '--print-certs', source);
  const signers = new Set([...signature.matchAll(/certificate SHA-256 digest: ([0-9a-f]{64})$/gmi)]
    .map((match) => match[1].toLowerCase()));
  if (signers.size !== 1 || !signers.has(expectedSigner) ||
      !signature.includes('Verified using v2 scheme (APK Signature Scheme v2): true')) {
    throw new Error(`Unexpected release signature for ${abi}`);
  }
  apks.push({ source, name: `QuanToot-${version}-${abi}.apk`, baseVersionCode });
  console.log(`Verified ${abi} (${apk.versionCode})`);
}

await mkdir(releaseDir, { recursive: true });
const manifest = [];
for (const { source, name } of apks) {
  const dest = join(releaseDir, name);
  await copyFile(source, dest);
  manifest.push(`${createHash('sha256').update(await readFile(dest)).digest('hex')}  ${name}\n`);
}
await writeFile(join(releaseDir, 'SHA256SUMS.txt'), manifest.join(''));
