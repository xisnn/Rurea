/** 侧边栏跟手开合：能用 Reanimated 就在界面线程上跟手，否则退回 PanResponder。 */
import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Animated, BackHandler, Easing, Keyboard, PanResponder } from 'react-native';
import {
  clamp,
  isSidebarCloseGesture,
  isSidebarOpenGesture,
  shouldSettleSidebarOpen,
  shouldYieldSidebarOpenToChild,
  SIDEBAR_CLOSE_DX_MIN,
  SIDEBAR_CLOSE_KEEP_THRESHOLD,
  SIDEBAR_EDGE_PRIORITY_MAX,
  SIDEBAR_FLING_VELOCITY,
  SIDEBAR_OPEN_DX_MIN,
  SIDEBAR_OPEN_THRESHOLD,
  SIDEBAR_RIGHT_EDGE_GUARD,
  SIDEBAR_SYSTEM_EDGE_GUARD,
  sidebarDragProgress,
  sidebarWidthForScreen,
} from '../core/gesturePhysics';
import { haptic } from '../design/haptics';
import { MOTION, useMotionPreference } from '../design/motion';

type ReanimatedModule = typeof import('react-native-reanimated');
type GestureHandlerModule = typeof import('react-native-gesture-handler');
type WorkletsModule = typeof import('react-native-worklets');

export interface UiScalar {
  value: number;
}

function loadReanimated(): ReanimatedModule | null {
  try {
    // eslint-disable-next-line @typescript-eslint/no-var-requires
    const mod = require('react-native-reanimated') as Partial<ReanimatedModule> | null;
    return typeof mod?.useSharedValue === 'function' &&
      typeof mod?.useAnimatedStyle === 'function' &&
      typeof mod?.withSpring === 'function' &&
      typeof mod?.withTiming === 'function' &&
      typeof mod?.cancelAnimation === 'function' &&
      Boolean(mod?.default?.View)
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

export const REANIMATED = loadReanimated();
const RNGH = loadGestureHandler();
const WORKLETS = loadWorklets();
export const UI_THREAD_SIDEBAR = Boolean(REANIMATED && RNGH);

const uiCancelAnimation = REANIMATED?.cancelAnimation;
const uiWithSpring = REANIMATED?.withSpring;
const uiWithTiming = REANIMATED?.withTiming;
const uiScheduleOnRN = WORKLETS?.scheduleOnRN;
const uiRunOnJS = REANIMATED?.runOnJS;
export const ReanimatedView: any = REANIMATED?.default?.View ?? null;
export const GestureDetectorComp: any = RNGH?.GestureDetector ?? null;

export interface SidebarGestureController {
  progress: Animated.Value;
  uiProgress?: UiScalar;
  drawerWidth: number;
  interactive: boolean;
  openPanHandlers: ReturnType<typeof PanResponder.create>['panHandlers'];
  closePanHandlers: ReturnType<typeof PanResponder.create>['panHandlers'];
  openGesture?: unknown;
  closeGesture?: unknown;
  markChildYield?: () => void;
}

export function useSidebarGesture({
  open,
  enabled,
  screenWidth,
  onOpen,
  onClose,
  onDragBegin,
  shouldYieldRef,
}: {
  open: boolean;
  enabled: boolean;
  screenWidth: number;
  onOpen: () => void;
  onClose: () => void;
  onDragBegin?: () => void;
  shouldYieldRef?: React.MutableRefObject<boolean>;
}): SidebarGestureController {
  const reduceMotion = useMotionPreference();
  const drawerWidth = useMemo(() => sidebarWidthForScreen(screenWidth), [screenWidth]);
  const progress = useRef(new Animated.Value(open ? 1 : 0)).current;
  const uiProgress: UiScalar | undefined = UI_THREAD_SIDEBAR ? REANIMATED!.useSharedValue(open ? 1 : 0) : undefined;
  const uiOrigin: UiScalar | undefined = UI_THREAD_SIDEBAR ? REANIMATED!.useSharedValue(open ? 1 : 0) : undefined;
  const uiOpenFlag: UiScalar | undefined = UI_THREAD_SIDEBAR ? REANIMATED!.useSharedValue(open ? 1 : 0) : undefined;
  const uiEnabledFlag: UiScalar | undefined = UI_THREAD_SIDEBAR ? REANIMATED!.useSharedValue(enabled ? 1 : 0) : undefined;
  const uiScreenW: UiScalar | undefined = UI_THREAD_SIDEBAR ? REANIMATED!.useSharedValue(screenWidth) : undefined;
  const uiDrawerW: UiScalar | undefined = UI_THREAD_SIDEBAR ? REANIMATED!.useSharedValue(drawerWidth) : undefined;
  const uiReducedFlag: UiScalar | undefined = UI_THREAD_SIDEBAR ? REANIMATED!.useSharedValue(reduceMotion ? 1 : 0) : undefined;
  const uiYieldChild: UiScalar | undefined = UI_THREAD_SIDEBAR ? REANIMATED!.useSharedValue(0) : undefined;
  const uiTouchStartX: UiScalar | undefined = UI_THREAD_SIDEBAR ? REANIMATED!.useSharedValue(0) : undefined;
  const uiTouchStartY: UiScalar | undefined = UI_THREAD_SIDEBAR ? REANIMATED!.useSharedValue(0) : undefined;

  if (UI_THREAD_SIDEBAR) {
    uiOpenFlag!.value = open ? 1 : 0;
    uiEnabledFlag!.value = enabled ? 1 : 0;
    uiScreenW!.value = screenWidth;
    uiDrawerW!.value = drawerWidth;
    uiReducedFlag!.value = reduceMotion ? 1 : 0;
  }

  const [dragging, setDragging] = useState(false);
  const [animating, setAnimating] = useState(false);

  const openRef = useRef(open);
  openRef.current = open;
  // 收起动画在这次渲染之后才开始。这一帧也得算抽屉还在，否则它先整块消失、再回来滑出去，看着就是闪一下。
  const prevOpenRef = useRef(open);
  const interactive = open || dragging || animating || (enabled && prevOpenRef.current);
  const enabledRef = useRef(enabled);
  enabledRef.current = enabled;
  const screenWidthRef = useRef(screenWidth);
  screenWidthRef.current = screenWidth;
  const drawerWidthRef = useRef(drawerWidth);
  drawerWidthRef.current = drawerWidth;
  const reduceRef = useRef(reduceMotion);
  reduceRef.current = reduceMotion;
  const onOpenRef = useRef(onOpen);
  onOpenRef.current = onOpen;
  const onCloseRef = useRef(onClose);
  onCloseRef.current = onClose;
  const onDragBeginRef = useRef(onDragBegin);
  onDragBeginRef.current = onDragBegin;
  const yieldRef = useRef(shouldYieldRef);
  yieldRef.current = shouldYieldRef;

  const dragActiveRef = useRef(false);
  const lastProgressRef = useRef(open ? 1 : 0);
  const runningRef = useRef<Animated.CompositeAnimation | null>(null);
  const settleTokenRef = useRef(0);
  const settleGuardRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  const dismissKeyboardSafely = useCallback(() => {
    Keyboard?.dismiss?.();
  }, []);

  const clearSettleGuard = useCallback(() => {
    if (settleGuardRef.current != null) {
      clearTimeout(settleGuardRef.current);
      settleGuardRef.current = null;
    }
  }, []);

  const runSettle = useCallback(
    (targetOpen: boolean, vx = 0, syncState = true, fromDrag = false) => {
      const token = ++settleTokenRef.current;
      clearSettleGuard();
      const wasRunning = runningRef.current !== null;
      runningRef.current?.stop();
      const target = targetOpen ? 1 : 0;

      if (targetOpen) {
        dismissKeyboardSafely();
      }

      // 关键根治（R27.9.2）：
      // 当抽屉由「完全收起卸载态」通过点击 ☰ 等非手势方式重新打开时，
      // 必须先将 progress 显式归零，再启动原生驱动动画（0 -> 1）；
      // 防止 RN 0.81 Fabric 下上次点击遮罩/会话收起并卸载 Animated.View 时
      // JS 侧 _value 停留在 1 导致二次打开瞬间弹出无动画。
      if (targetOpen && !fromDrag && !wasRunning && lastProgressRef.current <= 0.01) {
        progress.setValue(0);
        if (uiProgress) uiProgress.value = 0;
      }

      lastProgressRef.current = target;

      if (syncState) {
        if (targetOpen && !openRef.current) onOpenRef.current();
        if (!targetOpen && openRef.current) onCloseRef.current();
      }

      // 页面在同帧切走隐藏（如侧边栏点「设置」触发 closeAnd）时，Android 原生动画可能被视图隐藏打断；
      // 此时直接瞬落到关闭态，避免回到对话页时抽屉卡在 animating=true。
      if (!targetOpen && !enabledRef.current) {
        runningRef.current = null;
        progress.setValue(0);
        if (uiProgress) {
          uiCancelAnimation?.(uiProgress as never);
          uiProgress.value = 0;
        }
        setAnimating(false);
        return;
      }

      setAnimating(true);

      const finish = () => {
        if (settleTokenRef.current !== token) return;
        clearSettleGuard();
        runningRef.current = null;
        // 无论正常完成还是中断，都在卸载交互层前将 JS/原生驱动值同步到精确终点，
        // 杜绝卸载后再挂载时读到旧值 1。
        progress.setValue(target);
        if (uiProgress) uiProgress.value = target;
        lastProgressRef.current = target;
        setAnimating(false);
      };

      const guardMs = reduceRef.current ? MOTION.reducedFade + 120 : 480;
      settleGuardRef.current = setTimeout(() => finish(), guardMs);

      if (UI_THREAD_SIDEBAR && uiProgress) {
        uiCancelAnimation?.(uiProgress as never);
        const schedule = uiScheduleOnRN;
        const runOnJS = uiRunOnJS;
        if (reduceRef.current) {
          uiProgress.value = uiWithTiming!(
            target,
            { duration: MOTION.reducedFade, easing: REANIMATED!.Easing.out(REANIMATED!.Easing.quad) },
            () => {
              'worklet';
              if (schedule) schedule(finish);
              else if (runOnJS) runOnJS(finish)();
            },
          ) as unknown as number;
          return;
        }
        const velocity = clamp((vx * 1000) / Math.max(drawerWidthRef.current, 1), -10, 10);
        uiProgress.value = uiWithSpring!(
          target,
          { velocity, stiffness: 320, damping: 34, mass: 0.9, overshootClamping: true },
          () => {
            'worklet';
            if (schedule) schedule(finish);
            else if (runOnJS) runOnJS(finish)();
          },
        ) as unknown as number;
        return;
      }

      if (reduceRef.current) {
        const anim = Animated.timing(progress, {
          toValue: target,
          duration: MOTION.reducedFade,
          easing: Easing.out(Easing.quad),
          useNativeDriver: true,
        });
        runningRef.current = anim;
        anim.start(() => {
          finish();
        });
        return;
      }

      const velocity = clamp((vx * 1000) / Math.max(drawerWidthRef.current, 1), -10, 10);
      const anim = Animated.spring(progress, {
        toValue: target,
        velocity,
        stiffness: 320,
        damping: 34,
        mass: 0.9,
        overshootClamping: true,
        useNativeDriver: true,
      });
      runningRef.current = anim;
      anim.start(() => {
        finish();
      });
    },
    [clearSettleGuard, dismissKeyboardSafely, progress],
  );

  // 响应外部受控开关（点 ☰、点遮罩、选会话、硬件返回键）
  useEffect(() => {
    if (prevOpenRef.current === open) return;
    prevOpenRef.current = open;
    if (dragActiveRef.current) return;
    runSettle(open, 0, false, false);
  }, [open, runSettle]);

  // 宿主页面隐藏且抽屉已要求关闭时，立即回收残留动画态
  useEffect(() => {
    if (enabled || open) return;
    settleTokenRef.current += 1;
    clearSettleGuard();
    runningRef.current?.stop();
    runningRef.current = null;
    dragActiveRef.current = false;
    lastProgressRef.current = 0;
    prevOpenRef.current = false;
    progress.setValue(0);
    if (uiProgress) {
      uiCancelAnimation?.(uiProgress as never);
      uiProgress.value = 0;
    }
    setDragging(false);
    setAnimating(false);
  }, [clearSettleGuard, enabled, open, progress, uiProgress]);

  useEffect(() => {
    if (!open) return;
    const sub = BackHandler.addEventListener('hardwareBackPress', () => {
      onCloseRef.current();
      return true;
    });
    return () => sub.remove();
  }, [open]);

  useEffect(
    () => () => {
      settleTokenRef.current += 1;
      clearSettleGuard();
      runningRef.current?.stop();
    },
    [clearSettleGuard],
  );

  const dragOrigin = useRef<number | null>(null);
  const pendingDx = useRef(0);
  const moveDrag = useCallback((dx: number) => {
    if (!dragActiveRef.current) return;
    pendingDx.current = dx;
    if (dragOrigin.current === null) return;
    const next = sidebarDragProgress(dragOrigin.current, dx, drawerWidthRef.current);
    lastProgressRef.current = next;
    progress.setValue(next);
  }, [progress]);
  const beginDrag = useCallback(() => {
    const token = ++settleTokenRef.current;
    clearSettleGuard();
    dragActiveRef.current = true;
    pendingDx.current = 0;
    dragOrigin.current = null;
    if (runningRef.current) {
      runningRef.current = null;
      progress.stopAnimation(value => {
        if (settleTokenRef.current !== token || !dragActiveRef.current) return;
        dragOrigin.current = value;
        moveDrag(pendingDx.current);
      });
    } else {
      dragOrigin.current = lastProgressRef.current;
    }
    setDragging(true);
  }, [clearSettleGuard, moveDrag, progress]);

  const markChildYield = useCallback(() => {
    if (yieldRef.current) yieldRef.current.current = true;
    if (uiYieldChild) uiYieldChild.value = 1;
  }, [uiYieldChild]);

  const handleUiOpenDragStart = useCallback(() => {
    settleTokenRef.current += 1;
    clearSettleGuard();
    dragActiveRef.current = true;
    setDragging(true);
    dismissKeyboardSafely();
    onDragBeginRef.current?.();
  }, [clearSettleGuard, dismissKeyboardSafely]);

  const handleUiCloseDragStart = useCallback(() => {
    settleTokenRef.current += 1;
    clearSettleGuard();
    dragActiveRef.current = true;
    setDragging(true);
  }, [clearSettleGuard]);

  const handleUiDragSettle = useCallback(
    (targetOpen: boolean, vxPxMs: number, isOpenGesture: boolean, canceled: boolean) => {
      if (!dragActiveRef.current) return;
      dragActiveRef.current = false;
      setDragging(false);
      if (!canceled) {
        if (isOpenGesture && targetOpen) haptic('tick');
        if (!isOpenGesture && !targetOpen) haptic('tick');
      }
      prevOpenRef.current = targetOpen;
      runSettle(targetOpen, vxPxMs, !canceled || isOpenGesture, true);
    },
    [runSettle],
  );

  const openGesture = useMemo(() => {
    if (!UI_THREAD_SIDEBAR || !uiProgress || !uiOrigin || !uiOpenFlag || !uiEnabledFlag || !uiScreenW || !uiDrawerW || !uiYieldChild || !uiTouchStartX || !uiTouchStartY) {
      return undefined;
    }
    const cancelAnim = uiCancelAnimation;
    const schedule = uiScheduleOnRN;
    const runOnJS = uiRunOnJS;
    const edgeGuard = SIDEBAR_SYSTEM_EDGE_GUARD;
    const rightGuard = SIDEBAR_RIGHT_EDGE_GUARD;
    const edgePriorityMax = SIDEBAR_EDGE_PRIORITY_MAX;
    const openDxMin = SIDEBAR_OPEN_DX_MIN;
    const flingVel = SIDEBAR_FLING_VELOCITY;
    const openThreshold = SIDEBAR_OPEN_THRESHOLD;
    const activeState = RNGH!.State.ACTIVE;

    return RNGH!.Gesture.Pan()
      .manualActivation(true)
      .onTouchesDown((e, manager) => {
        'worklet';
        // 激活后触摸回调仍会触发；起手判定只在激活前有效，否则拖动中手指一偏就会被掐断。
        if (e.state === activeState) return;
        uiYieldChild.value = 0;
        if (!uiEnabledFlag.value || uiOpenFlag.value || e.numberOfTouches !== 1) {
          manager.fail();
          return;
        }
        const t = e.allTouches[0];
        if (!t) {
          manager.fail();
          return;
        }
        const sx = t.absoluteX;
        const sw = uiScreenW.value;
        if (sx < edgeGuard || (sw > edgeGuard + rightGuard && sx > sw - rightGuard)) {
          manager.fail();
          return;
        }
        uiTouchStartX.value = sx;
        uiTouchStartY.value = t.absoluteY;
      })
      .onTouchesMove((e, manager) => {
        'worklet';
        if (e.state === activeState) return;
        if (!uiEnabledFlag.value || uiOpenFlag.value) {
          manager.fail();
          return;
        }
        const t = e.allTouches[0];
        if (!t) return;
        const dx = t.absoluteX - uiTouchStartX.value;
        const dy = t.absoluteY - uiTouchStartY.value;
        if (Math.abs(dy) > 10 && Math.abs(dy) >= Math.abs(dx) * 0.75) {
          manager.fail();
          return;
        }
        if (dx < -10) {
          manager.fail();
          return;
        }
        if (dx >= openDxMin && dx > Math.abs(dy) * 1.5) {
          if (uiYieldChild.value && uiTouchStartX.value > edgePriorityMax) {
            manager.fail();
            return;
          }
          manager.activate();
        }
      })
      .onStart(() => {
        'worklet';
        if (cancelAnim) cancelAnim(uiProgress as never);
        uiOrigin.value = uiProgress.value;
        if (schedule) schedule(handleUiOpenDragStart);
        else if (runOnJS) runOnJS(handleUiOpenDragStart)();
      })
      .onUpdate((e) => {
        'worklet';
        const dw = uiDrawerW.value > 0 ? uiDrawerW.value : 304;
        const next = Math.max(0, Math.min(1, uiOrigin.value + e.translationX / dw));
        uiProgress.value = next;
      })
      .onEnd((e, success) => {
        'worklet';
        // 被系统取消时也会先进 onEnd，交给 onFinalize 回到起始状态。
        if (!success) return;
        const vxPxMs = e.velocityX / 1000;
        const p = uiProgress.value;
        const willOpen = vxPxMs >= flingVel ? true : vxPxMs <= -flingVel ? false : p >= openThreshold;
        if (schedule) schedule(handleUiDragSettle, willOpen, vxPxMs, true, false);
        else if (runOnJS) runOnJS(handleUiDragSettle)(willOpen, vxPxMs, true, false);
      })
      .onFinalize((_e, success) => {
        'worklet';
        if (!success) {
          if (schedule) schedule(handleUiDragSettle, false, 0, true, true);
          else if (runOnJS) runOnJS(handleUiDragSettle)(false, 0, true, true);
        }
      });
  }, [
    handleUiDragSettle,
    handleUiOpenDragStart,
    uiDrawerW,
    uiEnabledFlag,
    uiOpenFlag,
    uiOrigin,
    uiProgress,
    uiScreenW,
    uiTouchStartX,
    uiTouchStartY,
    uiYieldChild,
  ]);

  const closeGesture = useMemo(() => {
    if (!UI_THREAD_SIDEBAR || !uiProgress || !uiOrigin || !uiOpenFlag || !uiDrawerW || !uiTouchStartX || !uiTouchStartY) {
      return undefined;
    }
    const cancelAnim = uiCancelAnimation;
    const schedule = uiScheduleOnRN;
    const runOnJS = uiRunOnJS;
    const closeDxMin = SIDEBAR_CLOSE_DX_MIN;
    const flingVel = SIDEBAR_FLING_VELOCITY;
    const keepThreshold = SIDEBAR_CLOSE_KEEP_THRESHOLD;
    const activeState = RNGH!.State.ACTIVE;

    return RNGH!.Gesture.Pan()
      .manualActivation(true)
      .onTouchesDown((e, manager) => {
        'worklet';
        if (e.state === activeState) return;
        if (!uiOpenFlag.value || e.numberOfTouches !== 1) {
          manager.fail();
          return;
        }
        const t = e.allTouches[0];
        if (!t) {
          manager.fail();
          return;
        }
        uiTouchStartX.value = t.absoluteX;
        uiTouchStartY.value = t.absoluteY;
      })
      .onTouchesMove((e, manager) => {
        'worklet';
        if (e.state === activeState) return;
        if (!uiOpenFlag.value) {
          manager.fail();
          return;
        }
        const t = e.allTouches[0];
        if (!t) return;
        const dx = t.absoluteX - uiTouchStartX.value;
        const dy = t.absoluteY - uiTouchStartY.value;
        if (Math.abs(dy) > 10 && Math.abs(dy) >= Math.abs(dx) * 0.8) {
          manager.fail();
          return;
        }
        if (dx <= -closeDxMin && Math.abs(dx) > Math.abs(dy) * 1.35) {
          manager.activate();
        }
      })
      .onStart(() => {
        'worklet';
        if (cancelAnim) cancelAnim(uiProgress as never);
        uiOrigin.value = uiProgress.value;
        if (schedule) schedule(handleUiCloseDragStart);
        else if (runOnJS) runOnJS(handleUiCloseDragStart)();
      })
      .onUpdate((e) => {
        'worklet';
        const dw = uiDrawerW.value > 0 ? uiDrawerW.value : 304;
        const next = Math.max(0, Math.min(1, uiOrigin.value + e.translationX / dw));
        uiProgress.value = next;
      })
      .onEnd((e, success) => {
        'worklet';
        // 被系统取消时也会先进 onEnd，交给 onFinalize 回到起始状态。
        if (!success) return;
        const vxPxMs = e.velocityX / 1000;
        const p = uiProgress.value;
        const keepOpen = vxPxMs >= flingVel ? true : vxPxMs <= -flingVel ? false : p > keepThreshold;
        if (schedule) schedule(handleUiDragSettle, keepOpen, vxPxMs, false, false);
        else if (runOnJS) runOnJS(handleUiDragSettle)(keepOpen, vxPxMs, false, false);
      })
      .onFinalize((_e, success) => {
        'worklet';
        if (!success) {
          const keep = Boolean(uiOpenFlag.value);
          if (schedule) schedule(handleUiDragSettle, keep, 0, false, true);
          else if (runOnJS) runOnJS(handleUiDragSettle)(keep, 0, false, true);
        }
      });
  }, [
    handleUiCloseDragStart,
    handleUiDragSettle,
    uiDrawerW,
    uiOpenFlag,
    uiOrigin,
    uiProgress,
    uiTouchStartX,
    uiTouchStartY,
  ]);

  const openPan = useMemo(
    () =>
      UI_THREAD_SIDEBAR
        ? { panHandlers: {} }
        : PanResponder.create({
        onStartShouldSetPanResponder: () => false,
        onStartShouldSetPanResponderCapture: () => {
          // 每次新触摸落下时在父级捕获阶段复位横滑子容器标记，防止状态残留；
          // 随后若触摸落在可横滑子容器（空会话建议卡/代码块/附件轨）内，其 onTouchStart 会置为 true。
          if (yieldRef.current) yieldRef.current.current = false;
          return false;
        },
        onMoveShouldSetPanResponderCapture: (evt, g) => {
          if (!enabledRef.current || openRef.current) return false;
          const startX = evt.nativeEvent.pageX - g.dx;
          const blocked = shouldYieldSidebarOpenToChild(startX, Boolean(yieldRef.current?.current));
          return isSidebarOpenGesture(startX, g.dx, g.dy, screenWidthRef.current, openRef.current, blocked);
        },
        onMoveShouldSetPanResponder: (evt, g) => {
          if (!enabledRef.current || openRef.current) return false;
          const startX = evt.nativeEvent.pageX - g.dx;
          const blocked = shouldYieldSidebarOpenToChild(startX, Boolean(yieldRef.current?.current));
          return isSidebarOpenGesture(startX, g.dx, g.dy, screenWidthRef.current, openRef.current, blocked);
        },
        onPanResponderTerminationRequest: () => false,
        onPanResponderGrant: () => {
          beginDrag();
          dismissKeyboardSafely();
          onDragBeginRef.current?.();
        },
        onPanResponderMove: (_evt, gesture) => moveDrag(gesture.dx),
        onPanResponderRelease: (_evt, g) => {
          if (!dragActiveRef.current) return;
          dragActiveRef.current = false;
          setDragging(false);
          const willOpen = shouldSettleSidebarOpen(lastProgressRef.current, g.vx, false);
          if (willOpen) haptic('tick');
          prevOpenRef.current = willOpen;
          runSettle(willOpen, g.vx, true, true);
        },
        onPanResponderTerminate: () => {
          if (!dragActiveRef.current) return;
          dragActiveRef.current = false;
          setDragging(false);
          prevOpenRef.current = false;
          runSettle(false, 0, true, true);
        },
      }),
    [beginDrag, dismissKeyboardSafely, moveDrag, runSettle],
  );

  const closePan = useMemo(
    () =>
      UI_THREAD_SIDEBAR
        ? { panHandlers: {} }
        : PanResponder.create({
        onStartShouldSetPanResponder: () => false,
        onStartShouldSetPanResponderCapture: () => {
          // 每次新触摸落下时在父级捕获阶段复位横滑子容器标记，防止状态残留；
          // 随后若触摸落在可横滑子容器（空会话建议卡/代码块/附件轨）内，其 onTouchStart 会置为 true。
          if (yieldRef.current) yieldRef.current.current = false;
          return false;
        },
        onMoveShouldSetPanResponderCapture: (_evt, g) =>
          openRef.current && isSidebarCloseGesture(g.dx, g.dy, openRef.current),
        onMoveShouldSetPanResponder: (_evt, g) =>
          openRef.current && isSidebarCloseGesture(g.dx, g.dy, openRef.current),
        onPanResponderTerminationRequest: () => false,
        onPanResponderGrant: () => {
          beginDrag();
        },
        onPanResponderMove: (_evt, gesture) => moveDrag(gesture.dx),
        onPanResponderRelease: (_evt, g) => {
          if (!dragActiveRef.current) return;
          dragActiveRef.current = false;
          setDragging(false);
          const keepOpen = shouldSettleSidebarOpen(lastProgressRef.current, g.vx, true);
          if (!keepOpen) haptic('tick');
          prevOpenRef.current = keepOpen;
          runSettle(keepOpen, g.vx, true, true);
        },
        onPanResponderTerminate: () => {
          if (!dragActiveRef.current) return;
          dragActiveRef.current = false;
          setDragging(false);
          prevOpenRef.current = openRef.current;
          runSettle(openRef.current, 0, false, true);
        },
      }),
    [beginDrag, moveDrag, runSettle],
  );

  return useMemo(
    () => ({
      progress,
      uiProgress,
      drawerWidth,
      interactive,
      openPanHandlers: openPan.panHandlers,
      closePanHandlers: closePan.panHandlers,
      openGesture,
      closeGesture,
      markChildYield,
    }),
    [closeGesture, closePan.panHandlers, drawerWidth, interactive, markChildYield, openGesture, openPan.panHandlers, progress, uiProgress],
  );
}
