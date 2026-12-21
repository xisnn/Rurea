import {readFileSync} from 'node:fs';
import assert from 'node:assert/strict';
import test from 'node:test';
import vm from 'node:vm';
import ts from 'typescript';
import {componentHarness} from './support/component-harness.mjs';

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
  MINIAPP_INSPIRATIONS,
  buildMiniAppCreateDraft,
  buildMiniAppEditDraft,
  chunkMiniAppPairs,
  classifyMiniAppPinOutcome,
  formatMiniAppBadge,
  formatMissingShortcutNotice,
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
const view = read(android + 'MiniAppView.kt');

test('sandbox rejects external requests/navigation, serves same-origin private media, and exposes data + haptic + photo API', async () => {
  for (const setting of ['allowFileAccess','allowContentAccess','allowFileAccessFromFileURLs','allowUniversalAccessFromFileURLs','javaScriptCanOpenWindowsAutomatically','domStorageEnabled']) assert.ok(view.includes(setting + ' = false'));
  for (const guard of ['blockNetworkLoads = true', 'shouldInterceptRequest', 'shouldOverrideUrlLoading', "connect-src 'none'", "form-action 'none'", "frame-src 'none'", 'withPage(id, lease)', 'MiniAppStore.parseMediaPath']) assert.ok(view.includes(guard));
  assert.ok(view.includes('request?.isForMainFrame == true && request.method == "GET" && request.url.toString() == pageUrl && firstLoad.compareAndSet(true, false)'));
  assert.ok(view.includes("img-src 'self' https://$pageHost data:"));
  assert.ok(view.includes('ByteArrayInputStream(document)'));
  assert.ok(view.includes('view.loadUrl(pageUrl)'));
  // Clean canvas by default: no permanent local-storage banner, only shown on block or error.
  assert.ok(view.includes('visibility = View.GONE'));
  assert.ok(!view.includes('status.text = "数据仅保存在本机"'));
  assert.ok(view.includes('showStatusBanner("离线保护已拦截" + kind)'));
  assert.ok(view.includes('performHapticFeedback'));
  assert.ok(view.includes('if (reduced || !alive.get())'));

  const raw = view.match(/<script>([\s\S]+?)<\/script>/)[1].replace('$callbackToken', '__testCb');
  const calls = [];
  const pickRequests = [];
  const window = {};
  const host = {
    call: json => {calls.push(JSON.parse(json)); return '{"value":true}';},
    pickPhoto: (reqId, optsJson) => {pickRequests.push([reqId, JSON.parse(optsJson)]);},
  };
  vm.runInNewContext(raw, {window, MiniAppHost: host, addEventListener() {}});
  const api = window.RureaMiniApp;
  assert.deepEqual(Object.keys(api), [
    'getData','setData','listRecords','appendRecord','deleteRecord','getTheme','haptic','deletePhoto','listPhotos','pickPhoto',
  ]);
  assert.equal(api.setData('volume',250), true);
  assert.equal(api.haptic('success'), true);
  assert.equal(api.haptic(), true);
  assert.equal(api.deletePhoto('img_1'), true);
  assert.equal(api.listPhotos(), true);
  // Large payloads (> 32KB) are now supported smoothly, while extreme OOM payloads (> 8MiB) still fail closed.
  const largeEntry = 'x'.repeat(100_000);
  assert.equal(api.appendRecord(largeEntry), true);
  assert.throws(() => api.appendRecord('x'.repeat(8_400_000)));
  assert.equal(calls.length, 6);

  // Async pickPhoto Promise resolves with saved photo metadata or null on cancel.
  const p1 = api.pickPhoto({maxEdge: 1200});
  assert.deepEqual(pickRequests[0], [1, {maxEdge: 1200}]);
  window.__testCb(1, true, {id: 'img_demo', url: '/media/img_demo.jpg', width: 1200, height: 900});
  assert.deepEqual(await p1, {id: 'img_demo', url: '/media/img_demo.jpg', width: 1200, height: 900});

  const p2 = api.pickPhoto();
  window.__testCb(2, true, null);
  assert.equal(await p2, null);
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
  const runtime = read(android + 'AgentRuntime.kt');
  assert.ok(runtime.includes('MiniAppIconAttachmentLoader'));
  assert.ok(runtime.includes('uploads/'));
  const moduleKt = read(android + 'AgentModule.kt');
  assert.ok(moduleKt.includes('MiniAppShortcuts.enrichListWithIconUris('));
  assert.ok(read('src/screens/MiniAppsScreen.tsx').includes('app.iconUri'));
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
  const screen = read('src/screens/MiniAppsScreen.tsx');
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
  assert.ok(read(android + 'AgentRuntime.kt').includes('miniAppCards.values.toList()'));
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
  assert.ok(edited.includes('miniapp_update'));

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
  const screen = read('src/screens/MiniAppsScreen.tsx');
  assert.ok(screen.includes('去开启权限'));
  assert.ok(screen.includes('没看到弹窗？去开权限'));
  assert.ok(screen.includes('openShortcutSettings'));
  const moduleKt = read(android + 'AgentModule.kt');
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
  const runtimeKt = read(android + 'AgentRuntime.kt');
  assert.ok(runtimeKt.includes('sourceSessionId = targetSessionId'));
});
