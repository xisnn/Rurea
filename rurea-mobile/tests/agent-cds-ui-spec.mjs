/**
 * Rurea × CDS 产品级 UI 与连通测试回归用例（归入 test:agentChain）：
 *
 * 覆盖：
 *   1. 纯逻辑（src/core/agentUi.ts）：
 *      - 9 个模型服务商预设均严格使用 HTTPS（除 custom），推荐模型列表一致；
 *      - detectProviderPreset 精确识别与自定义地址回退；
 *      - 11 个原生工具中文视觉元信息、审批动作摘要、执行时间线摘要、模型徽标；
 *   2. CDS UI 组件（AgentApprovalCard / AgentExecutionTimeline / AgentWelcomeCanvas）：
 *      - 审批卡默认折叠 JSON 参数/摘要、展开审阅、过期禁用、三主题色板兼容；
 *      - 执行时间线运行中/完成态折叠切换、无障碍错误恢复快捷入口；
 *      - 首页欢迎画布未配置 3 步上手引导 vs 已配置就绪状态与示例任务；
 *   3. 跨层接线与安全边界：
 *      - AgentSettingsStore.resolveProbeConfig（同域名边界校验）与 AgentModule.testModelConnection；
 *      - RureaApp 暖白默认 + ThemeHydrator 持久化回填；
 *      - 全部 Rurea 页面与新建组件均保持无 dsh AppContext 耦合。
 */
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { componentHarness, loadSource } from './support/component-harness.mjs';
import { kotlinClass } from './support/kotlin-class.mjs';

const tokens = loadSource('design/tokens.ts');
const agentUi = loadSource('core/agentUi.ts');
const rureaAvatarMotion = loadSource('core/rureaAvatarMotion.ts');
const {
  AGENT_TOOL_META,
  MODEL_PROVIDER_PRESETS,
  RUREA_STARTER_PROMPTS,
  describeAgentTool,
  detectProviderPreset,
  formatModelBadge,
  pairTimelineSteps,
  summarizeApprovalAction,
  summarizeTimelineSteps,
} = agentUi;

test('MODEL_PROVIDER_PRESETS enforce HTTPS and resolve accurately via detectProviderPreset', () => {
  assert.equal(MODEL_PROVIDER_PRESETS.length, 10);
  for (const preset of MODEL_PROVIDER_PRESETS) {
    if (preset.id === 'custom') {
      assert.equal(preset.baseUrl, '');
      continue;
    }
    assert.ok(preset.baseUrl.startsWith('https://'), `${preset.id} baseUrl must be HTTPS`);
    assert.ok(preset.models.includes(preset.defaultModel), `${preset.id} defaultModel missing from models`);
  }

  assert.equal(detectProviderPreset('OPENAI_COMPAT', 'https://api.deepseek.com/v1/'), 'deepseek');
  assert.equal(detectProviderPreset('OPENAI_RESPONSES', 'https://api.openai.com/v1'), 'openai');
  assert.equal(detectProviderPreset('ANTHROPIC', 'https://api.anthropic.com'), 'anthropic');
  assert.equal(detectProviderPreset('GEMINI', 'https://generativelanguage.googleapis.com'), 'gemini');
  assert.equal(detectProviderPreset('OPENAI_COMPAT', 'https://dashscope.aliyuncs.com/compatible-mode/v1'), 'qwen');
  assert.equal(detectProviderPreset('OPENAI_COMPAT', 'https://open.bigmodel.cn/api/paas/v4'), 'zhipu');
  for (const host of ['minimax.cn', 'minimax.chat', 'minimaxi.com']) assert.equal(detectProviderPreset('OPENAI_COMPAT', `https://api.${host}/v1`), 'minimax');
  assert.equal(detectProviderPreset('OPENAI_COMPAT', 'https://api.siliconflow.cn/v1'), 'siliconflow');
  assert.equal(detectProviderPreset('OPENAI_COMPAT', 'https://openrouter.ai/api/v1'), 'openrouter');
  assert.equal(detectProviderPreset('OPENAI_COMPAT', 'https://relay.example.com/v1'), 'custom');
  assert.equal(detectProviderPreset('OPENAI_COMPAT', ''), 'custom');
});

test('describeAgentTool, summarizeApprovalAction, summarizeTimelineSteps, and formatModelBadge map all 11 tools', () => {
  const expectedTools = [
    'phone_screen',
    'phone_apps',
    'phone_open',
    'phone_tap',
    'phone_type',
    'phone_scroll',
    'phone_key',
    'phone_handoff',
    'workspace_list',
    'workspace_read',
    'workspace_write',
  ];
  for (const tool of expectedTools) {
    assert.ok(AGENT_TOOL_META[tool], `missing AGENT_TOOL_META for ${tool}`);
    const meta = describeAgentTool(tool);
    assert.ok(meta.title.length >= 3);
  }
  assert.equal(describeAgentTool('unknown_custom').title, 'unknown_custom');

  const openApproval = summarizeApprovalAction({
    toolName: 'phone_open',
    risk: 'phone',
    arguments: { package: 'com.android.settings', reason: 'check wifi' },
  });
  assert.equal(openApproval.toolTitle, '打开应用');
  assert.equal(openApproval.riskLabel, '手机操作');
  assert.match(openApproval.headline, /打开应用.*com\.android\.settings/);
  assert.equal(openApproval.previewArgs.length, 2);

  const dangerous = summarizeApprovalAction({
    toolName: 'workspace_write',
    risk: 'dangerous',
    arguments: { path: 'a.txt', content: 'hi', mode: 'overwrite' },
  });
  assert.equal(dangerous.riskLabel, '高风险操作');
  assert.equal(dangerous.riskTone, 'danger');
  assert.equal(dangerous.previewArgs.length, 2);

  const filling = summarizeApprovalAction({
    toolName: 'browser_type',
    risk: 'phone',
    arguments: { ref: '12-34-2', tabId: 'tab-1', text: '13800000000' },
    argumentLabels: { text: '输入内容' },
  });
  assert.deepEqual(Array.from(filling.previewArgs, (item) => item.label + '：' + item.value), ['输入内容：13800000000'], 'the user sees what goes into the page');
  assert.match(filling.headline, /13800000000/);
  const named = summarizeApprovalAction({
    toolName: 'phone_tap', risk: 'phone', arguments: { element: 'n7' }, argumentLabels: { element: '目标元素' },
    target: { name: '256GB SSD', rows: [{ label: '要点的是', value: '256GB SSD', ours: false }, { label: '所在应用', value: '京东', ours: false }] },
  });
  assert.equal(named.headline, '点击屏幕元素 · 256GB SSD', 'the button, not its number');
  assert.deepEqual(Array.from(named.previewArgs, (item) => item.label + '：' + item.value), ['要点的是：256GB SSD', '所在应用：京东']);
  const opening = summarizeApprovalAction({
    toolName: 'phone_open', risk: 'phone', arguments: { package: 'com.android.settings' }, argumentLabels: { package: '目标应用' }, appNames: { package: '设置' }, target: null,
  });
  assert.equal(opening.headline, '打开应用 · 设置', 'the app, not its package');
  assert.deepEqual(Array.from(opening.previewArgs, (item) => item.label + '：' + item.value), ['目标应用：设置']);
  const remote = summarizeApprovalAction({
    toolName: 'mcp__pc__run', risk: 'write', arguments: { target_host: 'nas', zz: 1, command: 'rm a' }, argumentLabels: { command: '执行命令' },
  });
  assert.deepEqual(Array.from(remote.previewArgs, (item) => item.label), ['执行命令', 'target_host']);

  const runningSummary = summarizeTimelineSteps(
    [{ seq: 1, type: 'tool_started', toolName: 'phone_screen', status: null, detail: '', at: 1 }],
    true,
  );
  assert.equal(runningSummary.stepCount, 1);
  assert.equal(runningSummary.statusTone, 'brand');
  assert.match(runningSummary.title, /正在读取当前屏幕/);

  const doneSummary = summarizeTimelineSteps(
    [
      { seq: 1, type: 'tool_started', toolName: 'workspace_list', status: null, detail: '', at: 1 },
      { seq: 2, type: 'tool_finished', toolName: 'workspace_list', status: 'OK', detail: '', at: 2 },
    ],
    false,
  );
  assert.equal(doneSummary.stepCount, 1, 'the start and the end of a step are one step');
  assert.equal(doneSummary.title, '已完成 1 个执行步骤');
  assert.equal(doneSummary.statusTone, 'success');

  const errorSummary = summarizeTimelineSteps(
    [{ seq: 1, type: 'tool_finished', toolName: 'phone_screen', status: 'ERROR', detail: 'ACCESSIBILITY_NOT_CONNECTED', at: 1 }],
    false,
  );
  assert.equal(errorSummary.statusTone, 'danger');

  assert.equal(formatModelBadge({ model: 'deepseek-chat', hasKey: true }).ready, true);
  assert.equal(formatModelBadge({ model: 'deepseek-chat', hasKey: false }).ready, false);
  assert.equal(formatModelBadge(null).text, '配置模型');
  assert.equal(RUREA_STARTER_PROMPTS.length, 4);
});

/** Every tool the model can call, read from where the tools are declared. */
function declaredTools() {
  const names = new Set();
  const visit = (dir) => {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      const file = new URL(entry.name + (entry.isDirectory() ? '/' : ''), dir);
      if (entry.isDirectory()) visit(file);
      else if (entry.name.endsWith('.kt')) {
        const text = fs.readFileSync(file, 'utf8');
        for (const pattern of [
          /ToolSpec\(\s*(?:name\s*=\s*)?"([a-z][a-z0-9_]+)"/g,
          /\b(?:tool|outboundTool|Triple)\(\s*"([a-z][a-z0-9]*_[a-z0-9_]+)"/g,
          /ToolSpec\(if \(\w+\) "([a-z_]+)"/g,
        ]) for (const found of text.matchAll(pattern)) names.add(found[1]);
      }
    }
  };
  visit(new URL('../android/agent-core/src/main/kotlin/', import.meta.url));
  visit(new URL('../android/app/src/main/java/', import.meta.url));
  names.delete('confirm_sample'); // Only asked of the model while probing what it can do.
  return [...names];
}

test('every tool has the same Chinese name in the app and on the floating card', () => {
  const names = declaredTools();
  assert.ok(names.length >= 85, `only ${names.length} tools found`);
  for (const known of ['use_pack', 'phone_do_steps', 'browser_open', 'phone_share_file', 'schedule_task']) {
    assert.ok(names.includes(known), known);
  }
  const native = Object.fromEntries([...fs.readFileSync(new URL(
    '../android/agent-core/src/main/kotlin/com/dshpocket/agent/core/ToolTitles.kt', import.meta.url), 'utf8')
    .matchAll(/"([a-z_]+)" to "([^"]+)"/g)].map((found) => [found[1], found[2]]));
  for (const name of names) assert.match(describeAgentTool(name).title, /[\u4e00-\u9fff]/, `name this tool: ${name}`);
  for (const name of new Set([...names, ...Object.keys(AGENT_TOOL_META)])) {
    assert.equal(native[name], describeAgentTool(name).title, name);
  }
});

test('step lines read as sentences: no JSON, no English refusals, no extra step for an expired approval', () => {
  const finished = (seq, toolName, status, detail) => ({ seq, at: seq, type: 'tool_finished', toolName, status, detail });
  const started = (seq, toolName) => ({ seq, at: seq, type: 'tool_started', toolName });
  const labels = (events) => [...pairTimelineSteps(events)].map((step) => step.label);
  assert.deepEqual(labels([
    started(1, 'use_pack'), finished(2, 'use_pack', 'OK', 'Mounted phone. - If you need to choose an installed app'),
    started(3, 'phone_open'), finished(4, 'phone_open', 'OK', 'OPENED com.google.android.deskclock\n{"screenId":9,"windowId":26}'),
    started(5, 'phone_screen'), finished(6, 'phone_screen', 'OK', '{"screenId":17,"elements":[["n1"]]}'),
    started(7, 'web_fetch'), finished(8, 'web_fetch', 'OK', 'Use {braces} freely'),
    started(9, 'phone_screenshot'), finished(10, 'phone_screenshot', 'OK', 'Captured phone screenshot (image=576x1280, display=1080x2400, displayId=4, package=com.example.app).'),
  ]), ['完成', '完成', '完成', '完成 · Use {braces} freely', '完成']);

  // Failure codes are for the model: Chinese after the code stays, known codes get words, others say only "failed".
  for (const [status, detail, label] of [
    ['ERROR', 'BACKGROUND_DISPLAY_LOST: 已配对，请先开启系统「无线调试」开关后再启动', '失败 · 已配对，请先开启系统「无线调试」开关后再启动'],
    ['ERROR', 'BACKGROUND_DISPLAY_LOST', '失败 · 后台屏已断开'],
    ['ERROR', 'SCREEN_LOCKED: unlock the phone first', '失败 · 屏幕已锁定'],
    ['ERROR', 'CANCELLED', '失败 · 已取消'],
    ['ERROR', 'HTTP_404: failed to fetch https://example.com', '失败 · 网页打不开'],
    ['ERROR', 'INVALID_ELEMENT', '失败'],
    ['ERROR', 'exit 1: no such file', '失败 · exit 1: no such file'],
    ['ERROR', 'tool error: 第 1 处：没有这段原文，什么都没有改。请先用 miniapp_read_source 读取最新代码。', '失败 · 第 1 处：没有这段原文，什么都没有改。'],
    ['ERROR', 'tool error: symlink is not allowed', '失败 · tool error: symlink is not allowed'],
    ['DENIED', 'APP_BLOCKED: com.example.pay is disabled in Rurea App access. Do not retry.', '已拦截 · 你已禁止 Rurea 使用这个应用'],
    ['DENIED', 'SENSITIVE_SCREEN: DSH Outpost itself; screen image is not sent to the model. 可调用 phone_open 打开其他非敏感应用', '已拦截 · 当前是 Rurea 自己的页面，不读取也不操作'],
    ['DENIED', 'SENSITIVE_SCREEN: password field; screen image is not sent to the model. 可调用 phone_open 打开其他非敏感应用', '已拦截 · 敏感页面已拦截，可返回或换应用离开'],
    ['DENIED', 'VERIFIED_ROUTE_REQUIRED: 请用带条目和核验条件的 phone_do_steps', '已拦截'],
    ['DENIED', 'skipped_for_new_message', '已拦截 · 收到你的新消息，先不做这一步'],
  ]) assert.deepEqual(labels([started(1, 'phone_open'), finished(2, 'phone_open', status, detail)]), [label]);

  const refused = [started(1, 'phone_clipboard_write'), finished(3, 'phone_clipboard_write', 'DENIED', 'approval rejected')];
  assert.deepEqual(labels(refused), ['已拦截 · 你没有允许这一步']);
  const timedOut = [refused[0], { seq: 2, at: 2, type: 'approval_expired', toolName: 'phone_clipboard_write', status: 'DENIED' }, refused[1]];
  assert.deepEqual(labels(timedOut), ['已拦截 · 等待确认超时，已自动拒绝']);
  assert.equal(summarizeTimelineSteps(timedOut, false).stepCount, 1);
  // Nothing was waiting: the expiry is all there is to show.
  assert.deepEqual(labels([timedOut[1]]), ['审批已超时自动拒绝']);
});

test('AgentApprovalCard folds raw parameters/digest by default, disables allow on expiry, and supports all palettes', () => {
  let allowed = 0;
  let rejected = 0;
  const approval = {
    callId: 'c-1',
    toolName: 'phone_tap',
    digest: 'abcdef1234567890',
    reason: '点击确认按钮',
    arguments: { nodeId: 'e12', secretExtra: 'trace-detail' },
    risk: 'phone',
    backgroundLost: false,
  };

  const h = componentHarness('components/AgentApprovalCard.tsx', 'AgentApprovalCard', {
    approval,
    busy: false,
    allowDisabled: false,
    approvalExpired: false,
    allowBlocked: false,
    countdownText: '剩余 4:59 后自动拒绝',
    onAllow: () => { allowed += 1; },
    onReject: () => { rejected += 1; },
  });

  // Raw JSON details stay folded behind toggle until opened.
  assert.doesNotMatch(h.text(), /校验摘要 abcdef123456/);
  assert.match(h.text(), /点击屏幕元素 · e12/);
  // 工具图标要画出来，不能把图标名当文字印在卡片上。
  const { icon } = describeAgentTool('phone_tap');
  assert.ok(!h.nodes().some(node => node.type === 'Text' && node.children.includes(icon)));
  assert.match(h.text(), /剩余 4:59 后自动拒绝/);

  h.button('查看完整参数与校验摘要').props.onPress();
  h.render();
  assert.match(h.text(), /校验摘要 abcdef123456/);
  assert.match(h.text(), /trace-detail/);

  h.button('允许一次').props.onPress();
  h.button('拒绝').props.onPress();
  assert.equal(allowed, 1);
  assert.equal(rejected, 1);

  h.render({
    approvalExpired: true,
    allowDisabled: true,
    countdownText: '审批已超时失效',
  });
  assert.equal(h.button('允许一次（已超时失效）').props.disabled, true);
  assert.match(h.text(), /审批已超时失效，本次操作不会执行。/);

  // A button's own words are never translated, ours are.
  h.render({ approval: { ...approval, arguments: { element: 'n7' }, target: { name: '没有文字的位置', rows: [
    { label: '旁边写着', value: '确定', ours: false }, { label: '屏幕位置', value: '右上方', ours: true }] } } });
  assert.match(h.text(), /点击屏幕元素 · 没有文字的位置/);
  const raw = value => h.nodes().find(node => node.type === 'Text' && node.children.includes(value)).props.raw;
  assert.equal(raw('确定'), true);
  assert.equal(raw('右上方'), false);

  // The app's name is what the user reads; its package stays among the full arguments.
  h.render({ approval: { ...approval, toolName: 'phone_open', arguments: { package: 'com.android.settings' }, argumentLabels: { package: '目标应用' }, appNames: { package: '设置' } } });
  assert.match(h.text(), /打开应用 · 设置/);
  assert.equal(raw('设置'), true);
  assert.equal(h.text().split('com.android.settings').length, 2, 'only in the details, which are open here');

  for (const colors of [tokens.lightPalette, tokens.warmPalette, tokens.darkPalette]) {
    h.theme.colors = colors;
    h.render();
    assert.ok(h.text().length > 0);
  }
});

test('AgentExecutionTimeline toggles collapsed finished runs and exposes accessibility shortcut on error', () => {
  let openedA11y = 0;
  const okEvents = [
    { seq: 1, type: 'tool_started', toolName: 'workspace_list', status: null, detail: '', at: 1 },
    { seq: 2, type: 'tool_finished', toolName: 'workspace_list', status: 'OK', detail: 'ok', at: 2 },
  ];

  const h = componentHarness('components/AgentExecutionTimeline.tsx', 'AgentExecutionTimeline', {
    events: okEvents,
    running: false,
    onOpenAccessibility: () => { openedA11y += 1; },
  });

  // Finished without errors starts collapsed; toggling expands timeline rows.
  assert.ok(h.button('展开执行步骤'));
  assert.equal(h.button('打开无障碍设置'), undefined);
  h.button('展开执行步骤').props.onPress();
  h.render();
  assert.ok(h.button('收起执行步骤'));
  assert.match(h.text(), /列出工作区文件/);

  // Accessibility error surfaces recovery shortcut cleanly.
  h.render({
    events: [
      { seq: 1, type: 'tool_finished', toolName: 'phone_screen', status: 'ERROR', detail: 'ACCESSIBILITY_NOT_CONNECTED', at: 3 },
    ],
    running: false,
  });
  const a11yBtn = h.button('打开无障碍设置');
  assert.ok(a11yBtn);
  a11yBtn.props.onPress();
  assert.equal(openedA11y, 1);
});

test('the step list stays one line while steps pile up, go wrong and finish, until someone opens it', () => {
  const step = (seq, status = 'OK') => [
    { seq: seq * 2, type: 'tool_started', toolName: 'phone_screen', status: null, detail: '', at: seq },
    { seq: seq * 2 + 1, type: 'tool_finished', toolName: 'phone_screen', status, detail: '细节', at: seq },
  ];
  const h = componentHarness('components/AgentExecutionTimeline.tsx', 'AgentExecutionTimeline', { events: step(1), running: true });
  const states = [
    { events: step(1), running: true },
    { events: [...step(1), ...step(2, 'ERROR')], running: true },
    { events: [...step(1), ...step(2, 'ERROR'), ...step(3)], running: false },
  ];
  for (const [i, state] of states.entries()) {
    h.render(state);
    assert.ok(h.button('展开执行步骤'), `state ${i}`);
    assert.doesNotMatch(h.text(), /细节/, `state ${i}`);
    assert.match(h.text(), new RegExp(`${i + 1} 步`), 'the line still says how far it is');
  }
  assert.match(h.text(), /部分步骤执行异常/);

  h.button('展开执行步骤').props.onPress();
  for (const state of states) {
    h.render(state);
    assert.ok(h.button('收起执行步骤'), 'an opened list is not closed behind the reader');
  }
});

test('AgentWelcomeCanvas shows clean greetings and editable examples without duplicate status pills', () => {
  let promptGoal = null;
  const h = componentHarness('components/AgentWelcomeCanvas.tsx', 'AgentWelcomeCanvas', {
    configured: false,
    onSelectPrompt: (goal) => { promptGoal = goal; },
  });

  assert.match(h.text(), /早上好|下午好|晚上好|夜深了/);
  // R27.18：新对话默认收起，四条固定任务不再默认摊满屏幕，必须先展开。
  assert.equal(h.button('尝试任务：收集小红书攻略'), undefined);
  assert.ok(h.button('展开推荐任务'));
  assert.equal(h.button('当前模型 配置模型，点击进入设置'), undefined);
  assert.doesNotMatch(h.text(), /无障碍未开启|无障碍已连接|悬浮控制已就绪|deepseek-chat/);

  h.button('展开推荐任务').props.onPress();
  h.render();
  assert.ok(h.button('尝试任务：收集小红书攻略'));
  assert.equal(
    h.nodes().filter((n) => typeof n.props?.accessibilityLabel === 'string' && n.props.accessibilityLabel.startsWith('尝试任务：')).length,
    4,
  );

  h.render({
    configured: true,
  });
  assert.doesNotMatch(h.text(), /无障碍未开启|无障碍已连接|悬浮控制已就绪|deepseek-chat/);  h.button('尝试任务：收集小红书攻略').props.onPress();
  assert.match(promptGoal, /小红书/);
});

test('CDS tokens, native probe endpoint guard, theme hydration, and Rurea shell isolation hold across layers', () => {
  for (const palette of [tokens.lightPalette, tokens.warmPalette, tokens.darkPalette]) {
    for (const key of ['brand', 'brandHover', 'brandWash', 'onBrand', 'surfaceElevated', 'fillControl', 'gold', 'goldWash', 'sakura', 'sakuraWash']) {
      assert.equal(typeof palette[key], 'string', `missing token ${key}`);
      assert.ok(palette[key].length > 0, `empty token ${key}`);
    }
  }
  assert.equal(tokens.warmPalette.bg, '#FAF6F5');
  assert.equal(tokens.warmPalette.brand, '#756497');
  assert.equal(tokens.darkPalette.brand, '#A496C4');
  assert.equal(tokens.darkPalette.onBrand, '#14121B');

  const avatarStat = fs.statSync(new URL('../src/rurea/assets/rurea-avatar.jpg', import.meta.url));
  assert.ok(avatarStat.isFile() && avatarStat.size > 0, 'rurea-avatar.jpg must exist and be non-empty');

  const overlayKt = fs.readFileSync(
    new URL('../android/app/src/main/java/com/dshpocket/agent/AgentOverlayController.kt', import.meta.url),
    'utf8',
  );
  assert.match(overlayKt, /0xFF756497/);
  assert.doesNotMatch(overlayKt, /0xFFC6613F/);

  const welcomeCanvas = componentHarness('components/AgentWelcomeCanvas.tsx', 'AgentWelcomeCanvas', {
    settings: { supported: true, protocol: 'OPENAI_COMPAT', baseUrl: 'https://api.deepseek.com/v1', model: 'deepseek-chat', hasKey: true },
    phone: { supported: true, accessibilityEnabled: true, accessibilityConnected: true, overlayAllowed: true, screenLocked: false },
    configured: true,
    onOpenSettings: () => undefined,
    onOpenAccessibility: () => undefined,
    onSelectPrompt: () => undefined,
  });
  for (const colors of [tokens.lightPalette, tokens.warmPalette, tokens.darkPalette]) {
    welcomeCanvas.theme.colors = colors;
    welcomeCanvas.render();
    assert.ok(
      welcomeCanvas.nodes().some((node) => node.type === 'Image' && node.props.accessibilityLabel === 'Rurea 头像'),
      'AgentWelcomeCanvas must render portrait avatar across all palettes',
    );
  }

  const settingsStore = fs.readFileSync(
    new URL('../android/app/src/main/java/com/dshpocket/agent/AgentSettingsStore.kt', import.meta.url),
    'utf8',
  );
  assert.match(settingsStore, /fun resolveProbeConfig\(/);
  assert.match(settingsStore, /savedEndpoint == null \|\| savedEndpoint != probeEndpoint/);

  const agentModule = kotlinClass('AgentModule');
  assert.match(agentModule, /fun testModelConnection\(/);
  assert.match(agentModule, /ModelCapabilityProbe\.run\(CloudModelClient\(config,/);

  const agentTs = fs.readFileSync(new URL('../src/core/agent.ts', import.meta.url), 'utf8');
  assert.match(agentTs, /testModelConnection:/);

  const rureaApp = fs.readFileSync(new URL('../src/rurea/RureaApp.tsx', import.meta.url), 'utf8');
  assert.match(rureaApp, /rurea_theme_v1/);
  assert.match(rureaApp, /initial="warm"/);
  assert.match(rureaApp, /ThemeHydrator/);

  for (const rel of [
    '../src/screens/AgentSettingsScreen.tsx',
    '../src/screens/AgentButlerScreen.tsx',
    '../src/screens/AgentHistoryScreen.tsx',
    '../src/screens/AgentMemoryScreen.tsx',
    '../src/components/AgentApprovalCard.tsx',
    '../src/components/AgentExecutionTimeline.tsx',
    '../src/components/AgentWelcomeCanvas.tsx',
    '../src/components/AgentRecoveryCard.tsx',
    '../src/components/AgentStreamingBubble.tsx',
    '../src/components/AgentApprovalPrompt.tsx',
    '../src/components/AgentBackgroundRecoveryNotice.tsx',
    '../src/components/AgentButlerStyles.ts',
    '../src/components/PhoneSeatNotice.tsx',
    '../src/components/AgentStreamingReply.tsx',
    '../src/components/AgentThreadMessageRow.tsx',
    '../src/components/RureaLiveAvatar.tsx',
    '../src/core/rureaAvatarMotion.ts',
  ]) {
    const src = fs.readFileSync(new URL(rel, import.meta.url), 'utf8');
    assert.doesNotMatch(src, /useApp\(/, `${rel} must remain isolated from dsh AppContext`);
  }
});

for (const dev of [false, true]) test(`Rurea shell routes and demo gate (__DEV__=${dev})`, () => {
  let nav;
  const react = {
    createElement(type, props, ...children) {
      if (type === 'NavHost') nav = props;
      return { type, props, children };
    },
    useCallback: fn => fn,
    useState: value => [value, () => {}],
  };
  const screenModules = Object.fromEntries([
    'AgentButlerScreen', 'AgentDemoScreen', 'AgentSettingsScreen', 'AgentMemoryScreen',
    'AgentHistoryScreen', 'AgentNodesScreen', 'AgentWorkspaceScreen', 'BackgroundDisplayScreen',
  ].map(name => [`../screens/${name}`, { [name]: name }]));
  const { default: RureaApp } = loadSource('rurea/RureaApp.tsx', {
    __DEV__: dev, ...screenModules,
    react: { ...react, default: react },
    'react-native-gesture-handler': { GestureHandlerRootView: 'GestureHandlerRootView' },
    'react-native-safe-area-context': { SafeAreaProvider: 'SafeAreaProvider' },
    '@react-native-async-storage/async-storage': {},
    'react-native': { StatusBar: 'StatusBar' },
    '../components/RureaDialog': { DialogProvider: 'DialogProvider' },
    '../design/theme': { ThemeProvider: 'ThemeProvider' },
    '../design/motion': { MotionProvider: 'MotionProvider' },
    '../core/agent': {},
    '../nav/NavHost': { NavHost: 'NavHost' },
    './RureaSplashOverlay': { RureaSplashOverlay: 'RureaSplashOverlay' },
    './CallBanner': { CallBanner: 'CallBanner' },
    './ShareArrival': { ShareArrival: 'ShareArrival' },
    './VoiceCallScreen': { VoiceCallScreen: 'VoiceCallScreen' },
    // R26.3：悬浮文档查看器 + 小书架的唯一宿主（挂在 App 根部）。
    '../components/DocumentViewerHost': { DocumentViewerHost: 'DocumentViewerHost' },
  });

  RureaApp();
  assert.equal(nav.initial.name, 'AgentButler');
  assert.equal(nav.render(nav.initial, true).type, 'AgentButlerScreen');
  assert.equal(nav.render({ name: 'VoiceCall' }, true).type, 'VoiceCallScreen');
  assert.deepEqual(nav.header.children.map(part => part.type), ['ShareArrival', 'CallBanner']);
  const settings = nav.render({ name: 'AgentSettings' }, true);
  assert.equal(settings.type, 'AgentSettingsScreen');
  assert.equal('showDshEntry' in settings.props, false);
  assert.equal(nav.render({ name: 'DshClient' }, true).type, 'AgentButlerScreen');
  assert.equal(nav.render({ name: 'AgentDemo' }, true).type, dev ? 'AgentDemoScreen' : 'AgentButlerScreen');
});

test('RureaLiveAvatar motion helpers, WebP assets, reduceMotion fallback, and welcome tap whisper work end-to-end', () => {
  const {
    RUREA_AVATAR_TIMING,
    RUREA_AVATAR_TAP_WHISPERS,
    pickNextAvatarWhisper,
    resolveAvatarAuraTone,
  } = rureaAvatarMotion;

  for (const [key, val] of Object.entries(RUREA_AVATAR_TIMING)) {
    assert.equal(typeof val, 'number', `timing ${key} must be numeric`);
    assert.ok(val > 0, `timing ${key} must be positive`);
  }
  assert.ok(RUREA_AVATAR_TAP_WHISPERS.length >= 4, 'must provide at least 4 whisper lines');
  const firstWhisper = pickNextAvatarWhisper(-1);
  assert.equal(firstWhisper.index, 0);
  assert.equal(firstWhisper.text, RUREA_AVATAR_TAP_WHISPERS[0]);
  const wrappedWhisper = pickNextAvatarWhisper(RUREA_AVATAR_TAP_WHISPERS.length - 1);
  assert.equal(wrappedWhisper.index, 0);
  assert.equal(wrappedWhisper.text, RUREA_AVATAR_TAP_WHISPERS[0]);
  for (const state of ['idle', 'active', 'unconfigured']) {
    const tone = resolveAvatarAuraTone(state);
    assert.equal(typeof tokens.warmPalette[tone.ringRole], 'string', `missing ringRole palette token for ${state}`);
    assert.equal(typeof tokens.warmPalette[tone.haloRole], 'string', `missing haloRole palette token for ${state}`);
    assert.equal(typeof tokens.warmPalette[tone.dotRole], 'string', `missing dotRole palette token for ${state}`);
  }

  const webpBuf = fs.readFileSync(new URL('../src/rurea/assets/rurea-avatar-live.webp', import.meta.url));
  assert.ok(webpBuf.length > 10000, 'rurea-avatar-live.webp must exceed 10KB');
  assert.equal(webpBuf.subarray(0, 4).toString('ascii'), 'RIFF');
  assert.equal(webpBuf.subarray(8, 12).toString('ascii'), 'WEBP');
  assert.ok(webpBuf.subarray(0, 128).toString('latin1').includes('ANIM'), 'animated WebP must contain ANIM chunk');

  const blinkBuf = fs.readFileSync(new URL('../src/rurea/assets/rurea-avatar-blink.png', import.meta.url));
  assert.ok(blinkBuf.length > 100, 'rurea-avatar-blink.png must exceed 100 bytes');
  assert.deepEqual([...blinkBuf.subarray(0, 4)], [0x89, 0x50, 0x4e, 0x47]);

  const gradleSrc = fs.readFileSync(new URL('../android/app/build.gradle', import.meta.url), 'utf8');
  assert.match(gradleSrc, /com\.facebook\.fresco:animated-webp:3\.6\.0/);
  assert.match(gradleSrc, /com\.facebook\.fresco:webpsupport:3\.6\.0/);

  const liveHero = componentHarness('components/RureaLiveAvatar.tsx', 'RureaLiveAvatar', {
    variant: 'hero',
    reduceMotionOverride: false,
    imageAccessibilityLabel: 'Rurea 头像',
  });
  const liveImages = liveHero.nodes().filter((node) => node.type === 'Image');
  assert.ok(liveImages.length >= 2, 'live hero avatar should render live WebP image and blink patch overlay');
  const livePortrait = liveImages.find((node) => node.props.accessibilityLabel === 'Rurea 头像');
  assert.ok(livePortrait, 'live hero portrait Image must preserve accessibilityLabel');

  const staticHero = componentHarness('components/RureaLiveAvatar.tsx', 'RureaLiveAvatar', {
    variant: 'hero',
    reduceMotionOverride: true,
    imageAccessibilityLabel: 'Rurea 头像',
  });
  const staticImages = staticHero.nodes().filter((node) => node.type === 'Image');
  assert.equal(staticImages.length, 1, 'reduceMotion hero must render single static image without blink overlay');
  const coveredHero = componentHarness('components/RureaLiveAvatar.tsx', 'RureaLiveAvatar', {
    variant: 'hero', visible: false, reduceMotionOverride: false,
  });
  assert.deepEqual(coveredHero.nodes().find(node => node.type === 'Image').props.source, staticImages[0].props.source);
  assert.equal(livePortrait.props.source, staticImages[0].props.source, 'the still portrait stays underneath while resting');
  assert.ok(
    liveImages.some((node) => node.props.source !== staticImages[0].props.source && !node.props.accessibilityLabel),
    'live animated hero and static reduceMotion hero should reference distinct image assets',
  );

  const compactAvatar = componentHarness('components/RureaLiveAvatar.tsx', 'RureaLiveAvatar', {
    variant: 'compact',
    size: 22,
    active: true,
    statusDotColor: tokens.warmPalette.gold,
    reduceMotionOverride: false,
  });
  assert.equal(compactAvatar.nodes().filter((node) => node.type === 'Image').length, 1);

  const welcomeTap = componentHarness('components/AgentWelcomeCanvas.tsx', 'AgentWelcomeCanvas', {
    settings: { supported: true, protocol: 'OPENAI_COMPAT', baseUrl: 'https://api.deepseek.com/v1', model: 'deepseek-chat', hasKey: true },
    phone: { supported: true, accessibilityEnabled: true, accessibilityConnected: true, overlayAllowed: true, screenLocked: false },
    configured: true,
    onOpenSettings: () => undefined,
    onOpenAccessibility: () => undefined,
    onSelectPrompt: () => undefined,
  });
  const interactBtn = welcomeTap.button('与 Rurea 互动');
  assert.ok(interactBtn, 'AgentWelcomeCanvas must expose interactive avatar button');
  assert.ok(welcomeTap.text().includes('Rurea'));
  assert.ok(!welcomeTap.text().includes('本机手机与工作区智能管家'));
  interactBtn.props.onPress();
  welcomeTap.render();
  assert.ok(
    welcomeTap.text().includes(RUREA_AVATAR_TAP_WHISPERS[0]),
    'tapping welcome avatar should show first whisper line',
  );
  welcomeTap.button('与 Rurea 互动').props.onPress();
  welcomeTap.render();
  assert.ok(
    welcomeTap.text().includes(RUREA_AVATAR_TAP_WHISPERS[1]),
    'tapping welcome avatar again should advance to second whisper line',
  );
});

test('a table shows bold and code as styles, not as stars and backticks', () => {
  const h = componentHarness('components/MarkdownView.tsx', 'MarkdownView', {
    reply: true, text: '| 项目 | **花费** |\n| --- | --- |\n| **合计** | `30` 元 |\n| 只有一格 |',
  });
  assert.match(h.text(), /项目[\s\S]*花费[\s\S]*合计[\s\S]*30[\s\S]*元[\s\S]*只有一格/);
  assert.doesNotMatch(h.text(), /[*`]/);
});
