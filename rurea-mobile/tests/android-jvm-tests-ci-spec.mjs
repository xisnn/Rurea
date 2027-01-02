/**
 * agent-core JVM 单元测试的 CI 接入回归测试（TEST-17(1)）。
 *
 * ## 守什么
 *
 * 本门禁覆盖 agent-core JVM 测试。ADB 配对模块有独立的 Android 单测任务。
 *
 * 本 spec 守两件事：
 *   1. **逐类核对 agent-core 测试文件与数量**（防止被删或被静默缩减）
 *   2. **CI 真的会执行它们**，且执行它们的 job：
 *        · 不带 `workflow_dispatch` 之类的 job 级 `if:`（否则几乎不会跑 ——
 *          现有的 `build-test` job 正是这样，只在手动触发时执行）
 *        · 具备必要的环境（setup-java、`npm ci`）
 *        · 被 `release` 依赖（否则 JVM 测试失败不会阻止发版，等于装饰）
 *
 * ## 为什么 npm ci 是必需的
 *
 * `settings.gradle` 有 `includeBuild('../node_modules/@react-native/gradle-plugin')`。
 * 没有 `node_modules`，Gradle 连配置阶段都过不去 —— 这与 agent-core 是不是
 * 纯 JVM 模块无关。
 *
 * ## 为什么不用 YAML 库
 *
 * `yaml` 与 `js-yaml` 都**只是传递依赖**（不在 package.json 的 dependencies /
 * devDependencies 里）。测试依赖传递包会在某次 `npm ci` 后悄悄断掉，所以这里
 * 用缩进感知的结构化解析 —— 与 `signing-workflow-gates-spec.mjs`、
 * `security-remediation-spec.mjs` 读 workflow 的方式一致。
 */

import { existsSync, readFileSync, readdirSync } from 'node:fs';
import path from 'node:path';

let pass = 0;
let fail = 0;
const ok = (n) => {
  pass += 1;
  console.log('  OK    ' + n);
};
const bad = (n, d) => {
  fail += 1;
  console.log('  FAIL  ' + n + (d ? ' — ' + d : ''));
};
const check = (c, n, d) => (c ? ok(n) : bad(n, d));

const repo = path.resolve(import.meta.dirname, '..', '..');
const read = (p) => readFileSync(path.join(repo, p), 'utf8');

const androidDir = path.join(repo, 'rurea-mobile', 'android');
const testRoot = path.join(androidDir, 'agent-core', 'src', 'test', 'kotlin', 'com', 'dshpocket', 'agent', 'core');

/** agent-core 各测试类及其预期 @Test 数量。 */
const EXPECTED = {
  'PackDownloadTest.kt': 4,
  'LocalMomentTest.kt': 3,
  'ExcelShownNumberTest.kt': 2,
  'AppNotesTest.kt': 1,
  'AccessibilityKeepalivePolicyTest.kt': 10,
  'AccessibilityRepairMonitorTest.kt': 5,
  'AccessibilityRepairPolicyTest.kt': 3,
  'AppAccessPolicyTest.kt': 3,
  'AudioMuteLedgerTest.kt': 4,
  // 5555 保活改为用户主动开启：默认值与老用户迁移、关闭端口的前置条件与确认。
  'TcpKeepalivePolicyTest.kt': 7,
  'ScrollFallbackPolicyTest.kt': 10,
  // R25.5 内置后台浏览器安全策略、页面提取、路径边界与接管状态机。
  'BrowserCoreTest.kt': 16,
  'BrowserPagePartsTest.kt': 7,
  'BuddyMemoryTest.kt': 5,
  // R25.6 免 Root 本地 Linux 沙箱：扩展包清单/SHA-256/Zip-Slip/HTTP/SAF/卸载/PRoot/隔离护栏/超时/产出追踪。
  'LinuxSandboxTest.kt': 21,
  'SandboxBridgeTest.kt': 2,
  // C2 安全门与 R11 微信单收件人审批、文档出站审批。
  // AgentLoopTest +2（在途取消写 INTERRUPTED / hard-deny 不问批）；
  // SensitiveWordMatch/ApprovalTtl/RunDeadline 各 +2。
  'ActionSafetyPolicyTest.kt': 17,
  // C1 流式 UX：AgentLoopTest 新增 2 条流式 observer 契约（14 -> 16），
  // CloudModelClientTest 新增 5 条 Responses/Anthropic/Gemini 流式增量与失败闭环契约（13 -> 18）。
  'AgentLoopTest.kt': 23,
  'CloudModelClientTest.kt': 24,
  // R27.12：补齐第 4 个尾部移动断点 / 网关 prompt_cache_key / 新一代 1M 窗口推断（11 -> 14）。
  'PromptCacheTest.kt': 14,
  // R27.12：跨步 & 跨轮 Prompt Cache 前缀命中率量化基准（三类高频场景，优化前 vs 优化后）。
  'PromptCacheEfficiencyTest.kt': 6,
  'ModelCapabilityProbeTest.kt': 5,
  'ModelCatalogFetcherTest.kt': 3,
  'FixedPhoneLocatorTest.kt': 1,
  // C3 记忆与持久化深度，及 R9 Office 交付物持久化。
  'FileRunStoreTest.kt': 24,
  'PublishedWorkspaceTest.kt': 2,
  'RunRecoveryTest.kt': 7,
  'StorageMigratorTest.kt': 10,
  // 对话归档分块：提交顺序、断电恢复、冲突拒写、清理边界与只读模式。
  'ThreadArchiveFilesTest.kt': 8,
  // P4-0.1 P0-3 设备控制安全：屏幕生成绑定 + phone_open 预发射拒绝。
  // P4-0.2 新增 4 个 isStaleScreen 安全方向负向测试（10 -> 14）。
  'ScreenGuardTest.kt': 20,
  'ScreenSettleTest.kt': 6,
  'SpeechLevelsTest.kt': 3,
  'PhoneOpenPolicyTest.kt': 5,
  // P6-next：审批节点身份绑定（9）+ 自定义输入 guarded fallback 契约（12）。
  'ApprovalNodeBindingTest.kt': 9,
  'TypeFallbackDecisionTest.kt': 12,
  // P6-next 批2：敏感词词边界(10) + 审批TTL(9) + run deadline(8) + 取消边界(6) + 键注入三态(5)。
  'SensitiveWordMatchTest.kt': 10,
  'ApprovalTtlTest.kt': 9,
  'RunDeadlineTest.kt': 8,
  'InterruptPolicyTest.kt': 6,
  'KeyOutcomeDecisionTest.kt': 5,
  // R1 电脑节点 / Streamable HTTP MCP 客户端与安全门适配（14）。
  'McpClientTest.kt': 14,
  'RemoteMcpBoundaryTest.kt': 8,
  'AssistantPageTest.kt': 3,
  // R3 手机独立助理策略校验（URL/提醒/技能Slug/安全门扩展）（10）。
  'LocalAssistantPolicyTest.kt': 11,
  // R4 多模型 ThinkingEffort / Stream Thinking + TokenUsage / 均衡安全门 / 每日技能调度（14）。
  'PhaseR4ModelAndPolicyTest.kt': 14,
  // R5 Pi/Hermes 工程加固：分层上下文压缩 / 工具错误恢复与熔断 / 断点检查点与安全续跑（18）。
  'PhaseR5HarnessHardeningTest.kt': 19,
  // R7 联网搜索与网页精读：SSRF/Redirect/FreeAuto/Bocha/Tavily/Brave/SearXNG/HTML提取/Loop集成（14）。
  'PhaseR7WebSearchTest.kt': 14,
  // R8 多模态图片与文件上传 + 工具级视觉通道 / PDF 翻页 / Vision 降级 / 步数合成与空回复自愈 / 并发批次保真 / phone_tap_xy 安全坐标兜底（26）。
  'PhaseR8AttachmentsTest.kt': 26,
  'AttachmentStorageTest.kt': 11,
  'OfficeDocumentToolsTest.kt': 14,
  'PowerPointDocumentToolsTest.kt': 11,
  'OfficeEditAndPdfToolsTest.kt': 10,
  'AppCatalogAndPlaybookTest.kt': 14,
  'SomOverlayPlannerTest.kt': 6,
  'BalancedPhoneAutonomyTest.kt': 10,
  'AppShortcutPolicyTest.kt': 13,
  'PlaybookRunTrackerTest.kt': 8,
  'CollectionBudgetGuardTest.kt': 23,
  'WorkspaceOutboundTest.kt': 4,
  'AppPlaybookExploreTest.kt': 6,
  'QuickPassTest.kt': 10,
  'SplashSkipPolicyTest.kt': 10,
  'MediaPipelineTest.kt': 7,
  'PhoneGestureTest.kt': 3,
  'PipelineActionSafetyTest.kt': 4,
  'AgentTouchFeedbackTest.kt': 3,
  // R16：敏感边界重构（单节点脱敏 vs 真敏感分级）/敏感页逃离/元素微变重定位/
  // 三层点击兜底决策/完全访问三档自主（支付·密码·自身写操作铁律恒硬拒）。
  'ScreenSensitivityTest.kt': 12,
  'SensitiveEscapePolicyTest.kt': 4,
  'ElementRelocatorTest.kt': 5,
  'TapFallbackDecisionTest.kt': 4,
  'FullAccessModeTest.kt': 9,
  // R17：真·副屏人工接管状态机（21）/ 主屏溢出拉回策略（13）/ 系统弹窗让位守卫（8）。
  'VirtualDisplayTakeoverTest.kt': 21,
  'MainScreenSpillPolicyTest.kt': 21,
  'DisplayDialogGuardTest.kt': 8,
  'BatchStepRunnerTest.kt': 8,
  'BatchConfigurationTest.kt': 10,
  'BackupArchiveTest.kt': 4,
  'MiniAppTest.kt': 16,
  'MiniAppEditTest.kt': 9,
  // 换着写法却总是同一个错：按报错归类后提醒模型，改过文件的同一条命令可以再跑。
  'RepeatedErrorsTest.kt': 23,
  // 命令输出再长，最后的报错也看得到：给模型看的、压缩后的、步骤详情里的都一样。
  'SandboxReceiptTest.kt': 7,
  'StepWaitPolicyTest.kt': 6,
  'RunSteerInboxTest.kt': 9,
  'UnsentMessagesTest.kt': 4,
  'VisibleAreaTest.kt': 7,
  'ScreenCaptureTest.kt': 5,
  'BatchHandoffTextTest.kt': 2,
  'AgentRuntimeQueueTest.kt': 1,
  'PhoneSeatSchedulerTest.kt': 7,
  'PhoneDataPolicyTest.kt': 11,
  'StopSummaryBuilderTest.kt': 2,
  'ScreenOcrFallbackPolicyTest.kt': 3,
  'PointTapReviewTest.kt': 6,
  'ButtonInkTest.kt': 3,
  'FloatingCapsulePolicyTest.kt': 5,
  'FloatingCapsuleAppearanceTest.kt': 11,
  'DemonstrationRecorderTest.kt': 5,
  'ScheduleCalculatorTest.kt': 5,
  'ScheduledTaskStoreTest.kt': 4,
  'ConditionTriggerPolicyTest.kt': 3,
  'UnattendedSafetyPolicyTest.kt': 5,
  'SoulPersonaPolicyTest.kt': 4,
  'SoulPersonaStoreTest.kt': 3,
  'BackgroundKeepAlivePolicyTest.kt': 5,
  'ThreadMessageDeletionPolicyTest.kt': 5,
  'DemonstrationDraftBuilderTest.kt': 7,
  'CapsuleHttpTransportTest.kt': 3,
  'CapsuleReplyAdoptionTest.kt': 5,
  'CapsuleRequestsTest.kt': 5,
  'CapsuleTransitionTest.kt': 3,
  'CaptureTrayTest.kt': 11,
  'VoiceCallTest.kt': 14,
  'DuplexVoiceTest.kt': 9,
  'ToolPacksAndHistoryTest.kt': 16,
  'EarlierToolsTest.kt': 4,
  'FinalAnswerCheckTest.kt': 17,
  'BrowsingTrailTest.kt': 8,
  'AnswerClaimsTest.kt': 7,
  'OutgoingPrivacyTest.kt': 5,
  'ProductNamesTest.kt': 3,
  'RecallResultTest.kt': 11,
  'RollingSummaryTest.kt': 7,
  'TaskPinTest.kt': 10,
  'UncertainSendsTest.kt': 4,
  'SpeechExtensionTest.kt': 14,
  'FileTransferRegressionTest.kt': 8,
  // R26.4：后台虚拟屏需核实页面身份，缺失或敏感页 fail closed（7）。
  'BackgroundDirectInputPolicyTest.kt': 8,
  'VerifiedPhoneStepsTest.kt': 10,
  'R278MinimalConfigAndCardsTest.kt': 10,
  'R2781CapsuleOpticsAndCleanCopyTest.kt': 2,
  'SkillManifestTest.kt': 6,
  'SkillPackageImporterTest.kt': 5,
  'ReadSkillToolTest.kt': 3,
  // R27.9.6：随身拟回复 2.0（顶栏联系人去噪识别 / 3条结构化回复解析与兜底 / 分人上下文严格隔离 / 敏感过滤 / 安全直填与永不自动发送）。
  'FloatingReplyAndPeopleContextTest.kt': 21,
  // R27.9.8 / R27.9.8.1：本机系统助手 MCP（5 工具契约与固定顺序 / Prompt Cache 前缀稳定 / 高危硬拒含完全访问与入参藏词 /
  // 厂商探测与精准候选包名 / 结果卡片清洗与防读旧卡片跟踪器 / 指令拼装 / 审批分级与无人值守护栏）。
  'SystemAssistantMcpTest.kt': 21,
  // R27.11：总结要点 / 提炼待办结构化解析与纯文本回退。
  'FloatingQuickCardEngineTest.kt': 3,
  'SelfStyleDreamTest.kt': 6,
  // R27.10：无感做梦 2.0 语义记忆沉淀（6）+ 记之前核对用户原话、长聊天分批读完（7）+ 日期由程序算、名字相近的卡合到一张（4） + 分几条发的一句话当成一段核对（4）
  // + 从“下周六”“明天”这类词算出日期，聊天时也附给模型（8）+ 原生本地视频理解契约与采样策略（4）。
  // + 只对一件事说的「当天提醒就行」不写成习惯（1）；改正过的记忆替换旧的那条。
  'SemanticDreamTest.kt': 22,
  'NearNotesTest.kt': 2,
  'SpokenDatesTest.kt': 10,
  'VideoInspectPolicyTest.kt': 4,
  // R27.13 副屏资料搜索：增量读屏回执与树质量读字（17）/ 视觉双角色与证据账本核查（18）/
  // 不可逆硬拒、页数预算、屏幕诊断、停滞熔断与唯一执行入口（18）/ 资料研究编排、任务卡与运行记录（16）。
  'R2713ScreenReadTest.kt': 17,
  'R2713VisionAndEvidenceTest.kt': 20,
  'ScreenModelReceiptTest.kt': 2,
  'R2713SafetyAndBudgetTest.kt': 21,
  'R2713ResearchAndTaskTest.kt': 17,
  // R27.14 手机设置自动化三层：厂商适配表四张（10）/ 无障碍代点编排 11 条铁律与失败处理（22）/
  // 直接写系统设置的 settle·退避·收回·去掉再加回·退出码标记（12）/
  // 检测改推送·配对码·厂商 ROM 字符串·高亮跳转（9）。
  'R2714VendorSetupProfileTest.kt': 10,
  'R2714AssistedVendorSetupTest.kt': 34,
  'R2714SystemSettingsWriteTest.kt': 12,
  'R2714SetupProbeAndPairingTest.kt': 10,
  'WirelessPairingDialogTest.kt': 3,
  'WirelessAdbFailureTest.kt': 4,
  'ApprovalTargetTest.kt': 10,
  'ApprovalWordingTest.kt': 8,
  'LinkOpeningTest.kt': 5,
  // R27.26：后台副屏桌面只用 Rurea 自带的（系统桌面会被 Android 改放到主屏），挑选系统桌面的 5 个用例随逻辑一起删除。
  'BackgroundDisplayHomePolicyTest.kt': 4,
  'BackgroundScreenWishTest.kt': 6,
  // 键盘弹出/收起时对话与输入框一起上移、回落：贴底、翻历史、短对话、打字期间来新消息。
  'ChatKeyboardLiftTest.kt': 7,
  // R27.27：扒边三角色完整拎起态拖拽物理摆动、朝向滞回、贴边回弹与轻戳 Q 弹策略。
  'CapsuleDragPhysicsTest.kt': 6,
  // 桌宠全屏透明层拖拽：抓点缓动、帧率无关回正与弹簧滑回贴边运动学。
  'CapsuleDragMotionTest.kt': 9,
  // 桌宠自己的动作：睡着与醒来、戳一下、甩晕与生闷气、听人说话、没人理时停止重画、贴边不露缝、伸懒腰不变脸也不被窗口裁掉、甩一下停一下。
  'CapsulePetMotionTest.kt': 18,
  // 聊天页头像：手绘外圈与状态记号、简笔画平时只眨眼、答完才蹦、静止时停止重画。
  'ChatAvatarMotionTest.kt': 17,
  // 手绘风格：框、圆、图标、梅枝、远山和纸纹都在自己的范围里，同一个种子每次画得一样。
  'InkScenesTest.kt': 19,
  // 伙伴主动搭话：只看还新鲜的对话，问候要对得上现在的时间。
  'BuddyGreetingTest.kt': 8,
  // 每日手账：几点写、补写哪天、事情和数字由程序认、没做过的不许说成做过、难过的日子不笑、不重样。
  'JournalPageTest.kt': 18,
  'KeptDayTest.kt': 30,
  'MonthPlanTest.kt': 2,
  // 120Hz 高刷屏幕模式选择策略（同分辨率最高刷新率、防降分辨率、抖动容差与异常兜底）。
  'DisplayRefreshPolicyTest.kt': 5,
  // R27.29：小工具零配置安全联网与 AI 能力体系（权限 schema 校验、导出不含授权与导入清权、更新防静默提权、
  // 三档权限矩阵、HTTPS GET / URL 长度 / 重定向与 SSRF 全私网段拦截、60s 熔断与单并发锁）。
  'MiniAppCapabilitiesTest.kt': 11,
  // 小工具做好后自己试开一次、用的时候出错会记下来：位置算对、报错不带用户输入、改过就重新算。
  'MiniAppCheckTest.kt': 13,
  // 本机崩溃记录：白名单脱敏、条数与大小上限、损坏文件、退出原因归类与去重。
  'CrashRecordsTest.kt': 16,
  'UiTextTest.kt': 7,
  // 任务没做完时聊天里留下的那句话：不带代码和服务商的英文原文。
  'RunFailureTextTest.kt': 2,
  // 话没说全（“以后都不喝了”）不拿旧记忆去猜，先问。
  'HalfSaidTest.kt': 2,
  // vivo 全流程后的修复：接管卡片、锁屏停住、被拒绝的指点、公式结果、原地更新文件。
  'BackgroundStallTest.kt': 5,
  'ExcelFormulasTest.kt': 6,
  'HandoffCardTest.kt': 5,
  'OfficeReplaceTest.kt': 3,
  'RefusedPointingTest.kt': 3,
};
const EXPECTED_TOTAL = Object.values(EXPECTED).reduce((a, b) => a + b, 0);

// ── 缩进感知的 workflow 解析（不依赖 YAML 库）─────────────────────
/** 去掉纯注释行 —— 断言必须针对真正的 step，而不是解释性文字 */
const codeOnly = (s) =>
  s
    .split('\n')
    .filter((l) => !/^\s*#/.test(l))
    .join('\n');

/** 把 `jobs:` 下的每个 job 切成 { name, body, code, jobIf, needs } */
function parseJobs(src) {
  const lines = src.split('\n');
  const start = lines.findIndex((l) => /^jobs:\s*$/.test(l));
  if (start < 0) return {};
  const jobs = {};
  let current = null;
  let carry = [];
  for (let i = start + 1; i < lines.length; i += 1) {
    const l = lines[i];
    if (/^\S/.test(l) && l.trim().length > 0) break; // 顶格的下一个顶层键，jobs 块结束
    const jobHead = l.match(/^ {2}([A-Za-z0-9_-]+):\s*$/);
    if (jobHead) {
      // 上一个 job 末尾的注释/空行其实属于**下一个** job（YAML 里 job 前的
      // 2 空格缩进注释块是它的说明）。不归还的话，jvm-tests 的注释会被算进
      // test 的 body，于是"哪个 job 调用 :agent-core:test"就会指认错对象。
      if (current) {
        const moved = [];
        while (current.lines.length > 0 && /^\s*(#|$)/.test(current.lines[current.lines.length - 1])) {
          moved.unshift(current.lines.pop());
        }
        carry = moved;
      }
      current = { name: jobHead[1], lines: carry };
      carry = [];
      jobs[current.name] = current;
      continue;
    }
    if (current) current.lines.push(l);
  }
  for (const j of Object.values(jobs)) {
    j.body = j.lines.join('\n');
    j.code = codeOnly(j.body);
    // job 级 if: 是 4 空格缩进（step 级是 8 空格以上）
    const ifM = j.body.match(/^ {4}if:\s*(.+)$/m);
    j.jobIf = ifM ? ifM[1].trim() : null;
    const needsM = j.body.match(/^ {4}needs:\s*(.+)$/m);
    j.needs = needsM
      ? needsM[1]
          .replace(/[\[\]]/g, '')
          .split(',')
          .map((s) => s.trim())
          .filter(Boolean)
      : [];
  }
  return jobs;
}

const wf = read('.github/workflows/android.yml');
const wfCode = codeOnly(wf);
const jobs = parseJobs(wf);

check(
  /^ {2}pull_request:/m.test(wfCode) && /^ {2}push:\s*\n(?: {4}.*\n)*? {4}branches:\s*\n {6}-\s*main/m.test(wfCode),
  'android.yml triggers automatically on pull_request and push to main',
);
check(
  /working-directory:\s*rurea-mobile\s*\n\s*run:\s*npm test\s*$/m.test(jobs.test?.code ?? ''),
  'test job runs rurea-mobile suite and typecheck via npm test (run-suite.mjs)',
);
check(
  !/npm run test:agentChain|npm run test:shared/.test(jobs.test?.code ?? ''),
  'test job no longer splits into legacy fail-fast test:agentChain/test:shared steps',
);
check(
  /working-directory:\s*rurea-mcp-node\s*\n\s*run:\s*npm test\s*$/m.test(jobs.test?.code ?? ''),
  'test job runs the standalone Rurea MCP node tests',
);
const jvmCode = jobs['jvm-tests']?.code ?? '';
for (const task of [':adb-pairing:testDebugUnitTest', ':app:compileDebugKotlin', ':app:testDebugUnitTest']) {
  check(
    jvmCode.split('\n').some((line) => line.includes('gradlew') && line.trim().split(/\s+/).includes(task)),
    `jvm-tests executes ${task}`,
  );
}
check(
  /\('adb-pairing', 'testDebugUnitTest'\)/.test(jvmCode) &&
    /\('app', 'testDebugUnitTest'\)/.test(jvmCode) &&
    /counts\['tests'\] == 0 or counts\['failures'\] or counts\['errors'\]/.test(jvmCode) &&
    /if counts\['skipped'\]:/.test(jvmCode),
  'jvm-tests requires nonempty reports with zero failures, errors and skips',
);
check(jobs['build-test']?.needs.includes('jvm-tests'), 'manual Android APK builds depend on jvm-tests');

console.log('');
console.log(`── 1. 基线：核对 ${EXPECTED_TOTAL} 个 agent-core JVM 测试 ──`);

check(
  /include\s+':agent-core'/.test(read('rurea-mobile/android/settings.gradle')),
  "settings.gradle 里 include ':agent-core'",
);

{
  const bg = read('rurea-mobile/android/agent-core/build.gradle');
  check(/id 'org\.jetbrains\.kotlin\.jvm'/.test(bg), 'agent-core 是纯 JVM 模块（kotlin.jvm）');
  check(/id 'java-library'/.test(bg), 'agent-core 应用了 java-library');
  check(/testImplementation 'junit:junit:4\.13\.2'/.test(bg), 'agent-core 声明了 JUnit 4 测试依赖');
  check(/useJUnit\(\)/.test(bg), 'agent-core 的 test 任务用 useJUnit()');
  check(/jvmToolchain\(17\)/.test(bg), 'agent-core 钉住了 JVM toolchain 17（可复现）');
  check(
    /tasks\.named\('compileKotlin'\) \{[^}]*JVM_1_8[^}]*'-Xjdk-release=8'/.test(bg),
    'agent-core 只按 Java 8 接口编译（旧版 Android 没有的方法直接编译不过）',
  );
}

if (!existsSync(testRoot)) {
  bad(`测试源码目录不存在：${path.relative(repo, testRoot)}`);
} else {
  const files = readdirSync(testRoot).filter((f) => f.endsWith('.kt')).sort();
  check(
    files.length === Object.keys(EXPECTED).length,
    `测试类文件数为 ${Object.keys(EXPECTED).length}`,
    `实际 ${files.length}：${files.join(', ')}`,
  );
  let total = 0;
  for (const [name, want] of Object.entries(EXPECTED)) {
    const p = path.join(testRoot, name);
    if (!existsSync(p)) {
      bad(`${name} 存在`);
      continue;
    }
    const n = (readFileSync(p, 'utf8').match(/@Test\b/g) || []).length;
    total += n;
    check(n === want, `${name} 有 ${want} 个 @Test`, `实际 ${n}`);
  }
  check(
    total === EXPECTED_TOTAL,
    `@Test 总数为 ${EXPECTED_TOTAL}（不得被静默缩减）`,
    `实际 ${total}`,
  );
}

console.log('');
console.log('── 2. CI 接入：必须有 job 真的执行 :agent-core:test ──');

// 只认真正的 step 命令行：必须有一行同时含 gradlew 与 :agent-core:test。
// 注释里提到这个任务名不算（jvm-tests 的说明注释就提到了它）。
const runnerJobs = Object.values(jobs).filter((j) =>
  j.code.split('\n').some((l) => /gradlew/.test(l) && /:agent-core:test\b/.test(l)),
);
check(
  runnerJobs.length === 1,
  'android.yml 里恰好有一个 job 通过 gradlew 执行 :agent-core:test',
  runnerJobs.length === 0
    ? `没有任何 job 执行它 —— ${EXPECTED_TOTAL} 个测试不会运行。现有 job：${Object.keys(jobs).join(', ')}`
    : `有 ${runnerJobs.length} 个：${runnerJobs.map((j) => j.name).join(', ')}`,
);

if (runnerJobs.length === 1) {
  const j = runnerJobs[0];
  console.log(`  （执行 job：${j.name}）`);

  // build-test 的教训：带 workflow_dispatch 条件的 job 几乎不会跑
  check(
    j.jobIf === null,
    `${j.name} 没有 job 级 if: 条件（否则几乎不会执行 —— build-test 就是只在 workflow_dispatch 时跑）`,
    `if: ${j.jobIf}`,
  );
  check(
    /actions\/setup-java@/.test(j.code),
    `${j.name} 配置了 actions/setup-java（Gradle 需要 JDK）`,
  );
  check(
    /working-directory:\s*rurea-mobile\s*\n\s*run:\s*npm ci/.test(j.code),
    `${j.name} 先跑 npm ci（settings.gradle includeBuild 了 node_modules 里的 RN gradle 插件，缺它连配置阶段都过不去）`,
  );
  check(
    j.needs.includes('test'),
    `${j.name} needs: test（在 JS 套件之后跑，且与现有 job 图一致）`,
    `needs=${JSON.stringify(j.needs)}`,
  );
  check(
    /timeout-minutes:/.test(j.code),
    `${j.name} 设了 timeout-minutes（Gradle 卡死时不占满默认 6 小时额度）`,
  );
  check(
    /--no-daemon/.test(j.code),
    `${j.name} 用 --no-daemon（与 build-test / release 一致，CI 上不留驻留进程）`,
  );

  // 不执行 :app 的构建任务 —— 这个 job 只跑 JVM 测试，不该顺带打 APK
  check(!/assembleRelease/.test(j.code), `${j.name} 不执行 assembleRelease（不打正式包）`);
  check(!/assembleDebug/.test(j.code), `${j.name} 不执行 assembleDebug（不打测试包）`);

  console.log('');
  console.log('── 3. 门禁：release 必须依赖这个 job ──');
  const release = jobs.release;
  check(release !== undefined, 'android.yml 里有 release job');
  if (release) {
    check(
      release.needs.includes(j.name),
      `release 的 needs 包含 ${j.name}（否则 JVM 测试失败不会阻止发版，接入等于装饰）`,
      `release.needs=${JSON.stringify(release.needs)}`,
    );
    check(
      release.needs.includes('test') && release.needs.includes('jvm-tests'),
      'release 原有的 needs（test、jvm-tests）未被削弱',
      `release.needs=${JSON.stringify(release.needs)}`,
    );
    check(
      /^ {4}if:\s*github\.event_name == 'push' && startsWith\(github\.ref, 'refs\/tags\/v'\)/m.test(release.body),
      'release 的 tag 触发条件严格锁死在 push v* tag（PR / push main / workflow_dispatch 不可触发）',
    );
    check(
      jobs['build-test']?.jobIf === "github.event_name == 'workflow_dispatch'",
      'build-test 仅在 workflow_dispatch 手动触发',
      `build-test if: ${jobs['build-test']?.jobIf}`,
    );
    check(!/secrets\./.test(jobs.test?.code ?? ''), 'test job 不引用任何 secrets');
    check(!/secrets\./.test(jobs['build-test']?.code ?? ''), 'build-test job 不引用任何 secrets');
  }

  console.log('');
  console.log('── 4. 边界：不得触碰签名材料与发布动作 ──');
  check(!/secrets\./.test(j.code), `${j.name} 不引用任何 secrets（不触碰签名材料）`);
  check(
    !/softprops|action-gh-release|releases\/create|gh release/i.test(j.code),
    `${j.name} 不含任何发布动作（不自动发布版本）`,
  );
  check(
    !/KEYSTORE|KEY_ALIAS|KEY_PASSWORD|EXPECTED_CERT/i.test(j.code),
    `${j.name} 不引用 keystore / 证书相关变量`,
  );
  check(
    !/^ {4}permissions:/m.test(j.body),
    `${j.name} 不声明任何 job 级 permissions（沿用顶层只读默认）`,
  );
  // 顶层 permissions 不得因为这次改动被放宽
  {
    const permM = wf.match(/^permissions:\s*\n((?: {2}\S.*\n?)+)/m);
    const perm = permM ? permM[1] : '';
    check(perm.length > 0, 'android.yml 顶层仍有 permissions 块');
    check(
      !/^ {2}contents:\s*write/m.test(perm),
      '顶层 permissions 未把 contents 放宽到 write（写权限只在 release job 内单独声明）',
      perm.trim().slice(0, 120),
    );
  }
} else {
  console.log('');
  console.log('── 3./4. 跳过：没有唯一执行 :agent-core:test 的 job，后续断言无对象 ──');
  bad('无法验证 release 门禁与签名边界', '第 2 节未通过');
}

console.log('');
console.log(`结果：${pass} 通过，${fail} 失败`);
process.exitCode = fail === 0 ? 0 : 1;
