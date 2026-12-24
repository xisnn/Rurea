/**
 * 手绘风格里长在输入框上的梅枝，欢迎页还有远山。
 *
 * 它们只待在内容下面的空白里：消息长到那里时淡出，绝不垫在文字后面；
 * 空白回来了（换对话、收起键盘）再淡入。
 */
import React, { useEffect, useRef, useState, useSyncExternalStore } from 'react';
import { Animated, StyleSheet, View } from 'react-native';
import { MOTION, useMotionPreference } from '../design/motion';
import { useHand } from '../design/handLook';
import { InkHills, InkPetals, InkTwig, PETALS, TWIG } from './Ink';

/** 梅枝上方至少留这么多空白。 */
const CLEAR = 10;
const HILLS_HEIGHT = 66;

export interface HandRoom {
  /** 内容的最下面在哪里、看得见的区域有多高 */
  set: (size: { end?: number; viewport?: number }) => void;
  subscribe: (listener: () => void) => () => void;
  /** 内容下面放得下梅枝 */
  isFree: () => boolean;
}

export function createHandRoom(): HandRoom {
  let end: number | undefined;
  let viewport = 0;
  let free = false;
  const listeners = new Set<() => void>();
  return {
    set(size) {
      end = size.end ?? end;
      viewport = size.viewport ?? viewport;
      const next = end !== undefined && viewport - end >= TWIG.height - TWIG.root + CLEAR;
      if (next === free) return;
      free = next;
      listeners.forEach((listener) => listener());
    },
    subscribe(listener) {
      listeners.add(listener);
      return () => { listeners.delete(listener); };
    },
    isFree: () => free,
  };
}

export const HandDecor = React.memo(function HandDecor({ room, hills }: { room: HandRoom; hills: boolean }) {
  const hand = useHand();
  const free = useSyncExternalStore(room.subscribe, room.isFree, room.isFree);
  const reduced = useMotionPreference();
  const shown = Boolean(hand) && free;
  const [mounted, setMounted] = useState(shown);
  const opacity = useRef(new Animated.Value(0)).current;
  if (shown && !mounted) setMounted(true);

  useEffect(() => {
    if (!mounted) return;
    if (reduced) {
      opacity.setValue(shown ? 1 : 0);
      if (!shown) setMounted(false);
      return;
    }
    const fade = Animated.timing(opacity, { toValue: shown ? 1 : 0, duration: shown ? MOTION.page : MOTION.exit, useNativeDriver: true });
    fade.start(({ finished }) => { if (finished && !shown) setMounted(false); });
    return () => fade.stop();
  }, [mounted, opacity, reduced, shown]);

  if (!mounted) return null;
  return (
    <Animated.View pointerEvents="none" style={[StyleSheet.absoluteFill, { opacity }]}>
      {hills ? <InkHills style={styles.hills} /> : null}
      <InkTwig style={styles.twig} />
    </Animated.View>
  );
});

/** 列表下面剩下的空白：够大才落几片花瓣。父级的内容要能撑满（flexGrow: 1）。 */
export function HandPetals() {
  const [height, setHeight] = useState(0);
  return (
    <View pointerEvents="none" style={styles.rest} onLayout={(event) => setHeight(event.nativeEvent.layout.height)}>
      {height >= PETALS.height * 2 ? <InkPetals style={styles.petals} /> : null}
    </View>
  );
}

const styles = StyleSheet.create({
  rest: { flex: 1 },
  petals: { right: 44, top: '38%' },
  hills: { left: 0, right: 0, bottom: -4, height: HILLS_HEIGHT },
  twig: { right: 0, bottom: -TWIG.root },
});
