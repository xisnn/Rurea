#!/usr/bin/env node
/**
 * Release-candidate APK gate.
 *
 * From the repository root, as the release workflow runs it:
 *   node rurea-mobile/scripts/release-gate.mjs --apk app-release.apk
 *
 * The size limit and the processor types come from .github/release-budgets.json.
 * The APK must hold exactly those types: releases up to v0.21.0 also shipped the
 * libraries and the Linux sandbox for emulators and 32-bit phones, which almost
 * doubled the download. `--abis x86_64` overrides the list for a test build.
 *
 * It also checks the required React Native libraries, the Hermes JS bundle, and
 * (by default) that the signer matches the recorded release certificate.
 * `--allow-test-signing` accepts the recorded debug certs for test-only builds
 * and marks the result testOnly. `--skip-signing` only avoids running apksigner;
 * it reports signing.skipped and fails the gate, because an unverified signer is
 * not a passing one.
 */
import fs from 'node:fs';
import path from 'node:path';
import { execFileSync } from 'node:child_process';

function arg(name, fallback = null) {
  const index = process.argv.indexOf(name);
  return index >= 0 ? process.argv[index + 1] : fallback;
}
const apk = path.resolve(arg('--apk', 'android/app/build/outputs/apk/release/app-release.apk'));
const budgetsPath = arg('--budgets', '.github/release-budgets.json');
const budgets = JSON.parse(fs.readFileSync(budgetsPath, 'utf8'));
const abis = (arg('--abis') ?? (budgets.abis || []).join(',')).split(',').map(value => value.trim()).filter(Boolean);
const allowTestSigning = process.argv.includes('--allow-test-signing');
const signingConfigPath = arg('--signing-config', '.github/release-signing.json');
const required = ['libreactnative.so', 'libhermes.so', 'librurea-speech.so'];

/** File names from the ZIP central directory, so the gate needs no JDK. */
function zipEntries(file) {
  const data = fs.readFileSync(file);
  const end = data.lastIndexOf(Buffer.from([0x50, 0x4b, 0x05, 0x06]));
  if (end < 0) throw new Error(`not a ZIP file: ${file}`);
  const names = [];
  let at = data.readUInt32LE(end + 16);
  for (let left = data.readUInt16LE(end + 10); left > 0; left--) {
    if (data.readUInt32LE(at) !== 0x02014b50) throw new Error(`damaged ZIP directory: ${file}`);
    const nameLength = data.readUInt16LE(at + 28);
    names.push(data.toString('utf8', at + 46, at + 46 + nameLength));
    at += 46 + nameLength + data.readUInt16LE(at + 30) + data.readUInt16LE(at + 32);
  }
  return names;
}
const entries = zipEntries(apk);
const abisUnder = prefix => [...new Set(entries.filter(name => name.startsWith(prefix))
  .map(name => name.slice(prefix.length).split('/')[0]))].sort();
const apkAbis = abisUnder('lib/');
const sandboxAbis = abisUnder('assets/sandbox-packs/');
const unexpectedAbis = [...new Set([...apkAbis, ...sandboxAbis])].filter(abi => !abis.includes(abi)).sort();
const missing = [];
for (const abi of abis) {
  for (const lib of required) if (!entries.includes(`lib/${abi}/${lib}`)) missing.push(`${abi}/${lib}`);
}
const bundlePresent = entries.includes('assets/index.android.bundle');
const bytes = fs.statSync(apk).size;
const abiPass = abis.length > 0 && abis.every(abi => apkAbis.includes(abi) && sandboxAbis.includes(abi)) &&
  unexpectedAbis.length === 0 && missing.length === 0;
const sizePass = bytes <= budgets.apkBytesMax;
const bundlePass = bundlePresent;

function findApksigner() {
  const sdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT;
  if (!sdk) return null;
  const tools = path.join(sdk, 'build-tools');
  if (!fs.existsSync(tools)) return null;
  const versions = fs.readdirSync(tools).sort((a, b) => b.localeCompare(a, undefined, { numeric: true }));
  for (const version of versions) {
    const candidate = path.join(tools, version, process.platform === 'win32' ? 'apksigner.bat' : 'apksigner');
    if (fs.existsSync(candidate)) return candidate;
  }
  return null;
}

// An unchecked signature must not read as a passed one: the overall gate ANDs
// signing.pass, so skipping the check has to fail the build instead of waving
// it through. abiPass/sizePass/bundlePass remain available separately.
let signing = { checked: false, skipped: true, pass: false, digests: [], testOnly: false };
if (!process.argv.includes('--skip-signing')) {
  try {
    const config = JSON.parse(fs.readFileSync(path.resolve(signingConfigPath), 'utf8'));
    const apksigner = findApksigner();
    if (!apksigner) throw new Error('apksigner not found; set ANDROID_HOME');
    const output = execFileSync(apksigner, ['verify', '--print-certs', apk], {
      encoding: 'utf8', maxBuffer: 16 * 1024 * 1024,
      shell: process.platform === 'win32',
    });
    const digests = [...output.matchAll(/certificate SHA-256 digest: ([0-9a-f]{64})/gi)].map(match => match[1].toLowerCase());
    const knownGood = new Set((config.knownGoodCertificateSha256 || []).map(value => value.toLowerCase()));
    const testCerts = new Set((config.testOnlyDebugCertificates || []).map(value => value.toLowerCase()));
    const testOnly = digests.some(digest => testCerts.has(digest));
    const knownGoodMatch = digests.some(digest => knownGood.has(digest));
    signing = {
      checked: true,
      skipped: false,
      digests,
      testOnly,
      pass: knownGoodMatch || (allowTestSigning && testOnly),
    };
  } catch (error) {
    signing = { checked: true, skipped: false, pass: false, digests: [], testOnly: false, error: String(error.message).slice(0, 300) };
  }
}

const result = {
  formatVersion: 1, apk, mode: 'p6',
  bytes, abis, apkAbis, sandboxAbis, unexpectedAbis, requiredLibraries: required,
  missingLibraries: missing,
  bundlePresent, bundlePass, signing,
  budget: { apkBytesMax: budgets.apkBytesMax }, abiPass, sizePass,
  pass: abiPass && sizePass && bundlePass && signing.pass,
};
const out = arg('--json');
if (out) fs.writeFileSync(out, JSON.stringify(result, null, 2));
console.log(JSON.stringify(result, null, 2));

const mb = value => (value / 1e6).toFixed(1) + ' MB';
const problems = [
  !sizePass && `安装包 ${mb(bytes)}，超过上限 ${mb(budgets.apkBytesMax)}`,
  unexpectedAbis.length > 0 && `安装包混进了多余的处理器文件：${unexpectedAbis.join('、')}`,
  !abiPass && unexpectedAbis.length === 0 &&
    `安装包缺少 ${abis.join('、') || '（未指定处理器类型）'} 需要的文件：${missing.join('、') || '内置沙箱或运行库'}`,
  !bundlePass && '安装包里没有 JS 代码包',
  !signing.pass && `签名没有通过核对${signing.error ? `：${signing.error}` : ''}`,
].filter(Boolean);
for (const problem of problems) console.error(`${process.env.GITHUB_ACTIONS ? '::error::' : ''}${problem}`);
if (!result.pass) process.exitCode = 1;
