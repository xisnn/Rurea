/**
 * Rurea C1 流式 UX 回归测试（归入 test:agentChain）：
 *
 * 覆盖：
 *   1. 纯逻辑（src/core/agentStream.ts）：自适应轮询节拍、平滑打字机推进（含 emoji 代理对安全与
 *      reduceMotion 零动效直出）、native agentStream 事件合并防回退/防串 run、零闪烁收尾视图模型；
 *   2. UI 组件（src/components/AgentStreamingBubble.tsx）：增量文本 + 光标渲染、可中断「停止」按钮、
 *      stopping / settling 状态边界；
 *   3. 跨层接线校验：CloudModel 4/4 协议全走 transport.stream、AgentRuntime 按步重置 liveText 与
 *      在途中断归因、AgentModule 节流推送与 invalidate 清理、AgentButlerScreen 完整接入流式 UX。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { componentHarness, loadSource } from './support/component-harness.mjs';
import { hookHarness } from './support/hook-harness.mjs';
import { kotlinClass, kotlinFunction } from './support/kotlin-class.mjs';

const agentStream = loadSource('core/agentStream.ts');
const {
  STREAM_POLL_MS,
  advanceRevealedLength,
  applyStreamEvent,
  resolveStreamingBubble,
  safeSlice,
} = agentStream;

function makeSnapshot(overrides = {}) {
  return {
    supported: true,
    ok: true,
    runId: 'run-1',
    phase: 'running',
    step: 1,
    paused: false,
    backgroundLost: false,
    streamText: null,
    backgroundDisplayId: null,
    events: [],
    text: null,
    error: null,
    output: null,
    pendingApproval: null,
    pendingHandoff: null,
    queue: [],
    recovery: null,
    ...overrides,
  };
}

const {
  agentScreenPollIntervals,
  nextReminderTickMs,
  reconcileAgentThread,
  sameBackgroundStatus,
  startAgentScreenPoll,
} = loadSource('core/agentScreenRefresh.ts');

test('foreground polling chooses slower idle cadences and never overlaps its reads', async (t) => {
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const idle = agentScreenPollIntervals('idle', false, null, false);
  const active = agentScreenPollIntervals('running', false, null, false);
  assert.ok(idle.snapshotMs >= 5 * active.snapshotMs);
  assert.ok(idle.backgroundMs >= 5 * active.backgroundMs);
  assert.equal(agentScreenPollIntervals('completed', true, null, false).backgroundMs, active.backgroundMs);
  for (const state of ['binding', 'retrying']) {
    assert.equal(agentScreenPollIntervals('idle', false, { state }, false).backgroundMs, active.backgroundMs);
  }
  assert.equal(agentScreenPollIntervals('idle', false, null, true).backgroundMs, active.backgroundMs);

  let foreground = true;
  let reads = 0;
  let finishRead;
  const stop = startAgentScreenPoll(() => new Promise((resolve) => {
    reads += 1;
    finishRead = resolve;
  }), active.snapshotMs, () => foreground);
  t.mock.timers.tick(active.snapshotMs);
  t.mock.timers.tick(active.snapshotMs * 3);
  assert.equal(reads, 1);
  finishRead();
  await new Promise(setImmediate);
  t.mock.timers.tick(active.snapshotMs);
  assert.equal(reads, 2);
  foreground = false;
  finishRead();
  await new Promise(setImmediate);
  t.mock.timers.tick(idle.snapshotMs);
  assert.equal(reads, 2);
  stop();

  foreground = true;
  const stopOnLeave = startAgentScreenPoll(async () => { reads += 1; }, idle.snapshotMs, () => foreground);
  stopOnLeave();
  t.mock.timers.tick(idle.snapshotMs);
  assert.equal(reads, 2);

  const stopOnBackground = startAgentScreenPoll(async () => { reads += 1; }, idle.snapshotMs, () => foreground);
  foreground = false;
  t.mock.timers.tick(idle.snapshotMs);
  assert.equal(reads, 2);
  stopOnBackground();
});

test('thread refresh retains identical rows and detects same-length edits and attachment changes', () => {
  const attachment = { id: 'att-1', uri: 'file:///a', workspacePath: 'uploads/a' };
  const previous = [
    { role: 'user', text: 'question', at: 1, attachments: [attachment] },
    { role: 'assistant', text: 'answer', at: 2 },
  ];
  const cloneThreadFixture = (messages) => JSON.parse(JSON.stringify(messages));
  const next = cloneThreadFixture(previous);
  next[1].attachments = [];
  assert.equal(reconcileAgentThread(previous, next), previous);

  next[0].attachments[0].workspacePath = 'uploads/b';
  const changed = reconcileAgentThread(previous, next);
  assert.notEqual(changed, previous);
  assert.equal(changed[0], next[0]);
  assert.equal(changed[1], previous[1]);

  const appended = reconcileAgentThread(changed, [...cloneThreadFixture(next), { role: 'user', text: 'next', at: 3 }]);
  assert.equal(appended.length, 3);
  assert.equal(appended[0], next[0]);
  assert.equal(appended[1], previous[1]);
  const edited = reconcileAgentThread(changed, [next[0], { ...next[1], text: 'edited' }]);
  assert.equal(edited[1].text, 'edited');
  assert.deepEqual(Array.from(reconcileAgentThread(changed, [])), []);

  assert.equal(sameBackgroundStatus(null, { state: 'idle' }), false);
  const status = { state: 'running', connected: true, frameAvailable: false, displayId: 2 };
  assert.equal(sameBackgroundStatus(status, { ...status }), true);
  assert.equal(sameBackgroundStatus(status, { ...status, frameAvailable: true }), false);
  assert.equal(sameBackgroundStatus(status, { ...status, discovering: false }), false);
});

test('reminder clock only wakes at the next displayed countdown change', () => {
  const now = 100_000;
  const reminder = (remaining, status = 'scheduled') => ({ triggerAt: now + remaining, status });
  assert.equal(nextReminderTickMs([], now), null);
  assert.equal(nextReminderTickMs([reminder(0), reminder(500, 'fired'), reminder(900, 'cancelled')], now), null);
  assert.equal(nextReminderTickMs([reminder(7_200_000)], now), 1_000);
  assert.equal(nextReminderTickMs([reminder(7_199_000)], now), 60_000);
  assert.equal(nextReminderTickMs([reminder(3_600_100)], now), 1_100);
  assert.equal(nextReminderTickMs([reminder(3_600_100), reminder(2_025)], now), 25);
  assert.equal(nextReminderTickMs([reminder(250)], now), 250);
});

test('chat refresh follows native thread commits and live state is scoped outside memoized history', () => {
  const screen = [
    '../src/screens/AgentButlerScreen.tsx',
    '../src/screens/useAgentButlerIntake.ts',
    '../src/screens/useAgentButlerScroll.ts',
    '../src/core/agentStore.ts',
  ].map((rel) => fs.readFileSync(new URL(rel, import.meta.url), 'utf8')).join('\n');
  const streaming = fs.readFileSync(new URL('../src/components/AgentStreamingReply.tsx', import.meta.url), 'utf8');
  const approval = fs.readFileSync(new URL('../src/components/AgentApprovalPrompt.tsx', import.meta.url), 'utf8');
  const history = fs.readFileSync(new URL('../src/components/AgentThreadMessageRow.tsx', import.meta.url), 'utf8');
  assert.match(screen, /if \(!visible\) return;[\s\S]*subscribeStream/);
  assert.match(screen, /if \(event\.threadChanged\) \{\s*void refreshThread\(\)/);
  assert.match(screen, /useButlerPolling\(/);
  assert.match(screen, /startAgentScreenPoll\(/);
  assert.doesNotMatch(screen, /setInterval|setRevealedLen|setApprovalNow/);
  assert.doesNotMatch(screen, /onSaveToMemory=/);
  assert.match(screen, /onContentSizeChange[\s\S]{0,160}nearBottomRef\.current[\s\S]{0,60}scrollToLatest\(false\)/);
  assert.match(screen, /const scrollToLatest = useCallback\(\(animated: boolean\) => \{[\s\S]{0,200}scrollRef\.current\?\.scrollToEnd\(\{ animated \}\)/);
  for (const component of ['AgentThreadHistory', 'AgentUserBubble', 'AgentAssistantBubble']) {
    assert.match(history, new RegExp(`export const ${component} = React\\.memo\\(function ${component}\\(`));
  }
  // The history row renders a plain static <Image> (brand-aware source), never the animated avatar.
  assert.match(history, /<Image source=\{avatar\.small\}/);
  assert.match(history, /const avatar = useBrandAvatar\(\)/);
  assert.doesNotMatch(history, /<RureaLiveAvatar/);
  assert.match(streaming, /setRevealedLen[\s\S]*onAdvance\(\)/);
  assert.match(approval, /setApprovalNow[\s\S]*approvalRemainingMs\(pending, now\)/);

  const runtime = kotlinClass('AgentRuntime');
  for (const role of ['user', 'assistant']) {
    assert.match(runtime, new RegExp(`thread\\.appendToSession\\(targetSessionId, "${role}"[^\\n]*\\)\\s*emitThreadChanged\\(\\)`));
  }
  const module = kotlinClass('AgentModule');
  assert.match(module, /if \(update\.threadChanged\) put\("threadChanged", true\)/);
  const workspace = [
    '../src/screens/AgentWorkspaceScreen.tsx',
    '../src/screens/AgentWorkspaceRemindersTab.tsx',
  ].map((rel) => fs.readFileSync(new URL(rel, import.meta.url), 'utf8')).join('\n');
  assert.match(workspace, /remindersVisible = active && foreground && tab === 'reminders'/);
  assert.match(workspace, /<AgentScheduledTasksPanel visible=\{visible\}/);
  const schedules = fs.readFileSync(new URL('../src/components/AgentScheduledTasksPanel.tsx', import.meta.url), 'utf8');
  assert.match(schedules, /if \(!visible\) return;[\s\S]*clearTimeout\(timer\)/);
});

test('snapshot polling is a slow fallback while pushes carry the live state', () => {
  assert.ok(STREAM_POLL_MS >= 1_000, 'pushes deliver text and state; polling must not run several times a second');
  for (const phase of ['queued', 'preparing', 'running', 'waiting_user', 'waiting_phone_seat', 'stopping']) {
    assert.equal(agentScreenPollIntervals(phase, false, null, false).snapshotMs, STREAM_POLL_MS);
  }
  assert.equal(agentScreenPollIntervals('completed', true, null, false).snapshotMs, STREAM_POLL_MS, 'queued work keeps polling');
  assert.ok(agentScreenPollIntervals('idle', false, null, false).snapshotMs > STREAM_POLL_MS);
});

test('the chat screen re-reads the snapshot as soon as pushed state needs it', async () => {
  const calls = { refresh: 0, refreshThread: 0, refreshSessions: 0 };
  const count = (name) => async () => { calls[name] += 1; };
  const noop = async () => undefined;
  let push;
  let snapshot = makeSnapshot({ threadId: 'main' });
  // 与推送无关的依赖一律给空实现：subscribe* 返回退订函数，其余返回空的异步结果。
  const stub = (extra = {}) => new Proxy(extra, {
    get: (target, key) => target[key] ?? (String(key).startsWith('subscribe') ? () => () => {} : noop),
  });
  const h = hookHarness((react) => loadSource('screens/useAgentButlerIntake.ts', {
    react: { ...react, useCallback: (fn, deps) => react.useMemo(() => fn, deps) },
    'react-native': {
      AppState: { currentState: 'active', addEventListener: () => ({ remove() {} }) },
      DeviceEventEmitter: { addListener: () => ({ remove() {} }) },
      PermissionsAndroid: {}, Platform: { OS: 'android', Version: 35 },
    },
    '../core/agentStream': agentStream,
    '../core/agent': { agentClient: stub({ subscribeStream: (listener) => { push = listener; return () => {}; } }) },
    '../core/agentCapabilities': stub(), '../core/agentStore': stub(), '../core/agentSkills': stub(),
    '../core/miniApps': stub({ miniApps: stub() }), '../core/capsuleDraft': stub(), '../core/draftStore': stub(),
    '../core/onboarding': stub({ initialOnboardingState: () => ({}), wizardResume: () => 'done', phoneOperationReady: () => false, modelConnectionReady: () => false }),
    '../core/rureaR21': { rureaR21: stub() }, '../core/shareIntake': stub(), '../core/voiceHold': stub(),
  }).useAgentButlerIntake, {
    active: true, visible: true, foreground: true, reduceMotion: true, maxDraft: 1_000, maxStagedAttachments: 4,
    draft: '', stagedAttachments: [], snapshot, settings: null, modelConnection: null, connectionLoaded: false,
    phone: null, background: null, overlayAttention: false,
    liveComposerRef: { current: { text: '', files: [] } }, selectedThreadRef: { current: 'main' }, autoStartRef: { current: false },
    scrollRef: { current: null }, attentionCardYRef: { current: { approval: 0, handoff: 0 } }, nav: { push() {}, popToRoot() {} },
    setSnapshot: (next) => { snapshot = typeof next === 'function' ? next(snapshot) : next; },
    ...Object.fromEntries(['setForeground', 'setDraft', 'setStagedAttachments', 'patchUi', 'bumpComposerFocus', 'setFollowing',
      'persistCurrentDraft', 'acceptStaged', 'showSession', 'handleDraftChange', 'voiceResult', 'reportError', 'showDialog',
      'refreshSettings', 'refreshStorage', 'refreshPhone', 'refreshBackground', 'checkPendingSkillLaunch', 'ensureAutoStart'].map((name) => [name, noop])),
    refresh: count('refresh'), refreshThread: count('refreshThread'), refreshSessions: count('refreshSessions'),
  });
  await new Promise(setImmediate);
  const event = (extra) => ({ threadId: 'main', runId: 'run-1', phase: 'running', step: 1, streamText: null, ...extra });
  const reads = (extra) => {
    Object.keys(calls).forEach((name) => { calls[name] = 0; });
    push(event(extra));
    return { ...calls };
  };

  assert.deepEqual(reads({ streamText: '你好' }), { refresh: 0, refreshThread: 0, refreshSessions: 0 }, 'text deltas are merged, not re-read');
  assert.equal(snapshot.streamText, '你好');
  assert.equal(reads({ phase: 'waiting_user', stateChanged: true }).refresh, 1, 'an approval or handoff shows without waiting for a poll');
  assert.equal(reads({ stateChanged: true }).refresh, 1, 'a finished tool step shows without waiting for a poll');
  assert.deepEqual(reads({ threadChanged: true }), { refresh: 1, refreshThread: 1, refreshSessions: 1 });
  assert.equal(reads({ phase: 'completed' }).refresh, 1);
  assert.equal(reads({ threadId: 'other', stateChanged: true }).refresh, 0, 'another conversation does not reload this one');
  h.unmount();
});

// AgentRuntime 依赖 Android 框架，JVM 单测跑不了；这里只守住"先推送、再等待"的顺序。
test('native pushes approval and handoff state before it starts waiting for the user', () => {
  const runtime = kotlinClass('AgentRuntime');
  const body = (name) => kotlinFunction(runtime, name);
  for (const [name, state] of [['awaitApproval', 'pending = request'], ['awaitHandoff', 'pendingHandoff = reason']]) {
    const code = body(name);
    const set = code.indexOf(state), pushed = code.indexOf('emitStateChanged()'), wait = code.indexOf('while (');
    assert.ok(set >= 0 && set < pushed && pushed < wait, `${name} must push between setting the state and waiting`);
  }
  assert.match(body('appendEvent'), /emitStateChanged\(\)/, 'tool steps are pushed');
});

test('advanceRevealedLength paces typewriter smoothly, catches up on bursts, and honors reduceMotion', () => {
  assert.equal(advanceRevealedLength(0, 0, false), 0);
  assert.equal(advanceRevealedLength(5, 0, false), 0);
  assert.equal(advanceRevealedLength(0, 5, false), 2);
  assert.equal(advanceRevealedLength(2, 5, false), 4);
  assert.equal(advanceRevealedLength(4, 5, false), 5);

  // Medium buffer advances steadily (4 chars/tick).
  assert.equal(advanceRevealedLength(0, 20, false), 4);
  // Large burst catches up smoothly (~1/6 backlog).
  assert.equal(advanceRevealedLength(0, 120, false), 20);
  // Clamps immediately if text shrinks on step switch.
  assert.equal(advanceRevealedLength(30, 8, false), 8);
  // Accessibility: reduceMotion jumps straight to full text.
  assert.equal(advanceRevealedLength(0, 120, true), 120);
});

test('safeSlice never splits UTF-16 surrogate pairs (emoji safety)', () => {
  const text = 'A🎉B🚀';
  // 'A' is index 0; '🎉' occupies UTF-16 indices 1 and 2.
  assert.equal(safeSlice(text, 0), '');
  assert.equal(safeSlice(text, 1), 'A');
  assert.equal(safeSlice(text, 2), 'A🎉');
  assert.equal(safeSlice(text, 3), 'A🎉');
  assert.equal(safeSlice(text, 4), 'A🎉B');
  assert.equal(safeSlice(text, 5), 'A🎉B🚀');
  assert.equal(safeSlice(text, 99), text);
});

test('applyStreamEvent updates streamText immediately and blocks stale/regressing events', () => {
  assert.equal(
    applyStreamEvent(null, { runId: 'run-1', phase: 'running', step: 1, streamText: 'hi' }),
    null,
  );

  const running = makeSnapshot({ runId: 'run-1', phase: 'running', step: 1, streamText: 'Hel' });
  const updated = applyStreamEvent(running, {
    runId: 'run-1',
    phase: 'running',
    step: 1,
    streamText: 'Hello world',
  });
  assert.equal(updated.streamText, 'Hello world');
  assert.equal(updated.phase, 'running');

  // Stale event from another run is ignored while current run is still active.
  const ignoredOther = applyStreamEvent(updated, {
    runId: 'run-old',
    phase: 'running',
    step: 1,
    streamText: 'stale',
  });
  assert.equal(ignoredOther, updated);

  // Terminal phase for the same run must never regress back to running.
  const completed = makeSnapshot({ runId: 'run-1', phase: 'completed', step: 2, text: 'Done' });
  const noRegress = applyStreamEvent(completed, {
    runId: 'run-1',
    phase: 'running',
    step: 2,
    streamText: 'late delta',
  });
  assert.equal(noRegress, completed);

  // A new run can replace a terminal snapshot.
  const nextRun = applyStreamEvent(completed, {
    runId: 'run-2',
    phase: 'running',
    step: 1,
    streamText: 'New',
  });
  assert.equal(nextRun.runId, 'run-2');
  assert.equal(nextRun.streamText, 'New');
  assert.equal(nextRun.step, 1);

  // Waiting for approval keeps waiting_user while non-terminal events arrive.
  const waiting = makeSnapshot({
    runId: 'run-1',
    phase: 'waiting_user',
    pendingApproval: {
      callId: 'c1',
      toolName: 'workspace_write',
      digest: 'abc',
      reason: 'write',
      arguments: {},
      risk: 'write',
      backgroundLost: false,
    },
  });
  const stillWaiting = applyStreamEvent(waiting, {
    runId: 'run-1',
    phase: 'running',
    step: 1,
    streamText: null,
  });
  assert.equal(stillWaiting.phase, 'waiting_user');
});

test('resolveStreamingBubble models working, streaming, stopping, settling, and hidden states', () => {
  // Working before first token arrives.
  const working = resolveStreamingBubble({
    snapshot: makeSnapshot({ phase: 'running', step: 1, streamText: null }),
    thread: [],
    backgroundPermissionMissing: false,
  });
  assert.equal(working.visible, true);
  assert.equal(working.mode, 'working');
  assert.equal(working.showCursor, false);
  assert.equal(working.canStop, true);

  // Actively streaming tokens.
  const streaming = resolveStreamingBubble({
    snapshot: makeSnapshot({ phase: 'running', step: 2, streamText: '正在输出', backgroundDisplayId: 7 }),
    thread: [],
    backgroundPermissionMissing: false,
  });
  assert.equal(streaming.visible, true);
  assert.equal(streaming.mode, 'streaming');
  assert.equal(streaming.targetText, '正在输出');
  assert.equal(streaming.showCursor, true);
  assert.equal(streaming.canStop, true);
  assert.match(streaming.statusLabel, /正在生成/);
  assert.match(streaming.statusLabel, /第 2 步/);
  assert.match(streaming.statusLabel, /后台屏/);

  // Stopping preserves partial text without cursor or stop button.
  const stopping = resolveStreamingBubble({
    snapshot: makeSnapshot({ phase: 'stopping', step: 2, streamText: '半截回答' }),
    thread: [],
    backgroundPermissionMissing: false,
  });
  assert.equal(stopping.visible, true);
  assert.equal(stopping.mode, 'stopping');
  assert.equal(stopping.targetText, '半截回答');
  assert.equal(stopping.showCursor, false);
  assert.equal(stopping.canStop, false);

  // Completed before thread refresh: settling holds text to prevent flicker.
  const settling = resolveStreamingBubble({
    snapshot: makeSnapshot({ phase: 'completed', text: '最终答复' }),
    thread: [{ role: 'user', text: '你好', at: 1 }],
    backgroundPermissionMissing: false,
  });
  assert.equal(settling.visible, true);
  assert.equal(settling.mode, 'settling');
  assert.equal(settling.targetText, '最终答复');
  assert.equal(settling.showCursor, false);
  assert.equal(settling.canStop, false);

  // Once thread catches up, bubble hides to avoid duplicate text.
  const synced = resolveStreamingBubble({
    snapshot: makeSnapshot({ phase: 'completed', text: '最终答复' }),
    thread: [
      { role: 'user', text: '你好', at: 1 },
      { role: 'assistant', text: '最终答复', at: 2 },
    ],
    backgroundPermissionMissing: false,
  });
  assert.equal(synced.visible, false);
  assert.equal(synced.mode, 'hidden');

  // Hidden when approval card is active.
  const withApproval = resolveStreamingBubble({
    snapshot: makeSnapshot({
      phase: 'waiting_user',
      streamText: '准备写入',
      pendingApproval: {
        callId: 'c1',
        toolName: 'workspace_write',
        digest: 'abc',
        reason: 'write',
        arguments: {},
        risk: 'write',
        backgroundLost: false,
      },
    }),
    thread: [],
    backgroundPermissionMissing: false,
  });
  assert.equal(withApproval.visible, false);
});

test('AgentStreamingBubble renders incremental text, cursor, and interruptible stop action', () => {
  let stopCalls = 0;
  const h = componentHarness('components/AgentStreamingBubble.tsx', 'AgentStreamingBubble', {
    mode: 'streaming',
    statusLabel: '正在生成 · 第 1 步',
    text: '你好，世界',
    showCursor: true,
    canStop: true,
    stopDisabled: false,
    reduceMotion: true,
    onStop: () => { stopCalls += 1; },
  });

  const text = h.text();
  assert.match(text, /正在生成 · 第 1 步/);
  assert.match(text, /你好，世界/);
  assert.match(text, /▍/);

  const stopBtn = h.button('停止当前回答');
  assert.ok(stopBtn, 'expected interruptible stop button');
  assert.equal(stopBtn.props.disabled, false);
  stopBtn.props.onPress();
  assert.equal(stopCalls, 1);

  // Stopping mode hides stop button and cursor while preserving partial text.
  h.render({
    mode: 'stopping',
    statusLabel: '正在中断…',
    text: '半截文本',
    showCursor: false,
    canStop: false,
  });
  assert.equal(h.button('停止当前回答'), undefined);
  assert.match(h.text(), /正在中断…/);
  assert.match(h.text(), /半截文本/);
  assert.doesNotMatch(h.text(), /▍/);

  // Settling mode renders clean assistant bubble without spinner or cursor.
  h.render({
    mode: 'settling',
    statusLabel: 'Rurea',
    text: '最终结果',
    showCursor: false,
    canStop: false,
  });
  assert.equal(h.nodes().some((n) => n.type === 'ActivityIndicator'), false);
  assert.match(h.text(), /Rurea/);
  assert.match(h.text(), /最终结果/);
});

test('end-to-end streaming wiring spans CloudModel (4/4 protocols), AgentRuntime, AgentModule, and AgentButlerScreen', () => {
  const cloudModel = fs.readFileSync(
    new URL('../android/agent-core/src/main/kotlin/com/dshpocket/agent/core/CloudModel.kt', import.meta.url),
    'utf8',
  );
  for (const [method, next, stream] of [
    ['openAiCompatible', 'openAiResponses', 'streamCompatible("/chat/completions"'],
    ['openAiResponses', 'anthropic', 'streamCompatible("/responses"'],
    ['anthropic', 'gemini', 'val response = stream('],
    ['gemini', 'streamCompatible', 'val response = stream('],
    ['streamCompatible', 'bearerHeaders', 'val response = stream(request)'],
  ]) {
    const start = cloudModel.indexOf('private fun WireCall.' + method + '(');
    const end = cloudModel.indexOf('private fun ' + (next === 'bearerHeaders' ? '' : 'WireCall.') + next + '(');
    assert.ok(start >= 0 && end > start);
    const adapter = cloudModel.slice(start, end);
    assert.ok(adapter.includes(stream), method + ' streams through ' + stream);
  }
  assert.match(cloudModel, /fun stream\(request: HttpRequest[\s\S]*?return transport\.stream\(request, onEvent\)/);
  assert.match(cloudModel, /responsesTextDelta\(event\)/);

  const runtime = kotlinClass('AgentRuntime');
  assert.match(runtime, /override fun onStepStarted\(step: Int\)/);
  assert.match(runtime, /fun setStreamListener\(/);
  assert.match(runtime, /abortedInFlight/);

  const moduleSrc = kotlinClass('AgentModule');
  assert.match(moduleSrc, /STREAM_EVENT_NAME = "agentStream"/);
  assert.match(moduleSrc, /detachStreamListener\(\)/);

  const screenSrc = [
    '../src/screens/AgentButlerScreen.tsx',
    '../src/screens/useAgentButlerIntake.ts',
    '../src/screens/useAgentButlerScroll.ts',
  ].map((rel) => fs.readFileSync(new URL(rel, import.meta.url), 'utf8')).join('\n');
  const streamingSrc = fs.readFileSync(new URL('../src/components/AgentStreamingReply.tsx', import.meta.url), 'utf8');
  assert.match(screenSrc, /agentClient\.subscribeStream\(/);
  assert.match(streamingSrc, /<AgentStreamingBubble\b/);
  assert.match(screenSrc, /resolveStreamingBubble\(/);
  assert.match(screenSrc, /distanceFromBottom\(/);
});


test('a saved reply is never shown a second time, however its text was cleaned up', () => {
  // The store trims and redacts replies and may add a progress summary, so the texts can differ.
  const live = '\n\n电话 13800000000，已经发好了。\n';
  const view = (thread, text = live) => resolveStreamingBubble({
    snapshot: makeSnapshot({ runId: 'run-1', phase: 'completed', text }), thread, backgroundPermissionMissing: false,
  }).mode;
  const reply = (over) => ({ role: 'assistant', at: 2, runId: 'run-1', text: '电话 [已隐藏]，已经发好了。\n\n已完成 3/3 项', ...over });
  assert.equal(view([]), 'settling', 'the live copy bridges the moment until the reply is saved');
  assert.equal(view([reply()]), 'hidden');
  assert.equal(view([reply({ text: live.trim() })]), 'hidden');
  assert.equal(view([reply({ runId: 'run-0' })]), 'settling', 'an older reply does not stand in for the new one');
  // What was said before an interruption is saved without a run id: the final reply is still missing.
  assert.equal(view([reply({ runId: undefined, text: '说到一半\n（被插话打断）' })]), 'settling');
  assert.equal(view([reply({ runId: undefined, text: live.trim() })]), 'hidden');
});

test('at the end of a run the reply is on screen all the time, and only once', () => {
  const said = '第一条，第二条，第三条。';
  const question = { role: 'user', at: 1, text: '整理一下' };
  const saved = { role: 'assistant', at: 2, runId: 'run-1', text: said };
  let snapshot = makeSnapshot({ runId: 'run-1', phase: 'running', streamText: said, text: null });
  const event = (over) => ({ threadId: snapshot.threadId, runId: 'run-1', phase: 'running', step: 5, streamText: null, ...over });
  const orders = {
    // The native side clears the live text, saves the reply, says the run is over; both reads answer when they like.
    'the reply is read first': ['clear', 'thread', 'over', 'snapshot'],
    'the reply is read last': ['clear', 'over', 'snapshot', 'thread'],
    'the final text comes before the reply': ['clear', 'over', 'thread', 'snapshot'],
  };
  const start = snapshot;
  for (const [name, order] of Object.entries(orders)) {
    snapshot = start;
    let thread = [question], held = said;
    for (const what of order) {
      if (what === 'clear') snapshot = applyStreamEvent(snapshot, event());
      if (what === 'over') snapshot = applyStreamEvent(snapshot, event({ phase: 'completed' }));
      if (what === 'snapshot') snapshot = { ...snapshot, phase: 'completed', text: said };
      if (what === 'thread') thread = [question, saved];
      const bubble = resolveStreamingBubble({ snapshot, thread, backgroundPermissionMissing: false });
      if (bubble.targetText) held = bubble.targetText;
      const copies = Number(bubble.visible && held === said) + Number(thread.includes(saved));
      assert.equal(copies, 1, `${name}: after "${what}"`);
    }
  }
});

test('what was said last stays on screen until the next words come', async () => {
  const bubble = (mode, targetText) => ({ visible: true, mode, statusLabel: '执行中', targetText, showCursor: mode === 'streaming', canStop: true });
  const props = (mode, text) => ({
    bubble: bubble(mode, text), latestEventSummary: null, active: true, stopDisabled: false, reduceMotion: false, onStop() {}, onAdvance() {},
  });
  const h = componentHarness('components/AgentStreamingReply.tsx', 'AgentStreamingReply', props('working', ''), {
    './AgentStreamingBubble': { AgentStreamingBubble: 'AgentStreamingBubble' },
    'react-native': { AppState: { currentState: 'active' } },
  });
  // Everything someone gets to see until the text on screen no longer changes.
  const watch = async (mode, text) => {
    const frames = [];
    for (let still = 0; still < 3;) {
      h.render(props(mode, text));
      const cleanups = h.effects.map((run) => run());
      await new Promise((resolve) => setTimeout(resolve, 30));
      cleanups.forEach((cleanup) => cleanup?.());
      const shown = h.nodes().find((node) => node.type === 'AgentStreamingBubble').props.text;
      still = shown === frames.at(-1) ? still + 1 : 0;
      if (!still) frames.push(shown);
    }
    return frames;
  };
  const [first, second] = ['我先看看页面。', '找到了，正在打开。'];
  assert.deepEqual(await watch('working', ''), [''], 'nothing said yet');
  assert.equal((await watch('streaming', first)).at(-1), first);
  // The next step begins: the native side clears the text while the model thinks.
  assert.deepEqual(await watch('working', ''), [first]);
  const typed = await watch('streaming', second);
  assert.ok(typed.length > 2 && typed.every((shown) => shown && second.startsWith(shown)), 'typed without an empty frame');
  assert.equal(typed.at(-1), second);
  assert.deepEqual(await watch('settling', ''), [second], 'the run is over, its final text is not here yet');
  assert.deepEqual(await watch('stopping', ''), [''], 'a stopped reply shows only what it really has');

  // A message sent in between is saved together with what was said before it: a new bubble, or it would be there twice.
  const screen = fs.readFileSync(new URL('../src/screens/AgentButlerScreen.tsx', import.meta.url), 'utf8');
  assert.match(screen, /const streamScope = `\$\{snapshot\?\.runId \?\? ''\}:\$\{userMessageCount\}`/);
  const feed = fs.readFileSync(new URL('../src/screens/AgentButlerFeed.tsx', import.meta.url), 'utf8');
  assert.match(feed, /<AgentStreamingReply\s+key=\{streamScope\}/);
});

// Seen on the K70: an answer was there, was gone at once, and came back after some more steps. Left as it was it would be
// taken for the final word, so it stays where it is, faded, and the line above says that it is being checked.
test('an answer that is being checked stays in place, faded, until other words come', async () => {
  const bubble = (mode, targetText, rejected) => ({ visible: true, mode, statusLabel: '执行中 · 第 9 步', targetText, showCursor: mode === 'streaming', canStop: true, rejected });
  const props = (...state) => ({
    bubble: bubble(...state), latestEventSummary: '读取网页', active: true, stopDisabled: false, reduceMotion: false, settledLabel: 'Rurea', onStop() {}, onAdvance() {},
  });
  const start = async () => {
    const made = componentHarness('components/AgentStreamingReply.tsx', 'AgentStreamingReply', props('working', '', 0), {
      './AgentStreamingBubble': { AgentStreamingBubble: 'AgentStreamingBubble' },
      'react-native': { AppState: { currentState: 'active' } },
    });
    await watch(made, 'working', '', 0);
    return made;
  };
  const watch = async (h, ...state) => {
    const frames = [];
    for (let still = 0; still < 3;) {
      h.render(props(...state));
      const cleanups = h.effects.map((run) => run());
      await new Promise((resolve) => setTimeout(resolve, 30));
      cleanups.forEach((cleanup) => cleanup?.());
      const shown = h.nodes().find((node) => node.type === 'AgentStreamingBubble')?.props;
      const frame = shown ? { text: shown.text, checking: shown.checking, label: shown.statusLabel, cursor: shown.showCursor } : null;
      still = JSON.stringify(frame) === JSON.stringify(frames.at(-1)) ? still + 1 : 0;
      if (!still) frames.push(frame);
    }
    return frames;
  };
  const claim = '绣球一束 68 元。页面上没有别的按钮。', label = '下面这段还在核对，可能会改';
  const waiting = { text: claim, checking: true, label, cursor: false };

  const h = await start();
  assert.equal((await watch(h, 'streaming', claim, 0)).at(-1).text, claim);
  assert.deepEqual(await watch(h, 'working', '', 1), [waiting], 'the same words in the same place');
  assert.deepEqual(await watch(h, 'working', '', 1), [waiting], 'also through the next steps');
  const other = '绣球一束 68 元。我只看了这一页。';
  const typed = await watch(h, 'streaming', other, 1);
  assert.ok(typed.every((frame) => !frame.checking && other.startsWith(frame.text)), 'other words take over');
  assert.equal(typed.at(-1).text, other);
  assert.deepEqual((await watch(h, 'working', '', 1)).map((frame) => [frame.text, frame.checking]), [[other, false]], 'an ordinary step fades nothing');

  // Sent again unchanged: it does not shrink to one letter to be typed a second time.
  const again = await start();
  await watch(again, 'streaming', claim, 0);
  await watch(again, 'working', '', 1);
  for (const part of [claim.slice(0, 1), claim.slice(0, 9), claim]) assert.deepEqual(await watch(again, 'streaming', part, 1), [waiting], part);
  const longer = `${claim}这页我读到底了。`;
  const grown = await watch(again, 'streaming', longer, 1);
  assert.ok(grown.every((frame) => frame.text.startsWith(claim) && !frame.checking), 'goes on from where it stood');
  assert.equal(grown.at(-1).text, longer);

  // Over or stopped: what was not confirmed is not left behind as an answer.
  for (const mode of ['settling', 'stopping']) {
    const end = await start();
    await watch(end, 'streaming', claim, 0);
    await watch(end, 'working', '', 1);
    assert.ok(!(await watch(end, mode, '', 1)).at(-1)?.text, mode);
  }
  const bubbleSource = fs.readFileSync(new URL('../src/components/AgentStreamingBubble.tsx', import.meta.url), 'utf8');
  assert.match(bubbleSource, /accessibilityLiveRegion="polite" style=\{checking \? styles\.muted : null\}/);
  const running = makeSnapshot({ runId: 'run-1', phase: 'running', streamText: null, repliesRejected: 2 });
  assert.equal(resolveStreamingBubble({ snapshot: running, thread: [], backgroundPermissionMissing: false }).rejected, 2);
});

test('a rejected answer changes the count on its way to the screen, an ordinary step does not', () => {
  const event = (over) => ({ runId: 'run-1', phase: 'running', step: 1, streamText: null, repliesRejected: 0, ...over });
  let snapshot = makeSnapshot({ runId: 'run-1', phase: 'running', step: 1, streamText: '我打开网页看过了。', repliesRejected: 0 });
  assert.equal(applyStreamEvent(snapshot, event({ step: 2 })).repliesRejected, 0);
  snapshot = applyStreamEvent(snapshot, event({ repliesRejected: 1 }));
  assert.equal(snapshot.repliesRejected, 1);
  assert.equal(applyStreamEvent(snapshot, { runId: 'run-1', phase: 'running', step: 2, streamText: '好' }).repliesRejected, 1);
  const over = makeSnapshot({ runId: 'run-1', phase: 'completed', repliesRejected: 1 });
  assert.equal(applyStreamEvent(over, event({ runId: 'run-2' })).repliesRejected, 0, 'the next run starts at zero');

  // Both ways to the screen carry it, and only the check itself raises it.
  const kotlin = (file) => fs.readFileSync(new URL(`../android/app/src/main/java/com/dshpocket/agent/${file}.kt`, import.meta.url), 'utf8');
  assert.match(kotlin('AgentModule'), /\.put\("repliesRejected", update\.repliesRejected\)/);
  assert.match(kotlin('AgentRuntimeSnapshot'), /\.put\("repliesRejected", repliesRejected\)/);
  assert.match(kotlin('AgentRuntimeStart'), /repliesRejected = 0/);
  assert.match(kotlin('AgentRuntimeRunObserver'), /onReplyRejected\(\) \{[\s\S]{0,160}liveText\.setLength\(0\)\s+repliesRejected \+= 1/);
});

test('closing the keyboard leaves a reader where they were instead of following the newest message', () => {
  const [tall, short, content, readingAt] = [671, 354, 18_535, 17_579];
  for (const layoutFirst of [true, false]) {
    const jumps = [];
    const h = hookHarness((react) => loadSource('screens/useAgentButlerScroll.ts', {
      react: { ...react, useCallback: (fn, deps) => react.useMemo(() => fn, deps) },
      'react-native': {
        AppState: { currentState: 'active' }, Platform: { OS: 'android', Version: 35 },
        Keyboard: { addListener: () => ({ remove() {} }), isVisible: () => false, dismiss() {} },
        Dimensions: { get: () => ({ width: 411, height: 914 }), addEventListener: () => ({ remove() {} }) },
      },
    }).useAgentButlerScroll, {
      visible: true, reduceMotion: true, hasAndroidImeInsets: true, showWelcome: false, searchWindowActive: false,
      clearSearchWindow() {}, onKeyboardHeightChange() {}, followDeps: [],
    });
    const at = (y, height) => ({ nativeEvent: {
      contentSize: { height: content }, contentOffset: { y }, layoutMeasurement: { height },
    } });
    const resize = (y, height) => {
      const steps = [() => h.render().handleViewportLayout(height), () => h.render().onScroll(at(y, height))];
      for (const step of layoutFirst ? steps : steps.reverse()) step();
    };
    let chat = h.render();
    chat.scrollRef.current = { scrollToEnd: () => jumps.push('end'), scrollTo: () => jumps.push('to') };
    chat.handleViewportLayout(tall);
    chat.onContentSizeChange(411, content);
    chat.onScroll(at(content - tall, tall));
    chat.onScrollBeginDrag();
    chat.onScroll(at(readingAt, tall));
    chat.onScrollEndDrag(at(readingAt, tall));
    assert.equal(h.render().scrollUi.reading, true);
    assert.equal(h.render().scrollUi.showJumpFab, true);

    jumps.length = 0;
    resize(readingAt + tall - short, short);
    // The system clamps the list to its end first. The chat view puts it back in the same frame, but
    // Android drops that second report, so the clamped position is the last one we hear about.
    resize(content - tall, tall);
    chat = h.render();
    assert.equal(chat.scrollUi.reading, true, `still reading (layout first: ${layoutFirst})`);
    assert.equal(chat.scrollUi.showJumpFab, true);
    chat.onContentSizeChange(411, content + 40);
    assert.deepEqual(jumps, [], 'a new message must not pull the reader down');

    // A screen reader scrolls without a drag: reaching the end that way still follows again.
    chat.onScroll(at(content + 30 - tall, tall));
    chat.onScroll(at(content + 40 - tall, tall));
    assert.equal(h.render().scrollUi.reading, false);
    h.unmount();
  }
});

test('a row that arrives right after another one is not left behind the composer', async () => {
  const h = hookHarness((react) => loadSource('screens/useAgentButlerScroll.ts', {
    react: { ...react, useCallback: (fn, deps) => react.useMemo(() => fn, deps) },
    'react-native': {
      AppState: { currentState: 'active' }, Platform: { OS: 'android', Version: 35 },
      Keyboard: { addListener: () => ({ remove() {} }), isVisible: () => false, dismiss() {} },
      Dimensions: { get: () => ({ width: 411, height: 914 }), addEventListener: () => ({ remove() {} }) },
    },
  }).useAgentButlerScroll, {
    visible: true, reduceMotion: false, hasAndroidImeInsets: true, showWelcome: false, searchWindowActive: false,
    clearSearchWindow() {}, onKeyboardHeightChange() {}, followDeps: [0],
  });
  // As on Android: a glide keeps writing the end it started with, whatever else scrolls in the meantime.
  let content = 3000, y = 0;
  const android = { target: 0, until: 0 };
  const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
  let chat = h.render();
  chat.scrollRef.current = { scrollTo() {}, scrollToEnd: ({ animated }) => {
    y = content - 600;
    if (animated) Object.assign(android, { target: y, until: Date.now() + 250 });
  } };
  const settle = async () => { while (Date.now() < android.until) { y = android.target; await wait(5); } };
  chat.handleViewportLayout(600);
  chat.onContentSizeChange(411, content);
  content = 3050;
  chat = h.render({ followDeps: [1] });
  chat.onContentSizeChange(411, content);
  await wait(90);
  content = 3110;
  h.render().onContentSizeChange(411, content);
  await settle();
  assert.equal(y, content - 600, 'the newest row is in view');
  h.unmount();
});

test('the chat follows a row that Android lays out after the list has reported it', async () => {
  const h = hookHarness((react) => loadSource('screens/useAgentButlerScroll.ts', {
    react: { ...react, useCallback: (fn, deps) => react.useMemo(() => fn, deps) },
    'react-native': {
      AppState: { currentState: 'active' }, Platform: { OS: 'android', Version: 35 },
      Keyboard: { addListener: () => ({ remove() {} }), isVisible: () => false, dismiss() {} },
      Dimensions: { get: () => ({ width: 411, height: 914 }), addEventListener: () => ({ remove() {} }) },
    },
  }).useAgentButlerScroll, {
    visible: true, reduceMotion: false, hasAndroidImeInsets: true, showWelcome: false, searchWindowActive: false,
    clearSearchWindow() {}, onKeyboardHeightChange() {}, followDeps: [0],
  });
  const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
  let laidOut = 3000, y = 0;
  const chat = h.render();
  chat.scrollRef.current = { scrollTo() {}, scrollToEnd: () => { y = laidOut - 600; } };
  chat.handleViewportLayout(600);
  chat.onContentSizeChange(411, 3000);
  await wait(300);
  chat.onContentSizeChange(411, 3060);
  assert.equal(y, 2400, 'the first go is too early');
  laidOut = 3060;
  await wait(80);
  assert.equal(y, 2460);

  // Someone who starts to read further up in that moment is left alone.
  chat.onContentSizeChange(411, 3120);
  laidOut = 3120;
  chat.onScrollBeginDrag();
  y = 2300;
  await wait(300);
  assert.equal(y, 2300);
  h.unmount();
});

test('sending while a search hit is open goes back to the newest messages', () => {
  let searching = true;
  const jumps = [];
  const h = hookHarness((react) => loadSource('screens/useAgentButlerScroll.ts', {
    react: { ...react, useCallback: (fn, deps) => react.useMemo(() => fn, deps) },
    'react-native': {
      AppState: { currentState: 'active' }, Platform: { OS: 'android', Version: 35 },
      Keyboard: { addListener: () => ({ remove() {} }), isVisible: () => false, dismiss() {} },
      Dimensions: { get: () => ({ width: 411, height: 914 }), addEventListener: () => ({ remove() {} }) },
    },
  }).useAgentButlerScroll, {
    visible: true, reduceMotion: true, hasAndroidImeInsets: true, showWelcome: false,
    searchWindowActive: searching,
    clearSearchWindow() { searching = false; }, onKeyboardHeightChange() {}, followDeps: [],
  });
  const at = (y) => ({ nativeEvent: {
    contentSize: { height: 3000 }, contentOffset: { y }, layoutMeasurement: { height: 600 },
  } });
  let chat = h.render();
  chat.scrollRef.current = { scrollToEnd: () => jumps.push('end'), scrollTo: () => jumps.push('to') };
  chat.handleViewportLayout(600);
  chat.onContentSizeChange(411, 3000);
  chat.onScroll(at(2400));
  assert.deepEqual(jumps, [], 'a search hit stays where it is');
  assert.equal(h.render().showJumpFab, true, 'the way back is offered even at the end of the old messages');

  h.render().markFollowingStartOfSend();
  assert.equal(searching, false, 'the message being sent is not among the old ones');
  chat = h.render({ searchWindowActive: searching });
  assert.equal(chat.showJumpFab, false);
  chat.onContentSizeChange(411, 4000);
  assert.deepEqual(jumps, ['end'], 'the newest messages are in view');
  h.unmount();
});

test('a chat that is still loading is not shown as an empty one', async () => {
  const reads = [];
  const h = hookHarness((react) => loadSource('screens/useAgentButlerThread.ts', {
    react: { ...react, useCallback: (fn, deps) => react.useMemo(() => fn, deps) },
    '../core/agent': { agentClient: { thread: () => new Promise((resolve, reject) => reads.push({ resolve, reject })) } },
  }).useAgentButlerThread, {});
  const message = (text) => ({ role: 'user', text, at: 1 });
  const settle = () => new Promise(setImmediate);
  const now = () => { const { thread, threadRead } = h.render(); return [Array.from(thread, (m) => m.text), threadRead]; };

  assert.deepEqual(now(), [[], false], 'nothing is known before the first read');
  void h.render().refreshThread();
  await settle();
  assert.deepEqual(now(), [[], false]);
  reads[0].resolve([message('旧消息')]);
  await settle();
  assert.deepEqual(now(), [['旧消息'], true]);

  // Opening another chat: its messages are unknown again, and a late answer for the old one is dropped.
  void h.render().refreshThread();
  h.render().leaveThread(false);
  reads[1].resolve([message('旧消息'), message('迟到')]);
  await settle();
  assert.deepEqual(now(), [[], false]);
  void h.render().refreshThread();
  reads[2].reject(new Error('unavailable'));
  await settle();
  assert.deepEqual(now(), [[], true], 'a failed read must not leave the page blank for good');

  h.render().leaveThread(true);
  assert.deepEqual(now(), [[], true], 'a new chat is empty right away');
  h.unmount();
  const screen = fs.readFileSync(new URL('../src/screens/AgentButlerScreen.tsx', import.meta.url), 'utf8');
  assert.match(screen, /const showWelcome =\s*threadRead && thread\.length === 0/);
});

test('background streams cannot replace an idle, waiting, or completed conversation', () => {
  for (const phase of ['idle', 'waiting_user', 'completed', 'waiting_phone_seat']) {
    const visible = makeSnapshot({threadId: 'B', phase, text: 'B only'});
    assert.equal(applyStreamEvent(visible, {threadId: 'A', phase: 'running', runId: 'a', streamText: 'A only'}), visible);
  }
});


test('phone seat notice opens the holder thread and cancels only through the waiting conversation', () => {
  const actions = [];
  const h = componentHarness('components/PhoneSeatNotice.tsx', 'PhoneSeatNotice', {
    styles: {}, snapshot: {phase: 'waiting_phone_seat', threadId: 'C', holderThreadId: 'A', holderThreadTitle: '对话 A'},
    onView: id => actions.push(id), onCancel: () => actions.push('cancel C'),
  }, {'./MotionModal': {}});
  assert.match(h.text(), /正在等待「对话 A」用完手机/);
  h.button('去查看').props.onPress(); h.button('取消等待').props.onPress();
  assert.deepEqual(actions, ['A', 'cancel C']);
  h.render({snapshot: {phase: 'running', threadId: 'C'}});
  assert.equal(h.text(), '');
});

test('R23.15 queued bubble expands, dispatches the selected action and collapses', () => {
  const actions = [];
  const task = {id: 'q1', goal: '改过的消息'};
  const h = componentHarness('components/AgentThreadMessageRow.tsx', 'QueuedMessageRow', {
    task, styles: {}, onAction: action => actions.push(action),
  }, {'./MarkdownView': {}, './AgentDeliverableCard': {}, './AgentMessageAttachments': {}, './clipboard': {}});
  assert.match(h.text(), /改过的消息/);
  assert.equal(h.button('修改排队消息'), undefined);
  for (const label of ['修改排队消息', '将排队消息插话到当前轮']) {
    h.button('排队消息操作').props.onPress(); h.render();
    assert.equal(h.button('排队消息操作').props.accessibilityState.expanded, true);
    h.button(label).props.onPress(); h.render();
    assert.equal(h.button('排队消息操作').props.accessibilityState.expanded, false);
  }
  assert.deepEqual(actions, ['edit', 'steer']);
  h.render({task: {...task, scheduled: true}});
  assert.equal(h.button('排队消息操作'), undefined);
});

test('retained rows survive trim, duplicate timestamps and same-sized archive windows', () => {
  const history = Array.from({length: 40}, (_, index) => ({role: 'assistant', at: 1, text: '相同', anchor: String(index)}));
  const next = history.slice(9).map(message => ({...message}));
  next.push({...history[0], anchor: '40'});
  const trimmed = reconcileAgentThread(history, next);
  assert.equal(trimmed[0], history[9]);
  assert.equal(trimmed[31], next[31]);
  const window = reconcileAgentThread(trimmed, [...trimmed].reverse());
  assert.equal(window[0], trimmed[31]);
  const growing = window.map(row => ({...row}));
  growing[0].text += '续写';
  const streamed = reconcileAgentThread(window, growing);
  assert.equal(streamed[0], growing[0]);
  assert.equal(streamed[1], window[1]);
  assert.equal(reconcileAgentThread(streamed, [{...streamed[0], anchor: 'other'}])[0].anchor, 'other');
});
