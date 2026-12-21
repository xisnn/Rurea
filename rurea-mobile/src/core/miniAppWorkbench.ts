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
  return `请调用 miniapp_create 为我创建一个离线小工具：${clean}\n要求：单页纯离线、善用内置 Rurea 设计 Token（--bg / --surface / --accent / --radius-card 等）做到精致原生质感，并在关键交互加上 RureaMiniApp.haptic() 轻触反馈。`;
}

export function buildMiniAppEditDraft(app: { id: string; name: string }): string {
  const name = app.name.trim() || app.id;
  return `请修改小工具「${name}」（miniappId: ${app.id}），调用 miniapp_update 原地热更新，并完整保留原有本地 KV 与 records 数据。\n我想调整：`;
}

export function formatMiniAppBadge(app: { recordCount?: number; kvCount?: number }): string {
  const records = app.recordCount ?? 0;
  const kv = app.kvCount ?? 0;
  if (records > 0) return `${records} 条记录`;
  if (kv > 0) return `${kv} 项数据`;
  return '离线就绪';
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
