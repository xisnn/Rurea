export interface MiniAppInspiration {
  id: string;
  icon: string;
  label: string;
  idea: string;
}

export const MINIAPP_INSPIRATIONS: readonly MiniAppInspiration[] = [
  {
    id: 'water',
    icon: '💧',
    label: '每日喝水打卡',
    idea: '做一个「每日喝水打卡」小工具：设定每日 2000ml 目标，带圆形进度环、+250ml / +500ml 快捷按钮、今日饮水记录和完成时的轻触震动反馈',
  },
  {
    id: 'food-wheel',
    icon: '🎡',
    label: '今天吃什么转盘',
    idea: '做一个「今天吃什么转盘」小工具：内置常见美食并支持自由增删选项，点击流畅转动抽签并记录每次结果',
  },
  {
    id: 'ledger',
    icon: '🧾',
    label: '极简记账',
    idea: '做一个「极简记账」小工具：显示本月和今日总支出、餐饮/交通/日用/娱乐分类标签、快速记一笔与按时间倒序的消费明细',
  },
  {
    id: 'countdown',
    icon: '📅',
    label: '倒数日',
    idea: '做一个「倒数日」小工具：顶部大字展示最关心的目标倒计时卡片，支持新增和删除多个纪念日、旅行或考试日期',
  },
];

export function buildMiniAppCreateDraft(idea: string): string {
  const clean = idea.trim();
  if (!clean) return '';
  return `请调用 miniapp_create 为我创建一个本地小工具：${clean}\n要求：优先纯离线实现；若确实需要公开联网或调用我的流云 AI，请先用大白话向我征询同意并说明不同意时的纯离线替代或降级方案。界面请善用内置 Rurea 设计 Token（--bg / --surface / --accent / --radius-card 等）做到精致原生质感，并在关键交互加上 RureaMiniApp.haptic() 轻触反馈。`;
}

export function buildMiniAppEditDraft(app: { id: string; name: string }): string {
  const name = app.name.trim() || app.id;
  return `请修改小工具「${name}」（miniappId: ${app.id}）：先用 miniapp_read_source 看现有代码，再用 miniapp_patch 只改需要改的地方，其余功能、样式和已有数据都保持不变。\n我想调整：`;
}

/** The errors themselves stay with the app: the partner reads them together with the code. */
export function buildMiniAppFixDraft(app: { id: string; name: string }): string {
  const name = app.name.trim() || app.id;
  return `小工具「${name}」（miniappId: ${app.id}）用的时候出错了，请帮我修好：先用 miniapp_read_source 看代码和记下来的报错（errors_while_used），找到原因，再用 miniapp_patch 只改有问题的地方，其余功能、样式和已有数据都保持不变。`;
}

export function formatMiniAppBadge(app: { recordCount?: number; kvCount?: number }): string {
  const records = app.recordCount ?? 0;
  const kv = app.kvCount ?? 0;
  if (records > 0) return `${records} 条记录`;
  if (kv > 0) return `${kv} 项数据`;
  return '离线就绪';
}

/** One row of the version list: which version it is, when it was made and what was changed after it. */
export function formatMiniAppVersion(item: { version: number; updatedAt: number; note?: string }): {
  title: string;
  detail: string;
} {
  const d = new Date(item.updatedAt);
  const pad = (n: number) => String(n).padStart(2, '0');
  const time = `${d.getMonth() + 1} 月 ${d.getDate()} 日 ${pad(d.getHours())}:${pad(d.getMinutes())}`;
  const note = item.note?.trim();
  return {
    title: `第 ${item.version} 版 · ${time}`,
    detail: note ? `之后的改动：${note}` : '之后又改过一次',
  };
}

export function chunkMiniAppPairs<T>(items: readonly T[]): Array<[T, T | null]> {
  const rows: Array<[T, T | null]> = [];
  for (let i = 0; i < items.length; i += 2) {
    rows.push([items[i], items[i + 1] ?? null]);
  }
  return rows;
}

export function formatMissingShortcutNotice(missingId?: string): string {
  return missingId
    ? '该桌面快捷方式对应的小工具已删除，已为你打开小工具货架'
    : '';
}

export interface MiniAppPinResultLike {
  supported: boolean;
  requested: boolean;
  permissionDenied?: boolean;
  permissionState?: 'allowed' | 'ask' | 'denied' | 'unknown';
  message: string;
}

export interface MiniAppPinOutcome {
  kind: 'permission_denied' | 'unsupported' | 'requested' | 'rejected';
  title: string;
  message: string;
  showSettingsAction: boolean;
}

export function classifyMiniAppPinOutcome(res: MiniAppPinResultLike): MiniAppPinOutcome {
  if (res.permissionDenied || res.permissionState === 'denied') {
    return {
      kind: 'permission_denied',
      title: '需要开启桌面快捷方式权限',
      message: res.message || '当前系统拦截了「桌面快捷方式」权限，开启后即可把小工具放到桌面',
      showSettingsAction: true,
    };
  }
  if (!res.supported) {
    return {
      kind: 'unsupported',
      title: '暂不支持放到桌面',
      message: res.message || '当前手机桌面暂不支持固定快捷方式',
      showSettingsAction: false,
    };
  }
  if (res.requested) {
    return {
      kind: 'requested',
      title: '已发送桌面请求',
      message: res.message || '已向桌面发送快捷方式请求，请在系统弹窗确认',
      showSettingsAction: true,
    };
  }
  return {
    kind: 'rejected',
    title: '未能添加到桌面',
    message: res.message || '桌面未接受添加请求，请检查系统「桌面快捷方式」权限',
    showSettingsAction: true,
  };
}

export interface MiniAppEditSessionPlan {
  action: 'keep' | 'switch' | 'create';
  targetSessionId?: string;
  newSessionTitle?: string;
}

export function resolveMiniAppEditSessionRoute(params: {
  sourceSessionId?: string | null;
  activeSessionId?: string | null;
  sessions: ReadonlyArray<{ id: string; buddyId?: string | null }>;
  miniAppName?: string | null;
}): MiniAppEditSessionPlan {
  const src = params.sourceSessionId?.trim() || null;
  if (src && params.sessions.some(session => session.id === src)) {
    if (params.activeSessionId === src) {
      return { action: 'keep', targetSessionId: src };
    }
    return { action: 'switch', targetSessionId: src };
  }
  const cleanName = params.miniAppName?.trim() ?? '';
  const newSessionTitle = cleanName ? `小工具 · ${cleanName.slice(0, 24)}` : '小工具编辑';
  return { action: 'create', newSessionTitle };
}

// ── R27.29 Leg 2: Capability badges, permission settings, and runtime consent modals ──

export type MiniAppCapabilityTierLike = 'offline' | 'network' | 'ai_network';
export type MiniAppAiModeLike = 'unset' | 'ask' | 'manual' | 'full' | 'paused';

export interface MiniAppDeclaredPermissionsLike {
  ai?: {
    enabled: boolean;
    vision?: boolean;
    reason?: string;
  };
  network?: {
    domains: Array<{ host: string; reason: string }>;
  };
}

export interface MiniAppPermissionGrantLike {
  aiMode: MiniAppAiModeLike;
  networkAllowed: boolean;
  allowedDomains: string[];
  networkPaused?: boolean;
  domainScopeRestricted?: boolean;
}

export interface MiniAppCapabilitySourceLike {
  capabilityTier?: MiniAppCapabilityTierLike;
  declaredPermissions?: MiniAppDeclaredPermissionsLike;
  permissionGrant?: MiniAppPermissionGrantLike;
}

export interface MiniAppCapabilityBadge {
  tier: MiniAppCapabilityTierLike;
  label: string;
  statusHint: string;
  pillText: string;
  tone: 'neutral' | 'network' | 'ai' | 'paused';
}

export interface MiniAppAiModeOption {
  mode: Exclude<MiniAppAiModeLike, 'unset'>;
  label: string;
  description: string;
  recommended?: boolean;
}

export const MINIAPP_AI_MODE_OPTIONS: readonly MiniAppAiModeOption[] = [
  {
    mode: 'full',
    label: '懒人最大权限',
    description: '自动放行该小工具的 AI 调用与声明的公开联网（底层保留 60 秒 10 次防死循环保护）',
  },
  {
    mode: 'manual',
    label: '手动点击允许（推荐）',
    description: '仅你主动点击按钮时才可调用 AI，禁止后台自动运行',
    recommended: true,
  },
  {
    mode: 'ask',
    label: '每次询问',
    description: '每次调用流云模型前都弹窗向你确认',
  },
  {
    mode: 'paused',
    label: '暂停使用',
    description: '一键停用 AI，立刻退回纯离线态',
  },
];

export function getMiniAppCapabilityTier(app: MiniAppCapabilitySourceLike): MiniAppCapabilityTierLike {
  if (app.capabilityTier) return app.capabilityTier;
  if (app.declaredPermissions?.ai?.enabled) return 'ai_network';
  if ((app.declaredPermissions?.network?.domains?.length ?? 0) > 0) return 'network';
  return 'offline';
}

export function hasMiniAppPermissionsMenu(app: MiniAppCapabilitySourceLike): boolean {
  return getMiniAppCapabilityTier(app) !== 'offline';
}

export function isMiniAppPublicNetworkEnabled(
  grant?: MiniAppPermissionGrantLike | null,
  declared?: MiniAppDeclaredPermissionsLike | null,
): boolean {
  const domains = declared?.network?.domains ?? [];
  if (domains.length === 0) return false;
  if (!grant) return false;
  if (grant.networkPaused) return false;
  return Boolean(grant.networkAllowed || grant.aiMode === 'full');
}

export function formatMiniAppCapabilityBadge(app: MiniAppCapabilitySourceLike): MiniAppCapabilityBadge {
  const tier = getMiniAppCapabilityTier(app);
  const grant = app.permissionGrant;
  if (tier === 'offline') {
    return {
      tier: 'offline',
      label: '纯离线',
      statusHint: '',
      pillText: '纯离线',
      tone: 'neutral',
    };
  }
  if (tier === 'network') {
    if (grant?.networkPaused) {
      return {
        tier: 'network',
        label: '联网',
        statusHint: '已暂停',
        pillText: '联网 · 已暂停',
        tone: 'paused',
      };
    }
    if (!grant?.networkAllowed) {
      return {
        tier: 'network',
        label: '联网',
        statusHint: '待授权',
        pillText: '联网 · 待授权',
        tone: 'network',
      };
    }
    return {
      tier: 'network',
      label: '联网',
      statusHint: '',
      pillText: '联网',
      tone: 'network',
    };
  }
  // ai_network
  if (grant?.aiMode === 'paused') {
    return {
      tier: 'ai_network',
      label: 'AI · 联网',
      statusHint: '已暂停',
      pillText: 'AI · 已暂停',
      tone: 'paused',
    };
  }
  if (!grant || grant.aiMode === 'unset') {
    return {
      tier: 'ai_network',
      label: 'AI · 联网',
      statusHint: '待授权',
      pillText: 'AI · 待授权',
      tone: 'ai',
    };
  }
  return {
    tier: 'ai_network',
    label: 'AI · 联网',
    statusHint: '',
    pillText: 'AI · 联网',
    tone: 'ai',
  };
}

export function formatMiniAppPermissionSummary(app: MiniAppCapabilitySourceLike): string {
  const tier = getMiniAppCapabilityTier(app);
  if (tier === 'offline') return '纯离线 · 零权限打扰';
  const grant = app.permissionGrant;
  const parts: string[] = [];
  if (tier === 'ai_network') {
    const modeLabel =
      grant?.aiMode === 'full'
        ? '懒人最大权限'
        : grant?.aiMode === 'manual'
          ? '手动点击允许'
          : grant?.aiMode === 'ask'
            ? '每次询问'
            : grant?.aiMode === 'paused'
              ? 'AI 已暂停'
              : 'AI 待授权';
    parts.push(modeLabel);
  }
  const hasDomains = (app.declaredPermissions?.network?.domains?.length ?? 0) > 0;
  if (hasDomains) {
    if (grant?.networkPaused) {
      parts.push('公开联网已暂停');
    } else if (isMiniAppPublicNetworkEnabled(grant, app.declaredPermissions)) {
      parts.push('公开联网已开启');
    } else {
      parts.push('公开联网待授权');
    }
  }
  return parts.join(' · ') || '权限可控';
}

export function buildMiniAppAiModePatch(
  currentGrant: MiniAppPermissionGrantLike | undefined,
  nextMode: Exclude<MiniAppAiModeLike, 'unset'>,
  declared?: MiniAppDeclaredPermissionsLike,
): MiniAppPermissionGrantLike {
  const hasDomains = (declared?.network?.domains?.length ?? 0) > 0;
  const base: MiniAppPermissionGrantLike = {
    aiMode: currentGrant?.aiMode ?? 'unset',
    networkAllowed: currentGrant?.networkAllowed ?? false,
    allowedDomains: currentGrant?.allowedDomains ? [...currentGrant.allowedDomains] : [],
    networkPaused: currentGrant?.networkPaused ?? false,
    domainScopeRestricted: currentGrant?.domainScopeRestricted ?? false,
  };
  if (nextMode === 'full') {
    return {
      aiMode: 'full',
      networkAllowed: hasDomains ? !base.networkPaused : false,
      allowedDomains: hasDomains && !base.networkPaused ? [] : base.allowedDomains,
      networkPaused: hasDomains ? base.networkPaused : false,
      domainScopeRestricted: hasDomains && base.networkPaused ? base.domainScopeRestricted : false,
    };
  }
  return {
    ...base,
    aiMode: nextMode,
  };
}

export function buildMiniAppNetworkTogglePatch(
  currentGrant: MiniAppPermissionGrantLike | undefined,
  enable: boolean,
  declared?: MiniAppDeclaredPermissionsLike,
): MiniAppPermissionGrantLike {
  const hasDomains = (declared?.network?.domains?.length ?? 0) > 0;
  const aiMode = currentGrant?.aiMode ?? 'unset';
  if (!hasDomains) {
    return {
      aiMode,
      networkAllowed: false,
      allowedDomains: [],
      networkPaused: false,
      domainScopeRestricted: false,
    };
  }
  if (enable) {
    return {
      aiMode,
      networkAllowed: true,
      allowedDomains: [],
      networkPaused: false,
      domainScopeRestricted: false,
    };
  }
  return {
    aiMode,
    networkAllowed: false,
    allowedDomains: [],
    networkPaused: true,
    domainScopeRestricted: false,
  };
}

export interface MiniAppPermissionPromptEventLike {
  requestId: string;
  appId: string;
  kind: 'ai' | 'network' | 'audio';
  host?: string;
  reason?: string;
  vision: boolean;
  askEveryTime: boolean;
}

export interface MiniAppPermissionDecisionLike {
  approved: boolean;
  allowOnce?: boolean;
  grant?: Partial<MiniAppPermissionGrantLike>;
}

export interface MiniAppPermissionPromptAction {
  id: string;
  label: string;
  tone: 'primary' | 'secondary' | 'danger';
  decision: MiniAppPermissionDecisionLike;
}

export interface MiniAppPermissionPromptModel {
  badgeLabel: string;
  title: string;
  purpose: string;
  host?: string;
  visionNotice?: string;
  transparencyNotice: string;
  actions: MiniAppPermissionPromptAction[];
}

export function buildMiniAppPermissionPromptModel(
  event: MiniAppPermissionPromptEventLike,
  appName: string,
  currentGrant?: MiniAppPermissionGrantLike,
  declared?: MiniAppDeclaredPermissionsLike,
): MiniAppPermissionPromptModel {
  const safeName = appName.trim() || event.appId;
  const hasDomains = (declared?.network?.domains?.length ?? 0) > 0;
  const baseGrant: MiniAppPermissionGrantLike = {
    aiMode: currentGrant?.aiMode ?? 'unset',
    networkAllowed: currentGrant?.networkAllowed ?? false,
    allowedDomains: currentGrant?.allowedDomains ? [...currentGrant.allowedDomains] : [],
    networkPaused: currentGrant?.networkPaused ?? false,
    domainScopeRestricted: currentGrant?.domainScopeRestricted ?? false,
  };

  if (event.kind === 'ai') {
    const purpose = event.reason?.trim() || declared?.ai?.reason?.trim() || '调用你的流云模型完成本次智能处理';
    const visionNotice = event.vision ? '本次包含发送你选中的照片进行识图' : undefined;
    const transparencyNotice =
      '会通过网络将本次内容发往你当前配置的模型服务商，并消耗模型额度；不会读取你的聊天记录、API 密钥或其他小工具数据。';

    if (event.askEveryTime) {
      return {
        badgeLabel: 'AI · 联网',
        title: `「${safeName}」想调用你的流云 AI`,
        purpose,
        visionNotice,
        transparencyNotice,
        actions: [
          {
            id: 'allow_once',
            label: '允许这一次',
            tone: 'primary',
            decision: { approved: true, allowOnce: true },
          },
          {
            id: 'switch_full',
            label: '切为懒人最大权限（以后不再问）',
            tone: 'secondary',
            decision: {
              approved: true,
              grant: buildMiniAppAiModePatch(baseGrant, 'full', declared),
            },
          },
          {
            id: 'deny',
            label: '拒绝本次',
            tone: 'danger',
            decision: { approved: false },
          },
        ],
      };
    }

    return {
      badgeLabel: 'AI · 联网',
      title: `「${safeName}」想调用你的流云 AI`,
      purpose,
      visionNotice,
      transparencyNotice,
      actions: [
        {
          id: 'manual',
          label: '手动点击允许（推荐）',
          tone: 'primary',
          decision: {
            approved: true,
            grant: { ...baseGrant, aiMode: 'manual' },
          },
        },
        {
          id: 'full',
          label: '懒人最大权限',
          tone: 'secondary',
          decision: {
            approved: true,
            grant: {
              aiMode: 'full',
              networkAllowed: hasDomains,
              allowedDomains: [],
              networkPaused: false,
              domainScopeRestricted: false,
            },
          },
        },
        {
          id: 'ask',
          label: '每次询问（仅这次允许）',
          tone: 'secondary',
          decision: {
            approved: true,
            allowOnce: true,
            grant: { ...baseGrant, aiMode: 'ask' },
          },
        },
        {
          id: 'deny',
          label: '拒绝（保持离线）',
          tone: 'danger',
          decision: { approved: false },
        },
      ],
    };
  }

  // network or audio
  const host = event.host?.trim() || '';
  const declaredHosts = (declared?.network?.domains ?? []).map(d => d.host);
  const existingAllowed =
    baseGrant.networkAllowed || baseGrant.aiMode === 'full' ? baseGrant.allowedDomains : [];
  const mergedAllowed = Array.from(new Set([...existingAllowed, ...(host ? [host] : [])]));
  const coversAllDeclared =
    declaredHosts.length > 0 && declaredHosts.every(item => mergedAllowed.includes(item));
  const purpose =
    event.reason?.trim() ||
    declared?.network?.domains?.find(d => d.host === host)?.reason ||
    (event.kind === 'audio' ? '播放公开音频资源' : '获取公开只读数据');

  return {
    badgeLabel: '公开联网',
    title: `「${safeName}」想连接公开网络`,
    purpose,
    host: host || undefined,
    transparencyNotice:
      '仅以只读方式获取公开数据，不消耗你的模型额度，不会上传你的本地记录、相册或账号信息。',
    actions: [
      {
        id: 'allow_always',
        label: '始终允许此公开接口',
        tone: 'primary',
        decision: {
          approved: true,
          grant: {
            ...baseGrant,
            networkAllowed: true,
            networkPaused: false,
            allowedDomains: coversAllDeclared ? [] : mergedAllowed,
            domainScopeRestricted: !coversAllDeclared && mergedAllowed.length > 0,
          },
        },
      },
      {
        id: 'allow_once',
        label: '仅允许这一次',
        tone: 'secondary',
        decision: { approved: true, allowOnce: true },
      },
      {
        id: 'deny',
        label: '拒绝（保持离线）',
        tone: 'danger',
        decision: { approved: false },
      },
    ],
  };
}
