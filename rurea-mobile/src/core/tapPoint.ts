/**
 * 记录「最近一次真实点击位置」，供悬浮文档查看器从实际点击处拓开。
 *
 * 为什么需要：查看器的展开起点必须是被点的那张卡片 / 链接的实际屏幕位置，
 * 而不是屏幕中心。各入口（聊天内链接、附件、产出卡、文件卡与文件库）在自己的
 * onPress 里调用 noteTapPoint，查看器打开时读一次即可。
 *
 * 只保留最后一次，不持久化 —— 纯瞬时状态。
 *
 * 另外转告「聊天页上刚按下了哪里」：展开着的小书架靠它知道手指落在了别处，该收起来了。
 */
import type { GestureResponderEvent } from 'react-native';

import type { ShelfRect } from './documentShelf';

let lastPoint: { x: number; y: number } | null = null;

/** 在 onPress 里调用：记下这次点击的屏幕坐标。 */
export function noteTapPoint(event?: GestureResponderEvent | null): void {
  const native = event?.nativeEvent;
  if (!native) return;
  const x = native.pageX;
  const y = native.pageY;
  if (!Number.isFinite(x) || !Number.isFinite(y)) return;
  lastPoint = { x, y };
}

/** 读出最近一次点击位置并清空（一次点击只用一次）。 */
export function consumeTapPoint(): { x: number; y: number } | null {
  const point = lastPoint;
  lastPoint = null;
  return point;
}

const touchListeners = new Set<(point: { x: number; y: number }) => void>();

/** 聊天页根视图在 onTouchStart 里调用；只旁听，不拦截任何触摸。 */
export function noteTouchStart(event: GestureResponderEvent): void {
  if (touchListeners.size === 0) return;
  const { pageX: x, pageY: y } = event.nativeEvent;
  touchListeners.forEach((listener) => listener({ x, y }));
}

export function subscribeTouchStart(listener: (point: { x: number; y: number }) => void): () => void {
  touchListeners.add(listener);
  return () => { touchListeners.delete(listener); };
}

/** 点击位置 → 展开起点矩形（以点击处为中心的 48dp 小方块）。 */
export function tapPointToRect(point: { x: number; y: number } | null): ShelfRect | null {
  if (!point) return null;
  return { x: point.x - 24, y: point.y - 24, width: 48, height: 48 };
}
