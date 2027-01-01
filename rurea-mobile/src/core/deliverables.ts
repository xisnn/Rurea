import type { AgentDeliverable } from './agent';

const SHOWN_FILES = 2;

/**
 * 文件多了只摆最要紧的两份，别把回答顶出屏幕：先挑文档和网页，再挑最新的。
 * 顺序还是做出来的先后；三份以内全摆出来，收起来并不省地方。
 */
export function splitDeliverables(all: readonly AgentDeliverable[]): { shown: readonly AgentDeliverable[]; folded: readonly AgentDeliverable[] } {
  if (all.length <= SHOWN_FILES + 1) return { shown: all, folded: [] };
  const finished = (item: AgentDeliverable) => item.kind !== 'file' || /\.html?$/i.test(item.name);
  const shown = new Set([...all.filter(item => !finished(item)), ...all.filter(finished)].slice(-SHOWN_FILES));
  return { shown: all.filter(item => shown.has(item)), folded: all.filter(item => !shown.has(item)) };
}

/** 以前做的文件，说明里还存着「每页至少 N 个非空白像素」，没人看得懂，不显示。 */
export function plainSummary(summary: string): string {
  return summary.replace(/ · 每页至少 \d+ 个非空白像素/g, '');
}
