/**
 * 正式包的体积和处理器类型门禁。
 *
 * 门禁脚本早就有，但没有任何工作流调用它，v0.19.0 到 v0.21.0 有 7 个版本超过上限
 * 也照发了；它当时也只看「该有的处理器在不在」，混进多余的照样放行。
 * 这里守两件事：脚本会拦下这两种包，而且两个工作流真的在用它。
 */
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

const repo = path.resolve(import.meta.dirname, '..', '..');
const gate = path.join(repo, 'rurea-mobile', 'scripts', 'release-gate.mjs');
const budgets = JSON.parse(fs.readFileSync(path.join(repo, '.github', 'release-budgets.json'), 'utf8'));
const read = (...parts) => fs.readFileSync(path.join(repo, ...parts), 'utf8').replaceAll('\r\n', '\n');

/** 只有文件名、没有内容的 ZIP，门禁只看目录。 */
function fakeApk(names) {
  const locals = [];
  const directory = [];
  let offset = 0;
  for (const name of names) {
    const bytes = Buffer.from(name);
    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(bytes.length, 26);
    const central = Buffer.alloc(46);
    central.writeUInt32LE(0x02014b50, 0);
    central.writeUInt16LE(bytes.length, 28);
    central.writeUInt32LE(offset, 42);
    locals.push(local, bytes);
    directory.push(central, bytes);
    offset += 30 + bytes.length;
  }
  const central = Buffer.concat(directory);
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0);
  end.writeUInt16LE(names.length, 8);
  end.writeUInt16LE(names.length, 10);
  end.writeUInt32LE(central.length, 12);
  end.writeUInt32LE(offset, 16);
  return Buffer.concat([...locals, central, end]);
}

const filesFor = abi => [
  `lib/${abi}/libreactnative.so`, `lib/${abi}/libhermes.so`, `lib/${abi}/librurea-speech.so`,
  `assets/sandbox-packs/${abi}/pack.zip`,
];
const bundle = 'assets/index.android.bundle';

function runGate(names, limits = {}) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'release-gate-'));
  try {
    const apk = path.join(dir, 'app.apk');
    const limitsFile = path.join(dir, 'budgets.json');
    fs.writeFileSync(apk, fakeApk(names));
    fs.writeFileSync(limitsFile, JSON.stringify({ ...budgets, ...limits }));
    const run = spawnSync(process.execPath, [gate, '--apk', apk, '--budgets', limitsFile, '--skip-signing'],
      { encoding: 'utf8', env: { ...process.env, GITHUB_ACTIONS: '' } });
    assert.ok(run.stdout, run.stderr);
    return { ...JSON.parse(run.stdout), status: run.status, stderr: run.stderr };
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
}

test('a 64-bit phone package within the limit passes the size and contents checks', () => {
  const result = runGate([bundle, ...filesFor('arm64-v8a')]);
  assert.equal(result.abiPass, true, result.stderr);
  assert.equal(result.sizePass, true);
  assert.equal(result.bundlePass, true);
  // 没核对签名不能算通过
  assert.equal(result.pass, false);
  assert.equal(result.status, 1);
});

test('libraries for other processors are refused, not only missing ones', () => {
  const result = runGate([bundle, ...filesFor('arm64-v8a'), ...filesFor('x86_64'), 'lib/armeabi-v7a/libhermes.so']);
  assert.equal(result.abiPass, false);
  assert.deepEqual(result.unexpectedAbis, ['armeabi-v7a', 'x86_64']);
  assert.match(result.stderr, /多余的处理器文件：armeabi-v7a、x86_64/);
});

test('an emulator sandbox pack alone is refused', () => {
  const result = runGate([bundle, ...filesFor('arm64-v8a'), 'assets/sandbox-packs/x86_64/pack.zip']);
  assert.equal(result.abiPass, false);
  assert.deepEqual(result.unexpectedAbis, ['x86_64']);
});

test('a package without its own library or sandbox is refused', () => {
  const files = filesFor('arm64-v8a');
  for (const lost of files) {
    const result = runGate([bundle, ...files.filter(name => name !== lost)]);
    assert.equal(result.abiPass, false, `${lost} is missing`);
    assert.match(result.stderr, /安装包缺少 arm64-v8a/);
  }
});

test('a package over the limit is refused and says by how much', () => {
  const result = runGate([bundle, ...filesFor('arm64-v8a')], { apkBytesMax: 100 });
  assert.equal(result.sizePass, false);
  assert.equal(result.status, 1);
  assert.match(result.stderr, /超过上限/);
});

test('releases hold 64-bit phone files only', () => {
  assert.deepEqual(budgets.abis, ['arm64-v8a']);
});

test('both workflows build for the listed processors and run the gate', () => {
  const abis = budgets.abis.join(',');
  for (const file of ['android.yml', 'signing-verify.yml']) {
    const workflow = read('.github', 'workflows', file);
    const build = workflow.indexOf(`:app:assembleRelease \\\n            -PreactNativeArchitectures=${abis} \\\n`);
    const check = workflow.indexOf('run: node rurea-mobile/scripts/release-gate.mjs --apk');
    assert.ok(build > 0, `${file} builds for ${abis}`);
    assert.ok(check > build, `${file} checks the package after building it`);
    assert.doesNotMatch(workflow, /release-gate\.mjs[^\n]*(--skip-signing|--allow-test-signing|\|\|)/);
  }
  const release = read('.github', 'workflows', 'android.yml');
  assert.ok(release.indexOf('release-gate.mjs --apk') < release.indexOf('Publish GitHub Release'),
    'the gate runs before anything is published');
  assert.match(read('build-signed-apk.ps1'), new RegExp(`ORG_GRADLE_PROJECT_reactNativeArchitectures = '${abis}'`));
});
