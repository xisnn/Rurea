/**
 * Rurea Phase R4 多模型方案、推理思考流、Token 用量与日常例行/独立自检回归测试：
 *
 * 覆盖：
 *   1. 纯逻辑（src/core/agentR4.ts & agentStream.ts）：
 *      - 5 档 ThinkingEffort / 3 档 ApprovalMode（R16 新增完全访问）选项与标签；
 *      - 思考耗时、Token 用量摘要、每日触发时间（HH:mm）解析与格式化；
 *      - 5 项本机自检（模型/无障碍/悬浮窗/通知/电池优化）构造与动作映射；
 *      - applyStreamEvent 对 thinkingText / thinkingLive / thinkingMs / usage 的同步合并与切 run 清空；
 *   2. CDS 组件行为（componentHarness）：
 *      - AgentThinkingAccordion 始终只占一行、手动展开后高度固定并跟到最新一句、三主题适配；
 *      - AgentModelEffortSheet 5 档推理强度切换与多模型方案选择回调；
 *      - AgentHealthChecklistCard 5 项就绪计数与系统设置跳转回调；
 *   3. 跨层接线与安全边界（agent-core / app Kotlin / RN / App isolation）。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { componentHarness, loadSource } from './support/component-harness.mjs';
import { kotlinClass } from './support/kotlin-class.mjs';

const tokens = loadSource('design/tokens.ts');
const agentR4 = loadSource('core/agentR4.ts');
const agentStream = loadSource('core/agentStream.ts');

const {
  APPROVAL_MODE_OPTIONS,
  THINKING_EFFORT_OPTIONS,
  buildHealthChecklist,
  formatDailyTime,
  formatThinkingDuration,
  formatTokenUsage,
  parseDailyTimeInput,
} = agentR4;

const { applyStreamEvent } = agentStream;

test('agentR4 formats durations, token usage, daily clocks, and 5-item health checklist', () => {
  assert.deepEqual(
    Array.from(THINKING_EFFORT_OPTIONS, (o) => o.value),
    ['auto', 'off', 'low', 'medium', 'high'],
  );
  assert.deepEqual(
    Array.from(APPROVAL_MODE_OPTIONS, (o) => o.value),
    ['strict', 'balanced', 'full_access'],
  );

  assert.equal(formatThinkingDuration(null), '');
  assert.equal(formatThinkingDuration(0), '');
  assert.equal(formatThinkingDuration(420), '420ms');
  assert.equal(formatThinkingDuration(1850), '1.9s');
  assert.equal(formatThinkingDuration(12400), '12s');

  assert.equal(formatTokenUsage(null), null);
  assert.equal(formatTokenUsage({ inputTokens: 0, outputTokens: 0, totalTokens: 0 }), null);
  assert.equal(
    formatTokenUsage({ inputTokens: 1250, outputTokens: 320, totalTokens: 1570 }),
    '↑1.3k ↓320 · 1.6k tok',
  );
  assert.equal(
    formatTokenUsage({ inputTokens: 80, outputTokens: 20, totalTokens: 0 }),
    '↑80 ↓20 · 100 tok',
  );
  assert.equal(
    formatTokenUsage({ inputTokens: 0, outputTokens: 0, totalTokens: 450 }),
    '450 tok',
  );

  const usage = { inputTokens: 600, outputTokens: 12, totalTokens: 612, attempts: 4, cacheReadReports: 2, measuredInputTokens: 400 };
  assert.match(formatTokenUsage({ ...usage, cachedInputTokens: 150 }), /缓存 37.5%（4 次里 2 次有数）/);
  assert.match(formatTokenUsage({ ...usage, cachedInputTokens: 0 }), /缓存 0.0%/);
  assert.equal(formatTokenUsage({ ...usage, cacheReadReports: 4, cachedInputTokens: 150 }), '↑600 ↓12 · 612 tok · 缓存 37.5%');
  assert.match(formatTokenUsage({ ...usage, cacheReadReports: 0, measuredInputTokens: 0 }), /缓存 未计（4 次里 0 次有数）/);

  assert.deepEqual({ ...parseDailyTimeInput('08:30') }, { hour: 8, minute: 30 });
  assert.deepEqual({ ...parseDailyTimeInput('9：05') }, { hour: 9, minute: 5 });
  assert.equal(parseDailyTimeInput('25:00'), null);
  assert.equal(parseDailyTimeInput('8:75'), null);
  assert.equal(parseDailyTimeInput('not-a-time'), null);
  assert.equal(formatDailyTime(8, 5), '08:05');
  assert.equal(formatDailyTime(-1, 5), null);

  const items = buildHealthChecklist({
    modelConfigured: true,
    modelSummary: 'DeepSeek V3',
    phone: {
      supported: true,
      accessibilityEnabled: true,
      accessibilityConnected: true,
      overlayAllowed: false,
      screenLocked: false,
      notificationsEnabled: false,
      ignoringBatteryOptimizations: false,
    },
  });
  assert.deepEqual(
    Array.from(items, (item) => item.key),
    ['model', 'accessibility', 'overlay', 'notifications', 'battery'],
  );
  assert.equal(items[0].ok, true);
  assert.equal(items[1].ok, true);
  assert.equal(items[2].ok, false);
  assert.equal(items[3].ok, false);
  assert.equal(items[3].action, 'openNotifications');
  assert.equal(items[4].ok, false);
  assert.equal(items[4].action, 'openBattery');

  const uiAutoConflictItems = buildHealthChecklist({
    modelConfigured: true,
    phone: {
      supported: true,
      accessibilityEnabled: true,
      accessibilityConnected: false,
      accessibilityDiagnostic: 'ui_automation_conflict',
      overlayAllowed: true,
      screenLocked: false,
    },
  });
  assert.equal(uiAutoConflictItems[1].ok, false);
  assert.equal(uiAutoConflictItems[1].actionLabel, '去重开');
  assert.match(uiAutoConflictItems[1].detail, /UiAutomation/);

  const rebindItems = buildHealthChecklist({
    modelConfigured: true,
    phone: {
      supported: true,
      accessibilityEnabled: true,
      accessibilityConnected: false,
      accessibilityDiagnostic: 'rebind_required',
      overlayAllowed: true,
      screenLocked: false,
    },
  });
  assert.equal(rebindItems[1].ok, false);
  assert.equal(rebindItems[1].actionLabel, '去重开');
  assert.match(rebindItems[1].detail, /关闭再开/);

  const shortcutOnlyItems = buildHealthChecklist({
    modelConfigured: true,
    phone: {
      supported: true,
      accessibilityEnabled: false,
      accessibilityConnected: false,
      accessibilityShortcutOnly: true,
      accessibilityDiagnostic: 'shortcut_only',
      overlayAllowed: true,
      screenLocked: false,
    },
  });
  assert.equal(shortcutOnlyItems[1].ok, false);
  assert.equal(shortcutOnlyItems[1].actionLabel, '去开启');
  assert.match(shortcutOnlyItems[1].detail, /快捷方式/);
});

test('applyStreamEvent carries thinking state and token usage without cross-run bleed', () => {
  const base = {
    supported: true,
    ok: true,
    runId: 'run-1',
    phase: 'running',
    step: 1,
    paused: false,
    backgroundLost: false,
    streamText: null,
    thinkingText: 'step-1-old',
    thinkingLive: true,
    thinkingMs: 500,
    usage: { inputTokens: 100, outputTokens: 20, totalTokens: 120 },
    backgroundDisplayId: null,
    events: [],
    text: null,
    error: null,
    output: null,
    pendingApproval: null,
    pendingHandoff: null,
    queue: [],
    recovery: null,
  };

  const updated = applyStreamEvent(base, {
    runId: 'run-1',
    phase: 'running',
    step: 1,
    streamText: 'hello',
    thinkingText: 'step-1-longer',
    thinkingLive: false,
    thinkingMs: 920,
    usage: { inputTokens: 150, outputTokens: 45, totalTokens: 195 },
  });
  assert.equal(updated.streamText, 'hello');
  assert.equal(updated.thinkingText, 'step-1-longer');
  assert.equal(updated.thinkingLive, false);
  assert.equal(updated.thinkingMs, 920);
  assert.equal(updated.usage.totalTokens, 195);

  const blocked = applyStreamEvent(updated, {
    runId: 'run-2',
    phase: 'running',
    step: 1,
    streamText: 'stale-other-run',
  });
  assert.equal(blocked.runId, 'run-1');

  const nextRun = applyStreamEvent(
    { ...updated, phase: 'completed' },
    {
      runId: 'run-2',
      phase: 'running',
      step: 1,
      streamText: 'new-run',
    },
  );
  assert.equal(nextRun.runId, 'run-2');
  assert.equal(nextRun.thinkingText, null);
  assert.equal(nextRun.thinkingLive, false);
  assert.equal(nextRun.thinkingMs, null);
  assert.equal(nextRun.usage, null);
});

test('AgentThinkingAccordion never opens by itself, and an opened box keeps its height while the thinking grows', () => {
  const scrolled = [];
  const h = componentHarness('components/AgentThinkingAccordion.tsx', 'AgentThinkingAccordion', {
    thinkingText: '正在对比本地目录与日程清单…',
    live: true,
    durationMs: 1200,
  });
  const thinking = (steps, live) => ({ thinkingText: '想一想。'.repeat(steps), live, durationMs: steps * 1200 });

  assert.match(h.text(), /正在思考/);
  assert.match(h.text(), /1\.2s/);
  // Every step thinks, stops and thinks again. The chat follows its end, so none of that may change the height.
  for (const [steps, live] of [[1, true], [1, false], [2, true], [2, false]]) {
    h.render(thinking(steps, live));
    assert.ok(h.button('展开思考过程'), `step ${steps}, live ${live}`);
    assert.doesNotMatch(h.text(), /想一想/);
  }
  assert.match(h.text(), /思考过程/);
  assert.match(h.text(), /2\.4s/);

  const box = () => h.nodes().find((node) => node.type === 'ScrollView');
  const height = () => Object.assign({}, ...[box().props.style].flat(9).filter(Boolean)).height;
  h.render(thinking(3, true));
  h.button('展开思考过程').props.onPress();
  for (const [steps, live] of [[3, true], [3, false], [4, true], [40, true]]) {
    h.render(thinking(steps, live));
    assert.ok(h.button('收起思考过程'), 'an opened box is not closed behind the reader');
    assert.equal(height(), 190, `step ${steps}, live ${live}`);
  }

  // The box shows the newest thought, unless the reader has scrolled up in it.
  const at = (offset) => ({ nativeEvent: { contentSize: { height: 900 }, contentOffset: { y: offset }, layoutMeasurement: { height: 190 } } });
  box().props.ref.current = { scrollToEnd: (options) => scrolled.push(options.animated) };
  box().props.onContentSizeChange();
  assert.deepEqual(scrolled, [false]);
  box().props.onScrollBeginDrag();
  box().props.onScrollEndDrag(at(300));
  box().props.onContentSizeChange();
  assert.equal(scrolled.length, 1, 'reading further up is left alone');
  box().props.onMomentumScrollEnd(at(705));
  box().props.onContentSizeChange();
  assert.equal(scrolled.length, 2);

  // Opened after the thinking is over, a short text gets a short box.
  h.button('收起思考过程').props.onPress();
  h.render(thinking(1, false));
  h.button('展开思考过程').props.onPress();
  h.render(thinking(1, false));
  assert.equal(height(), undefined);

  for (const colors of [tokens.lightPalette, tokens.warmPalette, tokens.darkPalette]) {
    h.theme.colors = colors;
    h.render();
    assert.ok(h.text().length > 0);
  }
});

test('AgentModelEffortSheet switches effort tiers and profiles and forwards navigation', () => {
  const pickedProfiles = [];
  const pickedEfforts = [];
  let settingsOpened = 0;
  let closed = 0;

  const h = componentHarness(
    'components/AgentModelEffortSheet.tsx',
    'AgentModelEffortSheet',
    {
      visible: true,
      profilesState: {
        supported: true,
        activeProfileId: 'p1',
        thinkingEffort: 'medium',
        approvalMode: 'balanced',
        profiles: [
          {
            id: 'p1',
            name: 'OpenAI 推理',
            protocol: 'OPENAI_RESPONSES',
            baseUrl: 'https://api.openai.com/v1',
            model: 'gpt-5',
            thinkingEffort: 'medium',
            hasKey: true,
          },
          {
            id: 'p2',
            name: 'Claude 深度',
            protocol: 'ANTHROPIC',
            baseUrl: 'https://api.anthropic.com',
            model: 'claude-3-7-sonnet-20250219',
            thinkingEffort: 'high',
            hasKey: true,
          },
        ],
      },
      onSelectProfile: (id) => pickedProfiles.push(id),
      onSelectEffort: (effort) => pickedEfforts.push(effort),
      onOpenSettings: () => { settingsOpened += 1; },
      onClose: () => { closed += 1; },
    },
    {
      './MotionModal': {
        MotionModal: ({ visible, children }) => (visible ? { type: 'Modal', props: {}, children } : null),
      },
    },
  );

  assert.match(h.text(), /推理深度/);
  assert.match(h.text(), /OpenAI 推理/);
  assert.match(h.text(), /Claude 深度/);

  h.button('切换推理深度为 深度').props.onPress();
  h.button('切换到模型方案 Claude 深度').props.onPress();
  h.button('前往完整模型设置').props.onPress();
  h.button('关闭模型与推理选择').props.onPress();

  assert.deepEqual(pickedEfforts, ['high']);
  assert.deepEqual(pickedProfiles, ['p2']);
  assert.equal(settingsOpened, 1);
  assert.equal(closed, 1);
});

test('battery check trusts what was measured behind the lock screen, not the whitelist', () => {
  const battery = (phone) => buildHealthChecklist({ modelConfigured: true, phone: {
    supported: true, accessibilityEnabled: true, accessibilityConnected: true, overlayAllowed: true, screenLocked: false, notificationsEnabled: true, ...phone,
  } })[4];
  const listed = { ignoringBatteryOptimizations: true };
  // vivo freezes an app on the whitelist about twenty seconds after the lock.
  const unmeasured = battery({ ...listed, backgroundPower: { vivo: true, at: 0, stalledMs: 0 } });
  assert.equal(unmeasured.ok, false);
  assert.match(unmeasured.detail, /允许后台高耗电/);
  assert.equal(unmeasured.action, 'openBattery');
  const stalled = battery({ ...listed, backgroundPower: { vivo: true, at: 5, stalledMs: 200_000 } });
  assert.equal(stalled.ok, false);
  assert.match(stalled.detail, /停了约 3 分钟/);
  const elsewhere = battery({ ...listed, backgroundPower: { vivo: false, at: 5, stalledMs: 40_000 } });
  assert.equal(elsewhere.ok, false);
  assert.match(elsewhere.detail, /停了约 1 分钟。.*应用详情/);
  assert.equal(battery({ ...listed, backgroundPower: { vivo: true, at: 5, stalledMs: 0 } }).ok, true);
  assert.equal(battery({ ...listed, backgroundPower: { vivo: false, at: 0, stalledMs: 0 } }).ok, true);
  assert.equal(battery(listed).ok, true);
  assert.equal(battery({ backgroundPower: { vivo: false, at: 5, stalledMs: 0 } }).ok, false);
});

test('AgentHealthChecklistCard summarizes readiness count and fires per-item setting actions', () => {
  const actions = [];
  let refreshes = 0;
  const h = componentHarness('components/AgentHealthChecklistCard.tsx', 'AgentHealthChecklistCard', {
    modelConfigured: true,
    modelSummary: 'DeepSeek',
    phone: {
      supported: true,
      accessibilityEnabled: true,
      accessibilityConnected: true,
      overlayAllowed: false,
      screenLocked: false,
      notificationsEnabled: false,
      ignoringBatteryOptimizations: true,
    },
    onAction: (action) => actions.push(action),
    onRefresh: () => { refreshes += 1; },
  });

  assert.match(h.text(), /已就绪 3 \/ 5 项/);
  h.button('定时技能系统通知 去允许').props.onPress();
  h.button('刷新本机自检状态').props.onPress();
  assert.deepEqual(actions, ['openNotifications']);
  assert.equal(refreshes, 1);
});

test('Phase R4 cross-layer wiring and isolation invariants hold across Kotlin and RN', () => {
  const cloudModel = fs.readFileSync(
    new URL('../android/agent-core/src/main/kotlin/com/dshpocket/agent/core/CloudModel.kt', import.meta.url),
    'utf8',
  );
  assert.match(cloudModel, /reasoning_effort/);
  assert.match(cloudModel, /thinkingConfig/);
  assert.match(cloudModel, /thinkingBudget/);
  assert.match(cloudModel, /onThinking/);
  assert.match(cloudModel, /TokenUsage/);

  const policy = fs.readFileSync(
    new URL('../android/agent-core/src/main/kotlin/com/dshpocket/agent/core/ActionSafetyPolicy.kt', import.meta.url),
    'utf8',
  );
  assert.match(policy, /enum class ApprovalMode/);
  assert.match(policy, /BALANCED_LOCAL_TOOLS/);
  assert.match(policy, /approvalMode/);

  const settingsStore = fs.readFileSync(
    new URL('../android/app/src/main/java/com/dshpocket/agent/AgentSettingsStore.kt', import.meta.url),
    'utf8',
  );
  assert.match(settingsStore, /fun resolveProbeConfig\(/);
  assert.match(settingsStore, /savedEndpoint == null \|\| savedEndpoint != probeEndpoint/);
  assert.match(settingsStore, /fun listProfiles\(/);
  assert.match(settingsStore, /fun saveProfile\(/);
  assert.match(settingsStore, /fun setApprovalMode\(/);

  const receiver = fs.readFileSync(
    new URL('../android/app/src/main/java/com/dshpocket/agent/AgentReminderReceiver.kt', import.meta.url),
    'utf8',
  );
  assert.match(receiver, /EXTRA_SKILL_SLUG/);
  assert.match(receiver, /EXTRA_SKILL_PROMPT/);
  assert.match(receiver, /AgentScheduledTasks\.get\(context\)\.startWakeJob\(\)/);
  const reminderStore = fs.readFileSync(
    new URL('../android/app/src/main/java/com/dshpocket/agent/AgentReminderStore.kt', import.meta.url),
    'utf8',
  );
  assert.match(reminderStore, /TaskSchedule\.Daily\(/);

  const mainActivity = fs.readFileSync(
    new URL('../android/app/src/main/java/com/dshpocket/MainActivity.kt', import.meta.url),
    'utf8',
  );
  assert.match(mainActivity, /capturePendingSkillLaunch/);
  assert.match(mainActivity, /PhoneBridge\.notifyCapabilitiesChanged\("activity_resume"\)/);
  assert.match(mainActivity, /override fun onWindowFocusChanged\(hasFocus: Boolean\)/);
  assert.match(mainActivity, /PhoneBridge\.notifyCapabilitiesChanged\("window_focus"\)/);

  const a11yService = kotlinClass('OutpostAccessibilityService');
  assert.match(a11yService, /if \(instance != null\) return true/);
  assert.match(a11yService, /Settings\.Secure\.ENABLED_ACCESSIBILITY_SERVICES/);
  assert.match(a11yService, /fun diagnose\(/);
  assert.match(a11yService, /PhoneBridge\.notifyCapabilitiesChanged\("accessibility_connected"\)/);
  assert.match(a11yService, /PhoneBridge\.notifyCapabilitiesChanged\("accessibility_disconnected"\)/);

  const a11yMeta = fs.readFileSync(
    new URL('../android/app/src/main/res/xml/outpost_accessibility_service.xml', import.meta.url),
    'utf8',
  );
  assert.match(a11yMeta, /android:settingsActivity="com\.dshpocket\.SplashActivity"/);

  const manifest = fs.readFileSync(
    new URL('../android/app/src/main/AndroidManifest.xml', import.meta.url),
    'utf8',
  );
  assert.match(manifest, /android\.permission\.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS/);
  assert.match(manifest, /android:stopWithTask="false"/);

  const agentModule = kotlinClass('AgentModule');
  assert.match(agentModule, /fun listModelProfiles\(/);
  assert.match(agentModule, /fun scheduleSkillRoutine\(/);
  assert.match(agentModule, /fun consumePendingSkillLaunch\(/);
  assert.match(agentModule, /fun openNotificationSettings\(/);
  assert.match(agentModule, /fun openBatteryOptimizationSettings\(/);
  assert.match(agentModule, /ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS/);
  assert.match(agentModule, /CAPABILITIES_EVENT_NAME\s*=\s*"agentCapabilitiesChanged"/);

  const agentRuntime = kotlinClass('AgentRuntime');
  assert.match(agentRuntime, /phoneCapabilityPromptBlock/);
  assert.match(agentRuntime, /Accessibility screen-control service IS CONNECTED right now/);

  for (const rel of [
    '../src/screens/AgentWorkspaceToolsTab.tsx',
    '../src/screens/AgentSettingsScreen.tsx',
    '../src/screens/useAgentButlerIntake.ts',
    '../src/screens/AgentDemoScreen.tsx',
  ]) {
    const src = fs.readFileSync(new URL(rel, import.meta.url), 'utf8');
    assert.match(src, /subscribeLivePhoneCapabilities\(/, `${rel} must wire subscribeLivePhoneCapabilities`);
  }

  for (const rel of [
    '../src/components/AgentThinkingAccordion.tsx',
    '../src/components/AgentModelEffortSheet.tsx',
    '../src/components/AgentHealthChecklistCard.tsx',
    '../src/core/agentCapabilities.ts',
    '../src/screens/AgentButlerScreen.tsx',
    '../src/screens/AgentSettingsScreen.tsx',
    '../src/screens/AgentWorkspaceScreen.tsx',
    '../src/screens/AgentDemoScreen.tsx',
  ]) {
    const src = fs.readFileSync(new URL(rel, import.meta.url), 'utf8');
    assert.doesNotMatch(src, /useApp\(/, `${rel} must remain isolated from dsh AppContext`);
  }
});

test('subscribeLivePhoneCapabilities refreshes on mount, native push, focus/active return with follow-ups, and drops stale resolutions', async () => {
  const listeners = new Map();
  const appStateMock = {
    currentState: 'active',
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, new Set());
      listeners.get(type).add(fn);
      return {
        remove() {
          listeners.get(type)?.delete(fn);
        },
      };
    },
  };
  const { subscribeLivePhoneCapabilities } = loadSource('core/agentCapabilities.ts', {
    'react-native': {
      AppState: appStateMock,
      PermissionsAndroid: { request: async () => 'granted' },
      Platform: { OS: 'android', Version: 34 },
      NativeModules: {},
      NativeEventEmitter: class {
        addListener() {
          return { remove: () => undefined };
        }
      },
    },
  });

  const makeCap = (accessibilityConnected, battery = false) => ({
    supported: true,
    accessibilityEnabled: accessibilityConnected,
    accessibilityConnected,
    overlayAllowed: accessibilityConnected,
    screenLocked: false,
    notificationsEnabled: accessibilityConnected,
    ignoringBatteryOptimizations: battery,
  });

  let fetchCalls = 0;
  let resolveDeferred = null;
  let pushListener = null;
  const updates = [];
  const foregroundCalls = [];

  const unsubscribe = subscribeLivePhoneCapabilities({
    followUpDelaysMs: [15, 35],
    appState: appStateMock,
    client: {
      getPhoneCapabilities() {
        fetchCalls += 1;
        if (fetchCalls === 1) return Promise.resolve(makeCap(false));
        if (fetchCalls === 2) return Promise.resolve(makeCap(true, false));
        if (fetchCalls === 3) return Promise.resolve(makeCap(true, true));
        return new Promise((resolve) => {
          resolveDeferred = () => resolve(makeCap(false, false));
        });
      },
      subscribePhoneCapabilities(listener) {
        pushListener = listener;
        return () => {
          pushListener = null;
        };
      },
    },
    onForeground: () => foregroundCalls.push('fg'),
    onUpdate: (cap) => updates.push({ a11y: cap.accessibilityConnected, bat: cap.ignoringBatteryOptimizations }),
  });

  await new Promise((r) => setTimeout(r, 10));
  assert.equal(fetchCalls, 1);
  assert.deepEqual(updates, [{ a11y: false, bat: false }]);

  // Native push updates immediately.
  pushListener(makeCap(true, false));
  assert.deepEqual(updates, [
    { a11y: false, bat: false },
    { a11y: true, bat: false },
  ]);

  // Background transitions are ignored; returning to 'active' triggers immediate + follow-up polls.
  for (const fn of listeners.get('change')) fn('background');
  assert.equal(foregroundCalls.length, 0);
  for (const fn of listeners.get('change')) fn('active');
  assert.equal(foregroundCalls.length, 1);
  await new Promise((r) => setTimeout(r, 60));
  assert.ok(fetchCalls >= 3);
  assert.deepEqual(updates[updates.length - 1], { a11y: true, bat: true });

  // Focus event triggers a foreground refresh whose in-flight resolution is dropped after unsubscribe.
  for (const fn of listeners.get('focus')) fn();
  assert.equal(foregroundCalls.length, 2);
  const countBeforeUnsub = updates.length;
  unsubscribe();
  assert.equal(pushListener, null);
  assert.equal(listeners.get('change').size, 0);
  assert.equal(listeners.get('focus').size, 0);

  resolveDeferred?.();
  await new Promise((r) => setTimeout(r, 50));
  assert.equal(updates.length, countBeforeUnsub, 'Late async result or cancelled follow-up must not fire after unsubscribe');
});
