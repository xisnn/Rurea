/**
 * Rurea C1 流式 UX 纯逻辑（零原生依赖，可完整单测）：
 *
 * 1. 快照以 native `agentStream` 推送为主，轮询只做兜底；
 * 2. 平滑打字机增量推进（含代理对安全切片，不把 emoji 截成乱码；尊重 reduceMotion）；
 * 3. `agentStream` 推送事件合并（不回退终态、不串老 runId、不覆盖等待审批状态）；
 * 4. 零闪烁收尾视图模型（streaming → stopping → completed 落盘前无缝衔接，直到 thread 同步完成）。
 */
import type {
  AgentDeliverable,
  AgentPhase,
  AgentSnapshot,
  AgentStreamEvent,
  AgentThreadMessage,
} from './agent';

/**
 * 有任务时的快照兜底轮询间隔。文本由 native 每 40ms 推送，审批、接管、工具步骤由
 * `stateChanged` 推送触发重读，所以这里只负责补上漏掉的推送，不必更快。
 */
export const STREAM_POLL_MS = 1_000;
/** 打字机增量逐帧推进间隔（仅在待显示缓冲 > 0 时运行） */
export const TYPEWRITER_TICK_MS = 24;

const PHASE_LABELS: Record<AgentPhase, string> = {
  idle: '等待任务',
  queued: '已排队',
  preparing: '准备中',
  running: '执行中',
  waiting_user: '等待你',
  waiting_phone_seat: '等待手机空闲',
  stopping: '正在中断…',
  completed: '已完成',
  failed: '失败',
  interrupted: '已中断',
};

export function isActiveAgentPhase(phase: AgentPhase): boolean {
  return (
    phase === 'queued' ||
    phase === 'preparing' ||
    phase === 'running' ||
    phase === 'waiting_user' || phase === 'waiting_phone_seat'
  );
}

export function isTerminalAgentPhase(phase: AgentPhase): boolean {
  return phase === 'completed' || phase === 'failed' || phase === 'interrupted';
}

/** 推送已带的内容直接合并；这几种情况还要重读权威快照。 */
export function streamEventNeedsSnapshot(event: AgentStreamEvent): boolean {
  return Boolean(event.threadChanged || event.stateChanged) || isTerminalAgentPhase(event.phase);
}

/**
 * 代理对安全切片：若 `end` 恰好落在 UTF-16 高代理码元上，向后多取 1 码元，
 * 避免打字机逐字推进时把 emoji 截成非法半字符。
 */
export function safeSlice(text: string, end: number): string {
  if (end <= 0) return '';
  if (end >= text.length) return text;
  const code = text.charCodeAt(end - 1);
  if (code >= 0xd800 && code <= 0xdbff && end < text.length) {
    return text.slice(0, end + 1);
  }
  return text.slice(0, end);
}

/**
 * 计算下一帧应展示的字符长度：
 * - `reduceMotion === true` 时直接展示全文（无障碍零动效）；
 * - 缓冲较小时以 2~4 字平稳推进（打字机观感），大块突增时按 1/6 追赶不积压；
 * - 目标文本清空或缩短（如切到下一步）时立即对齐。
 */
export function advanceRevealedLength(
  currentLen: number,
  targetLen: number,
  reduceMotion: boolean,
): number {
  if (targetLen <= 0) return 0;
  if (reduceMotion) return targetLen;
  if (currentLen >= targetLen) return targetLen;
  const backlog = targetLen - currentLen;
  const step =
    backlog <= 6 ? Math.min(backlog, 2)
    : backlog <= 24 ? Math.min(backlog, 4)
    : Math.ceil(backlog / 6);
  return Math.min(targetLen, currentLen + step);
}

/**
 * 将 native 推送的 `agentStream` 事件安全合并到现有快照：
 * - 不接受空基线（等首次权威 snapshot）；
 * - 同 runId 下绝不把已终态（completed/failed/interrupted）回退成 running；
 * - 正在等待用户审批或接管时，保留 `waiting_user` 阶段；
 * - 跨 runId 时仅在旧 run 已结束或空闲时接受新 run，防止延迟事件串写。
 */
export function applyStreamEvent(
  prev: AgentSnapshot | null,
  event: AgentStreamEvent,
): AgentSnapshot | null {
  if (!prev || (event.threadId && prev.threadId !== event.threadId)) return prev;
  const sameRun = prev.runId !== null && event.runId !== null && prev.runId === event.runId;
  if (prev.runId && event.runId && !sameRun) {
    if (!isTerminalAgentPhase(prev.phase) && prev.phase !== 'idle') {
      return prev;
    }
    return {
      ...prev,
      runId: event.runId,
      phase: event.phase,
      step: event.step,
      streamText: event.streamText,
      repliesRejected: event.repliesRejected ?? 0,
      thinkingText: event.thinkingText ?? null,
      thinkingLive: event.thinkingLive ?? false,
      thinkingMs: event.thinkingMs ?? null,
      usage: event.usage ?? null,
      compactionNotice: event.compactionNotice ?? null,
      retryNotice: event.retryNotice ?? null,
      deliverables: event.deliverables,
      events: event.progressEvent ? [event.progressEvent] : event.batchEvent ? [event.batchEvent] : [],
    };
  }
  if (sameRun && isTerminalAgentPhase(prev.phase) && !isTerminalAgentPhase(event.phase)) {
    return prev;
  }
  const keepWaiting = Boolean(prev.pendingApproval || prev.pendingHandoff);
  const progress = event.progressEvent ?? event.batchEvent;
  const nextPhase: AgentPhase = keepWaiting && !isTerminalAgentPhase(event.phase)
    ? 'waiting_user'
    : event.phase;
  return {
    ...prev,
    runId: event.runId ?? prev.runId,
    phase: nextPhase,
    ...(progress && !prev.events?.some(e => e.seq >= progress.seq && e.type === progress.type)
      ? {events: [...(prev.events ?? []), progress].slice(-40)} : {}),
    step: sameRun ? Math.max(prev.step, event.step) : event.step,
    streamText: event.streamText,
    ...(event.repliesRejected !== undefined ? { repliesRejected: event.repliesRejected } : {}),
    ...(event.thinkingText !== undefined ? { thinkingText: event.thinkingText } : {}),
    ...(event.thinkingLive !== undefined ? { thinkingLive: event.thinkingLive } : {}),
    ...(event.thinkingMs !== undefined ? { thinkingMs: event.thinkingMs } : {}),
    ...(event.usage !== undefined ? { usage: event.usage } : {}),
    ...(event.compactionNotice !== undefined ? { compactionNotice: event.compactionNotice } : {}),
    ...(event.phase === 'idle'
      ? { deliverables: undefined }
      : event.deliverables !== undefined ? { deliverables: event.deliverables } : {}),
    ...(event.retryNotice !== undefined ? { retryNotice: event.retryNotice } : {}),
  };
}

export type StreamingBubbleMode =
  | 'hidden'
  | 'working'
  | 'streaming'
  | 'stopping'
  | 'settling';

export interface StreamingBubbleState {
  visible: boolean;
  mode: StreamingBubbleMode;
  statusLabel: string;
  targetText: string;
  showCursor: boolean;
  canStop: boolean;
  /** 这次任务里没通过核对的回答数。多了一个，就是刚才那段不算数了。 */
  rejected?: number;
  deliverables?: readonly AgentDeliverable[];
}

export interface ResolveStreamingBubbleInput {
  snapshot: AgentSnapshot | null;
  thread: readonly AgentThreadMessage[];
  backgroundPermissionMissing: boolean;
}

/**
 * 推导当前流式气泡的渲染态：
 * - 有审批卡/接管卡时不重复占用主注意力；
 * - `queued`/`preparing`/`running`/`waiting_user` → 实时增量展示（可随时中断）；
 * - `stopping` → 保留已生成的半截文本并明确显示「正在中断…」，不突兀消失；
 * - `completed` 且 `thread` 尚未刷新出对应回复 → 进入 `settling` 无缝承接，消除完成瞬间闪烁。
 */
export function resolveStreamingBubble({
  snapshot,
  thread,
  backgroundPermissionMissing,
}: ResolveStreamingBubbleInput): StreamingBubbleState {
  const phase = snapshot?.phase ?? 'idle';
  const terminal = isTerminalAgentPhase(phase);
  const last = thread[thread.length - 1];
  const deliverables = phase === 'idle' ? undefined : snapshot?.deliverables;
  const savedReplies = snapshot && (terminal || deliverables?.length)
    ? thread.filter((message) => message.role === 'assistant' && (
        message.runId
          ? message.runId === snapshot.runId
          : terminal && message === last && message.text.trim() === snapshot.text?.trim()
      ))
    : [];
  const unsavedDeliverables = savedReplies.length > 0
    ? deliverables?.filter((file) => !savedReplies.some((message) =>
        message.deliverables?.some((saved) => saved.relativePath === file.relativePath)))
    : deliverables;
  const deliveryState = unsavedDeliverables?.length ? { deliverables: unsavedDeliverables } : {};
  const hidden: StreamingBubbleState = {
    visible: false,
    mode: 'hidden',
    statusLabel: '',
    targetText: '',
    showCursor: false,
    canStop: false,
    ...deliveryState,
  };
  if (!snapshot || snapshot.pendingApproval || snapshot.pendingHandoff) return hidden;

  const streamText = snapshot.streamText ?? '';
  const rejected = snapshot.repliesRejected ?? 0;

  // The reply is saved a moment before the run is reported as over. From then on the saved copy is the one to show.
  if (last?.role === 'assistant' && last.runId && last.runId === snapshot.runId) return hidden;

  if (isActiveAgentPhase(phase)) {
    const stepSuffix = snapshot.step ? ` · 第 ${snapshot.step} 步` : '';
    const bgSuffix = snapshot.backgroundDisplayId ? ' · 后台屏' : '';
    let statusLabel: string;
    if (snapshot.backgroundLost) {
      statusLabel = backgroundPermissionMissing ? '等待 Shizuku 授权…' : '等待后台屏恢复…';
    } else if (phase === 'waiting_user') {
      statusLabel = '等你处理…';
    } else if (streamText.length > 0) {
      statusLabel = `正在生成${stepSuffix}${bgSuffix}`;
    } else {
      statusLabel = `${PHASE_LABELS[phase]}${stepSuffix}${bgSuffix}`;
    }
    return {
      visible: true,
      mode: streamText.length > 0 ? 'streaming' : 'working',
      statusLabel,
      targetText: streamText,
      showCursor: streamText.length > 0,
      canStop: true,
      rejected,
      ...deliveryState,
    };
  }

  if (phase === 'stopping') {
    return {
      visible: true,
      mode: 'stopping',
      statusLabel: PHASE_LABELS.stopping,
      targetText: streamText,
      showCursor: false,
      canStop: false,
      rejected,
      ...deliveryState,
    };
  }

  // Only the final reply carries the run id. Never compare its text: the saved copy is trimmed and
  // redacted and may end with a progress summary, and the reply would then be shown twice.
  // The final text arrives after the phase, with the next snapshot. An empty target keeps what is on screen until
  // then: hiding it for that moment would throw the page back by the height of the whole reply.
  if (phase === 'completed' && savedReplies.length === 0) {
    return {
      visible: true,
      mode: 'settling',
      statusLabel: 'Rurea',
      targetText: snapshot.text?.trim() ? snapshot.text : '',
      showCursor: false,
      canStop: false,
      rejected,
      ...deliveryState,
    };
  }

  return hidden;
}
