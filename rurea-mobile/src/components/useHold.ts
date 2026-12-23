import { useEffect, useMemo, useRef } from 'react';
import type { GestureResponderEvent } from 'react-native';

/** 比系统选字（400ms）略晚，浮条跟在选中效果后面出现。 */
const HOLD_MS = 430;
const HOLD_SLOP = 10;

/**
 * 旁听「按住不动」，但不参与手势竞争。
 *
 * 不能用 Pressable 的 onLongPress：Pressable 一接手触摸，Android 就会取消文字自己的手势，
 * 按住正文便选不了字。这里只听原始触摸事件，选字照常由系统处理。
 */
export function useHold(onHold: (point: { x: number; y: number }) => void) {
  const latest = useRef(onHold);
  latest.current = onHold;
  const handlers = useMemo(() => {
    let timer: ReturnType<typeof setTimeout> | undefined;
    let start = { x: 0, y: 0 };
    const cancel = () => clearTimeout(timer);
    return {
      onTouchStart(event: GestureResponderEvent) {
        cancel();
        const { pageX: x, pageY: y, touches } = event.nativeEvent;
        if (touches && touches.length > 1) return;
        start = { x, y };
        timer = setTimeout(() => latest.current(start), HOLD_MS);
      },
      onTouchMove(event: GestureResponderEvent) {
        const { pageX, pageY } = event.nativeEvent;
        if (Math.hypot(pageX - start.x, pageY - start.y) > HOLD_SLOP) cancel();
      },
      onTouchEnd: cancel,
      onTouchCancel: cancel,
    };
  }, []);
  useEffect(() => handlers.onTouchCancel, [handlers]);
  return handlers;
}
