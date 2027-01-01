/**
 * Rurea R27.9.2 回归与契约测试：
 * 1. 聊天页悬浮圆形头像无整宽矩形遮罩（仅圆形本体悬浮、两侧透明、欢迎页无双头像）；
 * 2. 侧边抽屉全路径关闭再开 100% 流畅动画状态机 + 对话页任意区域右拉 1:1 仲裁 + 打开即收软键盘；
 * 3. NavHost 返回零闪烁状态机（待卸载页 dragX 不回弹到 0、底页 1:1 连续视差回位、已落稳页不重跑入场动画）；
 * 4. 沙箱页「从文件导入」与「按需下载」职责隔离 + 保留 SHA-256 清单安全防线 + 乐观超时切换零闪烁 + 全站 MotionPressable disabled 稳定不拆装；
 * 5. 聊天「精简模式」持久化开关、展示层过滤与安全审批/人工接管永不隐藏红线；
 * 6. 零外部参考项目名称与零 Alert.alert 校验。
 */
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { createRequire } from 'node:module';
import test from 'node:test';
import vm from 'node:vm';
import ts from 'typescript';

import { containsExternalReference } from './support/reference-check.mjs';
import { componentHarness, loadSource } from './support/component-harness.mjs';
import { createUiThreadMock } from './support/ui-thread-mock.mjs';

const require = createRequire(import.meta.url);
const read = (rel) => fs.readFileSync(new URL('../' + rel, import.meta.url), 'utf8');

const physics = loadSource('core/gesturePhysics.ts');

function createAnimatedHookHarness({ reduced = false, width = 411, height = 890, uiThread = false } = {}) {
  const env = { reduced, width, height, fontScale: 1, keyboardDismissCount: 0, keyboard: {}, animations: [], back: null };
  let owner;
  const same = (a, b) => a && b && a.length === b.length && a.every((v, i) => Object.is(v, b[i]));
  const react = {
    createContext: (value) => ({ value, Provider: 'Provider' }),
    useContext: (ctx) => ctx.value,
    createElement: (type, props, ...children) => ({
      type,
      props: { ...props, ...(children.length ? { children: children.length === 1 ? children[0] : children } : {}) },
    }),
    forwardRef: (fn) => (props) => fn(props, props.forwardedRef),
    useRef(value) {
      const i = owner.cursor++;
      return (owner.hooks[i] ??= { current: value });
    },
    useState(initial) {
      const current = owner;
      const i = current.cursor++;
      const slot = (current.hooks[i] ??= { value: typeof initial === 'function' ? initial() : initial });
      return [
        slot.value,
        (value) => {
          slot.value = typeof value === 'function' ? value(slot.value) : value;
        },
      ];
    },
    useMemo(fn, deps) {
      const i = owner.cursor++;
      let slot = owner.hooks[i];
      if (!slot || !same(slot.deps, deps)) slot = owner.hooks[i] = { value: fn(), deps };
      return slot.value;
    },
    useCallback(fn, deps) {
      return react.useMemo(() => fn, deps);
    },
    useEffect(fn, deps) {
      const current = owner;
      const i = current.cursor++;
      const old = current.hooks[i];
      if (!old || !same(old.deps, deps)) {
        current.effects.push(() => {
          old?.cleanup?.();
          current.hooks[i] = { deps, cleanup: fn() };
        });
      }
    },
  };

  react.useLayoutEffect = react.useEffect;

  class Value {
    constructor(value) {
      this.value = value;
      this.setHistory = [value];
    }
    setValue(value) {
      this.value = value;
      this.setHistory.push(value);
    }
    stopAnimation(callback) {
      this.animation?.stop();
      callback?.(this.value);
    }
    interpolate(config) {
      return { value: this, ...config };
    }
  }

  const makeAnim = (kind, value, config) => ({
    kind,
    value,
    config,
    fromValue: value.value,
    stopped: false,
    start(callback) {
      this.callback = callback;
      value.animation = this;
      env.animations.push(this);
    },
    stop() {
      if (this.stopped) return;
      this.stopped = true;
      if (value.animation === this) value.animation = null;
      this.callback?.({ finished: false });
    },
    finish({ syncJsValue = false } = {}) {
      assert.equal(this.stopped, false);
      // 默认模拟 RN 0.81 Fabric useNativeDriver 完成回调前 JS _value 未同步的真实竞态场景
      if (syncJsValue) value.value = config.toValue;
      if (value.animation === this) value.animation = null;
      this.callback?.({ finished: true });
    },
  });

  const native = {
    Animated: {
      Value,
      View: 'AnimatedView',
      createAnimatedComponent: (x) => x,
      timing: (value, config) => makeAnim('timing', value, config),
      spring: (value, config) => makeAnim('spring', value, config),
      add: (a, b) => ({ op: 'add', a, b }),
      multiply: (a, b) => ({ op: 'multiply', a, b }),
    },
    Easing: { quad: 'quad', cubic: 'cubic', out: (x) => x, in: (x) => x },
    BackHandler: {
      addEventListener: (_, fn) => {
        env.back = fn;
        return { remove: () => { env.back = null; } };
      },
    },
    PanResponder: { create: (handlers) => ({ panHandlers: handlers }) },
    useWindowDimensions: () => ({ width: env.width, height: env.height, fontScale: env.fontScale }),
    Platform: { OS: 'android' },
    Dimensions: { get: () => ({ width: env.width, height: env.height }) },
    Keyboard: {
      isVisible: () => false,
      dismiss: () => { env.keyboardDismissCount += 1; },
      addListener: (name, fn) => {
        env.keyboard[name] = fn;
        return { remove: () => { delete env.keyboard[name]; } };
      },
    },
    StyleSheet: {
      create: (styles) => styles,
      absoluteFillObject: {},
      absoluteFill: {},
      hairlineWidth: 1,
      flatten(value) {
        if (!Array.isArray(value)) return value;
        return Object.assign({}, ...value.filter(Boolean).map((v) => this.flatten(v)));
      },
    },
    View: 'View',
    Pressable: 'Pressable',
    Text: 'Text',
    ScrollView: 'ScrollView',
  };

  const modules = {
    react: { ...react, default: react },
    'react-native': native,
    '../i18n/native': { ...native, tr: text => text, useUiLabels: props => props },
    'react-native-safe-area-context': { useSafeAreaInsets: () => ({ top: 24, bottom: 16 }) },
    '../design/motion': {
      useMotionPreference: () => env.reduced,
      MOTION: { press: 100, enter: 160, exit: 120, layout: 200, toggle: 200, navigation: 220, reducedFade: 120 },
      decelerate: 'decelerate',
    },
    '../design/haptics': { haptic() {} },
    '../design/theme': {
      useTheme: () => ({ colors: { bg: '#131118', brand: '#A496C4', border: '#2D273A' }, type: {}, weight: {} }),
      useThemeOptional: () => ({ colors: { bg: '#131118', brand: '#A496C4' } }),
    },
    '../design/handLook': { HAND_CLEAR: '#FFFFFF00', HandScope: 'HandScope', useHandLook: () => null },
    './HandDecor': { HandPetals: 'HandPetals' },
    './Ink': { HandRing: 'HandRing', InkBox: 'InkBox', InkLine: 'InkLine', InkMark: 'InkMark', InkPanel: 'InkPanel', InkRound: 'InkRound', inkSeed: () => 1 },
    './ChatSearch': { ChatSearch: 'ChatSearch' },
    './BuddyAvatar': { BuddyAvatar: 'BuddyAvatar' },
    './MotionModal': { MotionModal: 'MotionModal', SheetPanel: 'SheetPanel', SheetScrim: 'SheetScrim' },
    './LineIcon': { LineIcon: 'LineIcon' },
    './RemovableRows': { RemovableRows: 'RemovableRows' },
    './MotionPressable': { MotionPressable: 'Pressable' },
    './OpticalCapsule': { OpticalCapsule: 'OpticalCapsule' },
    './RureaLiveAvatar': { RureaLiveAvatar: 'RureaLiveAvatar' },
    './VectorGlyphs': { ShortcutGlyph: 'ShortcutGlyph' },
    './ThemedTextInput': { ThemedTextInput: 'TextInput' },
    '../core/agentPersistence': { formatShortTime: () => '刚刚' },
    '../core/useBrand': { useDisplayName: () => 'Rurea' },
  };

  // uiThread 打开后走真机的 Reanimated + RNGH 分支，默认仍是 Node 回退分支。
  const ui = uiThread ? createUiThreadMock(react.useRef) : null;
  if (ui) Object.assign(modules, ui.modules);

  function load(relPath) {
    const src = read('src/' + relPath);
    const { outputText } = ts.transpileModule(src, {
      compilerOptions: { module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.React, esModuleInterop: true },
    });
    const exports = {};
    vm.runInNewContext(outputText, {
      exports,
      setTimeout,
      clearTimeout,
      require: (id) => {
        if (id === '../core/gesturePhysics') return load('core/gesturePhysics.ts');
        if (id === '../design/typography') return load('design/typography.ts');
        if (id === '../rurea/capsuleOptics') return load('rurea/capsuleOptics.ts');
        if (id === '../core/adaptiveNavigation') return load('core/adaptiveNavigation.ts');
        if (id === './NavigationPane' || id === '../nav/NavigationPane') return load('nav/NavigationPane.tsx');
        return modules[id] ?? require(id);
      },
    });
    return exports;
  }

  function mount(component, initialProps) {
    const current = { hooks: [], effects: [], cursor: 0, unmounted: false };
    let props = initialProps;
    return {
      result: null,
      render(next = props) {
        props = next;
        current.cursor = 0;
        current.effects = [];
        owner = current;
        try {
          this.result = component(props);
        } finally {
          owner = null;
        }
        current.effects.forEach((effect) => effect());
        return this.result;
      },
      unmount() {
        current.unmounted = true;
        current.hooks.forEach((slot) => slot?.cleanup?.());
      },
    };
  }

  return { env, ui, load, mount };
}

// ── 1. 悬浮圆形头像平滑纵向渐变羽化遮罩（无硬分割条） ────────────────────────

test('floating avatar uses a theme-adaptive vertical gradient fade mask while keeping circular overlay and welcome yield', () => {
  const butler = `${read('src/screens/AgentButlerScreen.tsx')}\n${read('src/screens/AgentButlerFeed.tsx')}`;
  const styles = read('src/components/AgentButlerStyles.ts');

  assert.doesNotMatch(butler, /floatingAvatarBand|floatingAvatarFeather|avatarScrollFeather/);
  assert.doesNotMatch(styles, /floatingAvatarBand:|floatingAvatarFeather:|avatarScrollFeather:/);
  assert.doesNotMatch(styles, /topBar:\s*\{[^}]*borderBottomWidth/);
  assert.match(butler, /styles\.floatingAvatarOverlay/);
  assert.match(butler, /styles\.floatingAvatarFadeMask/);
  assert.match(butler, /testID=\{showFloatingAvatar \? "floating-avatar-fade-mask" : "welcome-fade-mask"\}[\s\S]*pointerEvents="none"/);
  assert.match(butler, /floatingAvatar && !showWelcome && !uiFlags\.titleEditing/);
  assert.match(butler, /showFloatingAvatar[\s\S]{0,40}Math\.max\(FLOATING_AVATAR_SIZE, layout\.floatingAvatarHeight\)/);
  assert.match(butler, /style=\{styles\.scroll\}/);
  assert.match(butler, /showFloatingAvatar \? \{ paddingTop: tv\.space\.sm \+ floatingAvatarInset \} : null/);
  assert.match(styles, /floatingAvatarFadeMask:\s*\{[\s\S]*position:\s*'absolute'[\s\S]*zIndex:\s*3[\s\S]*backgroundColor:\s*'transparent'/);
  assert.match(styles, /floatingAvatarOverlay:\s*\{[\s\S]*position:\s*'absolute'[\s\S]*zIndex:\s*4[\s\S]*backgroundColor:\s*'transparent'/);

  // Verify pure gradient builder adapts across xuan-paper light, dark night, and Hotaru sakura backgrounds.
  const styleMod = loadSource('components/AgentButlerStyles.ts', {
    'react-native': { Platform: { OS: 'android' }, StyleSheet: { create: (x) => x, hairlineWidth: 1 } },
    '../design/handLook': { HAND_CLEAR: '#FFFFFF00' },
  });
  assert.ok(
    styleMod.FLOATING_AVATAR_FEATHER_TAIL >= 24 && styleMod.FLOATING_AVATAR_FEATHER_TAIL <= 32,
    `feather tail ${styleMod.FLOATING_AVATAR_FEATHER_TAIL} should extend 24-32dp past avatar bottom`,
  );
  const lightGrad = styleMod.buildAvatarFadeGradient('#FAF5EE');
  assert.match(lightGrad, /^linear-gradient\(to bottom, rgba\(250,245,238,1\) 0%,/);
  assert.match(lightGrad, /rgba\(250,245,238,0\) 100%\)$/);
  const darkGrad = styleMod.buildAvatarFadeGradient('#141219');
  assert.match(darkGrad, /^linear-gradient\(to bottom, rgba\(20,18,25,1\) 0%,/);
  assert.match(darkGrad, /rgba\(20,18,25,0\) 100%\)$/);
  const hotaruGrad = styleMod.buildAvatarFadeGradient('#FFF5F8');
  assert.match(hotaruGrad, /^linear-gradient\(to bottom, rgba\(255,245,248,1\) 0%,/);
  assert.match(hotaruGrad, /rgba\(255,245,248,0\) 100%\)$/);
});

// ── 2. 侧边抽屉关闭再开动画状态机 + 全宽右拉仲裁 + 自动收键盘 ──────────────

test('useSidebarGesture always animates 0 -> 1 after closing via scrim/session tap, dismisses keyboard, and arbitrates full-width right drag', () => {
  const h = createAnimatedHookHarness();
  const { useSidebarGesture } = h.load('components/useSidebarGesture.ts');

  let open = false;
  const yieldRef = { current: false };
  const props = () => ({
    open,
    enabled: true,
    screenWidth: 411,
    shouldYieldRef: yieldRef,
    onOpen: () => { open = true; },
    onClose: () => { open = false; },
    onDragBegin: () => {},
  });

  const hook = h.mount(useSidebarGesture, props());
  let ctrl = hook.render(props());
  assert.equal(ctrl.interactive, false);
  assert.equal(ctrl.progress.value, 0);

  // 1) First click ☰: opens smoothly 0 -> 1 and dismisses keyboard
  open = true;
  ctrl = hook.render(props());
  const firstOpen = h.env.animations.at(-1);
  assert.equal(firstOpen.kind, 'spring');
  assert.equal(firstOpen.fromValue, 0);
  assert.equal(firstOpen.config.toValue, 1);
  assert.equal(h.env.keyboardDismissCount, 1);
  firstOpen.finish({ syncJsValue: true });
  ctrl = hook.render(props());
  assert.equal(ctrl.progress.value, 1);

  // 2) Close via scrim/session tap (simulated Fabric native driver where JS _value wasn't synced prior to callback!)
  open = false;
  ctrl = hook.render(props());
  const closeAnim = h.env.animations.at(-1);
  assert.equal(closeAnim.kind, 'spring');
  assert.equal(closeAnim.config.toValue, 0);
  closeAnim.finish({ syncJsValue: false });
  ctrl = hook.render(props());
  assert.equal(ctrl.interactive, false);
  assert.equal(ctrl.progress.value, 0, 'closing must always sync progress back to 0 before unmount');

  // 3) Reopen via second click ☰: MUST start from 0 and play spring 0 -> 1 (zero instant pop!)
  open = true;
  ctrl = hook.render(props());
  const secondOpen = h.env.animations.at(-1);
  assert.equal(secondOpen.kind, 'spring');
  assert.equal(secondOpen.fromValue, 0);
  assert.equal(secondOpen.config.toValue, 1);
  assert.equal(h.env.keyboardDismissCount, 2);
  secondOpen.finish({ syncJsValue: false });
  ctrl = hook.render(props());
  assert.equal(ctrl.progress.value, 1);

  // 4) Close again, then test full-width right drag from screen center (x = 240)
  open = false;
  hook.render(props());
  h.env.animations.at(-1).finish({ syncJsValue: false });
  ctrl = hook.render(props());
  assert.equal(ctrl.progress.value, 0);

  // Vertical scroll must NOT trigger drawer
  assert.equal(
    ctrl.openPanHandlers.onMoveShouldSetPanResponderCapture({ nativeEvent: { pageX: 250 } }, { dx: 18, dy: 26 }),
    false,
  );
  // Child horizontal lock yields mid-screen swipe to card/code block
  yieldRef.current = true;
  assert.equal(
    ctrl.openPanHandlers.onMoveShouldSetPanResponderCapture({ nativeEvent: { pageX: 240 } }, { dx: 30, dy: 2 }),
    false,
  );
  // Left edge priority (24..28dp) still opens drawer even when child lock is active
  assert.equal(
    ctrl.openPanHandlers.onMoveShouldSetPanResponderCapture({ nativeEvent: { pageX: 56 } }, { dx: 30, dy: 2 }),
    true,
  );
  // Blank content area mid-screen right swipe opens drawer 1:1 and dismisses keyboard
  yieldRef.current = false;
  assert.equal(
    ctrl.openPanHandlers.onMoveShouldSetPanResponderCapture({ nativeEvent: { pageX: 270 } }, { dx: 30, dy: 2 }),
    true,
  );
  ctrl.openPanHandlers.onPanResponderGrant();
  assert.equal(h.env.keyboardDismissCount, 3);
  ctrl.openPanHandlers.onPanResponderMove(null, { dx: 160 });
  assert.ok(ctrl.progress.value > 0.45 && ctrl.progress.value < 0.6);
  ctrl.openPanHandlers.onPanResponderRelease(null, { dx: 160, vx: 0.4 });
  assert.equal(open, true);

  hook.unmount();
});

test('full-width sidebar open physics yields strictly to vertical scroll, system edges, and horizontal children', () => {
  const w = 411;
  assert.equal(physics.shouldYieldSidebarOpenToChild(26, true), false);
  assert.equal(physics.shouldYieldSidebarOpenToChild(28, true), false);
  assert.equal(physics.shouldYieldSidebarOpenToChild(120, true), true);
  assert.equal(physics.shouldYieldSidebarOpenToChild(120, false), false);

  // Mid-screen & right-center horizontal right-swipe accepted
  assert.equal(physics.isSidebarOpenGesture(200, 24, 3, w, false, false), true);
  assert.equal(physics.isSidebarOpenGesture(340, 24, 3, w, false, false), true);
  // Right edge guard rejected
  assert.equal(physics.isSidebarOpenGesture(395, 24, 3, w, false, false), false);
  // Left system edge guard rejected
  assert.equal(physics.isSidebarOpenGesture(16, 24, 3, w, false, false), false);
  // Vertical dominant (|dy| >= |dx|) rejected
  assert.equal(physics.isSidebarOpenGesture(200, 20, 20, w, false, false), false);
  assert.equal(physics.isSidebarOpenGesture(200, 20, -28, w, false, false), false);
  // Blocked child rejected
  assert.equal(physics.isSidebarOpenGesture(200, 24, 3, w, false, true), false);
});

// ── 3. NavHost 返回零闪烁状态机 ─────────────────────────────────────────────

test('NavHost keeps the outgoing pane offscreen until it unmounts and continuously reveals the underlying pane', () => {
  const harness = createAnimatedHookHarness({ width: 400 });
  const { NavHost } = harness.load('nav/NavHost.tsx');
  const host = harness.mount(NavHost, { initial: { name: 'AgentButler' }, render: screen => screen.name });
  host.render();
  const getNav = () => host.result.props.value;
  const getPanes = () => host.result.props.children.find(child => child?.type === 'View').props.children;

  getNav().push('AgentSettings');
  host.render();
  const [covered, top] = getPanes();
  const enter = harness.env.animations.at(-1);
  assert.equal(enter.fromValue, 1);
  assert.equal(covered.props.coverOffset, top.props.offset);
  const underlay = harness.mount(covered.type, covered.props);
  const shift = underlay.render().props.style[1].transform[0].translateX;
  assert.equal(shift.value, top.props.offset);
  assert.deepEqual(Array.from(shift.inputRange), [0, 1]);
  assert.deepEqual(Array.from(shift.outputRange), [-24, 0]);
  assert.equal(shift.extrapolate, 'clamp');

  enter.finish({ syncJsValue: true });
  host.render();
  getNav().pop();
  const exit = harness.env.animations.at(-1);
  assert.equal(exit.value, top.props.offset);
  assert.equal(exit.config.toValue, 1);
  exit.finish({ syncJsValue: true });
  host.render();
  assert.equal(getPanes().length, 1);
  assert.equal(exit.value.value, 1);
  assert.equal(getPanes()[0].props.coverOffset, undefined);
  underlay.unmount();
  host.unmount();
});

// ── 4. 沙箱页「从文件导入」隔离 + 保留 SHA-256 + 零点击闪烁 ─────────────────

test('AgentSandboxScreen keeps SHA-256 import guard, isolates import from download, and toggles timeout optimistically without flicker', async () => {
  const calls = [];
  let status = {
    installed: false,
    abi: 'arm64-v8a',
    sizeBytes: 0,
    usedBytes: 0,
    networkAllowed: false,
    timeoutProfile: 'standard',
  };

  const native = {
    Platform: { OS: 'android' },
    DeviceEventEmitter: { addListener: () => ({ remove: () => {} }) },
    NativeModules: {
      RureaSandbox: {
        sandboxStatus: async () => JSON.stringify(status),
        sandboxLogs: async () => '[]',
        sandboxDownloadPack: async (raw) => {
          calls.push(['download', raw ?? null]);
          return JSON.stringify(status);
        },
        sandboxImportPack: async (raw) => {
          calls.push(['import', raw ?? null]);
          return JSON.stringify(status);
        },
        sandboxSetTimeoutProfile: async (profile) => {
          calls.push(['timeout', profile]);
          status = { ...status, timeoutProfile: profile };
          return JSON.stringify(status);
        },
        sandboxSelfTest: async () => JSON.stringify({ ok: false, code: 'SANDBOX_NOT_INSTALLED' }),
      },
    },
    View: 'View',
    Text: 'Text',
    Pressable: 'Button',
    ScrollView: 'ScrollView',
    TextInput: 'TextInput',
    Switch: 'Switch',
    StyleSheet: { create: (styles) => styles, hairlineWidth: 1 },
  };

  const screen = componentHarness('screens/AgentSandboxScreen.tsx', 'AgentSandboxScreen', { active: true }, {
    'react-native': native,
    '../i18n/native': { ...native, tr: text => text, useUiLabels: props => props },
    '../components/MotionPressable': { MotionPressable: 'Button' },
    '../nav/NavHost': { useNav: () => ({ pop: () => {} }) },
    'react-native-safe-area-context': { useSafeAreaInsets: () => ({ top: 0, bottom: 0 }) },
    '../components/RureaDialog': { useDialog: () => () => {} },
  });

  const stop = screen.effects[0]();
  await new Promise((r) => setImmediate(r));
  await new Promise((r) => setImmediate(r));
  screen.render();
  if (typeof stop === 'function') stop();

  // 1) Empty manifest + tap 「从文件导入」: shows in-place SHA-256 hint, does NOT call download or toggle busy
  screen.button('展开高级').props.onPress();
  screen.render();
  const importBtn = screen.button('从文件导入');
  assert.equal(importBtn.props.style.flex, 1, 'import button must have fixed flex: 1 to prevent width squeeze');
  importBtn.props.onPress();
  screen.render();
  assert.equal(calls.filter((c) => c[0] === 'download').length, 0);
  assert.equal(calls.filter((c) => c[0] === 'import').length, 0);
  assert.match(screen.text(), /从文件导入需先在上方填入扩展包清单（含预期 SHA-256 校验）/);

  // 2) Empty manifest + tap 「按需下载」: shows distinct download hint, never calls import
  const downloadBtn = screen.button('按需下载');
  assert.equal(downloadBtn.props.style.flex, 1);
  downloadBtn.props.onPress();
  screen.render();
  assert.equal(calls.filter((c) => c[0] === 'download').length, 0);
  assert.match(screen.text(), /按需下载需先在上方填入扩展包清单地址或 JSON/);

  // 3) Tap timeout radio: optimistic update without disabling buttons or showing top banner
  const shortRadio = screen.nodes().find((n) => n.props?.accessibilityRole === 'radio' && !n.props?.accessibilityState?.selected);
  assert.ok(shortRadio, 'unselected timeout radio must exist');
  shortRadio.props.onPress();
  screen.render();
  assert.equal(calls.at(-1)?.[0], 'timeout');
  assert.doesNotMatch(screen.text(), /设置超时已完成/, 'timeout toggle must not inject top notice banner');
  assert.equal(screen.button('从文件导入').props.disabled, false, 'timeout toggle must not disable pack buttons');

  // Verify native LinuxSandboxModule still keeps SHA-256 manifest enforcement
  const ktModule = read('android/app/src/main/java/com/dshpocket/agent/LinuxSandboxModule.kt');
  assert.match(ktModule, /SANDBOX_MANIFEST_REQUIRED/);
  assert.match(ktModule, /importSaf/);
});

test('MotionPressable keeps native motion style and overlay subtree stable across disabled toggles (zero click flicker)', () => {
  const h = createAnimatedHookHarness();
  const { MotionPressable } = h.load('components/MotionPressable.tsx');

  const btn = h.mount(MotionPressable, {
    feedback: 'button',
    disabled: false,
    onPress: () => {},
    children: 'Tap',
  });
  const enabledTree = btn.render({ feedback: 'button', disabled: false, onPress: () => {}, children: 'Tap' });
  const disabledTree = btn.render({ feedback: 'button', disabled: true, onPress: () => {}, children: 'Tap' });
  assert.equal(
    enabledTree.props.style[1],
    disabledTree.props.style[1],
    'motionStyle reference must stay identical when disabled toggles to prevent Fabric native node teardown/rebuild flash',
  );
  // Pressing while disabled must still produce 0 animations
  disabledTree.props.onPressIn({});
  assert.equal(h.env.animations.length, 0);
  btn.unmount();

  // Icon/row overlay subtree must not unmount/remount when disabled toggles
  const row = h.mount(MotionPressable, {
    feedback: 'row',
    disabled: false,
    onPress: () => {},
    children: 'RowLabel',
  });
  const rowEnabled = row.render({ feedback: 'row', disabled: false, onPress: () => {}, children: 'RowLabel' });
  const rowDisabled = row.render({ feedback: 'row', disabled: true, onPress: () => {}, children: 'RowLabel' });
  assert.equal(rowEnabled.props.children.type, rowDisabled.props.children.type);
  row.unmount();
});

// ── 5. 精简模式持久化 + 展示层过滤 + 安全红线永不隐藏 ─────────────────────

test('compact mode defaults off, persists across hydration, hides thinking/steps, and NEVER hides approval or human takeover cards', async () => {
  const storage = new Map();
  const pref = loadSource('core/chatDisplayPreference.ts', {
    '@react-native-async-storage/async-storage': {
      default: {
        getItem: async (k) => (storage.has(k) ? storage.get(k) : null),
        setItem: async (k, v) => { storage.set(k, v); },
      },
    },
  });

  // Default OFF
  assert.equal(pref.getCompactModeSnapshot(), false);
  const fullVis = pref.resolveChatCompactVisibility(false);
  assert.equal(fullVis.showThinking, true);
  assert.equal(fullVis.showExecutionTimeline, true);
  assert.equal(fullVis.showBatchProgress, true);
  assert.equal(fullVis.showStreamingEventDetail, true);
  assert.equal(fullVis.showApprovalCard, true);
  assert.equal(fullVis.showHandoffCard, true);

  // Toggle ON & persist
  await pref.setCompactModeEnabled(true);
  assert.equal(pref.getCompactModeSnapshot(), true);
  assert.equal(storage.get('rurea.chatCompactMode.v1'), 'true');

  const compactVis = pref.resolveChatCompactVisibility(true);
  assert.equal(compactVis.showThinking, false);
  assert.equal(compactVis.showExecutionTimeline, false);
  assert.equal(compactVis.showBatchProgress, false);
  assert.equal(compactVis.showRuntimeNotices, false);
  assert.equal(compactVis.showUsagePill, false);
  assert.equal(compactVis.showStreamingEventDetail, false);
  // Safety redlines: NEVER hidden
  assert.equal(compactVis.showApprovalCard, true);
  assert.equal(compactVis.showHandoffCard, true);
  assert.equal(compactVis.showDeliverables, true);
  assert.equal(compactVis.showFinalReply, true);

  // Simulated app restart rehydrates persisted ON state
  pref.__resetCompactModeForTests();
  assert.equal(pref.getCompactModeSnapshot(), false);
  const rehydrated = await pref.hydrateCompactMode();
  assert.equal(rehydrated, true);
  assert.equal(pref.getCompactModeSnapshot(), true);

  // Toggle OFF restores immediately
  await pref.setCompactModeEnabled(false);
  assert.equal(pref.getCompactModeSnapshot(), false);
  assert.equal(storage.get('rurea.chatCompactMode.v1'), 'false');

  // UI wiring assertions in BrandSettingsPanel & AgentButlerScreen
  const brandPanel = read('src/components/BrandSettingsPanel.tsx');
  assert.match(brandPanel, /testID="chat-compact-mode"/);
  assert.match(brandPanel, /accessibilityLabel="精简模式"/);
  assert.match(brandPanel, /setCompactModeEnabled/);

  const butler = `${read('src/screens/AgentButlerScreen.tsx')}\n${read('src/screens/AgentButlerFeed.tsx')}`;
  assert.match(butler, /resolveChatCompactVisibility\(compactMode\)/);
  assert.match(butler, /compactVisibility\.showThinking\s*\?/);
  assert.match(butler, /compactVisibility\.showExecutionTimeline\s*\?/);
  assert.match(butler, /compactVisibility\.showStreamingEventDetail\s*\?\s*latestEventSummary\s*:\s*null/);
  // Approval & Handoff cards are NOT gated by compactVisibility
  assert.doesNotMatch(butler, /compactVisibility\.[^&]*&&\s*pending/);
  assert.doesNotMatch(butler, /compactVisibility\.[^&]*&&\s*handoff/);
});

// Found by the user: for one frame the menu was gone, then it was back and slid out.
test('the drawer stays on the screen from the tap beside it until it has slid out', () => {
  for (const uiThread of [false, true]) {
    const h = createAnimatedHookHarness({ uiThread });
    const { useSidebarGesture } = h.load('components/useSidebarGesture.ts');
    const options = { open: true, enabled: true, screenWidth: 411, onOpen() {}, onClose() {} };
    const hook = h.mount(useSidebarGesture, options);
    assert.equal(hook.render().interactive, true);
    const closing = { ...options, open: false };
    assert.equal(hook.render(closing).interactive, true, 'the very first render after the tap');
    assert.equal(hook.render().interactive, true, 'while it slides');
    const finish = () => { (uiThread ? h.ui : h.env).animations.at(-1).finish(); if (uiThread) h.ui.flush(); return hook.render(); };
    assert.equal(finish().interactive, false, 'nothing is left over the chat');
    hook.render(options);
    finish();
    assert.equal(hook.render({ ...closing, enabled: false }).interactive, false, 'another page covers the chat: gone at once');
    assert.equal(hook.render(closing).interactive, false, 'and it does not come back with the chat');
  }
});

test('a reverse drag starts at the partial drawer position and ignores stale completion', () => {
  const harness = createAnimatedHookHarness();
  const {useSidebarGesture} = harness.load('components/useSidebarGesture.ts');
  const options = {open: false, enabled: true, screenWidth: 411, onOpen() {}, onClose() {}};
  const hook = harness.mount(useSidebarGesture, options);
  hook.render();
  const controller = hook.render({...options, open: true});
  const previous = harness.env.animations.at(-1);
  controller.progress.value = 0.6;
  controller.closePanHandlers.onPanResponderGrant();
  controller.closePanHandlers.onPanResponderMove(null, {dx: -controller.drawerWidth * 0.25});
  assert.ok(Math.abs(controller.progress.value - 0.35) < 0.001);
  assert.equal(previous.stopped, true);
  previous.callback({finished: true});
  assert.ok(Math.abs(controller.progress.value - 0.35) < 0.001);
  controller.closePanHandlers.onPanResponderTerminate();
  assert.equal(harness.env.animations.at(-1).config.toValue, 1);
  hook.unmount();
});

// ── 真机分支：侧边抽屉的 UI 线程手势 ─────────────────────────────────────────

function uiSidebar(initiallyOpen) {
  const h = createAnimatedHookHarness({ uiThread: true });
  const { useSidebarGesture } = h.load('components/useSidebarGesture.ts');
  const state = { open: initiallyOpen };
  const props = () => ({
    open: state.open, enabled: true, screenWidth: 411, shouldYieldRef: { current: false },
    onOpen: () => { state.open = true; }, onClose: () => { state.open = false; },
  });
  const hook = h.mount(useSidebarGesture, props());
  const settle = () => { for (let i = 0; i < 3; i += 1) { h.ui.flush(); hook.render(props()); } };
  settle();
  const finger = (name) => h.ui.finger(() => hook.result[name], settle);
  const finishMotion = () => { h.ui.animations.at(-1).finish(); settle(); };
  return { state, hook, settle, finger, finishMotion, progress: () => hook.result.uiProgress.value };
}

test('UI thread drawer: an active drag survives vertical drift, reversal and a second finger', () => {
  const opening = uiSidebar(false);
  const open = opening.finger('openGesture').down(120, 300).move(150).move(170, 380).secondFinger().move(110, 380).move(330, 380);
  assert.equal(open.active, true, 'intent checks only apply before activation');
  open.up();
  opening.finishMotion();
  assert.equal(opening.state.open, true);
  assert.equal(opening.progress(), 1);

  const closing = uiSidebar(true);
  const close = closing.finger('closeGesture').down(300, 300).move(270).move(260, 380).move(60, 380);
  assert.equal(close.active, true);
  close.up();
  closing.finishMotion();
  assert.equal(closing.state.open, false);
  assert.equal(closing.progress(), 0);
});

test('UI thread drawer: a drag cancelled by the system returns to where it started', () => {
  const opening = uiSidebar(false);
  opening.finger('openGesture').down(120, 300).move(150).move(380).cancel();
  opening.finishMotion();
  assert.equal(opening.state.open, false, 'a cancelled drag must not open the drawer');
  assert.equal(opening.progress(), 0);

  const closing = uiSidebar(true);
  closing.finger('closeGesture').down(300, 300).move(270).move(20).cancel();
  closing.finishMotion();
  assert.equal(closing.state.open, true, 'a cancelled drag must not close the drawer');
  assert.equal(closing.progress(), 1);
});
