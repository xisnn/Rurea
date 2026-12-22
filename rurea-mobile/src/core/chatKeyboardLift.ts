/**
 * Pure scroll-compensation and IME padding math for AgentButlerScreen:
 * - Fixes bottom message occlusion when soft keyboard opens, multiline input grows,
 *   or the '+' tools drawer expands;
 * - Keeps reading position anchored when scrolling history (compensates by exact delta);
 * - Prevents Edge-to-Edge IME Insets double padding and residual bottom gaps on dismiss.
 */

export interface ViewportShrinkInput {
  prevViewportHeight: number;
  nextViewportHeight: number;
  contentHeight: number;
  offsetY: number;
  nearBottom: boolean;
  userDragging: boolean;
  preserveFirstVisible?: boolean;
}

export type ViewportShrinkAction =
  | { kind: 'none'; targetY: number }
  | { kind: 'scrollToEnd'; targetY: number }
  | { kind: 'compensate'; targetY: number };

export function computeViewportShrinkScrollAction(
  input: ViewportShrinkInput,
): ViewportShrinkAction {
  const {
    prevViewportHeight,
    nextViewportHeight,
    contentHeight,
    offsetY,
    nearBottom,
    userDragging,
  } = input;

  if (
    userDragging ||
    !Number.isFinite(prevViewportHeight) ||
    !Number.isFinite(nextViewportHeight) ||
    prevViewportHeight <= 0 ||
    nextViewportHeight <= 0
  ) {
    return { kind: 'none', targetY: Math.max(0, offsetY) };
  }

  const maxScrollY = Math.max(0, contentHeight - nextViewportHeight);
  const delta = prevViewportHeight - nextViewportHeight;

  if (delta > 1) {
    if (nearBottom) {
      return { kind: 'scrollToEnd', targetY: maxScrollY };
    }
    if (input.preserveFirstVisible) return { kind: 'none', targetY: Math.max(0, offsetY) };
    const compensated = Math.min(maxScrollY, Math.max(0, offsetY + delta));
    if (Math.abs(compensated - offsetY) > 1) {
      return { kind: 'compensate', targetY: compensated };
    }
    return { kind: 'none', targetY: Math.max(0, offsetY) };
  }

  if (delta < -1 && nearBottom && contentHeight > nextViewportHeight) {
    return { kind: 'scrollToEnd', targetY: maxScrollY };
  }

  return { kind: 'none', targetY: Math.max(0, offsetY) };
}

export function resolveNextNearBottom(params: {
  distance: number;
  nearBottomThreshold: number;
  prevNearBottom: boolean;
  userInteracting: boolean;
}): boolean {
  const { distance, nearBottomThreshold, prevNearBottom, userInteracting } = params;
  if (!userInteracting || !Number.isFinite(distance)) return prevNearBottom;
  return distance <= nearBottomThreshold;
}

/** The system's animated scroll takes 250 ms; the rest covers late events on a busy phone. */
export const AUTO_SCROLL_MS = 600;

/**
 * Distance to the newest message, as far as following it is concerned.
 *
 * Android reports scroll positions at most every 32 ms and never repeats the last one, so our own
 * scroll to the end can finish without a report of its arrival. The positions on the way there are
 * not the user scrolling away: count them as "at the end" until the scroll must be over.
 */
export function followDistance(params: {
  distance: number;
  following: boolean;
  userInteracting: boolean;
  now: number;
  autoScrollUntil: number;
}): number {
  const headingToEnd = params.following && !params.userInteracting && params.now < params.autoScrollUntil;
  return headingToEnd ? 0 : params.distance;
}

export function computeComposerBottomPadding(params: {
  keyboardHeight: number;
  safeBottom: number;
  minRestPadding?: number;
}): number {
  const rest = Math.max(params.safeBottom, params.minRestPadding ?? 4);
  return params.keyboardHeight > 0 ? (params.minRestPadding ?? 4) : rest;
}
