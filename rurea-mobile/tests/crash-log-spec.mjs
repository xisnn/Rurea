/** 本机崩溃记录：错误边界、全局捕获、查看 / 导出 / 清空。脱敏与条数上限的行为测试在 CrashRecordsTest.kt。 */
import assert from 'node:assert/strict';
import fs from 'node:fs';
import test from 'node:test';
import { componentHarness, loadSource } from './support/component-harness.mjs';

const read = (file) => fs.readFileSync(new URL('../' + file, import.meta.url), 'utf8');
const settle = () => new Promise((resolve) => setImmediate(resolve));

function nativeLog(overrides = {}) {
  const records = [];
  return {
    records,
    record: (name, message, stack, componentStack, fatal) => {
      records.push({ name, message, stack, componentStack, fatal });
      return true;
    },
    list: async () => '[]',
    clear: async () => true,
    ...overrides,
  };
}
const nativeModules = (log, os = 'android') => ({
  'react-native': { Platform: { OS: os, Version: 35 }, NativeModules: log ? { RureaCrashLog: log } : {} },
});

// ── 错误边界 ─────────────────────────────────────────────────────────

/** 按 React 的约定驱动边界：子组件抛错 → getDerivedStateFromError → 重新渲染 → componentDidCatch。 */
function mountBoundary(log, child) {
  class Component {
    constructor(props) { this.props = props; }
    setState(update) { this.state = { ...this.state, ...(typeof update === 'function' ? update(this.state) : update) }; }
  }
  const createElement = (type, props, ...children) => ({ type, props: props ?? {}, children });
  const react = { Component, createElement, Fragment: 'Fragment' };
  react.default = react;
  const base = nativeModules(log);
  const { AppErrorBoundary } = loadSource('components/AppErrorBoundary.tsx', {
    ...base,
    react,
    'react-native': {
      ...base['react-native'],
      Appearance: { getColorScheme: () => 'light' },
      Pressable: 'Pressable', ScrollView: 'ScrollView', StatusBar: 'StatusBar', Text: 'Text', View: 'View',
      StyleSheet: { create: (styles) => styles },
    },
  });
  const boundary = new AppErrorBoundary({ children: createElement(child) });
  const expand = (node) => {
    if (Array.isArray(node)) return node.flatMap(expand);
    if (!node || typeof node !== 'object') return [node];
    if (typeof node.type === 'function') return expand(node.type(node.props));
    return [node, ...node.children.flatMap(expand)];
  };
  const page = { keys: [] };
  page.render = () => {
    const tree = boundary.render();
    if (tree.type === 'Fragment') page.keys.push(tree.props.key);
    try {
      page.nodes = expand(tree);
    } catch (error) {
      boundary.setState(AppErrorBoundary.getDerivedStateFromError(error));
      page.nodes = expand(boundary.render());
      boundary.componentDidCatch(error, { componentStack: '\n    at Crashing\n    at RureaApp' });
    }
    return page;
  };
  page.text = () => page.nodes.filter((node) => typeof node === 'string').join('\n');
  page.press = (label) => { page.nodes.find((node) => node?.props?.accessibilityLabel === label).props.onPress(); return page.render(); };
  return page.render();
}

test('render error shows a Chinese retry page, records it, and retry rebuilds the app', () => {
  const log = nativeLog();
  let broken = true;
  const page = mountBoundary(log, () => {
    if (broken) throw new TypeError('妈妈的号码 13800138000');
    return { type: 'Text', props: {}, children: ['正常界面'] };
  });

  assert.match(page.text(), /界面出了点问题/);
  assert.match(page.text(), /重试/);
  assert.doesNotMatch(page.text(), /13800138000|妈妈|TypeError/, 'the page must not show the raw error');
  assert.equal(log.records.length, 1);
  assert.equal(log.records[0].fatal, false);
  assert.match(log.records[0].componentStack, /Crashing/);

  page.press('重试');
  assert.match(page.text(), /还是没能打开/, 'a second failure must stay on the page');
  assert.equal(log.records.length, 2);

  broken = false;
  page.press('重试');
  assert.equal(page.text(), '正常界面');
  assert.equal(new Set(page.keys).size, 3, 'each retry must remount the tree under a new key');
});

test('boundary still shows the retry page when recording itself fails', () => {
  const failing = nativeLog({ record: () => { throw new Error('disk'); } });
  for (const log of [failing, undefined]) {
    assert.match(mountBoundary(log, () => { throw null; }).text(), /重试/);
  }
});

test('boundary wraps the registered root and capture is installed before the app loads', () => {
  const index = read('index.js');
  assert.match(index, /setWrapperComponentProvider\(\(\) => AppErrorBoundary\)/);
  assert.ok(index.indexOf("'./src/setup'") < index.indexOf("'./src/components/AppErrorBoundary'"));
  assert.ok(index.indexOf("'./src/setup'") < index.indexOf("'./src/rurea/RureaApp'"));
  assert.match(read('src/setup.ts'), /^installGlobalErrorCapture\(\);$/m);
});

// ── 全局捕获 ─────────────────────────────────────────────────────────

function globalCapture(log) {
  const forwarded = [];
  const original = (error, isFatal) => forwarded.push([error, isFatal]);
  let handler = original;
  const errorUtils = { getGlobalHandler: () => handler, setGlobalHandler: (next) => { handler = next; } };
  const { installGlobalErrorCapture } = loadSource('core/crashLog.ts', nativeModules(log));
  installGlobalErrorCapture(errorUtils);
  return { forwarded, install: () => installGlobalErrorCapture(errorUtils), raise: (error, isFatal) => handler(error, isFatal) };
}

test('uncaught JS errors are recorded and always handed to the original handler', () => {
  const log = nativeLog();
  const capture = globalCapture(log);
  const error = new RangeError('boom');
  capture.raise(error, true);
  capture.raise('plain string', false);

  assert.deepEqual(log.records.map(({ name, message, componentStack, fatal }) => [name, message, componentStack, fatal]), [
    ['RangeError', 'boom', null, true],
    [null, null, null, false],
  ]);
  assert.equal(log.records[0].stack, error.stack);
  assert.deepEqual(capture.forwarded, [[error, true], ['plain string', false]]);
});

test('original handler runs when recording throws, and installing twice does not duplicate records', () => {
  const failing = globalCapture(nativeLog({ record: () => { throw new Error('disk'); } }));
  failing.raise(new Error('x'), true);
  assert.equal(failing.forwarded.length, 1);

  const log = nativeLog();
  const capture = globalCapture(log);
  capture.install();
  capture.raise(new Error('x'), true);
  assert.equal(log.records.length, 1);
  assert.equal(capture.forwarded.length, 1);
});

// ── 查看 / 导出 / 清空 ────────────────────────────────────────────────

const entry = (patch = {}) => ({
  time: 1_766_000_000_000, kind: 'js', type: 'TypeError', hint: '调用了不是函数的值', frames: ['sendMessage (index.android.bundle:1:234)'],
  components: [], fatal: true, foreground: true, pid: 7, appVersion: '0.19.4', ...patch,
});

function reportModule({ save, log = nativeLog() } = {}) {
  const files = new Map();
  const saves = [];
  const report = loadSource('core/crashReport.ts', {
    ...nativeModules(log),
    './version': { APP_VERSION: '0.19.4' },
    'react-native-blob-util': { __esModule: true, default: { fs: {
      dirs: { CacheDir: '/cache' },
      writeFile: async (path, text) => { files.set(path, text); },
      unlink: async (path) => { files.delete(path); },
    } } },
    '@react-native-documents/picker': {
      errorCodes: { OPERATION_CANCELED: 'OPERATION_CANCELED' },
      isErrorWithCode: (error) => Boolean(error?.code),
      saveDocuments: async (options) => {
        saves.push({ ...options, text: files.get(options.sourceUris[0].replace('file://', '')) });
        return save ? save() : [{ uri: 'content://x', name: 'x', error: null }];
      },
    },
  });
  return { ...report, files, saves };
}

test('export hands the picker a readable report and never leaves the temporary copy behind', async () => {
  const report = reportModule();
  assert.equal(await report.exportCrashReport([entry(), entry({ kind: 'anr', type: 'anr', hint: undefined, memoryMb: 512 })]), true);
  const [{ text, mimeType }] = report.saves;
  assert.equal(mimeType, 'text/plain');
  for (const part of ['脚本错误', 'TypeError：调用了不是函数的值', 'sendMessage (index.android.bundle:1:234)', '长时间无响应', '占用内存 512 MB']) {
    assert.ok(text.includes(part), part);
  }
  assert.doesNotMatch(text, /^anr$/m, 'system exits have no exception type to show');
  assert.equal(report.files.size, 0);

  const cancelled = reportModule({ save: () => { throw Object.assign(new Error('cancel'), { code: 'OPERATION_CANCELED' }); } });
  assert.equal(await cancelled.exportCrashReport([entry()]), false);
  assert.equal(cancelled.files.size, 0);

  const failed = reportModule({ save: () => [{ uri: 'content://x', name: 'x', error: 'no output stream' }] });
  await assert.rejects(failed.exportCrashReport([entry()]));
  assert.equal(failed.files.size, 0);
});

test('missing native module reads as empty and an incomplete clear is reported', async () => {
  const absent = loadSource('core/crashReport.ts', { ...nativeModules(undefined), './version': { APP_VERSION: '0' } });
  assert.equal((await absent.listCrashes()).length, 0);
  await assert.rejects(reportModule({ log: nativeLog({ clear: async () => false }) }).clearCrashes());
});

function crashScreen(rows, overrides = {}) {
  const state = { rows, exported: [], cleared: 0, dialogs: [] };
  const report = reportModule();
  const page = componentHarness('screens/CrashLogScreen.tsx', 'CrashLogScreen', { active: true }, {
    '../components/Header': { Header: 'Header' },
    '../components/MotionPressable': { MotionPressable: 'Pressable' },
    '../components/RureaDialog': { useDialog: () => (title, message, buttons) => state.dialogs.push({ title, message, buttons }) },
    '../core/crashReport': {
      CRASH_KIND_LABELS: report.CRASH_KIND_LABELS,
      crashFacts: report.crashFacts,
      listCrashes: async () => state.rows,
      clearCrashes: async () => { state.cleared += 1; state.rows = []; },
      exportCrashReport: async (entries) => { state.exported.push(entries.length); return true; },
      ...overrides,
    },
  });
  const load = async () => { page.effects.forEach((effect) => effect()); await settle(); page.render(); };
  return { page, state, load };
}

test('crash screen lists records, expands code locations, exports, and clears only after confirmation', async () => {
  const { page, state, load } = crashScreen([entry()]);
  await load();
  assert.match(page.text(), /脚本错误/);
  assert.match(page.text(), /不会自动上传/);
  assert.doesNotMatch(page.text(), /index\.android\.bundle/);
  page.button('查看脚本错误的代码位置').props.onPress();
  page.render();
  assert.match(page.text(), /sendMessage \(index\.android\.bundle:1:234\)/);

  page.button('导出崩溃记录').props.onPress();
  await settle();
  assert.deepEqual(state.exported, [1]);
  assert.equal(state.dialogs.at(-1).title, '已导出');

  page.render();
  page.button('清空崩溃记录').props.onPress();
  assert.equal(state.cleared, 0);
  const confirm = state.dialogs.at(-1);
  assert.equal(confirm.buttons[0].style, 'cancel');
  confirm.buttons[1].onPress();
  await settle();
  assert.equal(state.cleared, 1);
  page.render();
  await load();
  assert.match(page.text(), /还没有崩溃记录/);
  assert.equal(page.button('导出崩溃记录'), undefined);
});

test('crash screen reports read failures instead of claiming there are no records', async () => {
  const { page, load } = crashScreen([], { listCrashes: async () => { throw new Error('io'); } });
  await load();
  assert.match(page.text(), /暂时无法读取崩溃记录/);
  assert.doesNotMatch(page.text(), /还没有崩溃记录/);
});

test('crash log is reachable from the diagnostics page and from settings search', () => {
  assert.match(read('src/screens/AgentSettingsScreen.tsx'), /onOpenCrashLog=\{\(\) => nav\.push\('CrashLog'\)\}/);
  assert.match(read('src/rurea/RureaApp.tsx'), /case 'CrashLog':/);
  const { SETTINGS_SEARCH_INDEX } = loadSource('core/settingsSearch.ts', {});
  assert.equal(SETTINGS_SEARCH_INDEX.find((item) => item.id === 'crashlog').destination.screen, 'CrashLog');
});

test('native side keeps the system crash handler, stays off backups, and has no network path', () => {
  const app = read('android/app/src/main/java/com/dshpocket/CrashLog.kt');
  assert.match(app, /previous\.uncaughtException\(failed, error\)/);
  assert.match(app, /noBackupFilesDir/);
  assert.match(app, /SDK_INT >= 30/);
  const sources = [app, read('android/agent-core/src/main/kotlin/com/dshpocket/agent/core/CrashRecords.kt'),
    read('src/core/crashLog.ts'), read('src/core/crashReport.ts')];
  for (const source of sources) assert.doesNotMatch(source, /https?:\/\/|\bfetch\(|OkHttp|URLConnection|XMLHttpRequest|WebSocket/);
});
