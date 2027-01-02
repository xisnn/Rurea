/**
 * Rurea × CDS UI 语义与配置预设层（纯 TS，零原生依赖，可完整单测）：
 *
 * - 9 个主流模型服务商一键预设与当前配置自动识别（全部预设严格使用 HTTPS）；
 * - 11 个手机/工作区工具的中文动词、图标与类别映射；
 * - 审批动作摘要、执行步骤时间线摘要与模型胶囊徽标格式化；
 * - 首页空白画布引导示例任务（Starter Prompts）。
 *
 * 严格约束：只能引入类型和同样零原生依赖的纯 TS 模块，绝不触发 `react-native` 运行时加载。
 */
import { OFF_LABEL } from '../i18n/labels';
import type { LineIconName } from '../design/lineIcons';
import { describeToolFailure } from './agentRecovery';
import type {
  AgentApproval,
  AgentApprovalRisk,
  AgentModelSettings,
  AgentProtocol,
  AgentRunEvent,
  AgentWebSearchMode,
  AgentWebSearchProvider,
} from './agent';

export type ModelProviderPresetId =
  | 'deepseek'
  | 'openai'
  | 'anthropic'
  | 'gemini'
  | 'qwen'
  | 'zhipu'
  | 'minimax'
  | 'siliconflow'
  | 'openrouter'
  | 'custom';

export interface ModelProviderPreset {
  id: ModelProviderPresetId;
  name: string;
  badge: string;
  protocol: AgentProtocol;
  baseUrl: string;
  defaultModel: string;
  models: readonly string[];
  /** The everyday line of this provider, to find its newest member once the names above are outdated. */
  family?: RegExp;
  keyUrl?: string;
  keySteps?: string;
  keyPlaceholder: string;
  description: string;
}

export const MODEL_PROVIDER_PRESETS: readonly ModelProviderPreset[] = [
  {
    id: 'deepseek',
    name: 'DeepSeek',
    badge: '性价比推荐',
    protocol: 'OPENAI_COMPAT',
    baseUrl: 'https://api.deepseek.com/v1',
    defaultModel: 'deepseek-flash',
    models: ['deepseek-flash', 'deepseek-v4-pro'],
    family: /^deepseek-(?:flash|v\d[\d.]*-flash)$/,
    keyPlaceholder: 'sk-...',
    description: 'DeepSeek 官方接口（OpenAI 兼容），适合日常手机任务与工具调用',
    keyUrl: 'https://platform.deepseek.com/api_keys',
    keySteps: '登录 → 充值 → 创建 API key → 复制',
  },
  {
    id: 'openai',
    name: 'OpenAI',
    badge: 'Responses',
    protocol: 'OPENAI_RESPONSES',
    baseUrl: 'https://api.openai.com/v1',
    defaultModel: 'gpt-6.2-sol',
    models: ['gpt-6.2-sol', 'gpt-6.3-astra', 'gpt-6.1-terra', 'gpt-6-luna'],
    family: /^gpt-[\d.]+-sol$/,
    keyPlaceholder: 'sk-proj-...',
    description: 'OpenAI 官方 Responses 接口',
    keyUrl: 'https://platform.openai.com/api-keys',
    keySteps: '登录 → 充值 → 创建密钥 → 复制（中国大陆通常不能直接访问）',
  },
  {
    id: 'anthropic',
    name: 'Claude',
    badge: 'Anthropic',
    protocol: 'ANTHROPIC',
    baseUrl: 'https://api.anthropic.com',
    defaultModel: 'claude-sonnet-5-6',
    models: ['claude-sonnet-5-6', 'claude-opus-5-6', 'claude-haiku-5-5'],
    family: /^claude-sonnet-[\d-]+$/,
    keyPlaceholder: 'sk-ant-...',
    description: 'Anthropic Messages 原生接口',
    keyUrl: 'https://platform.claude.com/settings/keys',
    keySteps: '登录 → 充值 → 创建密钥 → 复制（中国大陆通常不能直接访问）',
  },
  {
    id: 'gemini',
    name: 'Gemini',
    badge: 'Google',
    protocol: 'GEMINI',
    baseUrl: 'https://generativelanguage.googleapis.com',
    defaultModel: 'gemini-3.8-flash',
    models: ['gemini-3.8-flash', 'gemini-4-neon', 'gemini-4-carbon'],
    family: /^gemini-[\d.]+-flash$/,
    keyPlaceholder: 'AIza...',
    description: 'Google Gemini generateContent 原生接口',
    keyUrl: 'https://aistudio.google.com/apikey',
    keySteps: '用 Google 账号登录 → 创建 API 密钥 → 复制（中国大陆通常不能直接访问）',
  },
  {
    id: 'qwen',
    name: '通义千问',
    badge: '阿里云',
    protocol: 'OPENAI_COMPAT',
    baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1',
    defaultModel: 'qwen3.7-plus',
    models: ['qwen3.7-plus', 'qwen4-max', 'qwen3.8-flash'],
    family: /^qwen[\d.]+-plus$/,
    keyPlaceholder: 'sk-...',
    description: '阿里云百炼通义千问 OpenAI 兼容端点',
    keyUrl: 'https://bailian.console.aliyun.com/cn-beijing/model/settings/api-key',
    keySteps: '用阿里云账号登录 → 开通百炼 → 创建 API Key → 复制',
  },
  {
    id: 'zhipu',
    name: '智谱 GLM',
    badge: 'BigModel',
    protocol: 'OPENAI_COMPAT',
    baseUrl: 'https://open.bigmodel.cn/api/paas/v4',
    defaultModel: 'glm-5.3-flash',
    models: ['glm-5.3-flash', 'glm-5.4'],
    family: /^glm-[\d.]+-flash$/,
    keyPlaceholder: '输入智谱 API Key',
    description: '智谱开放平台 BigModel V4 接口',
    keyUrl: 'https://bigmodel.cn/usercenter/proj-mgmt/apikeys',
    keySteps: '登录 → 添加新的 API Key → 复制',
  },
  {
    id: 'minimax',
    name: 'MiniMax',
    badge: '长文与推理',
    protocol: 'OPENAI_COMPAT',
    baseUrl: 'https://api.minimax.cn/v1',
    defaultModel: 'MiniMax-M4',
    models: ['MiniMax-M4', 'MiniMax-M4-Highspeed', 'MiniMax-M3.1-Flash'],
    family: /^MiniMax-M[\d.]+$/,
    keyPlaceholder: '输入 MiniMax API Key',
    description: 'MiniMax 官方接口，支持长文处理与分档思考',
    keyUrl: 'https://platform.minimax.cn/console/keys',
    keySteps: '登录 → 创建接口密钥 → 复制',
  },
  {
    id: 'siliconflow',
    name: '硅基流动',
    badge: '多模型聚合',
    protocol: 'OPENAI_COMPAT',
    baseUrl: 'https://api.siliconflow.cn/v1',
    defaultModel: 'deepseek-ai/DeepSeek-V4-Flash',
    models: ['deepseek-ai/DeepSeek-V4-Flash', 'deepseek-ai/DeepSeek-V4-Flash-0731'],
    family: /^deepseek-ai\/DeepSeek-V[\d.]+(?:-Flash)?$/,
    keyPlaceholder: 'sk-...',
    description: 'SiliconFlow 多模型推理托管端点',
    keyUrl: 'https://cloud.siliconflow.cn/account/ak',
    keySteps: '登录 → 新建 API 密钥 → 复制',
  },
  {
    id: 'openrouter',
    name: 'OpenRouter',
    badge: '全球路由',
    protocol: 'OPENAI_COMPAT',
    baseUrl: 'https://openrouter.ai/api/v1',
    defaultModel: 'anthropic/claude-sonnet-5.6',
    models: ['anthropic/claude-sonnet-5.6', 'openai/gpt-6.2-sol', 'google/gemini-3.8-flash'],
    family: /^anthropic\/claude-sonnet-[\d.]+$/,
    keyPlaceholder: 'sk-or-v1-...',
    description: 'OpenRouter 统一路由多种海内外大模型',
    keyUrl: 'https://openrouter.ai/settings/keys',
    keySteps: '登录 → 充值 → 创建密钥 → 复制（中国大陆通常不能直接访问）',
  },
  {
    id: 'custom',
    name: '自定义',
    badge: '中转 / 本地',
    protocol: 'OPENAI_COMPAT',
    baseUrl: '',
    defaultModel: '',
    models: [],
    keyPlaceholder: '输入对应服务商 API Key',
    description: '手动指定接口协议、HTTPS 中转站地址（或本机回环测试地址）及模型名',
  },
];

function normalizeUrlForMatch(raw: string): string {
  return raw.trim().toLowerCase().replace(/\/+$/, '');
}

/** The model to start with, from the list the provider just sent. */
export function chooseDefaultModel(preset: ModelProviderPreset, ids: readonly string[], current: string): string {
  const known = [current.trim(), preset.defaultModel, ...preset.models].find(id => id && ids.includes(id));
  if (known) return known;
  const version = (id: string) => (id.match(/\d+/g) ?? []).map(Number);
  const newest = ids.filter(id => preset.family?.test(id)).sort((a, b) => {
    const [x, y] = [version(a), version(b)];
    const at = x.findIndex((part, i) => part !== y[i]);
    return at < 0 ? y.length - x.length : (y[at] ?? -1) - x[at];
  });
  return newest[0] ?? ids[0];
}

/** Addresses this provider used before, still saved on some phones. */
const OLD_HOSTS: Readonly<Record<string, string>> = {
  'https://api.minimax.chat/v1': 'https://api.minimax.cn/v1',
  'https://api.minimaxi.com/v1': 'https://api.minimax.cn/v1',
};

export function detectProviderPreset(
  protocol: AgentProtocol,
  baseUrl: string,
): ModelProviderPresetId {
  const typed = normalizeUrlForMatch(baseUrl);
  const clean = OLD_HOSTS[typed] ?? typed;
  if (!clean) return 'custom';
  for (const preset of MODEL_PROVIDER_PRESETS) {
    if (preset.id === 'custom' || !preset.baseUrl) continue;
    const presetBase = normalizeUrlForMatch(preset.baseUrl);
    if (clean === presetBase || clean.startsWith(`${presetBase}/`)) {
      if (preset.protocol === protocol) return preset.id;
    }
  }
  for (const preset of MODEL_PROVIDER_PRESETS) {
    if (preset.id === 'custom' || !preset.baseUrl) continue;
    const presetBase = normalizeUrlForMatch(preset.baseUrl);
    if (clean === presetBase || clean.startsWith(`${presetBase}/`)) {
      return preset.id;
    }
  }
  return 'custom';
}

export interface AgentToolVisualMeta {
  title: string;
  icon: LineIconName;
  category: 'phone' | 'workspace' | 'remote' | 'other';
}

export const AGENT_TOOL_META: Record<string, AgentToolVisualMeta> = {
  phone_screen: { title: '读取当前屏幕', icon: 'scan', category: 'phone' },
  phone_screenshot: { title: '截取当前屏幕', icon: 'image', category: 'phone' },
  phone_apps: { title: '查看已安装应用', icon: 'apps', category: 'phone' },
  phone_open: { title: '打开应用', icon: 'open', category: 'phone' },
  app_shortcut_open: { title: '打开应用快捷路径', icon: 'open', category: 'phone' },
  phone_tap: { title: '点击屏幕元素', icon: 'tap', category: 'phone' },
  phone_tap_xy: { title: '坐标点击屏幕', icon: 'tap', category: 'phone' },
  phone_gesture: { title: '长按或拖拽', icon: 'scroll', category: 'phone' },
  phone_wait_for: { title: '等待屏幕或新文件', icon: 'clock', category: 'phone' },
  phone_type: { title: '输入文本', icon: 'pen', category: 'phone' },
  phone_scroll: { title: '滑动屏幕', icon: 'scroll', category: 'phone' },
  phone_key: { title: '按键操作', icon: 'keyboard', category: 'phone' },
  phone_handoff: { title: '请求人工接管', icon: 'person', category: 'phone' },
  phone_device_info: { title: '查看手机状态', icon: 'phone', category: 'phone' },
  phone_clipboard_read: { title: '读取剪贴板', icon: 'clipboard', category: 'phone' },
  phone_clipboard_write: { title: '写入剪贴板', icon: 'clipboard', category: 'phone' },
  phone_open_url: { title: '打开外部链接', icon: 'open', category: 'phone' },
  phone_share: { title: '调起系统分享', icon: 'share', category: 'phone' },
  phone_share_file: { title: '分享工作区文件', icon: 'share', category: 'phone' },
  phone_remind: { title: '设定本地提醒', icon: 'alarm', category: 'phone' },
  remember_day: { title: '记日子', icon: 'alarm', category: 'phone' },
  phone_calendar_list: { title: '查询日程', icon: 'calendar', category: 'phone' },
  phone_calendar_create: { title: '创建日程', icon: 'calendar', category: 'phone' },
  phone_contacts_search: { title: '检索联系人', icon: 'people', category: 'phone' },
  phone_gallery_list: { title: '查找照片', icon: 'image', category: 'phone' },
  phone_gallery_copy_to_workspace: { title: '复制照片到工作区', icon: 'image', category: 'phone' },
  schedule_task: { title: '管理定时任务', icon: 'alarm', category: 'phone' },
  workspace_list: { title: '列出工作区文件', icon: 'folder', category: 'workspace' },
  workspace_read: { title: '读取工作区文件', icon: 'file', category: 'workspace' },
  video_inspect: { title: '本地视频抽帧', icon: 'play', category: 'workspace' },
  workspace_write: { title: '写入工作区文件', icon: 'pen', category: 'workspace' },
  workspace_append: { title: '追加工作区笔记', icon: 'pen', category: 'workspace' },
  workspace_export_public: { title: '导出文档到下载目录', icon: 'download', category: 'workspace' },
  workspace_export_media: { title: '导出到系统媒体库', icon: 'download', category: 'workspace' },
  media_latest_output: { title: '查找外部应用新文件', icon: 'search', category: 'workspace' },
  doc_create_word: { title: '生成 Word 文档', icon: 'file', category: 'workspace' },
  doc_create_excel: { title: '生成 Excel 工作簿', icon: 'table', category: 'workspace' },
  doc_create_ppt: { title: '生成 PowerPoint 演示文稿', icon: 'slides', category: 'workspace' },
  doc_create_pdf: { title: '生成 PDF 文档', icon: 'file', category: 'workspace' },
  doc_edit_word: { title: '编辑 Word 文档', icon: 'file', category: 'workspace' },
  doc_edit_excel: { title: '编辑 Excel 工作簿', icon: 'table', category: 'workspace' },
  doc_edit_ppt: { title: '编辑 PowerPoint 演示文稿', icon: 'slides', category: 'workspace' },
  memory_search: { title: '检索本机记忆', icon: 'search', category: 'workspace' },
  memory_save: { title: '写入本机记忆', icon: 'bookmark', category: 'workspace' },
  sandbox_status: { title: '检查本地 Linux 沙箱状态', icon: 'terminal', category: 'workspace' },
  sandbox_exec: { title: '在本地 Linux 沙箱执行命令', icon: 'terminal', category: 'workspace' },
  web_search: { title: '联网搜索', icon: 'globe', category: 'other' },
  web_fetch: { title: '读取网页正文', icon: 'browser', category: 'other' },
  miniapp_create: { title: '创建离线小工具', icon: 'miniapp', category: 'other' },
  miniapp_update: { title: '更新离线小工具', icon: 'miniapp', category: 'other' },
  miniapp_read_source: { title: '查看小工具代码', icon: 'miniapp', category: 'other' },
  miniapp_patch: { title: '修改小工具', icon: 'miniapp', category: 'other' },
  miniapp_undo: { title: '恢复小工具旧版本', icon: 'miniapp', category: 'other' },
  miniapp_set_icon_from_attachment: { title: '设置小工具图标', icon: 'miniapp', category: 'other' },
  miniapp_list: { title: '查看离线小工具', icon: 'miniapp', category: 'other' },
  miniapp_read_data: { title: '读取小工具数据', icon: 'miniapp', category: 'other' },
  miniapp_write_data: { title: '写入小工具数据', icon: 'miniapp', category: 'other' },
  miniapp_delete: { title: '删除离线小工具', icon: 'miniapp', category: 'other' },
  use_pack: { title: '准备工具', icon: 'toolbox', category: 'other' },
  drop_pack: { title: '收起工具', icon: 'toolbox', category: 'other' },
  read_skill: { title: '阅读技能说明', icon: 'book', category: 'other' },
  recall_result: { title: '翻看之前的结果', icon: 'book', category: 'other' },
  do_each: { title: '逐项处理', icon: 'list', category: 'other' },
  app_catalog_search: { title: '查找应用', icon: 'search', category: 'phone' },
  app_playbook_get: { title: '查看应用操作经验', icon: 'book', category: 'phone' },
  app_playbook_save: { title: '记下应用操作经验', icon: 'pen', category: 'phone' },
  phone_do_steps: { title: '连续操作手机', icon: 'tap', category: 'phone' },
  phone_describe: { title: '看懂当前屏幕', icon: 'scan', category: 'phone' },
  phone_locate: { title: '在屏幕上找目标', icon: 'target', category: 'phone' },
  phone_confirm: { title: '核对要点的目标', icon: 'check', category: 'phone' },
  phone_usage_stats: { title: '查看应用使用时长', icon: 'chart', category: 'phone' },
  phone_alarm_read: { title: '查看闹钟', icon: 'alarm', category: 'phone' },
  phone_alarm_set: { title: '设置闹钟', icon: 'alarm', category: 'phone' },
  phone_dnd_read: { title: '查看勿扰状态', icon: 'bell', category: 'phone' },
  phone_dnd_set: { title: '切换勿扰', icon: 'bell', category: 'phone' },
  phone_brightness_read: { title: '查看屏幕亮度', icon: 'sun', category: 'phone' },
  phone_brightness_set: { title: '调整屏幕亮度', icon: 'sun', category: 'phone' },
  phone_volume_read: { title: '查看音量', icon: 'volume', category: 'phone' },
  phone_volume_set: { title: '调整音量', icon: 'volume', category: 'phone' },
  assistant_search: { title: '用系统助手查询', icon: 'search', category: 'phone' },
  assistant_smarthome: { title: '控制智能家居', icon: 'home', category: 'phone' },
  assistant_system_control: { title: '用系统助手调整手机设置', icon: 'sliders', category: 'phone' },
  assistant_shortcut: { title: '运行系统助手捷径', icon: 'open', category: 'phone' },
  assistant_ask: { title: '询问系统助手', icon: 'chat', category: 'phone' },
  doc_preview: { title: '预览文档排版', icon: 'file', category: 'workspace' },
  research_collect: { title: '整理收集到的资料', icon: 'list', category: 'workspace' },
  browser_open: { title: '打开网页', icon: 'browser', category: 'other' },
  browser_read_page: { title: '阅读网页', icon: 'browser', category: 'other' },
  browser_click: { title: '点击网页', icon: 'tap', category: 'other' },
  browser_type: { title: '在网页中输入', icon: 'pen', category: 'other' },
  browser_scroll: { title: '滑动网页', icon: 'scroll', category: 'other' },
  browser_list_tabs: { title: '查看网页标签', icon: 'browser', category: 'other' },
  browser_close_tab: { title: '关闭网页标签', icon: 'browser', category: 'other' },
  browser_download_to_workspace: { title: '从网页下载文件', icon: 'download', category: 'other' },
  browser_upload_from_workspace: { title: '上传文件到网页', icon: 'share', category: 'other' },
};

export function describeAgentTool(toolName: string | null | undefined): AgentToolVisualMeta {
  const clean = toolName?.trim() ?? '';
  if (!clean) return { title: '执行工具', icon: 'dot', category: 'other' };
  if (clean.startsWith('mcp__')) {
    const secondSep = clean.indexOf('__', 5);
    const remoteName = secondSep > 5 ? clean.slice(secondSep + 2).trim() : '';
    return {
      title: `远端 · ${remoteName || clean}`,
      icon: 'node',
      category: 'remote',
    };
  }
  return AGENT_TOOL_META[clean] ?? { title: clean, icon: 'dot', category: 'other' };
}

function formatArgValue(val: unknown, maxLen = 48): string {
  if (val === null || val === undefined) return '';
  const text = typeof val === 'string' ? val.replace(/\s+/g, ' ').trim() : JSON.stringify(val);
  if (text.length <= maxLen) return text;
  return `${text.slice(0, maxLen - 1)}…`;
}

const RISK_META: Record<
  AgentApprovalRisk,
  { label: string; tone: 'accent' | 'warning' | 'danger' }
> = {
  read: { label: '只读查询', tone: 'accent' },
  write: { label: '写入内容', tone: 'warning' },
  phone: { label: '手机操作', tone: 'warning' },
  dangerous: { label: '高风险操作', tone: 'danger' },
};

export interface ApprovalActionSummary {
  toolTitle: string;
  toolIcon: LineIconName;
  headline: string;
  riskLabel: string;
  riskTone: 'accent' | 'warning' | 'danger';
  /** `ours`: our own words, which are translated; everything else is shown as it is. */
  previewArgs: Array<{ label: string; value: string; ours?: boolean }>;
}

export function summarizeApprovalAction(
  approval: Pick<AgentApproval, 'toolName' | 'arguments' | 'argumentLabels' | 'appNames' | 'risk' | 'target'>,
): ApprovalActionSummary {
  const meta = describeAgentTool(approval.toolName);
  const args: Record<string, unknown> = { ...approval.arguments, ...approval.appNames };
  const riskInfo = RISK_META[approval.risk] ?? RISK_META.phone;

  let headline = meta.title;
  const xyTarget =
    approval.toolName === 'phone_tap_xy' && args.x !== undefined && args.y !== undefined
      ? `(${args.x}, ${args.y})${args.reason ? ` · ${formatArgValue(args.reason, 20)}` : ''}`
      : '';
  const target =
    formatArgValue(approval.target?.name, 28) ||
    xyTarget ||
    formatArgValue(args.command, 44) ||
    formatArgValue(args.package ?? args.packageName ?? args.app, 60) ||
    formatArgValue(args.path ?? args.file, 36) ||
    formatArgValue(args.url, 36) ||
    formatArgValue(args.query, 36) ||
    formatArgValue(args.title ?? args.key, 32) ||
    formatArgValue(args.nodeId ?? args.element, 24) ||
    formatArgValue(args.text, 28) ||
    formatArgValue(args.direction ?? args.kind, 24);
  if (target) {
    headline = `${meta.title} · ${target}`;
  }

  const previewArgs = approval.toolName === 'phone_calendar_create' ? [
    { label: '标题', value: String(args.title ?? '') },
    { label: '开始', value: typeof args.start === 'string' ? args.start : new Date(Number(args.startMs)).toLocaleString() },
    { label: '结束', value: typeof args.end === 'string' ? args.end : new Date(Number(args.endMs)).toLocaleString() },
    { label: '地点', value: String(args.location || '未指定'), ours: !args.location },
    ...(typeof args.remindMinutes === 'number' ? [{ label: '提醒', value: reminderWords(args.remindMinutes), ours: true }] : []),
  ] : approval.target ? approval.target.rows.map(row => ({ ...row, value: formatArgValue(row.value, 90) })) : Object.entries(args)
    .filter(([key, value]) => value !== undefined && value !== null && String(value).length > 0
      && !(approval.toolName.startsWith('browser_') && (key === 'ref' || key === 'tabId'))
      && !(key === 'submit' && value !== true))
    // What has a readable name comes first; the full list is one tap away.
    .sort(([a], [b]) => Number(!approval.argumentLabels?.[a]) - Number(!approval.argumentLabels?.[b]))
    .slice(0, 2)
    .map(([key, value]) => ({
      label: approval.argumentLabels?.[key] ?? key,
      value: formatArgValue(value, 64),
      ...(key === 'submit' ? { value: '按回车，文字马上交出去；在聊天里就是发送', ours: true } : {}),
    }));

  return {
    toolTitle: meta.title,
    toolIcon: meta.icon,
    headline,
    riskLabel: approval.toolName === 'phone_calendar_create' ? '写入系统日历' : riskInfo.label,
    riskTone: riskInfo.tone,
    previewArgs,
  };
}

/** 和 agent-core 的 ApprovalWording.reminder 说法一致：聊天里的卡片与悬浮卡片要写一样的话。 */
function reminderWords(minutes: number): string {
  if (minutes <= 0) return '开始时提醒';
  if (minutes % 1440 === 0) return `提前 ${minutes / 1440} 天`;
  if (minutes % 60 === 0) return `提前 ${minutes / 60} 小时`;
  return `提前 ${minutes} 分钟`;
}

export interface TimelineStepSummary {
  title: string;
  stepCount: number;
  statusTone: 'brand' | 'success' | 'warning' | 'danger';
}

export function summarizeTimelineSteps(
  events: readonly AgentRunEvent[],
  running: boolean,
): TimelineStepSummary {
  if (events.length === 0) {
    return {
      title: running ? '正在规划步骤…' : '暂无工具调用记录',
      stepCount: 0,
      statusTone: running ? 'brand' : 'success',
    };
  }

  let hasError = false;
  let hasWarning = false;
  let latestActiveTool: string | null = null;

  for (const event of events) {
    if (event.type === 'tool_started') {
      latestActiveTool = event.toolName;
    } else if (event.type === 'tool_finished') {
      if (event.status === 'ERROR') hasError = true;
      else if (event.status === 'DENIED') hasWarning = true;
    } else if (event.type === 'approval_expired') {
      hasWarning = true;
    }
  }

  // A finished step is reported twice, when it starts and when it ends: count what the list shows.
  const stepCount = pairTimelineSteps(events).length;

  if (running) {
    const activeMeta = describeAgentTool(latestActiveTool ?? events[events.length - 1]?.toolName);
    return {
      title: `正在${activeMeta.title}…`,
      stepCount,
      statusTone: hasError ? 'danger' : 'brand',
    };
  }

  if (hasError) {
    return {
      title: `部分步骤执行异常（共 ${stepCount} 步）`,
      stepCount,
      statusTone: 'danger',
    };
  }
  if (hasWarning) {
    return {
      title: `已拦截或中止部分动作（共 ${stepCount} 步）`,
      stepCount,
      statusTone: 'warning',
    };
  }
  return {
    title: `已完成 ${stepCount} 个执行步骤`,
    stepCount,
    statusTone: 'success',
  };
}

export interface TimelineTurnStep {
  id: string;
  seq: number;
  toolName: string | null;
  status: 'busy' | 'ok' | 'warning' | 'error';
  label: string;
  argsPreview: string | null;
  fullOutput: string | null;
  durationMs: number | null;
  at: number;
}

function normalizeStepSnippet(raw: string | null | undefined, maxLen = 88): string {
  const clean = (raw ?? '').replace(/\s+/g, ' ').trim();
  if (clean.length <= maxLen) return clean;
  return `${clean.slice(0, maxLen - 1)}…`;
}

/** One readable line of a tool's answer; the full answer stays behind the row's arrow. */
function briefToolResult(event: AgentRunEvent, expired: boolean): string {
  const detail = event.detail ?? '';
  if (event.status === 'DENIED' && /^approval rejected$/i.test(detail.trim())) {
    return expired ? '等待确认超时，已自动拒绝' : '你没有允许这一步';
  }
  // What these answer is a note to the model.
  if (event.status === 'OK' && ['use_pack', 'drop_pack', 'phone_screenshot', 'miniapp_read_source', 'recall_result'].includes(event.toolName ?? '')) return '';
  if (event.status !== 'OK') {
    const coded = /^(?:[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)+|CANCELLED|skipped_for_new_message)(?::\s*|$)([\s\S]*)/.exec(detail.trim());
    if (coded) {
      // Advice that names tools is for the model.
      const forUser = /^[“「\u4e00-\u9fff]/.test(coded[1]) && !/[a-z]+_[a-z]+/.test(coded[1]);
      return forUser ? normalizeStepSnippet(coded[1]) : describeToolFailure(detail) ?? '';
    }
    const plain = /^tool error:\s*([\s\S]+)/.exec(detail.trim());
    if (plain && /[\u4e00-\u9fff]/.test(plain[1])) {
      return normalizeStepSnippet(plain[1].replace(/[^。]*[a-z]+_[a-z]+[^。]*。?/g, ''));
    }
  }
  // Screen reads answer with JSON, sometimes after a readable first line.
  const text = detail.replace(/(^|\s)[{[]\s*["{[][\s\S]*$/, '');
  // Phone actions confirm with a code such as "OPENED com.example.app".
  if (event.status === 'OK' && event.toolName?.startsWith('phone_') && /^[A-Z][A-Z_]+(?![a-z])[^\u4e00-\u9fff]*$/.test(text.trim())) return '';
  return normalizeStepSnippet(text);
}

export function pairTimelineSteps(events: readonly AgentRunEvent[]): TimelineTurnStep[] {
  const steps: TimelineTurnStep[] = [];
  const expired = new Set<string>();
  const waiting = (toolName: string | null | undefined): number => {
    for (let i = steps.length - 1; i >= 0; i -= 1) {
      if (steps[i].status === 'busy' && steps[i].toolName === (toolName ?? null)) return i;
    }
    return -1;
  };
  for (const event of events) {
    if (event.type === 'tool_started') {
      steps.push({
        id: `${event.seq}-${event.toolName ?? 'tool'}`,
        seq: event.seq,
        toolName: event.toolName ?? null,
        status: 'busy',
        label: '正在执行工具…',
        argsPreview: event.argsPreview?.trim() || null,
        fullOutput: null,
        durationMs: null,
        at: event.at,
      });
      continue;
    }

    if (event.type === 'tool_finished') {
      const nextStatus: TimelineTurnStep['status'] =
        event.status === 'ERROR'
          ? 'error'
          : event.status === 'DENIED'
            ? 'warning'
            : 'ok';
      const prefix =
        nextStatus === 'error' ? '失败' : nextStatus === 'warning' ? '已拦截' : '完成';
      const pairedIndex = waiting(event.toolName);
      const brief = briefToolResult(event, pairedIndex >= 0 && expired.has(steps[pairedIndex].id));
      const label = brief ? `${prefix} · ${brief}` : prefix;
      const fullOut = event.fullDetail?.trim() || event.detail?.trim() || null;

      if (pairedIndex >= 0) {
        const existing = steps[pairedIndex];
        steps[pairedIndex] = {
          ...existing,
          status: nextStatus,
          label,
          argsPreview: event.argsPreview?.trim() || existing.argsPreview,
          fullOutput: fullOut,
          durationMs:
            typeof event.durationMs === 'number'
              ? event.durationMs
              : Math.max(0, event.at - existing.at) || null,
        };
      } else {
        steps.push({
          id: `${event.seq}-${event.toolName ?? 'tool'}`,
          seq: event.seq,
          toolName: event.toolName ?? null,
          status: nextStatus,
          label,
          argsPreview: event.argsPreview?.trim() || null,
          fullOutput: fullOut,
          durationMs: typeof event.durationMs === 'number' ? event.durationMs : null,
          at: event.at,
        });
      }
      continue;
    }

    if (event.type === 'approval_expired') {
      // The tool's own refusal follows; the expiry only says why, it is not another step.
      const index = waiting(event.toolName);
      if (index >= 0) {
        expired.add(steps[index].id);
        continue;
      }
    }

    const msg =
      event.type === 'approval_expired'
        ? '审批已超时自动拒绝'
        : normalizeStepSnippet(event.detail) || event.type;
    steps.push({
      id: `${event.seq}-${event.type}`,
      seq: event.seq,
      toolName: event.toolName ?? null,
      status: event.type === 'approval_expired' ? 'warning' : 'ok',
      label: msg,
      argsPreview: event.argsPreview?.trim() || null,
      fullOutput: event.fullDetail?.trim() || event.detail?.trim() || null,
      durationMs: typeof event.durationMs === 'number' ? event.durationMs : null,
      at: event.at,
    });
  }
  return steps;
}

export function formatModelBadge(
  settings: Pick<AgentModelSettings, 'model' | 'hasKey'> | null | undefined,
): { text: string; ready: boolean } {
  const cleanModel = settings?.model?.trim() ?? '';
  if (settings?.hasKey && cleanModel) {
    return { text: cleanModel, ready: true };
  }
  if (cleanModel) {
    return { text: `${cleanModel} · 缺 Key`, ready: false };
  }
  return { text: '配置模型', ready: false };
}

export interface RureaStarterPrompt {
  id: string;
  title: string;
  subtitle: string;
  goal: string;
}

/**
 * 新对话欢迎页的四条「你可以这样」。
 *
 * 每条都是可以直接开始的日常任务，并把「做完之后你拿到什么」写清楚 ——
 * 不再用「查看工作区 / 识别当前屏幕 / 检查系统设置」这类开发味文案。
 */
export const RUREA_STARTER_PROMPTS: readonly RureaStarterPrompt[] = [
  {
    id: 'collect_guide',
    title: '收集小红书攻略',
    subtitle: '整理成一份可离线看的文档',
    goal: '请去小红书搜集「周末两天一夜周边游」的攻略，把交通、住宿、景点路线和花费整理成一份 Markdown 文档存到工作区，写完把文档发给我。',
  },
  {
    id: 'offline_mini_tool',
    title: '做一个离线小工具',
    subtitle: '一句话造个不用联网的小应用',
    goal: '请帮我做一个可以离线使用的小工具：输入金额和人数，自动算出每人应付和四舍五入后的零钱。做好后放到小工具里，我点开就能用。',
  },
  {
    id: 'morning_brief',
    title: '设每日早间简报',
    subtitle: '每天早上定时把重点送到手机上',
    goal: '请设一个每天早上 8 点的定时简报：把当天的天气、我在工作区里的待办和最近三条重要记忆汇总成一段话推送到手机上。',
  },
  {
    id: 'browser_compare',
    title: '浏览器比价整理成表',
    subtitle: '查完资料汇总成一张对比表',
    goal: '请用内置浏览器查一下「降噪耳机」在几个主流电商的价格和主要参数，整理成一张对比表（型号、价格、续航、降噪深度、优缺点）存到工作区，并把表格发给我。',
  },
];

export interface WebSearchModeOption {
  value: AgentWebSearchMode;
  label: string;
  hint: string;
}

export const WEB_SEARCH_MODE_OPTIONS: readonly WebSearchModeOption[] = [
  {
    value: 'auto',
    label: '按需自动',
    hint: '默认交给模型按问题时效性自主决定是否联网搜索，无需任何手动开关',
  },
  {
    value: 'ask',
    label: '每次询问',
    hint: '模型准备联网搜索或抓取网页前先弹出审批确认卡',
  },
  {
    value: 'off',
    label: OFF_LABEL,
    hint: '完全卸载联网工具，仅使用大模型先验知识、工作区与本机能力',
  },
];

export interface WebSearchProviderPreset {
  id: AgentWebSearchProvider;
  name: string;
  badge: string;
  defaultBaseUrl: string;
  requiresKey: boolean;
  keyPlaceholder: string;
  description: string;
}

export const WEB_SEARCH_PROVIDER_PRESETS: readonly WebSearchProviderPreset[] = [
  {
    id: 'free_auto',
    name: '免 Key 自动',
    badge: '默认零配置',
    defaultBaseUrl: '',
    requiresKey: false,
    keyPlaceholder: '无需 API Key',
    description: '优先使用轻量公共搜索源并自动回退；若遇频控可随时切换下方付费 API 引擎',
  },
  {
    id: 'bocha',
    name: '博查 Bocha',
    badge: '国内直连',
    defaultBaseUrl: 'https://api.bochaai.com/v1/web-search',
    requiresKey: true,
    keyPlaceholder: 'sk-...',
    description: '中文网页与实时资讯友好，国内网络直连稳定（需博查 Web Search API Key）',
  },
  {
    id: 'tavily',
    name: 'Tavily',
    badge: 'AI 搜索',
    defaultBaseUrl: 'https://api.tavily.com/search',
    requiresKey: true,
    keyPlaceholder: 'tvly-...',
    description: '面向 Agent 的结构化摘要检索（需 Tavily API Key）',
  },
  {
    id: 'brave',
    name: 'Brave',
    badge: '独立索引',
    defaultBaseUrl: 'https://api.search.brave.com/res/v1/web/search',
    requiresKey: true,
    keyPlaceholder: 'BSA...',
    description: 'Brave Search 官方 JSON 索引（需 X-Subscription-Token）',
  },
  {
    id: 'searxng',
    name: 'SearXNG',
    badge: '自建聚合',
    defaultBaseUrl: '',
    requiresKey: false,
    keyPlaceholder: '可选 Bearer Token',
    description: '连接自己部署在公网 HTTPS 或局域网/Tailscale 上的 SearXNG 实例',
  },
];
