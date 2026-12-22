import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';

import * as agentRecovery from '../src/core/agentRecovery.ts';
import { GUIDE_FAILURE_HINT_KEYS } from '../src/core/vendorSetupGuide.ts';
import { VENDOR_SETUP_COPY as COPY } from '../src/core/vendorSetupCopy.ts';
import { componentHarness } from './support/component-harness.mjs';

const read = (path) => fs.readFileSync(new URL(`../${path}`, import.meta.url), 'utf8');
const MANUAL = '开始通知栏配对并打开无线调试';
const RECHECK = '我已打开，重新检查';

/** 真实页面 + 可控的手机状态；effects 由 load() 显式执行一次。 */
async function wizard({ phone = {}, pairing = {}, run = async () => 'done', prepare = { action: 'proceed' }, props = {} } = {}) {
  const calls = [];
  const setup = {
    accessibility: 'on', restricted: false, developerPage: true, developerOptions: false,
    wirelessSupported: true, developerPath: '关于手机 → OS 版本', autoAvailable: true, authHint: null, ...phone,
  };
  const status = {
    supported: true, installed: false, shizukuRunning: false, permissionGranted: false,
    connected: false, displayId: -1, frameAvailable: false, state: 'idle', error: null,
    backend: 'none', wifiConnected: true, builtinPaired: false, wirelessDebugging: false, ...pairing,
  };
  const record = (name, result) => async () => { calls.push(name); return typeof result === 'function' ? result() : result; };
  const h = componentHarness('screens/BackgroundDisplayScreen.tsx', 'BackgroundDisplayScreen', { guideOnly: true, ...props }, {
    'react-native': { AppState: { addEventListener: () => ({ remove() {} }) } },
    '../components/Header': { Header: 'Header' },
    '../components/MotionPressable': { MotionPressable: 'Pressable' },
    '../core/agent': { agentClient: {
      backgroundStatus: async () => ({ ...status }),
      vendorSetupState: async () => ({ ...setup }),
      prepareSystemAuthorization: async () => prepare,
      runVendorSetup: record('auto', run),
      backgroundStartPairingGuide: record('pairing-guide', null),
      openWirelessDebuggingSettings: record('manual', { opened: true }),
      openAccessibilitySettings: record('accessibility', true),
      openAppInfoSettings: record('app-info', true),
      backgroundPairWireless: async () => { throw new Error('配对失败'); },
    } },
    './agent': { agentClient: { vendorSetupState: async () => ({ ...setup }) } },
    '../core/agentCapabilities': {},
    '../core/agentTouchFeedback': { useAgentTouchFeedback: () => [] },
    '../core/agentRecovery': agentRecovery,
  });
  const settle = async () => { await new Promise((resolve) => setImmediate(resolve)); h.render(); };
  const load = async () => {
    const statusCleanup = h.effects[1]();
    const setupCleanup = h.effects[4]();
    await settle();
    statusCleanup(); setupCleanup();
  };
  await load();
  const press = async (label) => {
    const button = h.button(label);
    assert.ok(button, `按钮应当存在：${label}`);
    button.props.onPress();
    await settle();
  };
  return { h, calls, setup, status, load, press, text: () => h.text(), has: (label) => Boolean(h.button(label)) };
}

test('auto-open is the main action when this phone supports it, with a manual way next to it', async () => {
  const w = await wizard();
  assert.match(w.text(), /✓ {2}打开无障碍服务/);
  assert.ok(w.text().includes('在系统设置的「关于手机 → OS 版本」上连续点按'));
  assert.ok(w.text().includes(COPY['guide.auto.body']));
  assert.deepEqual(w.calls, [], '用户点之前什么都不做');

  await w.press(COPY['guide.action.auto']);
  assert.deepEqual(w.calls, ['auto']);
  await w.press(MANUAL);
  assert.deepEqual(w.calls, ['auto', 'pairing-guide', 'manual']);
});

test('without accessibility there is no auto-open, and only accessibility can be skipped', async () => {
  const w = await wizard({ phone: { accessibility: 'off', autoAvailable: false } });
  assert.equal(w.has(COPY['guide.action.auto']), false);
  assert.equal(w.has(MANUAL), false);
  await w.press('打开无障碍设置');
  assert.deepEqual(w.calls, ['accessibility']);

  await w.press(COPY['guide.action.skip']);
  assert.match(w.text(), /– {2}打开无障碍服务/, '跳过不能显示成已完成');
  assert.equal(w.has(COPY['guide.action.auto']), false);
  assert.ok(w.has(MANUAL));
  assert.equal(w.has(COPY['guide.action.skip']), false);

  // 跳过后可以点回去
  await w.press(`${COPY['guide.action.revisit']}：打开无障碍服务`);
  assert.ok(w.has('打开无障碍设置'));
});

test('phones that restrict sideloaded apps get the app-info shortcut; a stuck service says how to restart it', async () => {
  const restricted = await wizard({ phone: { accessibility: 'off', autoAvailable: false, restricted: true } });
  assert.ok(restricted.text().includes(COPY['guide.restricted']));
  await restricted.press(COPY['guide.action.appInfo']);
  assert.deepEqual(restricted.calls, ['app-info']);

  const stuck = await wizard({ phone: { accessibility: 'enabledNotRunning', autoAvailable: false } });
  assert.ok(stuck.text().includes(COPY['guide.accessibility.notRunning']));
  assert.equal(stuck.has(COPY['guide.action.appInfo']), false);
});

test('a failed auto-open explains why and leaves the rest of this guide manual', async () => {
  for (const [code, key] of Object.entries(GUIDE_FAILURE_HINT_KEYS)) {
    if (code === 'noPermission') continue;
    const w = await wizard({ run: async () => code });
    await w.press(COPY['guide.action.auto']);
    assert.ok(w.text().includes(COPY[key]), code);
    assert.equal(w.has(COPY['guide.action.auto']), false, code);
    assert.ok(w.has(MANUAL), code);
  }
});

test('native outcome codes and the guide failure hints stay in step', () => {
  const core = read('android/agent-core/src/main/kotlin/com/dshpocket/agent/core/AssistedVendorSetup.kt');
  const body = core.slice(core.indexOf('fun outcomeCode'), core.indexOf('fun autoAvailable'));
  const codes = [...body.matchAll(/-> "(\w+)"/g)].map((match) => match[1]);
  const failures = Object.keys(GUIDE_FAILURE_HINT_KEYS).filter((code) => code !== 'noPermission');
  assert.deepEqual(codes.sort(), ['done', 'manual', ...failures].sort());
});

test('a phone whose path is not verified goes straight on to the manual step', async () => {
  const w = await wizard({ run: async () => 'manual' });
  await w.press(COPY['guide.action.auto']);
  assert.deepEqual(w.calls, ['auto', 'pairing-guide', 'manual']);
  assert.equal(w.has(COPY['guide.action.auto']), false);
});

test('auto-open never starts while a task is using the phone, and errors free the buttons', async () => {
  const blocked = await wizard({ prepare: { action: 'blocked', hint: '请先停止任务' } });
  await blocked.press(COPY['guide.action.auto']);
  assert.deepEqual(blocked.calls, []);
  assert.ok(blocked.has(COPY['guide.action.auto']));

  const broken = await wizard({ run: async () => { throw new Error('服务断开'); } });
  await broken.press(COPY['guide.action.auto']);
  assert.equal(broken.h.button(MANUAL).props.disabled, false);
});

test('recheck reports what it could not detect, and a confirmed step moves on without faking readiness', async () => {
  const w = await wizard({ props: { onFinish() {}, onChatOnly() {}, onRecheck() {} } });
  assert.equal(w.has(COPY['guide.action.confirmed']), false);
  await w.press(RECHECK);
  assert.ok(w.text().includes(COPY['guide.missed.confirm']));
  await w.press(COPY['guide.action.confirmed']);
  assert.ok(w.text().includes(COPY['guide.step.wireless.body']));
  await w.press(RECHECK);
  await w.press(COPY['guide.action.confirmed']);
  assert.ok(w.text().includes(COPY['guide.step.pairing.body']));
  // 配对必须真的完成：没有「已打开，下一步」
  await w.press(RECHECK);
  assert.ok(w.text().includes(COPY['guide.missed']));
  assert.equal(w.has(COPY['guide.action.confirmed']), false);
  assert.equal(w.has('进入对话（手机已就绪）'), false);
  assert.ok(w.has('暂时只聊天'));
});

test('real progress moves the guide forward on its own', async () => {
  const w = await wizard();
  w.setup.developerOptions = true;
  await w.load();
  assert.ok(w.text().includes(COPY['guide.step.wireless.body']));
  w.status.wirelessDebugging = true;
  await w.load();
  assert.ok(w.text().includes(COPY['guide.step.pairing.body']));
  w.status.builtinPaired = true;
  await w.load();
  assert.equal(w.has(MANUAL), false);
  assert.equal(w.has('手填配对码'), false);
});

test('phones without wireless debugging are told so instead of being sent to a missing page', async () => {
  const w = await wizard({ phone: { wirelessSupported: false, autoAvailable: false, accessibility: 'off' } });
  assert.ok(w.text().includes(COPY['guide.noWireless']));
  assert.equal(w.has(MANUAL), false);
  assert.equal(w.has('手填配对码'), false);
  assert.ok(w.has('打开无障碍设置'));
});

test('a pairing failure adds the setting this vendor usually needs', async () => {
  const w = await wizard({ phone: { authHint: 'xiaomi' } });
  await w.press('手填配对码');
  w.h.button('无线调试 6 位配对码').props.onChangeText('123456');
  w.h.render();
  await w.press('完成无线调试配对');
  assert.ok(w.text().includes('配对失败'));
  assert.ok(w.text().includes(COPY['guide.authFailure.xiaomi']));
});
