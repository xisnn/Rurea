/**
 * Rurea Built-in Shizuku-free Background Display regression tests (agent-r6).
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { componentHarness, loadSource } from './support/component-harness.mjs';
import { kotlinClass, kotlinFunction } from './support/kotlin-class.mjs';

const repoRoot = path.resolve(import.meta.dirname, '..');
const read = (rel) => fs.readFileSync(path.join(repoRoot, rel), 'utf8');

const agentRecovery = loadSource('core/agentRecovery.ts');
const agentPip = loadSource('core/agentPip.ts');
const {
  classifyAgentFailure,
  canStopBackgroundDisplay,
  isBackgroundFailureState,
} = agentRecovery;
const {
  COMPACT_PIP_DIMENSIONS,
  EXPANDED_PIP_DIMENSIONS,
  HIDDEN_PIP_DIMENSIONS,
  framePollIntervalForPip,
  hasActiveScreenControlEvent,
  isScreenControlToolName,
  nextPipModeOnToggleZoom,
  resolveAgentPipViewModel,
} = agentPip;

test('Gradle & native :adb-pairing module configuration matches BoringSSL Prefab requirements', () => {
  const settingsGradle = read('android/settings.gradle');
  assert.match(settingsGradle, /include\s+':adb-pairing'/);

  const pairingBuild = read('android/adb-pairing/build.gradle');
  assert.match(pairingBuild, /id\s+'com\.android\.library'/);
  assert.match(pairingBuild, /prefab\s+true/);
  assert.match(pairingBuild, /path\s+'src\/main\/cpp\/CMakeLists\.txt'/);
  assert.match(pairingBuild, /io\.github\.vvb2060\.ndk:boringssl:/);

  const cmake = read('android/adb-pairing/src/main/cpp/CMakeLists.txt');
  assert.match(cmake, /find_package\(boringssl\s+REQUIRED\s+CONFIG\)/);
  assert.match(cmake, /add_library\(dsh-adb-pairing\s+SHARED/);
  assert.match(cmake, /boringssl::crypto_static/);

  const cpp = read('android/adb-pairing/src/main/cpp/adb_pairing.cpp');
  for (const symbol of [
    'SPAKE2_CTX_new',
    'SPAKE2_generate_msg',
    'SPAKE2_process_msg',
    'HKDF',
    'EVP_aead_aes_128_gcm',
    'OPENSSL_cleanse',
  ]) {
    assert.ok(cpp.includes(symbol), `Expected BoringSSL symbol ${symbol} in adb_pairing.cpp`);
  }

  for (const rel of [
    'android/adb-pairing/src/main/java/com/dshpocket/adbpairing/AdbPairingContext.kt',
    'android/adb-pairing/src/main/java/com/dshpocket/adbpairing/AdbPublicKeyEncoder.kt',
    'android/adb-pairing/src/main/java/com/dshpocket/adbpairing/X509SelfSignedCert.kt',
    'android/adb-pairing/src/main/java/com/dshpocket/adbpairing/AdbWireProtocol.kt',
  ]) {
    assert.ok(fs.existsSync(path.join(repoRoot, rel)), `Missing ${rel}`);
  }
});

test('App dependencies, Manifest provider, and ProGuard keep rules are wired safely', () => {
  const appBuild = read('android/app/build.gradle');
  assert.match(appBuild, /implementation\s+project\(':adb-pairing'\)/);
  assert.match(appBuild, /org\.conscrypt:conscrypt-android:/);

  const manifest = read('android/app/src/main/AndroidManifest.xml');
  assert.match(manifest, /com\.dshpocket\.agent\.background\.BackgroundDisplayBinderProvider/);
  assert.match(manifest, /\$\{applicationId\}\.rurea\.bgdisplay/);
  assert.match(manifest, /android:networkSecurityConfig="@xml\/network_security_config"/);
  assert.doesNotMatch(manifest, /android:usesCleartextTraffic="true"/);

  const proguard = read('android/app/proguard-rules.pro');
  assert.match(proguard, /com\.dshpocket\.agent\.background\.BackgroundDisplayDaemon/);
  assert.match(proguard, /com\.dshpocket\.agent\.background\.BackgroundDisplayUserService/);
  assert.match(proguard, /com\.dshpocket\.agent\.background\.BackgroundDisplayBinderProvider/);
});

test('BackgroundDisplayBinderProvider enforces UID gate, constant-time token compare, and single-use consumption', () => {
  const provider = read(
    'android/app/src/main/java/com/dshpocket/agent/background/BackgroundDisplayBinderProvider.kt',
  );
  assert.match(provider, /Binder\.getCallingUid\(\)/);
  assert.match(provider, /Process\.SHELL_UID/);
  assert.match(provider, /callerUid\s*!=\s*0/);
  assert.match(provider, /MessageDigest\.isEqual\(/);
  assert.match(provider, /pendingSession\s*=\s*null/);
  assert.match(provider, /SecurityException/);
});

test('Minimal-privilege daemon, ADB key storage, pairing client, and mDNS discovery are complete', () => {
  const daemon = read(
    'android/app/src/main/java/com/dshpocket/agent/background/BackgroundDisplayDaemon.kt',
  );
  assert.match(daemon, /com\.android\.shell/);
  assert.match(daemon, /BackgroundDisplayUserService/);
  assert.match(daemon, /METHOD_REGISTER_BINDER/);
  assert.match(daemon, /linkToDeath/);

  const adbKey = read(
    'android/app/src/main/java/com/dshpocket/agent/background/adb/AdbKey.kt',
  );
  assert.match(adbKey, /AndroidKeyStore/);
  assert.match(adbKey, /BLOCK_MODE_GCM/);
  assert.match(adbKey, /Conscrypt\.newProvider/);

  const pairing = read(
    'android/app/src/main/java/com/dshpocket/agent/background/adb/AdbPairingClient.kt',
  );
  assert.match(pairing, /Conscrypt\.exportKeyingMaterial/);
  assert.match(pairing, /adb-label\\u0000/);
  assert.match(pairing, /AdbPairingContext\.createClient/);

  const discovery = read(
    'android/app/src/main/java/com/dshpocket/agent/background/adb/AdbMdnsDiscovery.kt',
  );
  assert.match(discovery, /_adb-tls-pairing\._tcp/);
  assert.match(discovery, /_adb-tls-connect\._tcp/);
  assert.match(discovery, /registerServiceInfoCallback/);
});

test('Controller, RN bridge, TypeScript types, and UI isolate useApp() while preserving C4 controls', () => {
  const controller = kotlinClass('background/BackgroundDisplayController');
  for (const field of [
    '"backend"',
    '"builtinAvailable"',
    '"builtinPaired"',
    '"pairingPort"',
    '"connectPort"',
    '"discovering"',
  ]) {
    assert.ok(controller.includes(field), `Controller status() missing ${field}`);
  }
  assert.match(controller, /BackendMode\.BUILTIN/);
  assert.match(controller, /BackendMode\.SHIZUKU/);
  assert.match(controller, /if \(!retain && repairBinder != null\).*\.destroy\(\)/);

  const moduleKt = kotlinClass('AgentModule');
  const agentTs = read('src/core/agent.ts');
  for (const fn of [
    'backgroundStartDiscovery',
    'backgroundStopDiscovery',
    'backgroundPairWireless',
    'backgroundConnectBuiltin',
    'openWirelessDebuggingSettings',
  ]) {
    assert.ok(moduleKt.includes(fn), `AgentModule missing ${fn}`);
    assert.ok(agentTs.includes(fn), `src/core/agent.ts missing ${fn}`);
  }

  const screenTsx = read('src/screens/BackgroundDisplayScreen.tsx');
  assert.doesNotMatch(screenTsx, /\buseApp\b/);
  assert.ok(screenTsx.includes('canStopBackgroundDisplay(status)'));
  assert.ok(screenTsx.includes('agentClient.backgroundRetry()'));
  assert.ok(screenTsx.includes('取消连接'));
  assert.ok(screenTsx.includes('停止并释放'));
  assert.ok(screenTsx.includes('完成配对'));
  assert.ok(screenTsx.includes('唤醒后台虚拟屏'));
  assert.ok(screenTsx.includes('打开无线调试设置'));
  assert.ok(screenTsx.includes('backgroundStartDiscovery'));
  assert.ok(screenTsx.includes('backgroundStopDiscovery'));
});

test('Shizuku status allows stopping a starting background display', () => {
  assert.equal(canStopBackgroundDisplay({ connected: false, state: 'starting' }), true);
});

test('R6 gates 5555 promotion and connection on the preference while still reporting a listening port', () => {
  const native = 'android/app/src/main/java/com/dshpocket/agent/background/';
  const store = read(`${native}BackgroundModeStore.kt`);
  const controller = kotlinClass('background/BackgroundDisplayController');
  const adb = read(`${native}adb/AdbClient.kt`);
  // Off by default; the saved value (or its absence) goes through the unit-tested policy.
  assert.match(store, /fun tcpKeepaliveEnabled\(\): Boolean = TcpKeepalivePolicy\.enabled\(\s*if \(prefs\.contains\(KEY_TCP_KEEPALIVE_ENABLED\)\) prefs\.getBoolean\(KEY_TCP_KEEPALIVE_ENABLED, false\) else null,/);
  assert.doesNotMatch(store, /KEY_TCP_KEEPALIVE_ENABLED, true\)/);
  // The migration relies on the switch being the only writer of the key.
  assert.equal(store.match(/putBoolean\(KEY_TCP_KEEPALIVE_ENABLED/g).length, 1);
  assert.match(read(`${native}BackgroundDisplayUserService.kt`), /var tcpKeepaliveAllowed = false/);
  assert.match(store, /fun setTcpKeepaliveEnabled[\s\S]*synchronized\(tcpKeepaliveLock\)[\s\S]*putBoolean\(KEY_TCP_KEEPALIVE_ENABLED, value\)/);
  assert.match(store, /fun sendIfTcpKeepaliveEnabled[^\n]+synchronized\(tcpKeepaliveLock\)[\s\S]*if \(!tcpKeepaliveEnabled\(\)\) return@synchronized false\s+send\(\)/);
  assert.match(controller, /if \(modeStore\.tcpKeepaliveEnabled\(\) && endpoint\.port != 5555 && !probeTcpKeepalive\(\)\) \{[\s\S]*client\.enableTcpip\(5555, 4_000, modeStore::sendIfTcpKeepaliveEnabled\)/);
  assert.match(adb, /val sent = sendIfAllowed \{\s*writePacket\([\s\S]*\$service\\u0000[\s\S]*if \(!sent\) return false/);
  assert.match(controller, /eligibleEndpoint\(mdnsStatus\.connect\) \?: eligibleEndpoint\(cachedFallbackEndpoint\)/);
  assert.match(controller, /client\.connect\(8_000, requireTls = !modeStore\.tcpKeepaliveEnabled\(\)\)/);
  assert.match(adb, /check\(!requireTls \|\| tlsActive\)/);
  assert.match(controller, /endpoint\?\.takeIf \{ it\.port != 5555 \|\| modeStore\.tcpKeepaliveEnabled\(\) \}/);
  assert.match(controller, /\.put\("tcpKeepaliveActive", tcpKeepaliveActive\)/);
  assert.match(controller, /\.put\("tcpKeepaliveEnabled", keepaliveEnabled\)/);
});

test('R6 switching keepalive off closes 5555 only from the launch thread and never under a live daemon', () => {
  const native = 'android/app/src/main/java/com/dshpocket/agent/background/';
  const store = read(`${native}BackgroundModeStore.kt`);
  const controller = kotlinClass('background/BackgroundDisplayController');
  const adb = read(`${native}adb/AdbClient.kt`);
  assert.match(controller, /val closed = if \(enabled\) null else closeTcpKeepalivePort\(\)/);
  const close = kotlinFunction(controller, 'closeTcpKeepalivePort');
  assert.match(close, /daemonExecutor\.submit/);
  assert.match(close, /daemonInUse = \{\s*synchronized\(lock\) \{ service != null \} \|\|\s*BackgroundDisplayBinderProvider\.awaitRetainedBinder\(react\) != null/);
  assert.match(close, /offerPublicKey = false/);
  assert.match(close, /disableTcpip\(2_000, modeStore::sendIfTcpKeepaliveDisabled\)/);
  assert.match(adb, /requestAdbdRestart\("usb:", timeoutMs, sendIfDisabled\)/);
  assert.match(store, /fun sendIfTcpKeepaliveDisabled[^\n]+synchronized\(tcpKeepaliveLock\)[\s\S]*if \(tcpKeepaliveEnabled\(\)\) return@synchronized false\s+send\(\)/);
});

function keepaliveScreen(initial, onSave) {
  const calls = [];
  const dialogs = [];
  let current = {
    supported: true, installed: false, shizukuRunning: false, permissionGranted: false,
    connected: false, displayId: -1, frameAvailable: false, state: 'idle', error: null,
    wifiConnected: false, tcpKeepaliveActive: false, builtinPaired: true, ...initial,
  };
  const agentClient = {
    getBackgroundAutoStart: async () => ({ enabled: false }),
    backgroundStartDiscovery: async () => undefined,
    backgroundStatus: async () => current,
    async setBackgroundTcpKeepalive(enabled) {
      calls.push(enabled);
      const { close = null, ...changes } = onSave?.(enabled) ?? {};
      current = { ...current, tcpKeepaliveEnabled: enabled, ...changes };
      return { ...current, tcpKeepaliveClose: close };
    },
  };
  const h = componentHarness('screens/BackgroundDisplayScreen.tsx', 'BackgroundDisplayScreen', {}, {
    '../components/Header': { Header: 'Header' },
    '../components/MotionPressable': { MotionPressable: 'Pressable' },
    '../components/ui': { SectionLabel: 'SectionLabel' },
    '../components/RureaDialog': { useDialog: () => (...args) => dialogs.push(args) },
    '../core/agent': { agentClient },
    '../core/agentCapabilities': {},
    '../core/agentRecovery': agentRecovery,
  });
  const settle = async () => { await new Promise((resolve) => setImmediate(resolve)); h.render(); };
  return {
    h, calls, dialogs, settle,
    update: (changes) => { current = { ...current, ...changes }; },
    toggle: () => h.nodes().find((node) => node.type === 'Switch' && node.props.accessibilityLabel === '离开 Wi-Fi 后继续使用副屏'),
    async load() { const cleanup = h.effects[1](); await settle(); cleanup(); },
  };
}

test('R6 keepalive switch reads as off until the native side reports an opt-in', async () => {
  const s = keepaliveScreen({ tcpKeepaliveActive: true });
  assert.equal(s.toggle().props.disabled, true);
  assert.equal(s.toggle().props.value, false);
  await s.load();
  assert.equal(s.toggle().props.disabled, false);
  assert.equal(s.toggle().props.value, false);
  assert.doesNotMatch(s.h.text(), /移动数据可用/);
});

test('R6 the display page says when the keepalive switch is what stops the accessibility reconnect', async () => {
  const open = keepaliveScreen({ accessibilityRepairStatus: 'KEEPALIVE_OFF', tcpKeepaliveActive: true });
  await open.load();
  assert.match(open.h.text(), /无障碍没能自动重连。打开下面的「离开 Wi-Fi 后继续使用」就能重连/);
  const closed = keepaliveScreen({ accessibilityRepairStatus: 'KEEPALIVE_OFF' });
  await closed.load();
  assert.match(closed.h.text(), /再连一次 Wi-Fi 并启动副屏/);
  const other = keepaliveScreen({ accessibilityRepairStatus: 'SHELL_NOT_STARTED' });
  await other.load();
  assert.doesNotMatch(other.h.text(), /没能自动重连/);
});

function reconnectNotice(block, { save, stored = null } = {}) {
  const calls = [];
  const dialogs = [];
  const storage = new Map(stored === null ? [] : [['rurea.accessibilityReconnectNotice.hidden', stored]]);
  const h = componentHarness('components/AccessibilityReconnectNotice.tsx', 'AccessibilityReconnectNotice', { block, styles: {} }, {
    './MotionPressable': { MotionPressable: 'Pressable' },
    './RureaDialog': { useDialog: () => (...args) => dialogs.push(args) },
    '../core/agent': { agentClient: { async setBackgroundTcpKeepalive(enabled) { calls.push(enabled); await save?.(); } } },
    '../core/agentStore': { async refreshPhoneCapabilities() { calls.push('refresh'); } },
    '@react-native-async-storage/async-storage': { __esModule: true, default: {
      getItem: async (key) => storage.get(key) ?? null,
      setItem: async (key, value) => { storage.set(key, value); },
    } },
  });
  const settle = async () => { await new Promise((resolve) => setImmediate(resolve)); h.render(); };
  return { h, calls, dialogs, storage, settle, async load() { h.effects[0](); await settle(); } };
}

test('R6 a reconnect blocked by the switch is announced, and enabling it still needs the exposure notice', async () => {
  const s = reconnectNotice('switch_off');
  assert.equal(s.h.text(), '', 'nothing flashes before the saved choice is known');
  await s.load();
  assert.match(s.h.text(), /无障碍没能自动重连/);

  s.h.button('开启离开 Wi-Fi 后继续使用').props.onPress();
  assert.deepEqual(s.calls, [], 'the port is not opened before the user confirms');
  const [, message, buttons] = s.dialogs[0];
  assert.match(message, /同一网络的其他设备可能发现/);
  buttons.find((button) => button.text === '开启').onPress();
  await s.settle();
  assert.deepEqual(s.calls, [true, 'refresh']);
});

test('R6 the reconnect notice explains the Wi-Fi step, reports failures and can be turned off for good', async () => {
  const s = reconnectNotice('switch_off_needs_wifi', { save: async () => { throw new Error('boom'); } });
  await s.load();
  assert.match(s.h.text(), /再连一次 Wi-Fi/);
  s.h.button('开启离开 Wi-Fi 后继续使用').props.onPress();
  assert.match(s.dialogs[0][1], /端口现在是关闭的/);
  s.dialogs[0][2].find((button) => button.text === '开启').onPress();
  await s.settle();
  assert.deepEqual(s.dialogs[1].slice(0, 2), ['没能开启', 'boom']);

  s.h.button('不再提示无障碍自动重连').props.onPress();
  await s.settle();
  assert.equal(s.h.text(), '');
  const later = reconnectNotice('switch_off', { stored: s.storage.get('rurea.accessibilityReconnectNotice.hidden') });
  await later.load();
  assert.equal(later.h.text(), '');

  const fine = reconnectNotice(null);
  await fine.load();
  assert.equal(fine.h.text(), '');
});

test('R6 native code reports the blocked reconnect to the chat and retries once the switch is on', () => {
  const kotlin = (file) => fs.readFileSync(new URL(`../android/app/src/main/java/com/dshpocket/agent/${file}`, import.meta.url), 'utf8');
  const controller = kotlinClass('background/BackgroundDisplayController');
  assert.match(controller, /updateReconnectBlock\(block\)/);
  assert.match(controller, /reconnectBlock = next\s+PhoneBridge\.notifyCapabilitiesChanged/);
  assert.match(controller, /if \(enabled\) \{[^}]*lastRepairReconnectFailureMs = 0L\s+requestAccessibilityRepair\(\)/);
  assert.match(kotlinClass('AgentModule'), /"accessibilityReconnectBlock",\s*BackgroundDisplayController\.accessibilityReconnectBlock\(\)/);
  const activity = kotlin('../MainActivity.kt');
  assert.match(activity, /isKeyguardLocked == true\) \{\s+window\.decorView\.postDelayed\(\{ if \(AppForegroundTracker\.isForeground\) reconnectAccessibility\(\)/);
  const screen = fs.readFileSync(new URL('../src/screens/AgentButlerScreen.tsx', import.meta.url), 'utf8');
  assert.match(screen, /accessibilityReconnectBlock=\{phone\?\.accessibilityReconnectBlock\}/);
});

test('R6 turning keepalive on needs a confirmation that names the exposure', async () => {
  const s = keepaliveScreen({}, (enabled) => ({ tcpKeepaliveActive: enabled }));
  await s.load();

  s.toggle().props.onValueChange(true);
  await s.settle();
  assert.deepEqual(s.calls, []);
  assert.equal(s.toggle().props.value, false);
  assert.equal(s.dialogs.length, 1);
  const [title, message, buttons] = s.dialogs[0];
  assert.match(title, /离开 Wi-Fi 后继续使用/);
  assert.match(message, /同一网络的其他设备可能发现/);
  assert.match(message, /未授权的设备仍需.*ADB 授权/);
  assert.match(message, /重启手机后失效/);

  const cancel = buttons.find((button) => button.style === 'cancel');
  cancel.onPress?.();
  await s.settle();
  assert.deepEqual(s.calls, []);
  assert.equal(s.toggle().props.value, false);

  buttons.find((button) => button.text === '开启').onPress();
  await s.settle();
  assert.deepEqual(s.calls, [true]);
  assert.equal(s.toggle().props.value, true);
  assert.match(s.h.text(), /移动数据可用/);
});

test('R6 turning keepalive on mid-session says it applies from the next Wi-Fi start', async () => {
  const s = keepaliveScreen({ connected: true, displayId: 7, tcpKeepaliveEnabled: true });
  await s.load();
  assert.match(s.h.text(), /下次在 Wi-Fi 下启动副屏时生效/);
});

test('R6 turning keepalive off is immediate and reports a port that really closed', async () => {
  const s = keepaliveScreen({ tcpKeepaliveEnabled: true, tcpKeepaliveActive: true },
    () => ({ tcpKeepaliveActive: false, close: 'CLOSED' }));
  await s.load();
  await s.toggle().props.onValueChange(false);
  s.h.render();
  assert.deepEqual(s.calls, [false]);
  assert.equal(s.dialogs.length, 0);
  assert.equal(s.toggle().props.value, false);
  assert.doesNotMatch(s.h.text(), /5555 端口仍开着|没能关闭/);
});

test('R6 keeps the open-port notice while the display is in use, then offers to close it', async () => {
  const busy = keepaliveScreen({ tcpKeepaliveEnabled: true, tcpKeepaliveActive: true, connected: true, displayId: 7 },
    () => ({ close: 'IN_USE' }));
  await busy.load();
  await busy.toggle().props.onValueChange(false);
  busy.h.render();
  assert.match(busy.h.text(), /5555 端口仍开着。停止副屏后可以关闭，重启手机也会关闭/);
  assert.equal(busy.h.button('关闭 5555 端口'), undefined);
  busy.update({ connected: false, displayId: -1 });
  await busy.load();
  assert.match(busy.h.text(), /5555 端口仍开着，同一网络的其他设备可能发现它。可以现在关闭/);
  assert.ok(busy.h.button('关闭 5555 端口'));

  // Upgraded install: never opted in, but the old default left the port open until reboot.
  let outcome = { close: 'FAILED' };
  const idle = keepaliveScreen({ tcpKeepaliveEnabled: false, tcpKeepaliveActive: true }, () => outcome);
  await idle.load();
  assert.match(idle.h.text(), /5555 端口仍开着，同一网络的其他设备可能发现它/);
  idle.h.button('关闭 5555 端口').props.onPress();
  await idle.settle();
  assert.match(idle.h.text(), /没能关闭 5555 端口，重启手机后会关闭/);
  outcome = { close: 'CLOSED', tcpKeepaliveActive: false };
  idle.h.button('关闭 5555 端口').props.onPress();
  await idle.settle();
  assert.deepEqual(idle.calls, [false, false]);
  assert.doesNotMatch(idle.h.text(), /5555 端口仍开着|没能关闭/);
});

test('background poll retains a manual pairing failure until built-in pairing recovers', async () => {
  const message = 'Pairing endpoint not found';
  const waiting = {
    supported: true, installed: false, shizukuRunning: false, permissionGranted: false,
    connected: false, displayId: -1, frameAvailable: false, state: 'idle', error: null,
    backend: 'none', wifiConnected: true, builtinPaired: false,
  };
  let status = waiting;
  const agentClient = {
    backgroundStatus: async () => status,
    backgroundPairWireless: async () => { throw new Error(message); },
  };
  const h = componentHarness('screens/BackgroundDisplayScreen.tsx', 'BackgroundDisplayScreen', {}, {
    '../components/Header': { Header: 'Header' },
    '../components/MotionPressable': { MotionPressable: 'Pressable' },
    '../components/ui': { SectionLabel: 'SectionLabel' },
    '../core/agent': { agentClient },
    '../core/agentCapabilities': {},
    '../core/agentRecovery': agentRecovery,
  });
  async function refreshOnce() {
    const cleanup = h.effects[1]();
    await new Promise((resolve) => setImmediate(resolve));
    cleanup();
    h.render();
  }

  await refreshOnce();
  h.button('展开高级选项与诊断').props.onPress();
  h.render();
  h.button('无线调试 6 位配对码').props.onChangeText('123456');
  h.render();
  await h.button('完成无线调试配对').props.onPress();
  await refreshOnce();
  assert.match(h.text(), /Pairing endpoint not found/);

  status = { ...waiting, backend: 'builtin', builtinPaired: true };
  await refreshOnce();
  assert.match(h.text(), /Pairing endpoint not found/);

  status = { ...status, connected: true, displayId: 2, state: 'running' };
  await refreshOnce();
  assert.doesNotMatch(h.text(), /Pairing endpoint not found/);
  assert.match(h.text(), /running/);

  status = { ...status, error: 'New backend failure' };
  await refreshOnce();
  assert.match(h.text(), /New backend failure/);
});

test('agentRecovery classifies built-in setup states without regressing C4 Shizuku rules', () => {
  assert.equal(isBackgroundFailureState('wireless_setup_required'), true);
  assert.equal(isBackgroundFailureState('wireless_connect_required'), true);
  assert.equal(
    canStopBackgroundDisplay({ connected: false, state: 'wireless_setup_required' }),
    true,
  );

  const setupPlan = classifyAgentFailure({
    raw: 'BACKGROUND_NOT_READY',
    source: 'action',
    background: {
      supported: true,
      installed: false,
      shizukuRunning: false,
      permissionGranted: false,
      connected: false,
      displayId: -1,
      frameAvailable: false,
      state: 'wireless_setup_required',
      error: null,
    },
  });
  assert.equal(setupPlan.category, 'background_display');
  assert.equal(setupPlan.title, '需要完成内置无线调试配对');
  assert.equal(setupPlan.actions[0].id, 'open_background');

  const connectPlan = classifyAgentFailure({
    raw: 'BACKGROUND_NOT_READY',
    source: 'action',
    background: {
      supported: true,
      installed: false,
      shizukuRunning: false,
      permissionGranted: false,
      connected: false,
      displayId: -1,
      frameAvailable: false,
      state: 'wireless_connect_required',
      error: null,
    },
  });
  assert.equal(connectPlan.category, 'background_display');
  assert.equal(connectPlan.title, '需要开启无线调试开关');
  assert.equal(connectPlan.actions[0].id, 'retry_background');

  // Legacy C4 invariant: uninstalled Shizuku with state 'shizuku_not_running' unchanged.
  const legacyPlan = classifyAgentFailure({
    raw: 'BACKGROUND_NOT_READY',
    source: 'action',
    background: {
      supported: true,
      installed: false,
      shizukuRunning: false,
      permissionGranted: false,
      connected: false,
      displayId: -1,
      frameAvailable: false,
      state: 'shizuku_not_running',
      error: null,
    },
  });
  assert.equal(legacyPlan.title, '未安装 Shizuku');
});

test('agentPip models on-demand visibility, compact/expanded/hidden modes, and frame polling', () => {
  assert.equal(isScreenControlToolName('phone_open'), true);
  assert.equal(isScreenControlToolName('phone_tap'), true);
  assert.equal(isScreenControlToolName('workspace_read'), false);
  assert.equal(isScreenControlToolName('memory_save'), false);

  assert.equal(
    hasActiveScreenControlEvent([
      { seq: 1, type: 'tool_started', toolName: 'workspace_read', status: null, detail: '', at: 1 },
    ]),
    false,
  );
  assert.equal(
    hasActiveScreenControlEvent([
      { seq: 1, type: 'tool_started', toolName: 'phone_open', status: null, detail: '', at: 1 },
    ]),
    true,
  );

  // Idle normal chat -> floating PiP is completely hidden.
  const idleVm = resolveAgentPipViewModel({
    background: {
      supported: true,
      installed: false,
      shizukuRunning: false,
      permissionGranted: false,
      connected: false,
      displayId: -1,
      frameAvailable: false,
      state: 'idle',
      error: null,
    },
    mode: 'compact',
    running: true,
  });
  assert.equal(idleVm.visible, false);
  assert.equal(
    framePollIntervalForPip({
      visible: idleVm.visible,
      connected: idleVm.connected,
      mode: idleVm.mode,
      isAgentOperating: idleVm.isAgentOperating,
    }),
    null,
  );

  // Active on-demand virtual display in compact mode (frameless 96dp / 220dp dimensions).
  assert.equal(COMPACT_PIP_DIMENSIONS.cardWidth, COMPACT_PIP_DIMENSIONS.viewportWidth);
  assert.equal(EXPANDED_PIP_DIMENSIONS.cardWidth, EXPANDED_PIP_DIMENSIONS.viewportWidth);
  assert.equal(COMPACT_PIP_DIMENSIONS.cardWidth, 96);
  assert.equal(EXPANDED_PIP_DIMENSIONS.cardWidth, 220);

  const compactVm = resolveAgentPipViewModel({
    background: {
      supported: true,
      installed: false,
      shizukuRunning: false,
      permissionGranted: true,
      connected: true,
      displayId: 7,
      frameAvailable: true,
      state: 'running',
      error: null,
    },
    mode: 'compact',
    running: true,
    runBackgroundDisplayId: 7,
    latestEventLabel: '打开应用 com.android.settings',
    screenAspectRatio: 2408 / 1080,
  });
  assert.equal(compactVm.visible, true);
  assert.equal(compactVm.isAgentOperating, true);
  assert.equal(compactVm.title, '副屏 #7');
  assert.match(compactVm.statusLabel, /执行中/);
  assert.deepEqual({ ...compactVm.dimensions }, {
    cardWidth: 96,
    viewportWidth: 96,
    viewportHeight: 214,
  });
  assert.equal(nextPipModeOnToggleZoom('compact'), 'expanded');
  assert.equal(nextPipModeOnToggleZoom('expanded'), 'compact');

  const expandedVm = resolveAgentPipViewModel({
    background: {
      supported: true,
      installed: false,
      shizukuRunning: false,
      permissionGranted: true,
      connected: true,
      displayId: 7,
      frameAvailable: true,
      state: 'running',
      error: null,
    },
    mode: 'expanded',
    running: false,
  });
  assert.deepEqual(expandedVm.dimensions, EXPANDED_PIP_DIMENSIONS);
  assert.equal(
    framePollIntervalForPip({
      visible: expandedVm.visible,
      connected: expandedVm.connected,
      mode: expandedVm.mode,
      isAgentOperating: expandedVm.isAgentOperating,
    }),
    650,
  );

  const hiddenVm = resolveAgentPipViewModel({
    background: {
      supported: true,
      installed: false,
      shizukuRunning: false,
      permissionGranted: true,
      connected: true,
      displayId: 7,
      frameAvailable: true,
      state: 'running',
      error: null,
    },
    mode: 'hidden',
    running: true,
    runBackgroundDisplayId: 7,
  });
  assert.deepEqual(hiddenVm.dimensions, HIDDEN_PIP_DIMENSIONS);
  assert.equal(
    framePollIntervalForPip({
      visible: hiddenVm.visible,
      connected: hiddenVm.connected,
      mode: hiddenVm.mode,
      isAgentOperating: hiddenVm.isAgentOperating,
    }),
    null,
  );
});

test('AgentFloatingPip switches between compact, expanded, and hidden modes and triggers stop/settings', () => {
  const modeHistory = [];
  let settingsOpened = 0;
  let stopped = 0;

  const baseBg = {
    supported: true,
    installed: false,
    shizukuRunning: false,
    permissionGranted: true,
    connected: true,
    displayId: 7,
    frameAvailable: true,
    state: 'running',
    error: null,
  };

  const compactModel = resolveAgentPipViewModel({
    background: baseBg,
    mode: 'compact',
    running: true,
    runBackgroundDisplayId: 7,
    latestEventLabel: '打开设置',
  });

  const h = componentHarness(
    'components/AgentFloatingPip.tsx',
    'AgentFloatingPip',
    {
      model: compactModel,
      frame: 'QUFBQQ==',
      busy: false,
      onChangeMode: (m) => modeHistory.push(m),
      onOpenSettings: () => { settingsOpened += 1; },
      onStop: () => { stopped += 1; },
    },
    { '../core/agentPip': agentPip },
  );

  // Compact mode -> pure live screen with zero buttons and zero text badges.
  assert.equal(h.text(), '');
  assert.equal(h.button('关闭小窗'), undefined);
  assert.equal(h.button('停止后台屏'), undefined);

  // Compact idle mode -> still zero overlay clutter text when screenshot is present.
  const compactIdleModel = resolveAgentPipViewModel({
    background: baseBg,
    mode: 'compact',
    running: false,
  });
  h.render({ model: compactIdleModel });
  assert.equal(h.text(), '');

  // Restore operating compact mode and test tap-to-expand.
  h.render({ model: compactModel });
  h.render({ model: { ...compactModel, visible: false, connected: false, displayId: -1 } });
  h.render({ model: compactModel });

  // Tap compact 96dp PiP -> expanded
  const compactSurface = h.button('副屏小窗，轻点展开或拖动吸附到四角');
  assert.ok(compactSurface);
  compactSurface.props.onPanResponderGrant({ nativeEvent: { touches: [{ pageX: 1, pageY: 1 }] } });
  compactSurface.props.onPanResponderRelease({ nativeEvent: {} }, { dx: 0, dy: 0, vx: 0, vy: 0 });
  assert.deepEqual(modeHistory, ['expanded']);

  // Re-render in expanded mode -> controls appear only when expanded
  const expandedModel = resolveAgentPipViewModel({
    background: baseBg,
    mode: 'expanded',
    running: false,
  });
  h.render({ model: expandedModel });

  const hideBtn = h.button('关闭小窗');
  assert.ok(hideBtn);
  hideBtn.props.onPress();
  assert.deepEqual(modeHistory, ['expanded', 'hidden']);

  const collapseBtn = h.button('收起小窗');
  assert.ok(collapseBtn);
  collapseBtn.props.onPress();
  assert.equal(modeHistory[modeHistory.length - 1], 'compact');

  const fullscreenBtn = h.button('全屏查看后台屏');
  assert.ok(fullscreenBtn);
  fullscreenBtn.props.onPress();
  assert.equal(settingsOpened, 1);

  const stopBtn = h.button('停止后台屏');
  assert.ok(stopBtn);
  stopBtn.props.onPress();
  assert.equal(stopped, 1);

  // Re-render in hidden pill mode -> bottom-right glass capsule 「显示画面」 restores compact
  const hiddenModel = resolveAgentPipViewModel({
    background: baseBg,
    mode: 'hidden',
    running: true,
    runBackgroundDisplayId: 7,
  });
  h.render({ model: hiddenModel });
  assert.match(h.text(), /显示画面/);
  const restoreBtn = h.button('显示画面，重新打开副屏小窗');
  assert.ok(restoreBtn);
  restoreBtn.props.onPress();
  assert.equal(modeHistory[modeHistory.length - 1], 'compact');

  // Re-render when idle -> nothing rendered
  const idleModel = resolveAgentPipViewModel({
    background: { ...baseBg, connected: false, displayId: -1, state: 'idle' },
    mode: 'compact',
    running: false,
  });
  h.render({ model: idleModel });
  assert.equal(h.text(), '');
});

test('On-demand lazy background display activation is wired in AgentRuntime and AgentButlerScreen', () => {
  const runtimeKt = kotlinClass('AgentRuntime');
  assert.match(runtimeKt, /ON_DEMAND_DISPLAY_TOOLS/);
  assert.match(runtimeKt, /BackgroundDisplayController\.get\(app\)\s*\.startAndWait\(/);
  assert.match(runtimeKt, /BACKGROUND_DISPLAY_LOST/);

  const butlerTsx = `${read('src/screens/AgentButlerScreen.tsx')}\n${read('src/screens/AgentButlerOverlays.tsx')}`;
  assert.match(butlerTsx, /<AgentFloatingPip\b/);
  assert.doesNotMatch(butlerTsx, /agentClient\.backgroundArm\(\)/);

  const pipTsx = read('src/components/AgentFloatingPip.tsx');
  assert.doesNotMatch(pipTsx, /\buseApp\b/);
  assert.match(pipTsx, /resizeMode="contain"/);
  assert.doesNotMatch(pipTsx, /borderWidth:\s*1\b/);
  assert.doesNotMatch(pipTsx, /rgba\(15,\s*23,\s*42/);

  // Native Dynamic Island overlay + RN theme sync across warm / light / dark palettes.
  const overlayKt = read('android/app/src/main/java/com/dshpocket/agent/AgentOverlayController.kt');
  assert.match(overlayKt, /WARM_PALETTE/);
  assert.match(overlayKt, /LIGHT_PALETTE/);
  assert.match(overlayKt, /DARK_PALETTE/);
  assert.match(overlayKt, /fun saveThemeMode\(/);
  assert.match(overlayKt, /fun resolveThemeMode\(/);
  assert.match(overlayKt, /removeViewImmediate\(/);
  assert.match(overlayKt, /RureaOverlayNoAnimation/);

  const moduleKt = kotlinClass('AgentModule');
  assert.match(moduleKt, /fun setOverlayTheme\(/);

  const rureaApp = read('src/rurea/RureaApp.tsx');
  assert.match(rureaApp, /setOverlayTheme\(tv\.resolvedMode, tv\.brand\)/);
  assert.doesNotMatch(rureaApp, /context\/AppContext/);
});

test('Zero-PC notification-shade RemoteInput pairing and local 5555 5G keepalive are wired end-to-end', () => {
  const manifest = read('android/app/src/main/AndroidManifest.xml');
  assert.match(manifest, /android\.permission\.ACCESS_NETWORK_STATE/);
  assert.match(manifest, /com\.dshpocket\.agent\.background\.BackgroundPairingReceiver/);

  const pairingNotif = read(
    'android/app/src/main/java/com/dshpocket/agent/background/BackgroundPairingNotification.kt',
  );
  assert.match(pairingNotif, /RemoteInput\.Builder\(/);
  assert.match(pairingNotif, /PendingIntent\.FLAG_MUTABLE/);
  assert.match(pairingNotif, /ACTION_SUBMIT_PAIR_CODE/);
  assert.match(pairingNotif, /submitNotificationPairCode/);

  const adbClient = read(
    'android/app/src/main/java/com/dshpocket/agent/background/adb/AdbClient.kt',
  );
  assert.match(adbClient, /fun enableTcpip\(/);
  assert.match(adbClient, /requestAdbdRestart\("tcpip:\$tcpPort", timeoutMs, sendIfEnabled\)/);

  const controller = kotlinClass('background/BackgroundDisplayController');
  for (const field of [
    '"wifiConnected"',
    '"tcpKeepaliveActive"',
    '"pairingGuideActive"',
    '"notificationsEnabled"',
  ]) {
    assert.ok(controller.includes(field), `Controller status() missing ${field}`);
  }
  assert.match(controller, /client\.enableTcpip\(5555/);
  assert.match(controller, /fun startPairingGuide\(\)/);
  assert.match(controller, /fun stopPairingGuide\(\)/);
  assert.match(controller, /fun submitNotificationPairCode\(/);

  const moduleKt = kotlinClass('AgentModule');
  const agentTs = read('src/core/agent.ts');
  for (const fn of [
    'backgroundStartPairingGuide',
    'backgroundStopPairingGuide',
    'openWifiSettings',
  ]) {
    assert.ok(moduleKt.includes(fn), `AgentModule missing ${fn}`);
    assert.ok(agentTs.includes(fn), `src/core/agent.ts missing ${fn}`);
  }

  const screenTsx = read('src/screens/BackgroundDisplayScreen.tsx');
  assert.ok(screenTsx.includes('去连接 Wi-Fi'));
  assert.ok(screenTsx.includes('开始通知栏配对并打开无线调试'));
  assert.ok(screenTsx.includes('5G 保活'));

  // Wi-Fi-off recovery plans give explicit zero-PC Wi-Fi + 5G keepalive guidance without breaking titles.
  const wifiOffSetup = classifyAgentFailure({
    raw: 'BACKGROUND_NOT_READY',
    source: 'action',
    background: {
      supported: true,
      installed: false,
      shizukuRunning: false,
      permissionGranted: false,
      connected: false,
      displayId: -1,
      frameAvailable: false,
      state: 'wireless_setup_required',
      error: null,
      wifiConnected: false,
      tcpKeepaliveEnabled: true,
      tcpKeepaliveActive: false,
    },
  });
  assert.equal(wifiOffSetup.title, '需要完成内置无线调试配对');
  assert.match(wifiOffSetup.hint, /Wi-Fi/);
  assert.match(wifiOffSetup.hint, /5G/);

  const wifiOffConnect = classifyAgentFailure({
    raw: 'BACKGROUND_NOT_READY',
    source: 'action',
    autoStartEnabled: true,
    background: {
      supported: true,
      installed: false,
      shizukuRunning: false,
      permissionGranted: false,
      connected: false,
      displayId: -1,
      frameAvailable: false,
      state: 'wireless_connect_required',
      error: null,
      wifiConnected: false,
      tcpKeepaliveEnabled: true,
      tcpKeepaliveActive: false,
    },
  });
  assert.equal(wifiOffConnect.title, '需要开启无线调试开关');
  assert.match(wifiOffConnect.hint, /无线调试.*移动数据/);
  assert.ok(wifiOffConnect.actions.some((a) => a.id === 'disable_auto_start'));

  // Without an opt-in the hints must not promise that mobile data will keep working.
  for (const state of ['wireless_setup_required', 'wireless_connect_required']) {
    const optedOut = classifyAgentFailure({
      raw: 'BACKGROUND_NOT_READY',
      source: 'action',
      background: { supported: true, connected: false, displayId: -1, state, error: null, wifiConnected: false },
    });
    assert.match(optedOut.hint, /Wi-Fi/);
    assert.doesNotMatch(optedOut.hint, /5G|移动数据/);
  }
});

test('R27.26 background display boots to safe Home instead of Contacts without touching main display', () => {
  const controller = kotlinClass('background/BackgroundDisplayController');
  const service = read('android/app/src/main/java/com/dshpocket/agent/background/BackgroundDisplayUserService.kt');
  const aidl = read('android/app/src/main/aidl/com/dshpocket/agent/background/IBackgroundDisplayService.aidl');
  const standby = read('android/app/src/main/java/com/dshpocket/agent/background/BackgroundDisplayHomeActivity.kt');
  const manifest = read('android/app/src/main/AndroidManifest.xml');

  assert.doesNotMatch(controller, /launchInternal\(remote,\s*id,\s*"com\.android\.contacts"\)/);
  assert.match(controller, /launchDefaultHome\(remote,\s*id\)/);
  // The display carries no system decorations, so Android would open a system
  // launcher on the main screen instead (HyperOS: an empty page over Rurea).
  assert.doesNotMatch(service, /FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS\s*=|1 shl 9\b/);
  for (const source of [controller, service]) {
    assert.doesNotMatch(source, /Intent\.CATEGORY_SECONDARY_HOME/);
  }
  assert.doesNotMatch(manifest, /android\.intent\.category\.SECONDARY_HOME/);
  assert.match(controller, /BackgroundDisplayHomePolicy\.isHomeForegroundPackage/);

  assert.match(aidl, /void launchSecondaryHome\(int displayId, String component\) = 23;/);
  assert.match(service, /override fun launchSecondaryHome\(displayId: Int, component: String\)/);
  assert.match(service, /if \(displayId <= 0\) throw RemoteException\("refusing default display"\)/);
  assert.match(service, /if \(component != "\$\{BuildConfig\.APPLICATION_ID\}\/\$\{BackgroundDisplayHomeActivity::class\.java\.name\}"\)/);
  assert.match(service, /--activity-multiple-task/);

  assert.match(standby, /BackgroundDisplayHomePolicy\.shouldFinishStandbyHome\(currentDisplayId\(\)\)/);
  // Android sends Home and Recents to the main screen whatever display they are aimed at (seen on HyperOS).
  const input = read('android/app/src/main/java/com/dshpocket/agent/background/BackgroundDisplayControllerInput.kt');
  assert.match(input, /key == "home" -> launchDefaultHome\(remote, id\)/);
  // A field that is touched brings the keyboard up on the user's screen: the focus is taken by a touch that presses nothing.
  assert.match(aidl, /boolean takeFocus\(int displayId\) = 27;/);
  assert.match(service, /val down = touch\("DOWN"\)\s+return touch\("CANCEL"\) && down/);
  assert.match(service, /BackgroundDisplayHomePolicy\.keyCode\(key\.lowercase\(\)\) \?: throw/);
  assert.doesNotMatch(service, /"home" -> 3|"recents" -> 187/);
  // Rurea's windows count as protected: the desktop is recognised first, or Home looks like a failure.
  const tools = read('android/app/src/main/java/com/dshpocket/agent/PhoneTools.kt');
  const keyOutput = tools.slice(tools.indexOf('private fun keyOutput'));
  assert.ok(keyOutput.indexOf('backgroundDesktop(screen)') > 0);
  assert.ok(keyOutput.indexOf('backgroundDesktop(screen)') < keyOutput.indexOf('STILL_PROTECTED'));
  // Its own process: otherwise the app's overlays and toasts follow it to the second screen.
  assert.match(manifest, /android:name="com\.dshpocket\.agent\.background\.BackgroundDisplayHomeActivity"\s+android:process=":background_home"/);
  assert.match(read('android/app/src/main/java/com/dshpocket/MainApplication.kt'),
    /getProcessName\(\)\.endsWith\(":background_home"\)\) return[\s\S]*SoLoader\.init/);
  assert.match(manifest, /android:taskAffinity="\$\{applicationId\}\.background_home"/);
  assert.match(manifest, /android:excludeFromRecents="true"/);
});
