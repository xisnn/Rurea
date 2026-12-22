/**
 * 极简栈式导航 + UI 线程边缘滑动返回手势。
 *
 * 为什么不用 @react-navigation/native-stack：
 * 它依赖 react-native-screens，而后者在 RN 0.81 + Fabric 下存在
 * 原生 ABI 不兼容问题（RNSScreenStackHeaderConfigProps 析构崩溃）。
 * 三层导航本身很简单，自己实现更可控，也少一个原生依赖。
 *
 * ## 120Hz 优化设计
 *
 * 1. **UI 线程手势与动画**：真机运行时通过 `react-native-gesture-handler` +
 *    `react-native-reanimated` SharedValue 在 UI 线程直接驱动顶页位移与底层视差，
 *    手势拖动全过程零 JS 跨桥通信；返回手势只在左缘起手，避免和页内横滑列表打架或误触；
 *    纯 Node 单测环境自动回退确定性 `Animated.Value`。
 * 2. **底层已挂载页面零无谓重渲染**：按 `entry.key` 缓存已渲染子页面与稳定 `NavContext`，
 *    当上层 `push`/`pop`/手势拖动切换 `moving` 时，底层未变化页面不会重新执行 `render()`。
 */

import React, {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
} from 'react';
import { MOTION, useMotionPreference } from '../design/motion';
import { ENTER_DELAY_MS, NavigationPane, navigationTiming, type UiMotionScalar } from './NavigationPane';
import { useTheme } from '../design/theme';
import { navigationColumns } from '../core/adaptiveNavigation';
import {
  Animated,
  BackHandler,
  Dimensions,
  Keyboard,
  PanResponder,
  useWindowDimensions,
  View,
  StyleSheet,
} from 'react-native';

type ReanimatedModule = typeof import('react-native-reanimated');
type GestureHandlerModule = typeof import('react-native-gesture-handler');
type WorkletsModule = typeof import('react-native-worklets');

function loadReanimated(): ReanimatedModule | null {
  try {
    // eslint-disable-next-line @typescript-eslint/no-var-requires
    const mod = require('react-native-reanimated') as Partial<ReanimatedModule> | null;
    return typeof mod?.makeMutable === 'function' &&
      typeof mod?.withTiming === 'function' &&
      typeof mod?.withSpring === 'function' &&
      typeof mod?.cancelAnimation === 'function' &&
      typeof mod?.useSharedValue === 'function'
      ? (mod as ReanimatedModule)
      : null;
  } catch {
    return null;
  }
}

function loadGestureHandler(): GestureHandlerModule | null {
  try {
    // eslint-disable-next-line @typescript-eslint/no-var-requires
    const mod = require('react-native-gesture-handler') as Partial<GestureHandlerModule> | null;
    return typeof mod?.Gesture?.Pan === 'function' && Boolean(mod?.GestureDetector)
      ? (mod as GestureHandlerModule)
      : null;
  } catch {
    return null;
  }
}

function loadWorklets(): WorkletsModule | null {
  try {
    // eslint-disable-next-line @typescript-eslint/no-var-requires
    const mod = require('react-native-worklets') as Partial<WorkletsModule> | null;
    return typeof mod?.scheduleOnRN === 'function' ? (mod as WorkletsModule) : null;
  } catch {
    return null;
  }
}

const REANIMATED = loadReanimated();
const RNGH = loadGestureHandler();
const WORKLETS = loadWorklets();
const UI_THREAD_NAV = Boolean(REANIMATED && RNGH);
const uiCancelAnimation = REANIMATED?.cancelAnimation;
const uiScheduleOnRN = WORKLETS?.scheduleOnRN;
const uiRunOnJS = REANIMATED?.runOnJS;

export interface Screen {
  name: string;
  params?: Record<string, unknown>;
}

interface NavContextValue {
  stack: Screen[];
  push: (name: string, params?: Record<string, unknown>) => void;
  pop: () => void;
  popToRoot: () => void;
  reset: (name: string, params?: Record<string, unknown>) => void;
  canGoBack: boolean;
  isCurrent?: () => boolean;
  column?: 'master' | 'detail';
  selectedSessionId?: string;
}

const NavContext = createContext<NavContextValue | null>(null);

export function useOptionalNav(): NavContextValue | null {
  return useContext(NavContext);
}

export function useNav(): NavContextValue {
  const ctx = useOptionalNav();
  if (!ctx) throw new Error('useNav must be used inside NavHost');
  return ctx;
}

interface NavHostProps {
  initial: Screen;
  header?: React.ReactNode;
  render: (screen: Screen, active: boolean) => React.ReactNode;
  /** Normal Home contains the workspace list; the butler root contains a chat. */
  rootIsList?: boolean;
}

/** 手势起手的左缘宽度。窄一点更稳，避免和内容横滑冲突 */
export const EDGE_WIDTH = 28;

/** 滑过这个比例就判定为「返回」 */
export const DISMISS_RATIO = 0.35;

/** 松手时的速度阈值（px/ms），甩一下就返回 */
export const FLING_VELOCITY = 0.5;

/**
 * 判定松手后是否返回。
 *
 * @param dx 横向位移（向右为正）
 * @param vx 横向速度（px/ms）
 * @param width 屏宽
 */
export function shouldDismiss(dx: number, vx: number, width: number): boolean {
  if (dx <= 0) return false;
  if (vx > FLING_VELOCITY) return true;
  return dx > width * DISMISS_RATIO;
}

/**
 * 这一下手势该不该被认作「返回」。
 */
export function isBackGesture(
  startX: number,
  dx: number,
  dy: number,
  canGoBack: boolean,
): boolean {
  if (!canGoBack) return false;
  if (startX > EDGE_WIDTH) return false;
  if (dx <= 0) return false;
  if (Math.abs(dy) > Math.abs(dx)) return false;
  return true;
}

interface NavEntry {
  screen: Screen;
  key: number;
  offset: Animated.Value;
  uiOffset?: UiMotionScalar;
}

interface UiDragState {
  canEdgeBack: UiMotionScalar;
  /** 1 = 顶页正跟着手指走；JS 侧打断导航时置 0，本次触摸剩余的位移随即作废。 */
  dragging: UiMotionScalar;
  paneWidth: UiMotionScalar;
  touchStartX: UiMotionScalar;
  touchStartY: UiMotionScalar;
}

interface CachedPaneRecord {
  screen: Screen;
  active: boolean;
  render: (screen: Screen, active: boolean) => React.ReactNode;
  content: React.ReactNode;
  isCurrent: () => boolean;
  acceptsInput: () => boolean;
  masterPop: () => void;
  context: NavContextValue;
  contextKey: string;
}

function createNavEntry(screen: Screen, key: number, initialOffset: 0 | 1): NavEntry {
  return {
    screen,
    key,
    offset: new Animated.Value(initialOffset),
    uiOffset: UI_THREAD_NAV ? (REANIMATED!.makeMutable(initialOffset) as UiMotionScalar) : undefined,
  };
}

function stopEntryMotion(entry: NavEntry) {
  entry.offset.stopAnimation();
  if (UI_THREAD_NAV && entry.uiOffset) {
    REANIMATED!.cancelAnimation(entry.uiOffset as never);
  }
}

function setEntryOffsetImmediate(entry: NavEntry, value: number) {
  entry.offset.setValue(value);
  if (UI_THREAD_NAV && entry.uiOffset) {
    entry.uiOffset.value = value;
  }
}

export function NavHost({ initial, render, rootIsList = false, header }: NavHostProps) {
  const tv = useTheme();
  const [entries, setEntries] = useState<NavEntry[]>(() => [createNavEntry(initial, 0, 0)]);
  const entriesRef = useRef(entries);
  const nextKey = useRef(1);
  const [moving, setMoving] = useState(false);
  const movingRef = useRef(false);
  const pendingEnter = useRef<number | null>(null);
  const reduceMotion = useMotionPreference();
  const reduceMotionRef = useRef(reduceMotion);
  reduceMotionRef.current = reduceMotion;
  // 窗口宽度动态获取：旋转、分屏时手势比例跟随当前宽度。
  const { width, height, fontScale } = useWindowDimensions();
  const unobscured = useRef({ width, height });
  const [ime, setIme] = useState<{ width: number; height: number; fullHeight: number } | null>(null);
  useEffect(() => {
    const show = Keyboard.addListener('keyboardDidShow', () => {
      const window = Dimensions.get('window');
      setIme({
        width: window.width,
        height: window.height,
        fullHeight: unobscured.current.width === window.width ? unobscured.current.height : window.height,
      });
    });
    const hide = Keyboard.addListener('keyboardDidHide', () => setIme(null));
    return () => { show.remove(); hide.remove(); };
  }, []);
  const imeVisible = ime !== null || Keyboard.isVisible();
  if (!imeVisible) unobscured.current = { width, height };
  const availableHeight = ime && ime.width === width
    ? Math.max(height, ime.fullHeight + height - ime.height)
    : imeVisible && unobscured.current.width === width ? Math.max(height, unobscured.current.height) : height;
  const columns = navigationColumns(entries.map(entry => entry.screen), width,
    availableHeight, rootIsList, fontScale);
  const columnsRef = useRef(columns);
  columnsRef.current = columns;
  const paneWidth = columns?.detailWidth ?? width;
  const widthRef = useRef(paneWidth);
  widthRef.current = paneWidth;
  const committed = useRef(false);
  const pendingPop = useRef<number | null>(null);
  const motionToken = useRef(0);
  const paneCacheRef = useRef(new Map<number, CachedPaneRecord>());

  // 整个对象必须跨渲染稳定：updateMoving / interrupt 依赖它，而 interrupt 一变，
  // 下方按 [width, reduceMotion] 复位的 effect 就会重跑，把正在播放的转场和拖动全部打断。
  const uiDragStateRef = useRef<UiDragState | null>(null);
  const nextUiDragState = UI_THREAD_NAV
    ? {
        canEdgeBack: REANIMATED!.useSharedValue(0),
        dragging: REANIMATED!.useSharedValue(0),
        paneWidth: REANIMATED!.useSharedValue(paneWidth),
        touchStartX: REANIMATED!.useSharedValue(0),
        touchStartY: REANIMATED!.useSharedValue(0),
      }
    : null;
  uiDragStateRef.current ??= nextUiDragState;
  const uiDragState = uiDragStateRef.current;

  if (uiDragState) {
    uiDragState.canEdgeBack.value = !moving && !columns && entries.length > 1 ? 1 : 0;
    uiDragState.paneWidth.value = Math.max(1, paneWidth);
  }

  const updateEntries = useCallback((next: NavEntry[]) => {
    entriesRef.current = next;
    setEntries(next);
  }, []);

  const updateMoving = useCallback((next: boolean) => {
    if (movingRef.current === next) return;
    movingRef.current = next;
    if (uiDragState) {
      uiDragState.canEdgeBack.value = !next && !columnsRef.current && entriesRef.current.length > 1 ? 1 : 0;
    }
    setMoving(next);
  }, [uiDragState]);

  const interrupt = useCallback(() => {
    motionToken.current += 1;
    const target = pendingPop.current;
    pendingPop.current = null;
    pendingEnter.current = null;
    committed.current = false;
    if (uiDragState) uiDragState.dragging.value = 0;
    const current = entriesRef.current;
    const top = current[current.length - 1];
    stopEntryMotion(top);
    if (top.key === target) {
      updateEntries(current.slice(0, -1));
    } else {
      setEntryOffsetImmediate(top, 0);
    }
    updateMoving(false);
  }, [uiDragState, updateEntries, updateMoving]);

  const play = useCallback((entry: NavEntry, destination: 0 | 1, done: () => void, duration?: number, delay = 0) => {
    const token = ++motionToken.current;
    stopEntryMotion(entry);
    updateMoving(true);
    if (UI_THREAD_NAV && entry.uiOffset) {
      const dur = duration ?? MOTION.navigation;
      const finishIfCurrent = (finished?: boolean) => {
        if (finished && token === motionToken.current) {
          entry.offset.setValue(destination);
          done();
        }
      };
      const schedule = WORKLETS?.scheduleOnRN;
      const runOnJS = REANIMATED!.runOnJS;
      const easing = REANIMATED!.Easing.bezier(0.2, 0, 0, 1);
      const motion = REANIMATED!.withTiming(
        destination,
        { duration: dur, easing },
        (finished?: boolean) => {
          'worklet';
          if (schedule) {
            schedule(finishIfCurrent, finished);
          } else if (runOnJS) {
            runOnJS(finishIfCurrent)(finished);
          }
        },
      );
      entry.uiOffset.value = (delay > 0 ? REANIMATED!.withDelay(delay, motion) : motion) as unknown as number;
      return;
    }
    navigationTiming(entry.offset, destination, duration, delay).start(({ finished }) => {
      if (finished && token === motionToken.current) done();
    });
  }, [updateMoving]);

  useLayoutEffect(() => {
    const top = entries[entries.length - 1];
    if (pendingEnter.current !== top.key) return;
    pendingEnter.current = null;
    play(top, 0, () => updateMoving(false), undefined, ENTER_DELAY_MS);
  }, [entries, play, updateMoving]);

  const push = useCallback((name: string, params?: Record<string, unknown>) => {
    interrupt();
    const current = entriesRef.current;
    if (name === 'Chat' && columnsRef.current && typeof params?.sessionId === 'string') {
      const identity = (value?: Record<string, unknown>) => JSON.stringify([
        value?.sessionId, value?.address ?? null, !!value?.butler, !!value?.readOnly,
      ]);
      const target = identity(params);
      for (let i = current.length - 1; i > columnsRef.current.masterIndex; i--) {
        if (current[i].screen.name === 'Chat' && identity(current[i].screen.params) === target) {
          updateEntries(current.slice(0, i + 1));
          return;
        }
      }
    }
    const animated = !reduceMotionRef.current;
    const entry = createNavEntry({ name, params }, nextKey.current++, animated ? 1 : 0);
    pendingEnter.current = animated ? entry.key : null;
    updateMoving(animated);
    updateEntries([...current, entry]);
  }, [interrupt, updateEntries, updateMoving]);

  const pop = useCallback(() => {
    if (pendingPop.current !== null) interrupt();
    const current = entriesRef.current;
    if (current.length <= 1) return;
    const top = current[current.length - 1];
    const skip = reduceMotionRef.current || pendingEnter.current === top.key;
    pendingPop.current = top.key;
    if (skip) interrupt();
    else play(top, 1, interrupt);
  }, [interrupt, play]);

  const popToRoot = useCallback(() => {
    interrupt();
    const current = entriesRef.current;
    if (current.length <= 1) return;
    updateEntries(current.slice(0, 1));
  }, [interrupt, updateEntries]);

  const reset = useCallback((name: string, params?: Record<string, unknown>) => {
    interrupt();
    updateEntries([createNavEntry({ name, params }, nextKey.current++, 0)]);
  }, [interrupt, updateEntries]);

  useEffect(() => {
    const sub = BackHandler.addEventListener('hardwareBackPress', () => {
      if (entriesRef.current.length <= 1) return false;
      pop();
      return true;
    });
    return () => sub.remove();
  }, [pop]);

  useLayoutEffect(() => {
    interrupt();
  }, [width, reduceMotion, interrupt]);

  useEffect(() => () => {
    motionToken.current += 1;
    pendingPop.current = null;
    committed.current = false;
    for (const entry of entriesRef.current) {
      stopEntryMotion(entry);
    }
  }, []);

  const settleDrag = useCallback(() => {
    const current = entriesRef.current;
    const top = current[current.length - 1];
    if (reduceMotionRef.current) {
      setEntryOffsetImmediate(top, 0);
      updateMoving(false);
      return;
    }
    const token = ++motionToken.current;
    updateMoving(true);
    if (UI_THREAD_NAV && top.uiOffset) {
      const finishIfCurrent = (finished?: boolean) => {
        if (finished && token === motionToken.current) {
          top.offset.setValue(0);
          updateMoving(false);
        }
      };
      const schedule = WORKLETS?.scheduleOnRN;
      const runOnJS = REANIMATED!.runOnJS;
      top.uiOffset.value = REANIMATED!.withSpring(
        0,
        { stiffness: 360, damping: 36, mass: 0.85, overshootClamping: true },
        (finished?: boolean) => {
          'worklet';
          if (schedule) schedule(finishIfCurrent, finished);
          else if (runOnJS) runOnJS(finishIfCurrent)(finished);
        },
      ) as unknown as number;
      return;
    }
    Animated.spring(top.offset, { toValue: 0, useNativeDriver: true, bounciness: 0, speed: 20 }).start(({ finished }) => {
      if (finished && token === motionToken.current) updateMoving(false);
    });
  }, [updateMoving]);

  const dismissDrag = useCallback(() => {
    const current = entriesRef.current;
    if (current.length <= 1) return;
    const top = current[current.length - 1];
    pendingPop.current = top.key;
    if (reduceMotionRef.current) interrupt();
    else play(top, 1, interrupt, MOTION.exit);
  }, [interrupt, play]);

  const beginUiEdgeDrag = useCallback(() => {
    // 手势在 UI 线程先行激活，JS 可能刚开始另一次导航：立即落定，不能让顶页停在半路。
    if (movingRef.current || columnsRef.current || entriesRef.current.length <= 1) {
      interrupt();
      return;
    }
    committed.current = true;
    updateMoving(true);
  }, [interrupt, updateMoving]);

  const finishUiEdgeDrag = useCallback((shouldPop: boolean) => {
    if (!committed.current) return;
    committed.current = false;
    if (shouldPop) dismissDrag();
    else settleDrag();
  }, [dismissDrag, settleDrag]);

  const topIndex = entries.length - 1;
  const topEntry = entries[topIndex];
  const topUiOffset = topEntry.uiOffset;

  const uiEdgeGesture = useMemo(() => {
    if (!UI_THREAD_NAV || !uiDragState || !topUiOffset) return null;
    const schedule = uiScheduleOnRN;
    const runOnJS = uiRunOnJS;
    const cancelAnim = uiCancelAnimation;
    const canEdge = uiDragState.canEdgeBack;
    const dragging = uiDragState.dragging;
    const paneW = uiDragState.paneWidth;
    const startX = uiDragState.touchStartX;
    const startY = uiDragState.touchStartY;
    const activeOffset = topUiOffset;
    const edgeW = EDGE_WIDTH;
    const dismissRatio = DISMISS_RATIO;
    const flingVel = FLING_VELOCITY;
    const activeState = RNGH!.State.ACTIVE;

    // 激活后触摸回调仍会继续触发，而此时 canEdge 已随 moving 归零；
    // 起手判定只在激活前有效，否则会把进行中的拖动自己掐断。
    return RNGH!.Gesture.Pan()
      .manualActivation(true)
      .onTouchesDown((e, manager) => {
        'worklet';
        if (e.state === activeState) return;
        if (!canEdge.value || e.numberOfTouches !== 1) {
          manager.fail();
          return;
        }
        const t = e.allTouches[0];
        if (!t || t.absoluteX > edgeW) {
          manager.fail();
          return;
        }
        startX.value = t.absoluteX;
        startY.value = t.absoluteY;
      })
      .onTouchesMove((e, manager) => {
        'worklet';
        if (e.state === activeState) return;
        if (!canEdge.value) {
          manager.fail();
          return;
        }
        const t = e.allTouches[0];
        if (!t) return;
        const dx = t.absoluteX - startX.value;
        const dy = t.absoluteY - startY.value;
        if (Math.abs(dy) > Math.abs(dx) && Math.abs(dy) > 6) {
          manager.fail();
          return;
        }
        if (dx > 6 && dx >= Math.abs(dy)) {
          manager.activate();
        }
      })
      .onStart(() => {
        'worklet';
        dragging.value = 1;
        if (cancelAnim) cancelAnim(activeOffset as never);
        if (schedule) schedule(beginUiEdgeDrag);
        else if (runOnJS) runOnJS(beginUiEdgeDrag)();
      })
      .onUpdate((e) => {
        'worklet';
        if (!dragging.value) return;
        const w = paneW.value > 1 ? paneW.value : 1;
        const dx = e.translationX > 0 ? e.translationX : 0;
        activeOffset.value = dx / w;
      })
      .onEnd((e, success) => {
        'worklet';
        if (!dragging.value) return;
        dragging.value = 0;
        const dx = e.translationX;
        const vx = e.velocityX / 1000;
        const w = paneW.value > 1 ? paneW.value : 1;
        // 激活后被系统取消也会进 onEnd（success=false）：只回弹，绝不返回。
        const shouldPop = success && dx > 0 && (vx > flingVel || dx > w * dismissRatio);
        if (schedule) schedule(finishUiEdgeDrag, shouldPop);
        else if (runOnJS) runOnJS(finishUiEdgeDrag)(shouldPop);
      });
  }, [beginUiEdgeDrag, finishUiEdgeDrag, topUiOffset, uiDragState]);

  const pan = useMemo(
    () =>
      UI_THREAD_NAV
        ? null
        : PanResponder.create({
            onStartShouldSetPanResponder: () => false,
            onStartShouldSetPanResponderCapture: () => false,
            onMoveShouldSetPanResponderCapture: (evt, g) => {
              const startX = evt.nativeEvent.pageX - g.dx;
              return !movingRef.current && !columnsRef.current && isBackGesture(startX, g.dx, g.dy, entriesRef.current.length > 1);
            },
            onMoveShouldSetPanResponder: (evt, g) => {
              const startX = evt.nativeEvent.pageX - g.dx;
              return !movingRef.current && !columnsRef.current && isBackGesture(startX, g.dx, g.dy, entriesRef.current.length > 1);
            },
            onPanResponderTerminationRequest: () => false,
            onPanResponderGrant: () => {
              if (movingRef.current) return;
              interrupt();
              committed.current = !columnsRef.current && entriesRef.current.length > 1;
              if (committed.current) updateMoving(true);
            },
            onPanResponderMove: (_evt, g) => {
              if (!committed.current) return;
              const topEntry = entriesRef.current[entriesRef.current.length - 1];
              topEntry.offset.setValue(Math.max(0, g.dx) / Math.max(1, widthRef.current));
            },
            onPanResponderRelease: (_evt, g) => {
              if (!committed.current) return;
              committed.current = false;
              if (shouldDismiss(g.dx, g.vx, widthRef.current)) {
                dismissDrag();
              } else {
                settleDrag();
              }
            },
            onPanResponderTerminate: () => {
              if (!committed.current) return;
              committed.current = false;
              settleDrag();
            },
          }),
    [interrupt, dismissDrag, settleDrag, updateMoving],
  );

  const stack = useMemo(() => entries.map((entry) => entry.screen), [entries]);
  const canGoBack = stack.length > 1;
  const topScreen = stack[stack.length - 1];
  const selectedSessionId = topScreen?.name === 'Chat' && typeof topScreen.params?.sessionId === 'string'
    ? topScreen.params.sessionId : undefined;
  const value = useMemo<NavContextValue>(
    () => ({
      stack,
      push,
      pop,
      popToRoot,
      reset,
      canGoBack,
      selectedSessionId,
    }),
    [stack, push, pop, popToRoot, reset, canGoBack, selectedSessionId],
  );

  const popList = useCallback((key: number) => {
    const index = columnsRef.current?.masterIndex;
    if (index === undefined || index < 1 || entriesRef.current[index]?.key !== key) return;
    interrupt();
    updateEntries(entriesRef.current.slice(0, index));
  }, [interrupt, updateEntries]);

  const masterIndex = columns?.masterIndex;

  // 按 entry.key 缓存已挂载页面：底层页面 active 未变化时复用原 React element 与稳定 NavContext，
  // 消除 push/pop/拖拽时底层聊天主界面的同步重渲染卡顿。
  const panes = useMemo(() => {
    const cache = paneCacheRef.current;
    const liveKeys = new Set<number>();
    const result = entries.map((entry, index) => {
      liveKeys.add(entry.key);
      const isMaster = index === masterIndex;
      const isActive = isMaster || index === entries.length - 1;
      const column: NavContextValue['column'] = isMaster
        ? 'master'
        : masterIndex !== undefined && index === entries.length - 1
          ? 'detail'
          : undefined;
      const scopedCanGoBack = isMaster ? index > 0 : canGoBack;
      const prev = cache.get(entry.key);
      const isCurrent = prev?.isCurrent ?? (() => entriesRef.current.at(-1)?.key === entry.key);
      const acceptsInput = prev?.acceptsInput ?? (() => {
        const master = columnsRef.current?.masterIndex;
        return (master !== undefined && entriesRef.current[master]?.key === entry.key) || (!movingRef.current && isCurrent());
      });
      const masterPop = prev?.masterPop ?? (() => popList(entry.key));
      const contextKey = isActive
        ? `1:${scopedCanGoBack ? 1 : 0}:${column ?? ''}:${selectedSessionId ?? ''}:${stack.length}`
        : `0:${scopedCanGoBack ? 1 : 0}:${column ?? ''}`;
      let context = prev?.context;
      if (!prev || prev.contextKey !== contextKey) {
        context = {
          stack,
          push,
          pop: isMaster ? masterPop : pop,
          popToRoot,
          reset,
          canGoBack: scopedCanGoBack,
          selectedSessionId,
          isCurrent,
          column,
        };
      }
      const content =
        prev && prev.screen === entry.screen && prev.active === isActive && prev.render === render
          ? prev.content
          : render(entry.screen, isActive);
      const record: CachedPaneRecord = {
        screen: entry.screen,
        active: isActive,
        render,
        content,
        isCurrent,
        acceptsInput,
        masterPop,
        context: context!,
        contextKey,
      };
      cache.set(entry.key, record);
      return record;
    });
    for (const key of cache.keys()) {
      if (!liveKeys.has(key)) cache.delete(key);
    }
    return result;
  }, [canGoBack, entries, masterIndex, pop, popList, popToRoot, push, render, reset, selectedSessionId, stack]);

  const masterLayoutStyle = useMemo(
    () =>
      columns
        ? {
            left: 0,
            right: columns.detailWidth,
            borderRightWidth: StyleSheet.hairlineWidth,
            borderRightColor: tv.colors.border,
          }
        : undefined,
    [columns, tv.colors.border],
  );
  const detailLayoutStyle = useMemo(
    () => (columns ? { left: columns.masterWidth, right: 0 } : undefined),
    [columns],
  );

  const rootContent = (
    <View style={[styles.root, tv.colors.bg ? { backgroundColor: tv.colors.bg } : null]} {...(pan?.panHandlers ?? {})}>
      {entries.map((entry, i) => {
        const isTop = i === topIndex;
        const isMaster = columns?.masterIndex === i;
        const visible = isTop || isMaster;
        const { acceptsInput, context, content } = panes[i];
        const isImmediateUnderlay = !columns && i === topIndex - 1;
        const layoutStyle = columns
          ? isMaster
            ? masterLayoutStyle
            : isTop ? detailLayoutStyle : styles.hidden
          : visible || isImmediateUnderlay ? undefined : styles.hidden;
        return (
          <NavigationPane
            key={entry.key}
            active={visible && (!moving || isMaster)}
            acceptsInput={acceptsInput}
            width={isMaster && columns ? columns.masterWidth : paneWidth}
            layoutStyle={layoutStyle}
            testID={columns && visible ? (isMaster ? 'navigation-master' : 'navigation-detail') : undefined}
            offset={isTop ? entry.offset : undefined}
            coverOffset={isImmediateUnderlay && !reduceMotion ? topEntry.offset : undefined}
            uiThread={UI_THREAD_NAV}
            uiOffset={isTop ? entry.uiOffset : undefined}
            uiCoverOffset={isImmediateUnderlay && !reduceMotion ? topEntry.uiOffset : undefined}
          >
            <NavContext.Provider value={context}>{content}</NavContext.Provider>
          </NavigationPane>
        );
      })}
    </View>
  );

  const GestureDetectorComp: any = RNGH?.GestureDetector;

  return (
    <NavContext.Provider value={value}>
      {header}
      {UI_THREAD_NAV && uiEdgeGesture && GestureDetectorComp ? (
        <GestureDetectorComp gesture={uiEdgeGesture}>{rootContent}</GestureDetectorComp>
      ) : (
        rootContent
      )}
    </NavContext.Provider>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1, overflow: 'hidden' },
  hidden: { display: 'none' },
});
