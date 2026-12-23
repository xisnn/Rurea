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

type TouchListener = (point: { x: number; y: number }) => void;

function touchChannel() {
  const listeners = new Set<TouchListener>();
  return {
    note(event: GestureResponderEvent): void {
      if (listeners.size === 0) return;
      const { pageX: x, pageY: y } = event.nativeEvent;
      listeners.forEach((listener) => listener({ x, y }));
    },
    subscribe(listener: TouchListener): () => void {
      listeners.add(listener);
      return () => { listeners.delete(listener); };
    },
  };
}

/** 聊天页根视图在 onTouchStart 里调用；只旁听，不拦截任何触摸。 */
export const { note: noteTouchStart, subscribe: subscribeTouchStart } = touchChannel();

/** 设置页自己的一份：聊天页就在它后面，两边共用会把看不见的头像动画一直叫醒。 */
export const { note: noteSettingsTouch, subscribe: subscribeSettingsTouch } = touchChannel();

/** 点击位置 → 展开起点矩形（以点击处为中心的 48dp 小方块）。 */
export function tapPointToRect(point: { x: number; y: number } | null): ShelfRect | null {
  if (!point) return null;
  return { x: point.x - 24, y: point.y - 24, width: 48, height: 48 };
}
