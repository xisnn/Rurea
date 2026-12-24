import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import test from 'node:test';

import * as agentPip from '../src/core/agentPip.ts';
import * as pipPhysics from '../src/core/pipPhysics.ts';
import { componentHarness, loadSource } from './support/component-harness.mjs';
import { kotlinClass } from './support/kotlin-class.mjs';

const root = path.resolve(import.meta.dirname, '..');
const read = (rel) => fs.readFileSync(path.join(root, rel), 'utf8');

// 1. 发送消息后去掉主聊天输入框内的「暂停/打断」按钮（保留会话流停止与旧版 ChatComposer 默认契约）
test('1. ChatComposer supports showStopButton=false for AgentButlerScreen while keeping default contract', () => {
  const composerSrc = read('src/components/ChatComposer.tsx');
  assert.match(composerSrc, /showStopButton\s*=\s*true/);
  assert.match(composerSrc, /\{running && showStopButton \?/);

  const butlerComposerSrc = read('src/screens/AgentButlerComposer.tsx');
  const butlerFeedSrc = read('src/screens/AgentButlerFeed.tsx');
  assert.match(butlerComposerSrc, /<ChatComposer[\s\S]*?showStopButton=\{false\}/);
  // 会话流内停止入口完整保留
  assert.match(butlerFeedSrc, /<AgentStreamingReply[\s\S]*?onStop=\{onStop\}/);

  const baseProps = {
    value: '',
    attachments: [],
    sending: false,
    uploading: false,
    running: true,
    maxLength: 4000,
    onChangeText: () => {},
    onAddAttachment: () => {},
    onRemoveAttachment: () => {},
    onSend: () => {},
    onStop: () => {},
  };
  const hiddenStop = componentHarness('components/ChatComposer.tsx', 'ChatComposer', {
    ...baseProps,
    showStopButton: false,
  });
  assert.equal(hiddenStop.button('打断当前回复'), undefined);

  const defaultStop = componentHarness('components/ChatComposer.tsx', 'ChatComposer', baseProps);
  assert.ok(defaultStop.button('打断当前回复'));
});

// 2. 会话页顶部人物头像：外圈由原生按「下一帧何时需要」来画，回到前台自己恢复，状态变化不重建视图
test('2. the big avatar hands its motion to the native stage, which wakes with the window and never restarts for a new mood', () => {
  const avatarSrc = read('src/components/RureaLiveAvatar.tsx');
  assert.match(avatarSrc, /requireNativeComponent<AvatarStageProps>\('RureaAvatarStage'\)/);
  assert.match(avatarSrc, /visible\s*=\s*true/);
  assert.match(avatarSrc, /resting=\{resting\}\s+paused=\{!visible\}/);
  assert.match(avatarSrc, /animated=\{shouldAnimate\}/);
  assert.doesNotMatch(avatarSrc, /<NativeAvatarStage[^>]*\bkey=/);
  // 小头像的脉动仍在 JS 里：归零后再启动，回到前台重来。
  assert.match(avatarSrc, /AppState\.addEventListener\('change'/);
  assert.match(avatarSrc, /activePulse\.setValue\(0\)/);
  assert.match(avatarSrc, /resetBeforeIteration:\s*true/);
  assert.match(avatarSrc, /isInteraction:\s*false/);

  const stage = kotlinClass('RureaAvatarStageView');
  assert.match(stage, /override fun onVisibilityAggregated\(isVisible: Boolean\)[\s\S]*?restart\(\)/);
  assert.match(stage, /override fun onDetachedFromWindow\(\)[\s\S]*?removeCallbacks\(tick\)/);
  assert.match(kotlinClass('AgentModule'), /RureaAvatarStageViewManager\(\)/);

  const butlerFeedSrc = read('src/screens/AgentButlerFeed.tsx');
  assert.match(butlerFeedSrc, /<RureaLiveAvatar[\s\S]*?visible=\{visible\}/);
});

// 3. 「手机与副屏」：修复默认数字助理「打开系统设置」跳转 + 删除已废弃「弧形快捷盘」
test('3a. openAssistantSettings drops silent-fail createRequestRoleIntent and resolves prioritized Settings intents', () => {
  const moduleKt = kotlinClass('AgentModule');
  const fnStart = moduleKt.indexOf('fun openAssistantSettings(');
  const fnEnd = moduleKt.indexOf('private val personaDocuments', fnStart);
  const fnBody = moduleKt.slice(fnStart, fnEnd);
  const fnCode = fnBody.replace(/\/\/[^\n]*/g, '');

  assert.doesNotMatch(fnCode, /createRequestRoleIntent/);
  assert.match(fnCode, /resolveActivity\(/);
  const idxVoice = fnBody.indexOf('Settings.ACTION_VOICE_INPUT_SETTINGS');
  const idxDefaultApps = fnBody.indexOf('Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS');
  const idxAppDetails = fnBody.indexOf('Settings.ACTION_APPLICATION_DETAILS_SETTINGS');
  assert.ok(idxVoice > 0 && idxDefaultApps > idxVoice && idxAppDetails > idxDefaultApps);

  // 完整保留语音助理服务声明与能力
  const manifest = read('android/app/src/main/AndroidManifest.xml');
  assert.match(manifest, /RureaAssistantService/);
});

test('3b. the deprecated 弧形快捷盘 is gone from the panel, the capsule and new backups', () => {
  const panelSrc = read('src/components/AppAccessPanel.tsx');
  assert.doesNotMatch(panelSrc, /弧形快捷盘|setCapsuleArc|capsuleArc|arcTitles/);
  for (const file of ['AgentModule', 'AgentSettingsStore', 'FloatingCapsuleController', 'LocalConfiguration']) {
    assert.doesNotMatch(kotlinClass(file), /[Aa]rcQuick|capsuleArc|CapsuleArc/, file);
  }
  assert.match(panelSrc, /title=\{settingsText\('lowrisk\.capsule\.title'\)\}/);
  assert.match(read('src/core/settingsStrings.ts'), /'lowrisk\.capsule\.title': '全局悬浮胶囊'/);
});

// 5. 手机工作台定时提醒按钮文案瘦身为「创建」（忙碌态「创建中…」）
test('5. AgentWorkspaceScreen reminder submit CTA is slimmed to 创建 / 创建中… with comfortable HIG padding', () => {
  const wsSrc = `${read('src/screens/AgentWorkspaceRemindersTab.tsx')}\n${read('src/screens/AgentWorkspaceStyles.ts')}`;
  assert.doesNotMatch(wsSrc, /创建本地通知提醒/);
  assert.match(wsSrc, /reminderBusy \? '创建中…' : '创建'/);
  assert.match(wsSrc, /primaryBtn:\s*\{[\s\S]*?minHeight:\s*44[\s\S]*?paddingHorizontal:\s*22/);
});

// 6. 外观与品牌「聊天显示」统一改用主题化 Switch
test('6. BrandSettingsPanel replaces custom fake switches with themed <Switch {...switchColors(C, value)} />', () => {
  const panelSrc = read('src/components/BrandSettingsPanel.tsx');
  assert.match(panelSrc, /import \{ switchColors \} from '\.\.\/design\/switchColors'/);
  assert.doesNotMatch(panelSrc, /switchTrack|switchThumb/);
  assert.match(panelSrc, /<Switch[\s\S]*?testID="chat-floating-avatar"[\s\S]*?accessibilityLabel="聊天页悬浮人物头像"[\s\S]*?\{\.\.\.switchColors\(C,\s*floatingAvatar\)\}/);
  assert.match(panelSrc, /<Switch[\s\S]*?testID="chat-compact-mode"[\s\S]*?accessibilityLabel="精简模式"[\s\S]*?\{\.\.\.switchColors\(C,\s*compactMode\)\}/);
});

/** WCAG contrast of two #rrggbb colours, the first with an optional alpha over the second. */
const rgb = (hex) => [1, 3, 5].map((at) => parseInt(hex.slice(at, at + 2), 16));
const over = (color, base) => {
  const m = /^rgba\((\d+), ?(\d+), ?(\d+), ?([\d.]+)\)$/.exec(color);
  return m ? rgb(base).map((v, i) => Number(m[i + 1]) * Number(m[4]) + v * (1 - Number(m[4]))) : rgb(color);
};
const contrast = (a, b) => {
  const light = (c) => c.map((v) => v / 255).map((v) => (v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4))
    .reduce((sum, v, i) => sum + v * [0.2126, 0.7152, 0.0722][i], 0);
  const [hi, lo] = [light(a), light(b)].sort((x, y) => y - x);
  return (hi + 0.05) / (lo + 0.05);
};
const PALETTES = Object.entries(loadSource('design/tokens.ts')).filter(([, v]) => v?.surfaceElevated && v?.brand);

test('6b. a switch that is on can be told from one that is off in every theme', () => {
  const { switchColors } = loadSource('design/switchColors.ts');
  assert.ok(PALETTES.length >= 3);
  for (const [name, C] of PALETTES) {
    const on = switchColors(C, true), off = switchColors(C, false);
    const card = rgb(C.surfaceElevated);
    const onTrack = over(on.trackColor.true, C.surfaceElevated), offTrack = over(off.trackColor.false, C.surfaceElevated);
    assert.ok(contrast(onTrack, card) >= 1.6, `${name}: on track fades into the card (${contrast(onTrack, card).toFixed(2)})`);
    assert.ok(contrast(onTrack, card) > contrast(offTrack, card) + 0.3, `${name}: on must stand out more than off`);
    assert.ok(contrast(rgb(on.thumbColor), rgb(off.thumbColor)) >= 1.5, `${name}: thumbs look alike (${contrast(rgb(on.thumbColor), rgb(off.thumbColor)).toFixed(2)})`);
    assert.ok(contrast(rgb(on.thumbColor), card) >= 3, `${name}: thumb`);
  }
});

test('6c. the chosen safety mode has its own outline and a tick, not only a coloured title', () => {
  const styles = read('src/screens/AgentSettingsStyles.tsx');
  assert.match(styles, /approvalCardActive: \{ backgroundColor: C\.brandWash, borderColor: C\.brand \}/);
  for (const [name, C] of PALETTES) {
    assert.ok(contrast(rgb(C.brand), rgb(C.surfaceElevated)) >= 3, `${name}: outline`);
    assert.ok(contrast(rgb(C.onBrand), rgb(C.brand)) >= 3, `${name}: tick`);
  }
  const page = read('src/screens/AgentSettingsSubpages.tsx');
  assert.match(page, /accessibilityRole="radio"[\s\S]{0,160}checked: selected[\s\S]{0,120}selected \? styles\.approvalCardActive : null/);
  assert.match(page, /<RadioGlyph\s+selected=\{selected\}/);

  const glyph = (selected) => componentHarness('components/VectorGlyphs.tsx', 'RadioGlyph', {
    selected, color: '#756497', idleColor: '#999999', markColor: '#ffffff',
  }).nodes().map((n) => n.props.style);
  const [ring, ...none] = glyph(false);
  assert.equal(none.length, 0);
  assert.equal(ring.backgroundColor, 'transparent');
  const [disc, tick] = glyph(true);
  assert.equal(disc.backgroundColor, '#756497');
  assert.equal(tick.borderColor, '#ffffff');
});

// 7. 副屏小窗缩小后的「显示画面」胶囊支持自由拖动 + 双向原位锚定
test('7. AgentFloatingPip minimized capsule shares corner anchor bidirectionally and drags across corners', () => {
  const viewport = { width: 400, height: 860, top: 88, bottom: 120 };
  const capsuleBounds = pipPhysics.resolveClosedCapsuleBounds({
    viewportWidth: viewport.width,
    viewportHeight: viewport.height,
    top: viewport.top,
    bottom: viewport.bottom,
    margin: agentPip.PIP_EDGE_MARGIN,
    capsuleWidth: 108,
    capsuleHeight: 38,
  });
  const topStartPos = pipPhysics.cornerPosition('topStart', capsuleBounds);
  const bottomStartPos = pipPhysics.cornerPosition('bottomStart', capsuleBounds);
  assert.equal(topStartPos.x, agentPip.PIP_EDGE_MARGIN);
  assert.equal(topStartPos.y, viewport.top + agentPip.PIP_EDGE_MARGIN);
  assert.equal(bottomStartPos.x, agentPip.PIP_EDGE_MARGIN);
  assert.ok(bottomStartPos.y > topStartPos.y + 400);

  const corners = [];
  const modes = [];
  const baseBg = {
    supported: true,
    installed: false,
    shizukuRunning: false,
    permissionGranted: true,
    connected: true,
    displayId: 9,
    frameAvailable: true,
    state: 'running',
    error: null,
  };
  const h = componentHarness(
    'components/AgentFloatingPip.tsx',
    'AgentFloatingPip',
    {
      model: agentPip.resolveAgentPipViewModel({ background: baseBg, mode: 'hidden', running: true, runBackgroundDisplayId: 9 }),
      frame: 'QUFBQQ==',
      corner: 'topStart',
      viewport,
      onChangeCorner: (next) => corners.push(next),
      onChangeMode: (next) => modes.push(next),
      onOpenSettings: () => {},
      onStop: () => {},
    },
    { '../core/agentPip': agentPip, '../core/pipPhysics': pipPhysics },
  );

  // 最小化胶囊在 topStart 原位出现，并支持拖拽到 bottomStart
  const anchorNode = h.nodes().find((node) => node.props?.testID === 'pip-closed-capsule-anchor');
  assert.ok(anchorNode, 'Minimized capsule must render inside shared draggable Animated anchor');
  assert.equal(anchorNode.props.onMoveShouldSetPanResponder({}, { dx: 2, dy: 2 }), false);
  assert.equal(anchorNode.props.onMoveShouldSetPanResponder({}, { dx: 0, dy: 24 }), true);

  anchorNode.props.onPanResponderGrant({ nativeEvent: {} }, { dx: 0, dy: 0 });
  anchorNode.props.onPanResponderMove({ nativeEvent: {} }, { dx: 0, dy: 620 });
  anchorNode.props.onPanResponderRelease({ nativeEvent: {} }, { dx: 0, dy: 620, vx: 0, vy: 0.4 });
  assert.deepEqual(corners, ['bottomStart']);

  // 轻点胶囊原位展开小窗
  h.button('显示画面，重新打开副屏小窗').props.onPress();
  assert.deepEqual(modes, ['compact']);
});

// 8. 桌面悬浮小圆点：写条消息带截图进草稿 + Android 14+ BAL 合规拉起/通知兜底 + 按住说话与教 Rurea 根治
test('8. Global floating capsule carries tray screenshots on 写条消息, uses BAL-compliant PendingIntent + fallback notification, and fixes voice/teach', () => {
  const controllerKt = read('android/app/src/main/java/com/dshpocket/agent/FloatingCapsuleController.kt');
  // 8.1 写条消息在有收集篮素材时走 dispatch("", draft = true)，并移除重复的「带素材进草稿」
  assert.doesNotMatch(controllerKt, /"带素材进草稿"/);
  assert.match(controllerKt, /if \(running\) "快捷插话" else "写条消息"[\s\S]*?if \(tray\.items\.isNotEmpty\(\)\) dispatch\("", draft = true\) else open\("compose"\)/);

  // 8.2 & 8.4 RureaOverlayInbox 使用 Android 14+ PendingIntent + MODE_BACKGROUND_ACTIVITY_START_ALLOWED + 前台校验与高优可点击通知兜底
  const inboxKt = read('android/app/src/main/java/com/dshpocket/agent/RureaOverlayInbox.kt');
  assert.match(inboxKt, /PendingIntent\.getActivity/);
  assert.match(inboxKt, /MODE_BACKGROUND_ACTIVITY_START_ALLOWED/);
  assert.match(inboxKt, /AppForegroundTracker\.isForeground/);
  assert.match(inboxKt, /postFallbackNotification/);
  assert.match(inboxKt, /后台弹出界面/);
  assert.match(inboxKt, /onLaunchBlocked/);
  assert.match(controllerKt, /onLaunchBlocked\s*=\s*\{/);

  // 8.3 按住说话短按提示、识别中提示、空转写不静默关闭、缺权限/缺识别服务有清晰引导
  assert.match(controllerKt, /请按住「按住说话」不松手说话/);
  assert.match(controllerKt, /正在识别语音…/);
  assert.match(controllerKt, /未识别到语音/);
  assert.match(controllerKt, /open\("voice_permission"/);

  const routerKt = read('android/app/src/main/java/com/dshpocket/agent/VoiceRecognitionRouter.kt');
  assert.match(routerKt, /hasFallback/);
  assert.match(routerKt, /error\(NEEDS_PACK\)/);

  const mainActivityKt = read('android/app/src/main/java/com/dshpocket/MainActivity.kt');
  assert.match(mainActivityKt, /EXTRA_OVERLAY_ROUTE/);

  const butlerIntakeSrc = read('src/screens/useAgentButlerIntake.ts');
  assert.match(butlerIntakeSrc, /next\.route === 'voice_permission'/);
  assert.match(butlerIntakeSrc, /next\.route === 'teach'/);
});
