import {readFileSync} from 'node:fs';
import assert from 'node:assert/strict';
import test from 'node:test';
import vm from 'node:vm';
import ts from 'typescript';
import {componentHarness} from './support/component-harness.mjs';
import { kotlinClass } from './support/kotlin-class.mjs';
import { splitSource } from './support/split-source.mjs';

const read = p => readFileSync(new URL('../' + p, import.meta.url), 'utf8');
function loadPureTs(rel) {
  const {outputText} = ts.transpileModule(read(rel), {
    compilerOptions: {module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2022},
  });
  const mod = {exports: {}};
  new Function('exports', 'module', outputText)(mod.exports, mod);
  return mod.exports;
}
const {
  MINIAPP_AI_MODE_OPTIONS,
  MINIAPP_INSPIRATIONS,
  buildMiniAppAiModePatch,
  buildMiniAppCreateDraft,
  buildMiniAppEditDraft,
  buildMiniAppFixDraft,
  buildMiniAppNetworkTogglePatch,
  buildMiniAppPermissionPromptModel,
  chunkMiniAppPairs,
  classifyMiniAppPinOutcome,
  formatMiniAppBadge,
  formatMiniAppCapabilityBadge,
  formatMiniAppPermissionSummary,
  formatMiniAppVersion,
  formatMissingShortcutNotice,
  hasMiniAppPermissionsMenu,
  isMiniAppPublicNetworkEnabled,
  resolveMiniAppEditSessionRoute,
} = loadPureTs('src/core/miniAppWorkbench.ts');
const {
  setPendingSkillDraft,
  setPendingMiniAppIntent,
  consumePendingSkillDraft,
  consumePendingComposerIntent,
  subscribePendingComposerIntent,
} = loadPureTs('src/core/agentSkills.ts');

const android = 'android/app/src/main/java/com/dshpocket/agent/';
// The page itself is shared with the trial that opens it after a change.
const pageKt = read(android + 'MiniAppPage.kt');
const view = read(android + 'MiniAppView.kt') + pageKt;

test('sandbox rejects external requests/navigation, serves same-origin private media, and exposes data + haptic + photo API', async () => {
  for (const setting of ['allowFileAccess','allowContentAccess','allowFileAccessFromFileURLs','allowUniversalAccessFromFileURLs','javaScriptCanOpenWindowsAutomatically','domStorageEnabled']) assert.ok(view.includes(setting + ' = false'));
  for (const guard of ['blockNetworkLoads = true', 'shouldInterceptRequest', 'shouldOverrideUrlLoading', "connect-src 'none'", "form-action 'none'", "frame-src 'none'", 'withPage(id, lease)', 'MiniAppStore.parseMediaPath']) assert.ok(view.includes(guard));
  assert.ok(view.includes('request?.isForMainFrame == true && request.method == "GET" && request.url.toString() == pageUrl && page.firstLoad.compareAndSet(true, false)'));
  assert.ok(view.includes("img-src 'self' https://$pageHost data:"));
  assert.ok(view.includes('"sandbox allow-scripts allow-forms; default-src'), 'a form may call its own page, form-action keeps it there');
  assert.ok(view.includes('ByteArrayInputStream(page.document)'));
  assert.ok(view.includes('view.loadUrl(pageUrl)'));
  // Clean canvas by default: no permanent local-storage banner, only shown on block or error.
  assert.ok(view.includes('visibility = View.GONE'));
  assert.ok(!view.includes('status.text = "数据仅保存在本机"'));
  assert.ok(view.includes('showStatusBanner("离线保护已拦截" + kind)'));
  assert.ok(view.includes('performHapticFeedback'));
  assert.ok(view.includes('if (reduced || !alive.get())'));

  const raw = view.match(/<script>([\s\S]+?)<\/script>/)[1].replace('$callbackToken', '__testCb').replace('$prelude', '');
  const calls = [];
  const pickRequests = [];
  const fetchRequests = [];
  const audioRequests = [];
  const aiRequests = [];
  const window = {};
  const host = {
    call: json => {calls.push(JSON.parse(json)); return '{"value":true}';},
    pickPhoto: (reqId, optsJson) => {pickRequests.push([reqId, JSON.parse(optsJson)]);},
    fetchPublic: (reqId, url, optsJson) => {fetchRequests.push([reqId, url, JSON.parse(optsJson)]);},
    playAudio: (reqId, url) => {audioRequests.push([reqId, url]);},
    askAI: (reqId, optsJson) => {aiRequests.push([reqId, JSON.parse(optsJson)]);},
  };
  vm.runInNewContext(raw, {window, MiniAppHost: host, addEventListener() {}});
  const api = window.RureaMiniApp;
  assert.deepEqual(Object.keys(api), [
    'getData','setData','listRecords','appendRecord','deleteRecord','getTheme','haptic','deletePhoto','listPhotos','stopAudio','getPermissions','pickPhoto','fetchPublic','playAudio','askAI',
  ]);
  assert.equal(api.setData('volume',250), true);
  assert.equal(api.haptic('success'), true);
  assert.equal(api.haptic(), true);
  assert.equal(api.deletePhoto('img_1'), true);
  assert.equal(api.listPhotos(), true);
  assert.equal(api.stopAudio(), true);
  assert.equal(api.getPermissions(), true);
  // Large payloads (> 32KB) are now supported smoothly, while extreme OOM payloads (> 8MiB) still fail closed.
  const largeEntry = 'x'.repeat(100_000);
  assert.equal(api.appendRecord(largeEntry), true);
  assert.throws(() => api.appendRecord('x'.repeat(8_400_000)));
  assert.equal(calls.length, 8);

  // Async pickPhoto Promise resolves with saved photo metadata or null on cancel.
  const p1 = api.pickPhoto({maxEdge: 1200});
  assert.deepEqual(pickRequests[0], [1, {maxEdge: 1200}]);
  window.__testCb(1, true, {id: 'img_demo', url: '/media/img_demo.jpg', width: 1200, height: 900});
  assert.deepEqual(await p1, {id: 'img_demo', url: '/media/img_demo.jpg', width: 1200, height: 900});

  const p2 = api.pickPhoto();
  window.__testCb(2, true, null);
  assert.equal(await p2, null);

  // Async fetchPublic, playAudio, and askAI Promises propagate results and structured error codes/meta.
  const p3 = api.fetchPublic('https://api.open-meteo.com/v1/forecast', {timeoutMs: 8000});
  assert.deepEqual(fetchRequests[0], [3, 'https://api.open-meteo.com/v1/forecast', {timeoutMs: 8000}]);
  window.__testCb(3, true, {status: 200, ok: true, contentType: 'application/json', text: '{"temp":22}', json: {temp: 22}});
  assert.deepEqual(await p3, {status: 200, ok: true, contentType: 'application/json', text: '{"temp":22}', json: {temp: 22}});

  const p4 = api.playAudio('https://media.merriam-webster.com/audio.mp3');
  assert.deepEqual(audioRequests[0], [4, 'https://media.merriam-webster.com/audio.mp3']);
  window.__testCb(4, true, {playing: true, contentType: 'audio/mpeg'});
  assert.deepEqual(await p4, {playing: true, contentType: 'audio/mpeg'});

  const p5 = api.askAI({prompt: '估算热量', mediaIds: ['img_demo'], jsonMode: true});
  assert.deepEqual(aiRequests[0], [5, {prompt: '估算热量', mediaIds: ['img_demo'], jsonMode: true}]);
  window.__testCb(5, false, {code: 'PERMISSION_REQUIRED', message: '需要授权', meta: {requestId: 'req-1', kind: 'ai', vision: true}});
  await assert.rejects(p5, err => err.code === 'PERMISSION_REQUIRED' && err.meta?.requestId === 'req-1' && err.meta?.vision === true);
});

test('MiniAppPhotoPicker uses system Photo Picker with safe fallback, EXIF handling, and externalDocument guard', () => {
  const picker = read(android + 'MiniAppPhotoPicker.kt');
  for (const part of [
    'MediaStore.ACTION_PICK_IMAGES',
    'Intent.ACTION_GET_CONTENT',
    'react.externalDocument(',
    'ExifInterface',
    'inJustDecodeBounds = true',
    'savePhoto(appId, encoded.bytes)',
    '"/media/$mediaId.jpg"',
  ]) {
    assert.ok(picker.includes(part), `MiniAppPhotoPicker.kt missing: ${part}`);
  }
});

test('MiniAppView injects complete Rurea warm/dark design tokens and editorial base styles', () => {
  for (const token of [
    '--bg:', '--surface:', '--surface-2:', '--border:', '--text:', '--text-muted:',
    '--accent:', '--accent-soft:', '--danger:', '--radius-card:', '--radius-btn:', '--shadow-card:',
    'font-variant-numeric:tabular-nums', 'min-height:44px',
  ]) {
    assert.ok(view.includes(token), `MiniAppView.kt missing design token/rule: ${token}`);
  }
});

test('pinned desktop shortcut, icon rendering, and cold/warm launch routing are wired end-to-end', () => {
  const shortcuts = read(android + 'MiniAppShortcuts.kt');
  for (const part of [
    'ShortcutManagerCompat.isRequestPinShortcutSupported',
    'ShortcutManagerCompat.requestPinShortcut',
    'IconCompat.createWithAdaptiveBitmap',
    'SplashActivity::class.java',
    'MiniAppShortcutContract.parseLaunchId',
    'fun renderIcon(',
    'fun renderPhotoIcon(',
    'fun enrichSummaryWithIconUri(',
    'fun enrichListWithIconUris(',
  ]) {
    assert.ok(shortcuts.includes(part), `MiniAppShortcuts.kt missing: ${part}`);
  }
  const runtime = kotlinClass('AgentRuntime');
  assert.ok(runtime.includes('MiniAppIconAttachmentLoader'));
  assert.ok(runtime.includes('uploads/'));
  const moduleKt = kotlinClass('AgentModule');
  assert.ok(moduleKt.includes('MiniAppShortcuts.enrichListWithIconUris('));
  assert.ok(splitSource('src/screens/MiniAppsScreen.tsx').includes('app.iconUri'));
  assert.ok(read('src/components/AgentThreadMessageRow.tsx').includes('app.iconUri'));
  const splash = read('android/app/src/main/java/com/dshpocket/SplashActivity.kt');
  assert.ok(splash.includes('MiniAppShortcuts.isMiniAppLaunch(intent)'));
  assert.ok(splash.includes('MiniAppShortcuts.forwardLaunch(source, next)'));
  const mainActivity = read('android/app/src/main/java/com/dshpocket/MainActivity.kt');
  assert.ok(mainActivity.includes('MiniAppLaunchInbox.capture(incoming)'));
  assert.ok(mainActivity.includes('"miniapp_shortcut_open"'));
  const intake = read('src/screens/useAgentButlerIntake.ts');
  assert.ok(intake.includes('miniApps.takeLaunch()'));
  assert.ok(intake.includes("'rureaMiniAppLaunch'"));
  assert.ok(intake.includes('missingShortcutId'));
  const rureaApp = read('src/rurea/RureaApp.tsx');
  assert.ok(rureaApp.includes('missingShortcutId'));
});

test('assistant cards, quick creator workbench, 2-col shelf, and runner actions stay intact', () => {
  const screen = splitSource('src/screens/MiniAppsScreen.tsx');
  for (const action of [
    '一句话造个小工具', '去生成', '打开小工具', '放到桌面', '继续改', '放桌面',
    '导入定义包', '导出定义包', '查看数据', '清空数据', '删除小工具',
  ]) {
    assert.ok(screen.includes(action), `MiniAppsScreen.tsx missing: ${action}`);
  }
  for (const part of [
    'useDialog()', "style: 'destructive'", 'useMotionPreference()', 'minHeight: 44',
    "nav.push('MiniAppRunner'", 'MotionModal', 'setPendingSkillDraft',
  ]) {
    assert.ok(screen.includes(part), `MiniAppsScreen.tsx missing: ${part}`);
  }
  assert.ok(read('src/components/AgentThreadMessageRow.tsx').includes('message.miniApps?.map'));
  assert.ok(read('src/screens/AgentButlerScreen.tsx').includes("nav.push('MiniApps')"));
  assert.ok(kotlinClass('AgentRuntime').includes('miniAppCards.values.toList()'));
});

test('workbench pure helpers format creation/edit drafts, badges, pairs, and missing shortcut notices', () => {
  assert.equal(MINIAPP_INSPIRATIONS.length, 4);
  assert.deepEqual(
    MINIAPP_INSPIRATIONS.map(item => item.label),
    ['每日喝水打卡', '今天吃什么转盘', '极简记账', '倒数日'],
  );
  assert.equal(buildMiniAppCreateDraft('   '), '');
  const created = buildMiniAppCreateDraft('做一个番茄钟');
  assert.ok(created.includes('miniapp_create'));
  assert.ok(created.includes('做一个番茄钟'));
  assert.ok(created.includes('RureaMiniApp.haptic()'));

  const edited = buildMiniAppEditDraft({id: 'water_log', name: '每日喝水打卡'});
  assert.ok(edited.includes('water_log'));
  assert.ok(edited.includes('每日喝水打卡'));
  assert.ok(edited.includes('miniapp_read_source') && edited.includes('miniapp_patch'));

  const at = new Date(2026, 11, 3, 9, 5).getTime();
  assert.deepEqual(formatMiniAppVersion({version: 3, updatedAt: at, note: '打卡按钮改大'}), {
    title: '第 3 版 · 12 月 3 日 09:05', detail: '之后的改动：打卡按钮改大',
  });
  assert.equal(formatMiniAppVersion({version: 1, updatedAt: at}).detail, '之后又改过一次');

  assert.equal(formatMiniAppBadge({recordCount: 5, kvCount: 2}), '5 条记录');
  assert.equal(formatMiniAppBadge({recordCount: 0, kvCount: 3}), '3 项数据');
  assert.equal(formatMiniAppBadge({recordCount: 0, kvCount: 0}), '离线就绪');

  assert.deepEqual(chunkMiniAppPairs([]), []);
  assert.deepEqual(chunkMiniAppPairs(['a']), [['a', null]]);
  assert.deepEqual(chunkMiniAppPairs(['a', 'b', 'c']), [['a', 'b'], ['c', null]]);

  assert.equal(formatMissingShortcutNotice(undefined), '');
  assert.ok(formatMissingShortcutNotice('deleted_app').includes('已删除'));
});

test('assistant card opens exactly the app attached to the message', () => {
  const app = {id:'water', name:'喝水记录', icon:'杯', description:'本地记录'};
  const opened = [];
  const h = componentHarness('components/AgentThreadMessageRow.tsx', 'AgentAssistantBubble', {
    message: {role:'assistant', text:'', at:1, miniApps:[app]}, styles:{}, onOpenMiniApp: value => opened.push(value.id),
  }, {'./MarkdownView': {}, './AgentDeliverableCard': {}, './AgentMessageAttachments': {}, './clipboard': {}});
  assert.ok(h.text().includes('喝水记录'));
  h.button('打开小工具').props.onPress();
  assert.deepEqual(opened,['water']);
});

test('migration validates the optional mini app snapshot before journaling and SAF bounds content', () => {
  const backup = read(android + 'LocalConfiguration.kt');
  assert.ok(backup.includes('if (data.has("miniApps"))'));
  assert.ok(backup.indexOf('MiniAppStore.validateSnapshot') < backup.indexOf('atomicWriteBytes(journal'));
  assert.ok(backup.includes('apps?.let(miniApps::restore)'));
  const picker = read(android + 'MiniAppDocuments.kt');
  for (const part of ['ACTION_OPEN_DOCUMENT','ACTION_CREATE_DOCUMENT','MiniAppStore.PACKAGE_BYTES','importNew(raw)','decodeToString(throwOnInvalidSequence = true)']) assert.ok(picker.includes(part));
});

test('R27.28 pin permission outcome classification and MIUI OP_INSTALL_SHORTCUT detection + settings UI are wired', () => {
  const denied = classifyMiniAppPinOutcome({
    supported: true,
    requested: false,
    permissionDenied: true,
    permissionState: 'denied',
    message: '当前系统拦截了「桌面快捷方式」权限',
  });
  assert.equal(denied.kind, 'permission_denied');
  assert.equal(denied.showSettingsAction, true);

  const unsupported = classifyMiniAppPinOutcome({
    supported: false,
    requested: false,
    message: '当前手机桌面暂不支持',
  });
  assert.equal(unsupported.kind, 'unsupported');
  assert.equal(unsupported.showSettingsAction, false);

  const requested = classifyMiniAppPinOutcome({
    supported: true,
    requested: true,
    permissionState: 'ask',
    message: '已向桌面发送请求',
  });
  assert.equal(requested.kind, 'requested');
  assert.equal(requested.showSettingsAction, true);

  const rejected = classifyMiniAppPinOutcome({
    supported: true,
    requested: false,
    message: '桌面未接受添加请求',
  });
  assert.equal(rejected.kind, 'rejected');
  assert.equal(rejected.showSettingsAction, true);

  const shortcuts = read(android + 'MiniAppShortcuts.kt');
  for (const token of [
    'checkPinPermission',
    'MIUI_OP_INSTALL_SHORTCUT',
    'checkOpNoThrow',
    'permissionDenied',
    'openShortcutPermissionSettings',
    'miui.intent.action.APP_PERM_EDITOR',
    'ACTION_APPLICATION_DETAILS_SETTINGS',
  ]) {
    assert.ok(shortcuts.includes(token), `MiniAppShortcuts.kt missing: ${token}`);
  }
  const screen = splitSource('src/screens/MiniAppsScreen.tsx');
  assert.ok(screen.includes('去开启权限'));
  assert.ok(screen.includes('没看到弹窗？去开权限'));
  assert.ok(screen.includes('openShortcutSettings'));
  const moduleKt = kotlinClass('AgentModule');
  assert.ok(moduleKt.includes('openShortcutPermissionSettings'));
  assert.ok(moduleKt.includes('"openShortcutSettings"'));
});

test('R27.28 continue-edit routes to source session when alive, creates dedicated session when deleted or legacy', () => {
  const sessions = [
    {id: 'sess_current', buddyId: null},
    {id: 'sess_creator', buddyId: 'buddy_rurea'},
  ];

  // 1. Original session exists and differs from active -> switchSession
  assert.deepEqual(
    resolveMiniAppEditSessionRoute({
      sourceSessionId: 'sess_creator',
      activeSessionId: 'sess_current',
      sessions,
      miniAppName: '四级背词机',
    }),
    {action: 'switch', targetSessionId: 'sess_creator'},
  );

  // 2. Original session is already active -> keep
  assert.deepEqual(
    resolveMiniAppEditSessionRoute({
      sourceSessionId: 'sess_creator',
      activeSessionId: 'sess_creator',
      sessions,
      miniAppName: '四级背词机',
    }),
    {action: 'keep', targetSessionId: 'sess_creator'},
  );

  // 3. Original session was deleted -> createSession with descriptive title
  assert.deepEqual(
    resolveMiniAppEditSessionRoute({
      sourceSessionId: 'sess_deleted',
      activeSessionId: 'sess_current',
      sessions,
      miniAppName: '四级背词机',
    }),
    {action: 'create', newSessionTitle: '小工具 · 四级背词机'},
  );

  // 4. Legacy mini app without sourceSessionId -> createSession
  assert.deepEqual(
    resolveMiniAppEditSessionRoute({
      sourceSessionId: null,
      activeSessionId: 'sess_current',
      sessions,
      miniAppName: '极简记账',
    }),
    {action: 'create', newSessionTitle: '小工具 · 极简记账'},
  );

  // Pending intent pub/sub & backward compatibility with setPendingSkillDraft
  let notified = 0;
  const unsub = subscribePendingComposerIntent(() => { notified += 1; });
  setPendingMiniAppIntent({
    draft: '请修改小工具',
    mode: 'edit',
    miniAppId: 'cet4',
    miniAppName: '四级背词机',
    sourceSessionId: 'sess_creator',
  });
  assert.equal(notified, 1);
  const consumed = consumePendingComposerIntent();
  assert.equal(consumed?.mode, 'edit');
  assert.equal(consumed?.sourceSessionId, 'sess_creator');
  assert.equal(consumePendingComposerIntent(), null);

  setPendingSkillDraft('传统技能草稿');
  assert.equal(notified, 2);
  assert.equal(consumePendingSkillDraft(), '传统技能草稿');
  unsub();

  // Cross-layer wiring checks
  const intake = read('src/screens/useAgentButlerIntake.ts');
  assert.ok(intake.includes('resolveMiniAppEditSessionRoute'));
  assert.ok(intake.includes('agentClient.switchSession'));
  assert.ok(intake.includes('agentClient.createSession'));
  assert.ok(intake.includes('subscribePendingComposerIntent'));
  const runtimeKt = kotlinClass('AgentRuntime');
  assert.ok(runtimeKt.includes('sourceSessionId = targetSessionId'));
});

test('R27.29 Leg 1 controlled public network, audio, askAI bridge, permission broker, and AgentModule contracts stay wired without weakening offline CSP', () => {
  // Offline WebView sandbox remains strictly locked down.
  assert.ok(view.includes('blockNetworkLoads = true'));
  assert.ok(view.includes("connect-src 'none'"));
  assert.ok(view.includes("script-src 'unsafe-inline'"));
  assert.ok(view.includes('setOnTouchListener'));
  assert.ok(view.includes('流云正在思考…'));
  assert.ok(view.includes('topPermissionRequest'));
  assert.ok(view.includes('onPermissionRequest'));
  assert.ok(view.includes('permissionPromptEnabled'));
  assert.ok(view.includes('MiniAppPermissionBroker'));

  const publicClient = read(android + 'MiniAppPublicClient.kt');
  for (const part of [
    'instanceFollowRedirects = false',
    'validateResolvedAddresses',
    'validateRedirect',
    'SSRF_BLOCKED',
    'class MiniAppAudioPlayer',
    'MAX_TEXT_BYTES',
    'MAX_AUDIO_BYTES',
  ]) {
    assert.ok(publicClient.includes(part), `MiniAppPublicClient.kt missing: ${part}`);
  }

  const aiExec = read(android + 'MiniAppAiExecutor.kt');
  for (const part of [
    'VISION_UNSUPPORTED',
    'isVisionUnsupportedModelFailure',
    'tools = emptyList()',
    'resolvePhoto(appId, safeMid)',
    'cancelInFlight()',
  ]) {
    assert.ok(aiExec.includes(part), `MiniAppAiExecutor.kt missing: ${part}`);
  }

  const moduleKt = kotlinClass('AgentModule');
  for (const part of [
    '"getPermissions"',
    'fun setMiniAppPermissions(',
    'fun resolveMiniAppPermissionRequest(',
    'MiniAppPermissionBroker',
  ]) {
    assert.ok(moduleKt.includes(part), `AgentModule.kt missing: ${part}`);
  }

  const miniAppsTs = read('src/core/miniApps.ts');
  for (const part of [
    'MiniAppCapabilityTier',
    'MiniAppAiMode',
    'MiniAppPermissionGrant',
    'MiniAppPermissionRequestEvent',
    'getPermissions:',
    'setPermissions:',
    'resolvePermissionRequest:',
  ]) {
    assert.ok(miniAppsTs.includes(part), `miniApps.ts missing: ${part}`);
  }
});

test('R27.29 Leg 2 capability badges, offline zero-clutter menu visibility, and permission patch helpers', () => {
  // 1. Offline app: badge is 纯离线 and NEVER shows permission settings menu.
  const offlineApp = {capabilityTier: 'offline'};
  assert.equal(hasMiniAppPermissionsMenu(offlineApp), false);
  assert.equal(formatMiniAppCapabilityBadge(offlineApp).label, '纯离线');
  assert.equal(formatMiniAppCapabilityBadge(offlineApp).pillText, '纯离线');
  assert.equal(formatMiniAppCapabilityBadge(offlineApp).tone, 'neutral');

  // 2. Network-only app: badge is 联网 (待授权 / 已开启 / 已暂停) and shows permission menu.
  const netDeclared = {
    network: {
      domains: [{host: 'api.open-meteo.com', reason: '查询实时天气'}],
    },
  };
  assert.equal(
    hasMiniAppPermissionsMenu({capabilityTier: 'network', declaredPermissions: netDeclared}),
    true,
  );
  assert.equal(
    formatMiniAppCapabilityBadge({
      capabilityTier: 'network',
      declaredPermissions: netDeclared,
      permissionGrant: {aiMode: 'unset', networkAllowed: false, allowedDomains: []},
    }).pillText,
    '联网 · 待授权',
  );
  assert.equal(
    formatMiniAppCapabilityBadge({
      capabilityTier: 'network',
      declaredPermissions: netDeclared,
      permissionGrant: {aiMode: 'unset', networkAllowed: true, allowedDomains: []},
    }).pillText,
    '联网',
  );
  assert.equal(
    formatMiniAppCapabilityBadge({
      capabilityTier: 'network',
      declaredPermissions: netDeclared,
      permissionGrant: {aiMode: 'unset', networkAllowed: false, allowedDomains: [], networkPaused: true},
    }).tone,
    'paused',
  );

  // 3. AI_NETWORK app: badge is AI · 联网, supports 4 AI modes + independent public network toggle.
  const aiNetDeclared = {
    ai: {enabled: true, vision: true, reason: '拍照识别食物热量'},
    network: {domains: [{host: 'dict.youdao.com', reason: '播放真人发音'}]},
  };
  assert.equal(MINIAPP_AI_MODE_OPTIONS.map(o => o.mode).join(','), 'full,manual,ask,paused');
  const fullGrant = buildMiniAppAiModePatch(undefined, 'full', aiNetDeclared);
  assert.equal(fullGrant.aiMode, 'full');
  assert.equal(fullGrant.networkAllowed, true);
  assert.equal(fullGrant.networkPaused, false);
  assert.equal(isMiniAppPublicNetworkEnabled(fullGrant, aiNetDeclared), true);

  // Independently pausing public network in FULL mode keeps AI FULL while turning network off.
  const fullNetOff = buildMiniAppNetworkTogglePatch(fullGrant, false, aiNetDeclared);
  assert.equal(fullNetOff.aiMode, 'full');
  assert.equal(fullNetOff.networkAllowed, false);
  assert.equal(fullNetOff.networkPaused, true);
  assert.equal(isMiniAppPublicNetworkEnabled(fullNetOff, aiNetDeclared), false);
  assert.ok(formatMiniAppPermissionSummary({
    capabilityTier: 'ai_network',
    declaredPermissions: aiNetDeclared,
    permissionGrant: fullNetOff,
  }).includes('公开联网已暂停'));

  // Re-enabling public network clears networkPaused cleanly.
  const fullNetOn = buildMiniAppNetworkTogglePatch(fullNetOff, true, aiNetDeclared);
  assert.equal(fullNetOn.networkAllowed, true);
  assert.equal(fullNetOn.networkPaused, false);
  assert.equal(isMiniAppPublicNetworkEnabled(fullNetOn, aiNetDeclared), true);

  const pausedAi = formatMiniAppCapabilityBadge({
    capabilityTier: 'ai_network',
    declaredPermissions: aiNetDeclared,
    permissionGrant: {aiMode: 'paused', networkAllowed: false, allowedDomains: []},
  });
  assert.equal(pausedAi.label, 'AI · 联网');
  assert.equal(pausedAi.tone, 'paused');
});

test('R27.29 Leg 2 runtime permission modal decision matrix and UI/prompt wiring', () => {
  const aiDeclared = {
    ai: {enabled: true, vision: true, reason: '拍照估算食物热量'},
    network: {
      domains: [
        {host: 'api.open-meteo.com', reason: '查询实时天气'},
        {host: 'dict.youdao.com', reason: '播放真人发音'},
      ],
    },
  };

  // 1. First-time AI request with vision
  const firstAi = buildMiniAppPermissionPromptModel(
    {requestId: 'r1', appId: 'food', kind: 'ai', reason: '拍照估算食物热量', vision: true, askEveryTime: false},
    '热量日记',
    undefined,
    aiDeclared,
  );
  assert.equal(firstAi.title, '「热量日记」想调用你的流云 AI');
  assert.ok(firstAi.transparencyNotice.includes('消耗模型额度'));
  assert.ok(firstAi.visionNotice?.includes('照片'));
  assert.deepEqual(
    firstAi.actions.map(a => a.id),
    ['manual', 'full', 'ask', 'deny'],
  );
  assert.equal(firstAi.actions[0].decision.approved, true);
  assert.equal(firstAi.actions[0].decision.grant?.aiMode, 'manual');
  assert.equal(firstAi.actions[1].decision.grant?.aiMode, 'full');
  assert.equal(firstAi.actions[1].decision.grant?.networkAllowed, true);
  assert.equal(firstAi.actions[2].decision.allowOnce, true);
  assert.equal(firstAi.actions[2].decision.grant?.aiMode, 'ask');
  assert.equal(firstAi.actions[3].decision.approved, false);

  // 2. askEveryTime AI request
  const askAi = buildMiniAppPermissionPromptModel(
    {requestId: 'r2', appId: 'food', kind: 'ai', reason: '生成食谱', vision: false, askEveryTime: true},
    '热量日记',
    {aiMode: 'ask', networkAllowed: false, allowedDomains: []},
    aiDeclared,
  );
  assert.deepEqual(
    askAi.actions.map(a => a.id),
    ['allow_once', 'switch_full', 'deny'],
  );
  assert.equal(askAi.actions[0].decision.allowOnce, true);
  assert.equal(askAi.actions[1].decision.grant?.aiMode, 'full');
  assert.equal(askAi.actions[2].decision.approved, false);

  // 3. Public network / audio request merges approved hosts safely
  const netPrompt1 = buildMiniAppPermissionPromptModel(
    {requestId: 'r3', appId: 'food', kind: 'network', host: 'api.open-meteo.com', reason: '查询实时天气', vision: false, askEveryTime: false},
    '热量日记',
    {aiMode: 'manual', networkAllowed: false, allowedDomains: []},
    aiDeclared,
  );
  assert.equal(netPrompt1.title, '「热量日记」想连接公开网络');
  assert.ok(netPrompt1.transparencyNotice.includes('不消耗你的模型额度'));
  assert.equal(netPrompt1.host, 'api.open-meteo.com');
  assert.deepEqual(netPrompt1.actions.map(a => a.id), ['allow_always', 'allow_once', 'deny']);
  assert.deepEqual(netPrompt1.actions[0].decision.grant?.allowedDomains, ['api.open-meteo.com']);
  assert.equal(netPrompt1.actions[0].decision.grant?.domainScopeRestricted, true);

  // Approving the second declared domain lifts domainScopeRestricted cleanly
  const netPrompt2 = buildMiniAppPermissionPromptModel(
    {requestId: 'r4', appId: 'food', kind: 'audio', host: 'dict.youdao.com', reason: '播放真人发音', vision: false, askEveryTime: false},
    '热量日记',
    {aiMode: 'manual', networkAllowed: true, allowedDomains: ['api.open-meteo.com'], domainScopeRestricted: true},
    aiDeclared,
  );
  assert.equal(netPrompt2.actions[0].decision.grant?.networkAllowed, true);
  assert.equal(netPrompt2.actions[0].decision.grant?.domainScopeRestricted, false);

  // 4. UI and runtime prompt wiring checks
  const screen = splitSource('src/screens/MiniAppsScreen.tsx');
  for (const token of [
    '本地优先 · 权限可控',
    'hasMiniAppPermissionsMenu',
    '权限管理',
    'MiniAppPermissionsEditor',
    'permissionPromptEnabled',
    'onPermissionRequest={handlePermissionRequest}',
    'resolvePermissionRequest',
    'settlePermissionRequest',
    'MINIAPP_AI_MODE_OPTIONS',
    '公开联网（不消耗模型额度）',
  ]) {
    assert.ok(screen.includes(token), `MiniAppsScreen.tsx missing Leg 2 UI token: ${token}`);
  }
  const runtimeKt = kotlinClass('AgentRuntime');
  assert.ok(runtimeKt.includes('MiniAppPromptGuide.PACK_GUIDE'));
});

test('the version list says what each change did and restores only after a confirmation', async () => {
  const calls = [];
  const dialogs = [];
  const app = {id: 'water', name: '每日喝水', icon: '杯', description: '', version: 4, olderVersions: 2};
  const bridge = {
    manageMiniApp: async (op, id) => {
      calls.push([op, id]);
      if (op === 'list') return JSON.stringify([app, {id: 'sleep', name: '睡眠', icon: '月', description: '', version: 1}]);
      if (op === 'versions') return JSON.stringify([
        {version: 3, name: '每日喝水', updatedAt: 1_700_000_000_000, chars: 9, note: '标题换成蓝色'},
        {version: 1, name: '每日喝水', updatedAt: 1_600_000_000_000, chars: 8},
      ]);
      return 'true';
    },
    restoreMiniAppVersion: async (id, version) => { calls.push(['restore', id, version]); return JSON.stringify(app); },
  };
  const settle = () => new Promise(resolve => setTimeout(resolve, 0));
  const h = componentHarness('screens/MiniAppsScreen.tsx', 'MiniAppsScreen', {active: true}, {
    'react-native': {requireNativeComponent: name => name, Pressable: 'Pressable'},
    'react-native-safe-area-context': {useSafeAreaInsets: () => ({bottom: 0})},
    '../components/Header': {Header: 'Header'},
    '../components/MotionModal': {MotionModal: 'MotionModal', SheetPanel: 'SheetPanel', SheetScrim: 'SheetScrim', SheetContentScrollView: 'SheetContentScrollView'},
    '../components/MotionPressable': {MotionPressable: 'Pressable'},
    '../components/RureaDialog': {useDialog: () => (title, message, buttons) => dialogs.push({title, message, buttons})},
    '../nav/NavHost': {useNav: () => ({push() {}, popToRoot() {}})},
    '../design/typography': {typography: {}},
    './outpostBridge': {getOutpostAgentNative: () => bridge},
  });
  h.effects.forEach(run => run());
  await settle();
  h.render();

  h.button('更多操作 睡眠').props.onPress();
  h.render();
  assert.equal(h.button('历史版本'), undefined, 'an app that was never changed has nothing to go back to');
  h.button('更多操作 每日喝水').props.onPress();
  h.render();
  h.button('历史版本').props.onPress();
  await settle();
  h.render();
  assert.match(h.text(), /第 3 版/);
  assert.match(h.text(), /之后的改动：标题换成蓝色/);

  h.button('恢复到第 3 版').props.onPress();
  assert.ok(!calls.some(call => call[0] === 'restore'), 'nothing changes before the confirmation');
  assert.match(dialogs[0].title, /第 3 版/);
  assert.match(dialogs[0].message, /已有数据不变/);
  dialogs[0].buttons.find(button => button.text === '恢复').onPress();
  await settle();
  assert.deepEqual(calls.find(call => call[0] === 'restore'), ['restore', 'water', 3]);
  assert.equal(calls.filter(call => call[0] === 'list').length, 2, 'the shelf is read again');
});

/** Runs the script every mini app starts with. `fire` calls what it listens to on the page. */
function startPage(host = {}) {
  const raw = pageKt.match(/<script>([\s\S]+?)<\/script>/)[1].replace('$callbackToken', '__testCb').replace('$prelude', '');
  const problems = [];
  const window = {};
  const heard = {};
  vm.runInNewContext(raw, {
    window,
    MiniAppHost: {call: () => '{"error":"坏了"}', blocked() {}, problem: json => problems.push(JSON.parse(json)), ...host},
    addEventListener: (type, run) => { (heard[type] ??= []).push(run); },
  });
  return {window, problems, fire: (type, event) => heard[type].forEach(run => run(event))};
}
const element = (tagName, fields = {}) => {
  const el = {tagName, type: '', innerText: '', getAttribute: () => null, ...fields};
  el.closest = () => el;
  return el;
};

test('a mini app reports what goes wrong, with the place and the button pressed before it', () => {
  const {problems, fire, window} = startPage();
  fire('error', {message: 'Uncaught SyntaxError: x', lineno: 40, colno: 3});
  assert.deepEqual(problems[0], {kind: 'error', message: 'Uncaught SyntaxError: x', after: '', line: 40, col: 3, stack: ''});

  fire('click', {target: element('BUTTON', {innerText: ' 保存 '})});
  fire('error', {message: 'Uncaught TypeError: y', lineno: 41, colno: 1, error: {stack: 'TypeError: y\n at index.html:41:1'}});
  assert.equal(problems[1].after, '保存');
  assert.match(problems[1].stack, /index\.html:41:1/);
  // A picture that does not load is no script error.
  fire('error', {target: element('IMG')});
  assert.equal(problems.length, 2);

  fire('unhandledrejection', {reason: Object.assign(new Error('没有网络'), {code: 'NETWORK_ERROR'})});
  fire('unhandledrejection', {reason: 'plain text'});
  fire('unhandledrejection', {});
  assert.deepEqual(problems.slice(2).map(p => [p.kind, p.message, p.code]), [
    ['rejection', 'Error: 没有网络', 'NETWORK_ERROR'], ['rejection', 'plain text', ''], ['rejection', '', ''],
  ]);

  assert.equal(window.confirm('删除？'), false);
  assert.equal(window.prompt('名字'), null);
  assert.equal(window.alert('好了'), undefined);
  assert.deepEqual(problems.slice(5).map(p => [p.kind, p.message]), [['dialog', 'confirm'], ['dialog', 'prompt'], ['dialog', 'alert']]);
  fire('securitypolicyviolation', {blockedURI: 'https://cdn.example.com/a.js', effectiveDirective: 'script-src-elem', lineNumber: 9});
  assert.equal(problems.at(-1).message, 'https://cdn.example.com/a.js (script-src-elem)');
});

test('what the user typed is never in a report, and a page that fails in a loop does not flood it', () => {
  const {problems, fire} = startPage();
  fire('click', {target: element('INPUT', {type: 'text', value: '我的秘密', placeholder: '写点什么'})});
  fire('error', {message: 'a'});
  fire('click', {target: element('INPUT', {type: 'password', value: '1234'})});
  fire('error', {message: 'b'});
  fire('click', {target: element('INPUT', {type: 'submit', value: '提交'})});
  fire('error', {message: 'c'});
  assert.deepEqual(problems.map(p => p.after), ['写点什么', 'password', '提交']);
  for (let i = 0; i < 500; i++) fire('error', {message: 'again'});
  assert.equal(problems.filter(p => p.message === 'again').length, 20);
  for (let i = 0; i < 500; i++) fire('error', {message: 'other ' + i});
  assert.ok(problems.length < 40);
  // The report itself must never be what breaks the page.
  startPage({problem() { throw new Error('closed'); }}).fire('error', {message: 'x'});
});

test('the trial shares the page with the user but never the records, the network or the model', () => {
  const trial = read(android + 'MiniAppTrialRunner.kt');
  assert.ok(trial.includes('MiniAppPage(') && trial.includes('MiniAppPage.lockDown(') && trial.includes('MiniAppPage.Client('));
  assert.ok(trial.includes('store.copyTo(appId'));
  assert.ok(trial.includes('MiniAppBridge(\n                    copy, appId'));
  for (const real of ['MiniAppPublicClient', 'MiniAppAiExecutor', 'MiniAppAudioPlayer', 'MiniAppPhotoPicker', 'performHapticFeedback']) {
    assert.ok(!trial.includes(real), `the trial must not use ${real}`);
  }
  const run = read(android + 'AgentRuntimeRun.kt');
  assert.ok(run.includes('trial = miniAppTrial') && run.includes('problems = miniAppProblems'));
  assert.ok(read(android + 'MiniAppView.kt').includes('override fun onRenderProcessGone'));
});

test('an app that fails while it is open says so once and leads to the chat', async () => {
  const drafts = [];
  let left = 0;
  const h = componentHarness('screens/MiniAppRunner.tsx', 'MiniAppRunner', {id: 'water', title: '喝水', sourceSessionId: 's1'}, {
    'react-native': {requireNativeComponent: name => name, Pressable: 'Pressable'},
    'react-native-safe-area-context': {useSafeAreaInsets: () => ({bottom: 0})},
    '../components/Header': {Header: 'Header'},
    '../components/MotionModal': {MotionModal: 'MotionModal', SheetPanel: 'SheetPanel', SheetScrim: 'SheetScrim', SheetContentScrollView: 'SheetContentScrollView'},
    '../components/MotionPressable': {MotionPressable: 'Pressable'},
    '../components/RureaDialog': {useDialog: () => () => {}},
    '../nav/NavHost': {useNav: () => ({push() {}, popToRoot() { left++; }})},
    '../core/agentSkills': {setPendingMiniAppIntent: intent => drafts.push(intent)},
    '../design/typography': {typography: {}},
    './outpostBridge': {getOutpostAgentNative: () => ({})},
  });
  const runner = () => h.find(node => node.type === 'RureaMiniAppView');
  assert.doesNotMatch(h.text(), /出了点错/);
  runner().props.onProblem();
  h.render();
  assert.match(h.text(), /小工具出了点错/);
  const notice = h.find(node => [node.props?.style].flat(9).some(style => style?.position === 'absolute' && style.top === 0 && style.elevation));
  assert.ok(notice, 'the notice lies over the page: it may not push a button away under the finger');
  h.button('去聊天里修').props.onPress();
  await new Promise(resolve => setTimeout(resolve, 0));
  assert.equal(drafts.length, 1);
  assert.equal(drafts[0].sourceSessionId, 's1');
  assert.match(drafts[0].draft, /errors_while_used/);
  assert.equal(left, 1);
  h.button('先不管').props.onPress();
  h.render();
  runner().props.onProblem();
  h.render();
  assert.doesNotMatch(h.text(), /出了点错/, 'dismissed once is enough for this opening');
  assert.equal(drafts.length, 1);
});

test('the request to repair names the app, keeps the data and leaves the error text to the tool', () => {
  const draft = buildMiniAppFixDraft({id: 'water', name: ' 喝水 '});
  for (const part of ['「喝水」', 'miniappId: water', 'miniapp_read_source', 'errors_while_used', 'miniapp_patch', '已有数据都保持不变']) assert.ok(draft.includes(part), part);
  const row = read('src/components/AgentThreadMessageRow.tsx');
  assert.ok(row.includes('app.checkProblems ?'));
});
