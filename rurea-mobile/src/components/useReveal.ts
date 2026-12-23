import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { Animated, Easing, type LayoutChangeEvent } from 'react-native';
import { MOTION, useMotionPreference } from '../design/motion';

/**
 * 全 App 展开 / 收起共用的一份动画：一个 0→1 的进度同时带动高度、透明度、箭头和内容位移，
 * 因此各处快慢一致，中途反向也从当前位置接着走。
 *
 * 真机走 Reanimated：进度和内容高度都是 SharedValue，任务运行、正文流式输出时
 * JS 线程再忙也不掉帧，内容变高也不必重渲染。Node 单测没有原生模块，自动回退到 Animated。
 */
type ReanimatedModule = typeof import('react-native-reanimated');

function loadReanimated(): ReanimatedModule | null {
  try {
    // eslint-disable-next-line @typescript-eslint/no-var-requires
    const mod = require('react-native-reanimated') as Partial<ReanimatedModule> | null;
    return typeof mod?.useSharedValue === 'function' &&
      typeof mod?.useAnimatedStyle === 'function' &&
      typeof mod?.withTiming === 'function' &&
      typeof mod?.cancelAnimation === 'function' &&
      Boolean(mod?.default?.View)
      ? (mod as ReanimatedModule)
      : null;
  } catch {
    return null;
  }
}

function loadScheduleOnRN(): (typeof import('react-native-worklets'))['scheduleOnRN'] | null {
  try {
    // eslint-disable-next-line @typescript-eslint/no-var-requires
    const mod = require('react-native-worklets') as Partial<typeof import('react-native-worklets')> | null;
    return typeof mod?.scheduleOnRN === 'function' ? mod.scheduleOnRN : null;
  } catch {
    return null;
  }
}

const REANIMATED = loadReanimated();
const scheduleOnRN = loadScheduleOnRN();
const withTiming = REANIMATED?.withTiming;
const cancelAnimation = REANIMATED?.cancelAnimation;

const CONTENT_SHIFT = -6;
const HEIGHT_EPSILON = 0.5;

export interface Reveal {
  /** 内容是否挂载；收起动画结束后才卸载。 */
  visible: boolean;
  /** 配合本 hook 样式使用的动画容器。 */
  View: any;
  clipStyle: any;
  shiftStyle: any;
  chevronStyle: any;
  onLayout: (event: LayoutChangeEvent) => void;
  /**
   * 减少动态效果时内容按自然高度直接排版。把它放进容器的 key：Reanimated 解绑样式后
   * 不会还原已写入的高度，运行中切换偏好必须换一个新容器。
   */
  natural: boolean;
}

/** 两种驱动共用的状态：何时挂载、何时等首次测量、何时启动。 */
function useRevealState(open: boolean, drive: {
  height: (value: number) => void;
  jump: (value: number) => void;
  run: (value: number, done: () => void) => void;
  stop: () => void;
}) {
  const reduced = useMotionPreference();
  const [present, setPresent] = useState(open);
  const measured = useRef(0);
  const wanted = useRef(open);
  const wasOpen = useRef(open);
  const wasReduced = useRef(reduced);
  const generation = useRef(0);

  const unmount = useCallback(() => {
    measured.current = 0;
    drive.height(0);
    setPresent(false);
  }, [drive]);

  const start = useCallback((next: boolean) => {
    const id = ++generation.current;
    drive.run(next ? 1 : 0, () => {
      // 被打断的动画也可能补发完成回调。
      if (id === generation.current && !next) unmount();
    });
  }, [drive, unmount]);

  useLayoutEffect(() => {
    const changed = wasOpen.current !== open;
    const preferenceChanged = wasReduced.current !== reduced;
    wasOpen.current = open;
    wasReduced.current = reduced;
    wanted.current = open;
    if (!changed && !preferenceChanged) return;
    if (open) setPresent(true);
    if (reduced || (preferenceChanged && !changed)) {
      generation.current += 1;
      drive.stop();
      drive.jump(open ? 1 : 0);
      if (!open) unmount();
      return;
    }
    if (measured.current > 0) start(open);
    // 展开但还没量到高度：等 onLayout。收起但从没量到过：直接卸载。
    else if (!open) { drive.jump(0); unmount(); }
  }, [drive, open, reduced, start, unmount]);

  useLayoutEffect(() => () => {
    generation.current += 1;
    drive.stop();
  }, [drive]);

  const onLayout = useCallback((event: LayoutChangeEvent) => {
    const next = event.nativeEvent.layout.height;
    // 收起途中的布局变化、挂载瞬间的 0 高度都不作数。
    if (!wanted.current || !(next > 0)) return;
    const first = measured.current === 0;
    if (!first && Math.abs(measured.current - next) < HEIGHT_EPSILON) return;
    measured.current = next;
    drive.height(next);
    if (first && !wasReduced.current) start(true);
  }, [drive, start]);

  return { reduced, visible: open || (present && !reduced), onLayout };
}

function useAnimatedReveal(open: boolean, duration: number): Reveal {
  const progress = useRef(new Animated.Value(open ? 1 : 0)).current;
  const settled = useRef(open);
  const running = useRef<Animated.CompositeAnimation | null>(null);
  const [height, setHeight] = useState(0);
  const drive = useMemo(() => {
    const stop = () => {
      const current = running.current;
      running.current = null;
      current?.stop();
    };
    return {
      height: setHeight,
      stop,
      jump: (value: number) => { settled.current = value === 1; progress.setValue(value); },
      run: (value: number, done: () => void) => {
        stop();
        if (value === 1 && settled.current) return; // 挂载时就是展开的，不补进场动画。
        settled.current = false;
        const animation = Animated.timing(progress, {
          toValue: value, duration, easing: Easing.out(Easing.cubic), useNativeDriver: false,
        });
        running.current = animation;
        animation.start(({ finished }) => {
          if (!finished) return;
          settled.current = value === 1;
          done();
        });
      },
    };
  }, [duration, progress]);
  const { reduced, visible, onLayout } = useRevealState(open, drive);
  const clipHeight = useMemo(() => Animated.multiply(progress, height), [height, progress]);
  const styles = useMemo(() => ({
    chevron: { transform: [{ rotate: progress.interpolate({ inputRange: [0, 1], outputRange: ['0deg', '180deg'] }) }] },
    shift: { transform: [{ translateY: progress.interpolate({ inputRange: [0, 1], outputRange: [CONTENT_SHIFT, 0] }) }] },
  }), [progress]);
  return {
    visible, onLayout, natural: reduced, View: Animated.View,
    clipStyle: !reduced && { height: clipHeight, opacity: progress },
    shiftStyle: !reduced && styles.shift,
    chevronStyle: styles.chevron,
  };
}

function useUiThreadReveal(open: boolean, duration: number): Reveal {
  const { useAnimatedStyle, useSharedValue, Easing: UiEasing, default: UiAnimated } = REANIMATED!;
  const progress = useSharedValue(open ? 1 : 0);
  const height = useSharedValue(0);
  const drive = useMemo(() => {
    const easing = UiEasing.out(UiEasing.cubic);
    return {
      height: (value: number) => { height.value = value; },
      stop: () => cancelAnimation!(progress),
      jump: (value: number) => { progress.value = value; },
      run: (value: number, done: () => void) => {
        progress.value = withTiming!(value, { duration, easing }, finished => {
          'worklet';
          if (finished) scheduleOnRN!(done);
        });
      },
    };
  }, [UiEasing, duration, height, progress]);
  const { reduced, visible, onLayout } = useRevealState(open, drive);
  const clipStyle = useAnimatedStyle(() => ({
    height: progress.value * height.value,
    opacity: progress.value,
  }));
  const shiftStyle = useAnimatedStyle(() => ({
    transform: [{ translateY: (1 - progress.value) * CONTENT_SHIFT }],
  }));
  const chevronStyle = useAnimatedStyle(() => ({
    transform: [{ rotate: `${progress.value * 180}deg` }],
  }));
  return {
    visible, onLayout, natural: reduced, View: UiAnimated.View,
    clipStyle: !reduced && clipStyle,
    shiftStyle: !reduced && shiftStyle,
    chevronStyle,
  };
}

const useDriver = REANIMATED && scheduleOnRN ? useUiThreadReveal : useAnimatedReveal;

export function useReveal(open: boolean, duration: number = MOTION.layout): Reveal {
  return useDriver(open, duration);
}

/**
 * 删除一行 / 一格的动画（RemovableRows 用）：挂载时开始，1 → 0 只放一次，放完回调。
 * Reanimated 会把动画值写进每一次提交，动画途中列表刷新也不会闪回原位；
 * 但解绑后不会还原，所以这些容器用完即弃，不要复用。
 */
function useAnimatedCountdown(onDone: () => void) {
  const left = useRef(new Animated.Value(1)).current;
  useEffect(() => {
    const animation = Animated.timing(left, {
      toValue: 0, duration: MOTION.layout, easing: Easing.out(Easing.cubic), useNativeDriver: false,
    });
    animation.start(({ finished }) => { if (finished) onDone(); });
    return () => animation.stop();
  }, [left, onDone]);
  return left;
}

function useUiThreadCountdown(onDone: () => void) {
  const { useSharedValue, Easing: UiEasing } = REANIMATED!;
  const left = useSharedValue(1);
  useEffect(() => {
    left.value = withTiming!(0, { duration: MOTION.layout, easing: UiEasing.out(UiEasing.cubic) }, finished => {
      'worklet';
      if (finished) scheduleOnRN!(onDone);
    });
    return () => cancelAnimation!(left);
  }, [UiEasing, left, onDone]);
  return left;
}

/** 从已知高度收到 0。gap 是容器的行间距，一起收掉，最后拿掉这一行时才不会再跳一下。 */
export const useCollapseAway = REANIMATED && scheduleOnRN
  ? function useUiThreadCollapseAway(height: number, gap: number, onDone: () => void) {
    const left = useUiThreadCountdown(onDone);
    const style = REANIMATED.useAnimatedStyle(() => ({
      height: left.value * height,
      marginBottom: (left.value - 1) * gap,
      opacity: left.value,
    }));
    return { View: REANIMATED.default.View as any, style: style as any };
  }
  : function useAnimatedCollapseAway(height: number, gap: number, onDone: () => void) {
    const left = useAnimatedCountdown(onDone);
    const range = (from: number, to: number) => left.interpolate({ inputRange: [0, 1], outputRange: [to, from] });
    return { View: Animated.View as any, style: { height: range(height, 0), marginBottom: range(0, -gap), opacity: left } as any };
  };

/** 滑到别处（dx / dy）；fade 用于被删的那一格：原地淡出并略微缩小。 */
export const useMoveAway = REANIMATED && scheduleOnRN
  ? function useUiThreadMoveAway(dx: number, dy: number, fade: boolean, onDone: () => void) {
    const left = useUiThreadCountdown(onDone);
    const style = REANIMATED.useAnimatedStyle(() => ({
      opacity: fade ? Math.max(0, left.value * 1.6 - 0.6) : 1,
      transform: [
        { translateX: (1 - left.value) * dx },
        { translateY: (1 - left.value) * dy },
        { scale: fade ? 0.92 + left.value * 0.08 : 1 },
      ],
    }));
    return { View: REANIMATED.default.View as any, style: style as any };
  }
  : function useAnimatedMoveAway(dx: number, dy: number, fade: boolean, onDone: () => void) {
    const left = useAnimatedCountdown(onDone);
    const range = (from: number, to: number) => left.interpolate({ inputRange: [0, 1], outputRange: [to, from] });
    return {
      View: Animated.View as any,
      style: {
        opacity: fade ? left : 1,
        transform: [{ translateX: range(0, dx) }, { translateY: range(0, dy) }, { scale: fade ? range(1, 0.92) : 1 }],
      } as any,
    };
  };
