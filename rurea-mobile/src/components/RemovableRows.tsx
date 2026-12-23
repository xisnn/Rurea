import React, { useCallback, useLayoutEffect, useRef, useState, type ReactElement, type ReactNode } from 'react';
import { StyleSheet, View, type LayoutChangeEvent, type StyleProp, type ViewStyle } from 'react-native';
import { useMotionPreference } from '../design/motion';
import { useCollapseAway, useMoveAway } from './useReveal';

/**
 * 删掉一行后的过渡。
 *
 * React Native 自带的 LayoutAnimation 在 Android 新架构上默认是关的（0.81），调用了也不会动，
 * 所以这里自己留住刚被删的那一行，等动画放完再真正拿掉。
 * 不需要调用方通知：「只少了一行，其余顺序不变」就是删除；搜索、切换列表等大变动直接换。
 */
type Row = ReactElement;
type Box = { x: number; y: number; height: number };
interface Leaving { key: string; index: number; row: Row; box: Box }

/** 只少了一行时返回它原来的位置，否则 -1。 */
export function removedIndex(before: readonly string[], after: readonly string[]): number {
  if (before.length !== after.length + 1) return -1;
  const at = after.findIndex((key, index) => key !== before[index]);
  const index = at < 0 ? after.length : at;
  return after.slice(index).every((key, offset) => key === before[index + 1 + offset]) ? index : -1;
}

function useLeavingRow(children: ReactNode) {
  const reduced = useMotionPreference();
  const rows = React.Children.toArray(children).filter(React.isValidElement) as Row[];
  const keys = rows.map(row => String(row.key));
  const signature = keys.join('\n');
  const last = useRef(rows);
  const boxes = useRef(new Map<string, Box>()).current;
  const [seen, setSeen] = useState(signature);
  const [leaving, setLeaving] = useState<Leaving | null>(null);
  if (seen !== signature) {
    // 渲染途中改自己的状态：React 会立刻重来一遍，不会先画出已经少了一行的样子。
    setSeen(signature);
    const index = reduced ? -1 : removedIndex(last.current.map(row => String(row.key)), keys);
    const row = last.current[index];
    const box = row && boxes.get(String(row.key));
    setLeaving(box ? { key: String(row.key), index, row, box } : null);
  }
  useLayoutEffect(() => {
    last.current = rows;
    for (const key of boxes.keys()) if (!keys.includes(key)) boxes.delete(key);
  });
  const measure = (key: string) => ({ nativeEvent: { layout } }: LayoutChangeEvent) => { boxes.set(key, layout); };
  const done = useCallback(() => setLeaving(null), []);
  return { rows, keys, leaving, boxes, measure, done };
}

function CollapsingRow({ height, gap, onDone, children }: { height: number; gap: number; onDone: () => void; children: ReactNode }) {
  const { View: AwayView, style } = useCollapseAway(height, gap, onDone);
  return (
    <AwayView pointerEvents="none" accessibilityElementsHidden importantForAccessibility="no-hide-descendants" style={[styles.clip, style]}>
      {children}
    </AwayView>
  );
}

/**
 * 竖排列表：被删的一行收起来，下面的内容跟着上移。gap 填外层容器的行间距。
 * swipedAway：这一行已经被手指划出屏幕，只收它留下的空位，不再把内容画回来。
 */
export function RemovableRows({ gap = 0, swipedAway = false, children }: { gap?: number; swipedAway?: boolean; children: ReactNode }) {
  const { rows, keys, leaving, measure, done } = useLeavingRow(children);
  const shown = rows.map((row, index) => <View key={keys[index]} onLayout={measure(keys[index])}>{row}</View>);
  if (leaving) {
    shown.splice(leaving.index, 0, (
      <CollapsingRow key={'leaving:' + leaving.key} height={leaving.box.height} gap={gap} onDone={done}>
        {swipedAway ? null : leaving.row}
      </CollapsingRow>
    ));
  }
  return <>{shown}</>;
}

function MovingCell({ from, to, fade, style, onDone, children }: {
  from: Box; to: Box; fade: boolean; style?: StyleProp<ViewStyle>; onDone: () => void; children: ReactNode;
}) {
  const { View: MovingView, style: motion } = useMoveAway(to.x - from.x, to.y - from.y, fade, onDone);
  return <MovingView pointerEvents="none" style={[style, motion]}>{children}</MovingView>;
}

/** 换行排列的格子：被删的一格淡出，后面的依次滑到前一格的位置。 */
export function RemovableCells({ style, children }: { style?: StyleProp<ViewStyle>; children: ReactNode }) {
  const { rows, keys, leaving, boxes, measure, done } = useLeavingRow(children);
  if (!leaving) {
    return <>{rows.map((row, index) => <View key={keys[index]} onLayout={measure(keys[index])} style={style}>{row}</View>)}</>;
  }
  // 后面的格子先留在原位滑动，放完再整体换回普通容器：排版复位和位移清零在同一次提交里，不会闪。
  let previous = leaving.box;
  return (
    <>
      {rows.slice(0, leaving.index).map((row, index) => <View key={keys[index]} style={style}>{row}</View>)}
      <MovingCell key={'leaving:' + leaving.key} from={leaving.box} to={leaving.box} fade style={style} onDone={done}>
        {leaving.row}
      </MovingCell>
      {rows.slice(leaving.index).map((row, offset) => {
        const key = keys[leaving.index + offset];
        const to = previous;
        const from = boxes.get(key) ?? to;
        previous = from;
        return <MovingCell key={'moving:' + key} from={from} to={to} fade={false} style={style} onDone={ignore}>{row}</MovingCell>;
      })}
    </>
  );
}

const ignore = () => undefined;
const styles = StyleSheet.create({ clip: { overflow: 'hidden' } });
