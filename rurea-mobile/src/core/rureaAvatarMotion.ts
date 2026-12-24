export const RUREA_AVATAR_TIMING = {
  tapBlinkMs: 210,
  activePulseCycleMs: 1150,
  /** 没有任务、也没人碰屏幕多久后停下来休息，省电。 */
  idleRestMs: 20000,
  whisperVisibleMs: 2600,
} as const;

export const RUREA_AVATAR_TAP_WHISPERS = [
  '萤火在侧，有什么想交给我处理？',
  '轻声唤我一句，随时为你亮剑启程。',
  '每一步关键操作，都会先经你确认。',
  '风起花落之时，本机任务已准备就绪。',
  '我在听——直接说想做的事就好。',
] as const;

export type RureaAvatarActivityState = 'idle' | 'active' | 'unconfigured';

/** 头像正在表现什么：平时、正在想、正在回复、等用户确认或接手、刚回复完（之后和平时一样）。 */
export type RureaAvatarMood = 'idle' | 'thinking' | 'replying' | 'waiting' | 'done';

/** 聊天页的状态 → 头像的样子。等用户处理最要紧，其次是正在写出来的回复。停止和出错不算回复完。 */
export function resolveAvatarMood(state: { waiting: boolean; replying: boolean; running: boolean; completed: boolean }): RureaAvatarMood {
  if (state.waiting) return 'waiting';
  if (state.replying) return 'replying';
  if (state.running) return 'thinking';
  return state.completed ? 'done' : 'idle';
}

export interface RureaAvatarAuraTone {
  state: RureaAvatarActivityState;
  ringRole: 'brand' | 'gold' | 'sakura';
  haloRole: 'brandWash' | 'goldWash' | 'sakuraWash';
  dotRole: 'success' | 'gold' | 'warning';
}

export function pickNextAvatarWhisper(previousIndex: number): { index: number; text: string } {
  const total = RUREA_AVATAR_TAP_WHISPERS.length;
  if (!Number.isFinite(previousIndex) || previousIndex < 0) {
    return { index: 0, text: RUREA_AVATAR_TAP_WHISPERS[0] };
  }
  const nextIndex = (Math.floor(previousIndex) + 1) % total;
  return { index: nextIndex, text: RUREA_AVATAR_TAP_WHISPERS[nextIndex] };
}

export function resolveAvatarAuraTone(state: RureaAvatarActivityState): RureaAvatarAuraTone {
  switch (state) {
    case 'active':
      return {
        state,
        ringRole: 'gold',
        haloRole: 'goldWash',
        dotRole: 'gold',
      };
    case 'unconfigured':
      return {
        state,
        ringRole: 'sakura',
        haloRole: 'sakuraWash',
        dotRole: 'warning',
      };
    default:
      return {
        state: 'idle',
        ringRole: 'brand',
        haloRole: 'brandWash',
        dotRole: 'success',
      };
  }
}
