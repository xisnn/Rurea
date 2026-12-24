/**
 * Rurea 1:1 物理跟手左侧边二级抽屉（R27.8.1 极简瘦身重构）：
 * - 抽屉顶栏：左侧品牌头像 + 品牌/自定义名，右侧唯一圆形「新建对话」按钮；
 * - 高频常用功能区：等宽圆角浅底小卡（图标在上、文字在下），直达内置浏览器 / 小工具 / 产出文件库 / 定时任务；
 * - 「伙伴」区：极轻「+ 新建」光学胶囊，无伙伴时紧凑收口不留多余空白；
 * - 单区「对话」列表：合并进行中与最近聊天，释放整行标题宽度，长按或轻点右侧「⋯」呼出主题化操作菜单（重命名 / 删除）；
 * - 抽屉底栏：左侧圆底齿轮「设置」入口，右侧光学状态胶囊。
 */
import { isDefaultTitle } from '../core/agentPersistence';
import {ChatSearch} from './ChatSearch';
import {BuddyAvatar} from './BuddyAvatar';
import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  Animated,
  BackHandler,
  Easing,
  Keyboard,
  PanResponder,
  Platform,
  ScrollView,
  StyleSheet,
  View,
} from 'react-native';
import { Text } from '../i18n/native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { MotionModal, SheetPanel, SheetScrim } from './MotionModal';
import { MotionPressable as Pressable } from './MotionPressable';
import { RemovableRows } from './RemovableRows';
import { OpticalCapsule } from './OpticalCapsule';
import { RureaLiveAvatar } from './RureaLiveAvatar';
import { ShortcutGlyph } from './VectorGlyphs';
import { ThemedTextInput as TextInput } from './ThemedTextInput';
import { capsuleContainerStyle, capsuleTextStyle, computeGlyphOpticalOffset } from '../rurea/capsuleOptics';
import { type AgentSessionSummary } from '../core/agent';

export const QUICK_INBOX_SESSION_ID = 'system-quick-inbox';
import { formatShortTime } from '../core/agentPersistence';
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
import { useDisplayName } from '../core/useBrand';
import { haptic } from '../design/haptics';
import { HAND_CLEAR, HandScope, useHandLook, type HandLook } from '../design/handLook';
import { MOTION, useMotionPreference } from '../design/motion';
import { useTheme } from '../design/theme';
import { handFace, typography } from '../design/typography';
import { HandPetals } from './HandDecor';
import { HandRing, InkBox, InkLine, InkMark, InkPanel, InkRound, inkSeed } from './Ink';
import { LineIcon } from './LineIcon';

const SESSION_GAP = 6;

type ReanimatedModule = typeof import('react-native-reanimated');
type GestureHandlerModule = typeof import('react-native-gesture-handler');
type WorkletsModule = typeof import('react-native-worklets');

interface UiScalar {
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

const REANIMATED = loadReanimated();
const RNGH = loadGestureHandler();
const WORKLETS = loadWorklets();
const UI_THREAD_SIDEBAR = Boolean(REANIMATED && RNGH);

const uiCancelAnimation = REANIMATED?.cancelAnimation;
const uiWithSpring = REANIMATED?.withSpring;
const uiWithTiming = REANIMATED?.withTiming;
const uiScheduleOnRN = WORKLETS?.scheduleOnRN;
const uiRunOnJS = REANIMATED?.runOnJS;
const ReanimatedView: any = REANIMATED?.default?.View ?? null;
const GestureDetectorComp: any = RNGH?.GestureDetector ?? null;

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
  const interactiveRef = useRef(open);
  interactiveRef.current = open || dragging || animating;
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
  const prevOpenRef = useRef(open);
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
      interactive: open || dragging || animating,
      openPanHandlers: openPan.panHandlers,
      closePanHandlers: closePan.panHandlers,
      openGesture,
      closeGesture,
      markChildYield,
    }),
    [animating, closeGesture, closePan.panHandlers, dragging, drawerWidth, markChildYield, open, openGesture, openPan.panHandlers, progress, uiProgress],
  );
}

export interface AgentSidebarDrawerProps {
  open: boolean;
  controller: SidebarGestureController;
  sessions: AgentSessionSummary[];
  activeSessionId: string;
  sessionControlsLocked: boolean;
  sessionBusy: boolean;
  downgradeBlocked: boolean;
  renamingSessionId: string | null;
  renameTitle: string;
  running: boolean;
  configured: boolean;
  backgroundConnected?: boolean;
  onClose: () => void;
  onBuddy: (session?: AgentSessionSummary) => void;
  onChatHit: (hit: import('../core/agent').ChatHit) => void;
  onCreate: () => void;
  onSelect: (sessionId: string) => void;
  onBeginRename: (session: AgentSessionSummary) => void;
  onRenameTitleChange: (title: string) => void;
  onCommitRename: () => void;
  onCancelRename: () => void;
  onDelete: (session: AgentSessionSummary) => void;
  onOpenMiniApps: () => void;
  onOpenBrowser: () => void;
  onOpenFiles: () => void;
  onOpenReminders: () => void;
  onOpenBackgroundScreens?: () => void;
  onOpenSettings: () => void;
}

function UiThreadSidebarSurface({
  uiProgress,
  drawerWidth,
  reduceMotion,
  scrimColor,
  closeGesture,
  overlayStyle,
  panelBaseStyle,
  open,
  onClose,
  children,
}: {
  uiProgress: UiScalar;
  drawerWidth: number;
  reduceMotion: boolean;
  scrimColor: string;
  closeGesture?: unknown;
  overlayStyle: unknown;
  panelBaseStyle: unknown;
  open: boolean;
  onClose: () => void;
  children: React.ReactNode;
}) {
  const scrimStyle = REANIMATED!.useAnimatedStyle(() => {
    'worklet';
    return { opacity: uiProgress.value };
  }, [uiProgress]);
  const panelStyle = REANIMATED!.useAnimatedStyle(() => {
    'worklet';
    if (reduceMotion) return { opacity: uiProgress.value };
    return { transform: [{ translateX: (uiProgress.value - 1) * drawerWidth }] };
  }, [drawerWidth, reduceMotion, uiProgress]);

  const inner = (
    <View style={overlayStyle as never} pointerEvents="auto" importantForAccessibility="auto" accessibilityElementsHidden={false}>
      <ReanimatedView
        pointerEvents="none"
        accessible={false}
        style={[StyleSheet.absoluteFillObject, { backgroundColor: scrimColor }, scrimStyle]}
      />
      <Pressable
        feedback="none"
        style={StyleSheet.absoluteFill}
        onPress={onClose}
        accessibilityRole="button"
        accessibilityLabel="关闭侧边栏"
        accessible={open}
      />
      <ReanimatedView style={[panelBaseStyle as never, panelStyle]} accessibilityViewIsModal={open}>
        {children}
      </ReanimatedView>
    </View>
  );

  if (closeGesture && GestureDetectorComp) {
    return <GestureDetectorComp gesture={closeGesture}>{inner}</GestureDetectorComp>;
  }
  return inner;
}

const AgentSidebarDrawerInner = function AgentSidebarDrawer({
  onChatHit, onBuddy,
  open,
  controller,
  sessions,
  activeSessionId,
  sessionControlsLocked,
  sessionBusy,
  downgradeBlocked,
  renamingSessionId,
  renameTitle,
  running,
  configured,
  backgroundConnected = false,
  onClose,
  onCreate,
  onSelect,
  onBeginRename,
  onRenameTitleChange,
  onCommitRename,
  onCancelRename,
  onDelete,
  onOpenMiniApps,
  onOpenBrowser,
  onOpenFiles,
  onOpenReminders,
  onOpenBackgroundScreens,
  onOpenSettings,
}: AgentSidebarDrawerProps) {
  const tv = useTheme();
  const insets = useSafeAreaInsets();
  const reduceMotion = useMotionPreference();
  const displayName = useDisplayName();
  const hand = useHandLook();
  const styles = useMemo(() => {
    const base = makeStyles(tv);
    return hand ? handDrawerStyles(base, hand) : base;
  }, [hand, tv]);
  const [menuSession, setMenuSession] = useState<AgentSessionSummary | null>(null);

  useEffect(() => {
    if (!open) setMenuSession(null);
  }, [open]);

  const { progress, uiProgress, drawerWidth, interactive, closePanHandlers, closeGesture } = controller;

  const sessionScroll = useRef<ScrollView>(null);
  const lastScroll = useRef({session: activeSessionId, y: 0});
  const restoreScroll = useRef(true);
  if (!interactive) restoreScroll.current = true;

  const translateX = useMemo(
    () =>
      progress.interpolate({
        inputRange: [0, 1],
        outputRange: [-drawerWidth, 0],
      }),
    [drawerWidth, progress],
  );

  const closeAnd = (action: () => void) => {
    onClose();
    action();
  };

  const quickTools = [
    { key: 'browser', drawn: 'browser', title: '浏览器', label: '打开内置浏览器', run: onOpenBrowser },
    { key: 'miniApps', drawn: 'miniapp', title: '小工具', label: '打开小工具', run: onOpenMiniApps },
    { key: 'files', drawn: 'folder', title: '文件库', label: '打开产出文件库', run: onOpenFiles },
    { key: 'reminders', drawn: 'alarm', title: '定时任务', label: '打开定时任务', run: onOpenReminders },
  ] as const;

  const isActiveRunPhase = (phase?: AgentSessionSummary['runPhase']) =>
    phase === 'running' ||
    phase === 'stopping' ||
    phase === 'waiting_user' ||
    phase === 'waiting_phone_seat';

  const buddySessions = useMemo(
    () => sessions.filter((item) => item.buddyId === item.id && !item.systemInbox),
    [sessions],
  );
  const quickInbox = useMemo(
    () => sessions.find(
      (item) => item.id === QUICK_INBOX_SESSION_ID && item.systemInbox === true && item.messageCount > 0,
    ),
    [sessions],
  );
  const runningSessions = useMemo(
    () => sessions.filter((item) => !item.buddyId && !item.systemInbox && isActiveRunPhase(item.runPhase)),
    [sessions],
  );
  const recentSessions = useMemo(
    () => sessions.filter((item) => !item.buddyId && !item.systemInbox && !isActiveRunPhase(item.runPhase)),
    [sessions],
  );
  const dialogueSessions = useMemo(
    () => [...runningSessions, ...recentSessions],
    [runningSessions, recentSessions],
  );
  const buddyActiveJobsMap = useMemo(() => {
    const map = new Map<string, { count: number; waitingUser: boolean }>();
    for (const child of sessions) {
      if (!child.parentId || !isActiveRunPhase(child.runPhase)) continue;
      const existing = map.get(child.parentId);
      const waiting = child.runPhase === 'waiting_user';
      if (existing) {
        existing.count += 1;
        if (waiting) existing.waitingUser = true;
      } else {
        map.set(child.parentId, { count: 1, waitingUser: waiting });
      }
    }
    return map;
  }, [sessions]);

  const openSessionMenu = useCallback((session: AgentSessionSummary) => {
    haptic('tick');
    setMenuSession(session);
  }, []);

  const footerStatus = running
    ? { label: '运行中', color: tv.colors.gold, textColor: tv.colors.textSecondary }
    : configured
      ? { label: '已就绪', color: tv.colors.success, textColor: tv.colors.textTertiary }
      : { label: '待配置', color: tv.colors.warning, textColor: tv.colors.warning };

  const isSessionDeleteLocked = (session: AgentSessionSummary) => {
    const phase = session.runPhase;
    const active = phase === 'running' || phase === 'stopping' || phase === 'waiting_user' || phase === 'waiting_phone_seat';
    return sessionControlsLocked || active;
  };

  const more = hand ? <LineIcon name="more" size={20} color={hand.soft} /> : <Text style={styles.moreActionGlyph}>⋯</Text>;
  const next = hand ? <LineIcon name="forward" size={15} color={hand.soft} /> : null;
  /** 选中的一行：一片淡彩，左边一笔品牌色。 */
  const chosenRow = hand ? (
    <>
      <InkBox seed={41} radius={14} stroke={0} slip={0} lifted={false} fill={hand.wash} />
      <InkLine seed={42} stroke={2.6} color={hand.brand} style={styles.chosenEdge} />
    </>
  ) : null;

  const renderSessionRow = (session: AgentSessionSummary, index: number) => {
    const isActive = session.id === activeSessionId;
    const phase = session.runPhase;
    const status =
      phase === 'waiting_user'
        ? '等待确认'
        : phase === 'waiting_phone_seat'
          ? '等待手机空闲'
          : phase === 'running' || phase === 'stopping'
            ? '进行中'
            : phase === 'completed'
              ? '已完成'
              : '';
    const statusColor =
      phase === 'waiting_user' || phase === 'waiting_phone_seat'
        ? tv.colors.warning
        : phase === 'running' || phase === 'stopping'
          ? tv.colors.gold
          : phase === 'completed'
            ? tv.colors.success
            : isActive
              ? tv.colors.brand
              : tv.colors.borderStrong;
    const isRenaming = renamingSessionId === session.id;

    return (
      <View
        key={session.id}
        style={[styles.sessionRow, isActive ? styles.sessionRowActive : null]}
      >
        {hand && isActive ? chosenRow : null}
        {hand && !isActive && index > 0 && dialogueSessions[index - 1]?.id !== activeSessionId
          ? <InkLine seed={inkSeed(session.id)} color={hand.rule} style={styles.rowRule} /> : null}
        {isRenaming ? (
          <View style={styles.renameRow}>
            <TextInput
              style={styles.renameInput}
              value={renameTitle}
              onChangeText={onRenameTitleChange}
              placeholder="输入会话名称"
              placeholderTextColor={tv.colors.textFaint}
              maxLength={40}
              accessibilityLabel="会话新名称"
            />
            <OpticalCapsule
              height={32}
              kind="text-only"
              label="保存"
              fontSize={tv.type.xs}
              onPress={onCommitRename}
              feedback="button"
              style={styles.renameSavePill}
              textStyle={styles.renameSaveText}
            />
            <OpticalCapsule
              height={32}
              kind="text-only"
              label="取消"
              fontSize={tv.type.xs}
              onPress={onCancelRename}
              feedback="button"
              style={styles.renameCancelPill}
              textStyle={styles.inlineActionMuted}
            />
          </View>
        ) : (
          <View style={styles.sessionItemRow}>
            <Pressable
              onPress={() => {
                if (isActive) {
                  onClose();
                } else if (!sessionControlsLocked) {
                  onSelect(session.id);
                }
              }}
              onLongPress={() => openSessionMenu(session)}
              disabled={sessionControlsLocked}
              feedback="row"
              accessibilityRole="button"
              accessibilityLabel={`切换到会话 ${session.title}`}
              accessibilityHint="长按打开重命名与删除菜单"
              style={styles.sessionItemMain}
            >
              <View style={styles.sessionTitleRow}>
                <View style={[styles.sessionDot, { backgroundColor: statusColor }]} />
                <Text raw={!isDefaultTitle(session.title)}
                  style={[
                    styles.sessionTitle,
                    isActive ? styles.sessionTitleActive : null,
                  ]}
                  numberOfLines={1}
                >
                  {session.title}
                </Text>
              </View>
              <Text style={styles.sessionMeta} numberOfLines={1}>
                {status ? `${status} · ` : ''}
                {session.messageCount} 条 · {formatShortTime(session.updatedAt) || '新建'}
                {session.compactedCount ? ` · 已压缩 ${session.compactedCount} 条` : ''}
              </Text>
            </Pressable>
            <Pressable
              onPress={() => openSessionMenu(session)}
              disabled={sessionBusy && sessionControlsLocked}
              feedback="icon"
              hitSlop={4}
              accessibilityRole="button"
              accessibilityLabel={`会话操作 ${session.title}`}
              style={styles.moreActionBtn}
            >
              {more}
            </Pressable>
          </View>
        )}
      </View>
    );
  };

  const panelAnimatedStyle = reduceMotion
    ? { opacity: progress }
    : { transform: [{ translateX }] };

  const drawerInnerContent = (
    <>
        {hand ? <InkPanel radius={tv.radius.sheet} stroke={1.6} /> : null}
        {/* 1. 抽屉顶栏：左侧品牌头像 + 名称，右侧中性柔底圆形新建对话按钮 */}
        <View style={styles.drawerHeader}>
          <HandRing>
            <RureaLiveAvatar
              variant="compact"
              size={32}
              active={running}
              unconfigured={!configured}
              statusDotColor={footerStatus.color}
            />
          </HandRing>
          <View style={styles.drawerBrandCol}>
            {hand ? <InkMark seed={12} style={styles.brandMark} /> : null}
            <Text raw style={styles.drawerBrandName} numberOfLines={1}>
              {displayName}
            </Text>
          </View>
          <Pressable
            onPress={onCreate}
            disabled={sessionControlsLocked}
            feedback="icon"
            accessibilityRole="button"
            accessibilityLabel="新建对话"
            style={[styles.newChatHit, sessionControlsLocked ? styles.muted : null]}
          >
            <View style={styles.newChatCircle}>
              {hand ? <InkRound seed={13} stroke={1.3} slip={2.2} /> : null}
              {hand ? <LineIcon name="plus" size={18} color={hand.ink} /> : <Text style={styles.newChatPlus}>＋</Text>}
            </View>
          </Pressable>
        </View>

        <ChatSearch onHit={onChatHit} />
        {/* 2. 高频常用功能等宽圆角小卡区（图标在上、文字在下） */}
        <View style={styles.shortcutsRow}>
          {quickTools.map((tool, index) => (
            <Pressable
              key={tool.key}
              onPress={() => closeAnd(tool.run)}
              feedback="button"
              accessibilityRole="button"
              accessibilityLabel={tool.label}
              style={styles.shortcutCard}
            >
              {hand ? <InkBox seed={14 + index} radius={14} stroke={1.25} over={11} slip={2} /> : null}
              {hand ? <LineIcon name={tool.drawn} size={22} color={hand.ink} /> : <ShortcutGlyph kind={tool.key} size={22} color={tv.colors.text} />}
              <Text fit style={styles.shortcutLabel} numberOfLines={1}>
                {tool.title}
              </Text>
            </Pressable>
          ))}
        </View>

        {quickInbox ? (
          <View style={styles.quickInboxWrap}>
            <Pressable
              onPress={() => {
                if (quickInbox.id === activeSessionId) onClose();
                else if (!sessionControlsLocked) onSelect(quickInbox.id);
              }}
              disabled={sessionControlsLocked}
              feedback="row"
              accessibilityRole="button"
              accessibilityLabel="打开随手收集箱"
              accessibilityHint="查看已收集的要点与待办，可继续发消息"
              style={[
                styles.quickInboxRow,
                quickInbox.id === activeSessionId ? styles.quickInboxRowActive : null,
              ]}
            >
              {hand ? <InkBox seed={19} radius={14} stroke={1.25} slip={2} fill={quickInbox.id === activeSessionId ? hand.wash : hand.card} /> : null}
              <View style={styles.quickInboxIcon}>
                {hand ? <InkRound seed={20} stroke={0} slip={0} lifted={false} fill={hand.wash} /> : null}
                <LineIcon name="inbox" size={18} color={hand?.ink ?? tv.colors.textSecondary} />
              </View>
              <View style={styles.quickInboxText}>
                <Text
                  style={[
                    styles.quickInboxTitle,
                    quickInbox.id === activeSessionId ? styles.sessionTitleActive : null,
                  ]}
                >
                  随手收集箱
                </Text>
                <Text style={styles.quickInboxMeta} numberOfLines={1}>
                  {quickInbox.messageCount} 条收集 · 点开继续聊
                </Text>
              </View>
              {next ?? <Text style={styles.quickInboxChevron}>›</Text>}
            </Pressable>
          </View>
        ) : null}

        {/* 3. 中间主体：紧凑「伙伴」区 + 清爽单区「对话」列表 */}
        <ScrollView
            ref={sessionScroll}
            removeClippedSubviews={Platform.OS === 'android'}
            onContentSizeChange={() => {
              if (!restoreScroll.current) return;
              restoreScroll.current = false;
              if (lastScroll.current.session === activeSessionId && lastScroll.current.y > 0) {
                sessionScroll.current?.scrollTo({y: lastScroll.current.y, animated: false});
              }
            }}
            onScroll={event => { lastScroll.current = {session: activeSessionId, y: event.nativeEvent.contentOffset.y}; }}
            scrollEventThrottle={64}
          style={styles.sessionList}
          contentContainerStyle={styles.sessionListContent}
          keyboardShouldPersistTaps="handled"
          showsVerticalScrollIndicator={false}
        >
          <View style={[styles.buddySection, buddySessions.length === 0 ? styles.buddySectionEmpty : null]}>
            <View style={styles.sectionHead}>
              <Text style={styles.sectionTitle}>伙伴</Text>
              <OpticalCapsule
                height={30}
                kind="leading-icon"
                leadingGlyph="＋"
                leading={hand ? <LineIcon name="plus" size={13} color={hand.brand} /> : undefined}
                backdrop={hand ? <InkBox seed={22} radius={15} stroke={1.15} over={8} slip={0} lifted={false} fill={hand.wash} /> : undefined}
                label="新建"
                fontSize={tv.type.xs}
                accessibilityRole="button"
                accessibilityLabel="新建伙伴"
                disabled={sessionControlsLocked}
                onPress={() => closeAnd(() => onBuddy())}
                hitSlop={6}
                style={[styles.sectionActionPill, sessionControlsLocked ? styles.muted : null]}
                textStyle={styles.inlineActionPrimary}
                glyphStyle={styles.inlineActionPrimary}
              />
            </View>
            {buddySessions.length > 0 ? (
              <View style={styles.sessionGroup}>
                {buddySessions.map(item => {
                  const jobInfo = buddyActiveJobsMap.get(item.id);
                  const isBuddyActive = item.id === activeSessionId;
                  return (
                    <View key={item.id} style={[styles.sessionRow, isBuddyActive ? styles.sessionRowActive : null]}>
                      {hand && isBuddyActive ? chosenRow : null}
                      <View style={styles.sessionItemRow}>
                        <Pressable
                          accessibilityRole="button"
                          accessibilityLabel={'进入伙伴 ' + item.title}
                          onPress={() => onSelect(item.id)}
                          feedback="row"
                          style={[styles.sessionItemMain, styles.buddyRowMain]}
                        >
                          <HandRing><BuddyAvatar value={item.avatar} size={34} /></HandRing>
                          <View style={styles.buddyRowText}>
                            <Text raw
                              style={[styles.stackedRowTitle, isBuddyActive ? styles.sessionTitleActive : null]}
                              numberOfLines={1}
                            >
                              {item.title}
                            </Text>
                            <Text style={styles.stackedRowMeta} numberOfLines={1}>
                              {jobInfo?.waitingUser
                                ? '等待你确认'
                                : jobInfo?.count
                                  ? jobInfo.count + ' 项后台任务'
                                  : item.lastBeat
                                    ? '最近有搭话'
                                    : '长期对话'}
                            </Text>
                          </View>
                        </Pressable>
                        <Pressable
                          accessibilityRole="button"
                          accessibilityLabel={'编辑伙伴 ' + item.title}
                          onPress={() => closeAnd(() => onBuddy(item))}
                          style={styles.moreActionBtn}
                        >
                          {more}
                        </Pressable>
                      </View>
                    </View>
                  );
                })}
              </View>
            ) : null}
          </View>

          <View style={styles.sessionSection}>
            {hand && buddySessions.length > 0 ? <InkLine seed={23} color={hand.rule} style={styles.sectionRule} /> : null}
            <View style={styles.sectionHead}>
              <View style={styles.sectionHeadLeft}>
                <Text style={styles.sectionTitle}>对话</Text>
                {dialogueSessions.length > 0 ? (
                  <Text style={styles.sectionCount}>{dialogueSessions.length}</Text>
                ) : null}
              </View>
              {backgroundConnected && onOpenBackgroundScreens ? (
                <OpticalCapsule
                  height={30}
                  kind="both"
                  leadingSlot="dot"
                  leadingSize={6}
                  leading={<View style={[styles.screensLinkDot, { backgroundColor: tv.colors.success }]} />}
                  trailingGlyph="›"
                  trailing={hand ? <LineIcon name="forward" size={12} color={hand.brand} /> : undefined}
                  backdrop={hand ? <InkBox seed={24} radius={15} stroke={1.15} over={8} slip={0} lifted={false} fill={hand.wash} /> : undefined}
                  label="后台屏"
                  fontSize={tv.type.xs}
                  onPress={() => closeAnd(onOpenBackgroundScreens)}
                  feedback="button"
                  hitSlop={6}
                  accessibilityRole="button"
                  accessibilityLabel="打开后台屏"
                  style={styles.screensLinkBtn}
                  textStyle={styles.screensLinkText}
                  glyphStyle={styles.screensLinkText}
                />
              ) : null}
            </View>
            <View style={styles.sessionGroup}>
              <RemovableRows gap={SESSION_GAP}>{dialogueSessions.map(renderSessionRow)}</RemovableRows>
              {runningSessions.length === 0 && backgroundConnected && onOpenBackgroundScreens ? (
                <Pressable
                  onPress={() => closeAnd(onOpenBackgroundScreens)}
                  feedback="row"
                  accessibilityRole="button"
                  accessibilityLabel="查看已连接的后台屏"
                  style={styles.liveScreenBanner}
                >
                  {hand ? <InkBox seed={25} radius={14} stroke={1.15} slip={0} lifted={false} fill={hand.wash} /> : null}
                  <View style={[styles.sessionDot, { backgroundColor: tv.colors.success }]} />
                  <View style={styles.liveScreenBannerText}>
                    <Text style={styles.stackedRowTitle} numberOfLines={1}>
                      后台副屏运行中
                    </Text>
                    <Text style={styles.stackedRowMeta} numberOfLines={1}>
                      点击查看实时画面与全屏缩放
                    </Text>
                  </View>
                  {next ?? <Text style={styles.liveScreenChevron}>›</Text>}
                </Pressable>
              ) : null}
            </View>
          </View>
          {hand ? <HandPetals /> : null}
        </ScrollView>

        {/* 4. 抽屉底栏：左侧圆底齿轮「设置」入口，右侧光学状态胶囊 */}
        <View style={[styles.footerWrap, { paddingBottom: Math.max(insets.bottom, 10) }]}>
          {hand ? <InkLine seed={26} stroke={1.1} color={hand.edge} style={styles.footerRule} /> : null}
          <Pressable
            onPress={() => closeAnd(onOpenSettings)}
            feedback="row"
            accessibilityRole="button"
            accessibilityLabel="打开设置"
            style={styles.settingsEntry}
          >
            <View style={styles.settingsCircle}>
              {hand ? <InkRound seed={27} stroke={1.15} slip={1.4} lifted={false} fill={hand.wash} /> : null}
              <LineIcon name="sliders" size={18} color={hand?.ink ?? tv.colors.text} />
            </View>
            <Text style={styles.settingsLabel}>设置</Text>
          </Pressable>

          <OpticalCapsule
            height={32}
            kind="leading-icon"
            leadingSlot="dot"
            leadingSize={6}
            leading={<View style={[styles.statusDot, { backgroundColor: footerStatus.color }]} />}
            backdrop={hand ? <InkBox seed={28} radius={16} stroke={1.15} over={8} slip={0} lifted={false} fill={hand.wash} /> : undefined}
            label={footerStatus.label}
            fontSize={tv.type.xs}
            accessibilityLabel={`当前状态 ${footerStatus.label}`}
            style={styles.statusPill}
            textStyle={[styles.statusText, { color: footerStatus.textColor }]}
          />
        </View>
    </>
  );

  // 从侧边栏弹出来的菜单保持原样。
  const sessionMenuModal = (
      <HandScope value={null}>
      <MotionModal
        visible={Boolean(menuSession)}
        sheet
        transparent
        animationType="fade"
        statusBarTranslucent
        onRequestClose={() => setMenuSession(null)}
      >
        <View style={styles.menuBackdrop}>
          <SheetScrim color={tv.colors.scrim} />
          <Pressable
            feedback="none"
            accessible={false}
            style={StyleSheet.absoluteFill}
            onPress={() => setMenuSession(null)}
          />
          {menuSession ? (
            <SheetPanel style={[styles.menuSheet, { paddingBottom: Math.max(insets.bottom, 16) + 8 }]}>
              <View style={styles.menuHandle} />
              <Text raw={!isDefaultTitle(menuSession.title)} style={styles.menuTitle} numberOfLines={1}>
                {menuSession.title}
              </Text>
              <Text style={styles.menuMeta} numberOfLines={1}>
                {menuSession.messageCount} 条消息 · {formatShortTime(menuSession.updatedAt) || '新建'}
              </Text>
              <View style={styles.menuActionList}>
                <Pressable
                  onPress={() => {
                    const target = menuSession;
                    setMenuSession(null);
                    onBeginRename(target);
                  }}
                  disabled={sessionBusy || downgradeBlocked}
                  feedback="row"
                  accessibilityRole="button"
                  accessibilityLabel={`重命名会话 ${menuSession.title}`}
                  style={[styles.menuActionRow, sessionBusy || downgradeBlocked ? styles.muted : null]}
                >
                  <Text style={styles.menuActionPrimary}>重命名</Text>
                </Pressable>
                <Pressable
                  onPress={() => {
                    const target = menuSession;
                    setMenuSession(null);
                    onDelete(target);
                  }}
                  disabled={isSessionDeleteLocked(menuSession)}
                  feedback="row"
                  accessibilityRole="button"
                  accessibilityLabel={`删除会话 ${menuSession.title}`}
                  style={[styles.menuActionRow, isSessionDeleteLocked(menuSession) ? styles.muted : null]}
                >
                  <Text style={styles.menuActionDanger}>删除会话</Text>
                </Pressable>
                <Pressable
                  onPress={() => setMenuSession(null)}
                  feedback="row"
                  accessibilityRole="button"
                  accessibilityLabel="取消操作"
                  style={styles.menuCancelRow}
                >
                  <Text style={styles.menuCancelText}>取消</Text>
                </Pressable>
              </View>
            </SheetPanel>
          ) : null}
        </View>
      </MotionModal>
      </HandScope>
  );

  if (!interactive) {
    return (
      <View
        style={[styles.overlay, styles.overlayIdle]}
        pointerEvents="none"
        importantForAccessibility="no-hide-descendants"
        accessibilityElementsHidden
      />
    );
  }

  if (UI_THREAD_SIDEBAR && uiProgress) {
    return (
      <HandScope value={hand}>
        <UiThreadSidebarSurface
          uiProgress={uiProgress}
          drawerWidth={drawerWidth}
          reduceMotion={reduceMotion}
          scrimColor={tv.colors.scrim}
          closeGesture={closeGesture}
          overlayStyle={styles.overlay}
          panelBaseStyle={[styles.panel, { width: drawerWidth, paddingTop: insets.top + 10 }]}
          open={open}
          onClose={onClose}
        >
          {drawerInnerContent}
        </UiThreadSidebarSurface>
        {sessionMenuModal}
      </HandScope>
    );
  }

  return (
    <HandScope value={hand}>
    <View
      style={styles.overlay}
      pointerEvents="auto"
      importantForAccessibility="auto"
      accessibilityElementsHidden={false}
      {...closePanHandlers}
    >
      {/* 右侧半透明遮罩：透明度 1:1 联动抽屉位移 */}
      <Animated.View
        pointerEvents="none"
        accessible={false}
        style={[
          StyleSheet.absoluteFillObject,
          { backgroundColor: tv.colors.scrim, opacity: progress },
        ]}
      />
      <Pressable
        feedback="none"
        style={StyleSheet.absoluteFill}
        onPress={onClose}
        accessibilityRole="button"
        accessibilityLabel="关闭侧边栏"
        accessible={open}
      />

      {/* 左侧边二级抽屉主体 */}
      <Animated.View
        style={[
          styles.panel,
          { width: drawerWidth, paddingTop: insets.top + 10 },
          panelAnimatedStyle,
        ]}
        accessibilityViewIsModal={open}
      >
        {drawerInnerContent}
      </Animated.View>

      {/* 会话行主题化操作菜单（宣纸 / 暗夜双品牌一致，遵守 Reduce Motion） */}
      {sessionMenuModal}
    </View>
    </HandScope>
  );
};

export const AgentSidebarDrawer =
  typeof React.memo === 'function' ? React.memo(AgentSidebarDrawerInner) : AgentSidebarDrawerInner;

type DrawerStyles = ReturnType<typeof makeStyles>;

/** 手绘风格：底色和边框清空（由 Ink 画），名字和小标题换成手写字；行与行之间改用细线分开。 */
function handDrawerStyles(base: DrawerStyles, hand: HandLook): DrawerStyles {
  const bare = { backgroundColor: HAND_CLEAR, borderWidth: 0 } as const;
  const drawn = {
    panel: { ...base.panel, ...bare, borderRightWidth: 0, overflow: 'visible' },
    drawerBrandCol: { ...base.drawerBrandCol, flex: 0, flexShrink: 1, marginRight: 'auto' },
    drawerBrandName: { ...base.drawerBrandName, ...handFace, color: hand.ink, fontSize: 21, paddingRight: 10 },
    newChatCircle: { ...base.newChatCircle, ...bare },
    shortcutCard: { ...base.shortcutCard, ...bare, paddingHorizontal: 6 },
    quickInboxWrap: { ...base.quickInboxWrap, paddingBottom: 10 },
    quickInboxRow: { ...base.quickInboxRow, ...bare, overflow: 'visible' },
    quickInboxRowActive: {},
    quickInboxIcon: { ...base.quickInboxIcon, ...bare },
    sectionTitle: { ...base.sectionTitle, ...handFace, color: hand.soft, fontSize: 15.5 },
    sectionActionPill: bare,
    screensLinkBtn: bare,
    statusPill: bare,
    liveScreenBanner: { ...base.liveScreenBanner, ...bare, overflow: 'visible' },
    sessionListContent: { ...base.sessionListContent, flexGrow: 1 },
    sessionRow: { ...base.sessionRow, ...bare, overflow: 'visible' },
    sessionRowActive: {},
    // 行自己不再裁切，按下时的底色由这里收圆角。
    sessionItemMain: { ...base.sessionItemMain, borderRadius: 14 },
    footerWrap: { ...base.footerWrap, ...bare, borderTopWidth: 0 },
    settingsCircle: { ...base.settingsCircle, ...bare },
    settingsLabel: { ...base.settingsLabel, ...handFace, color: hand.ink, fontSize: 17 },
  };
  return { ...base, ...(drawn as unknown as Partial<DrawerStyles>) };
}

function makeStyles(tv: ReturnType<typeof useTheme>) {
  const C = tv.colors;
  const shadowColor = tv.isDark ? '#09070E' : '#2E243B';
  return StyleSheet.create({
    overlay: {
      ...StyleSheet.absoluteFillObject,
      zIndex: 40,
      flexDirection: 'row',
    },
    overlayIdle: {
      opacity: 0,
    },
    panel: {
      height: '100%',
      backgroundColor: C.bg,
      borderTopRightRadius: tv.radius.sheet,
      borderBottomRightRadius: tv.radius.sheet,
      borderRightWidth: StyleSheet.hairlineWidth,
      borderRightColor: C.border,
      shadowColor,
      shadowOpacity: tv.isDark ? 0.45 : 0.16,
      shadowRadius: 22,
      shadowOffset: { width: 4, height: 0 },
      overflow: 'hidden',
    },
    drawerHeader: {
      flexDirection: 'row',
      alignItems: 'center',
      paddingLeft: 18,
      paddingRight: 10,
      paddingTop: 6,
      paddingBottom: 10,
      gap: 11,
    },
    drawerBrandCol: {
      flex: 1,
      minWidth: 0,
      justifyContent: 'center',
    },
    drawerBrandName: {
      color: C.text,
      ...typography.heading,
      textAlignVertical: 'center',
    },
    newChatHit: {
      width: 44,
      height: 44,
      borderRadius: 22,
      alignItems: 'center',
      justifyContent: 'center',
    },
    newChatCircle: {
      width: 38,
      height: 38,
      borderRadius: 19,
      backgroundColor: C.fillControl,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
      alignItems: 'center',
      justifyContent: 'center',
    },
    newChatPlus: {
      color: C.text,
      fontSize: 18,
      fontWeight: '500',
      includeFontPadding: false,
      textAlignVertical: 'center',
      transform: [{ translateY: computeGlyphOpticalOffset('＋').translateY }],
    },
    shortcutsRow: {
      flexDirection: 'row',
      paddingHorizontal: 12,
      paddingTop: 4,
      paddingBottom: 8,
      gap: 8,
    },
    shortcutCard: {
      flex: 1,
      height: 70,
      borderRadius: 14,
      backgroundColor: C.fillControl,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
      paddingHorizontal: 3,
      paddingVertical: 10,
      justifyContent: 'center',
      gap: 7,
      alignItems: 'center',
    },
    shortcutIcon: {
      color: C.text,
      fontSize: 19,
      fontWeight: '500',
      includeFontPadding: false,
    },
    shortcutLabel: {
      color: C.text,
      fontSize: tv.type.micro + 1,
      fontWeight: '600',
    },
    quickInboxWrap: {
      paddingHorizontal: 12,
      paddingBottom: 6,
    },
    quickInboxRow: {
      overflow: 'hidden',
      minHeight: 52,
      flexDirection: 'row',
      alignItems: 'center',
      gap: 10,
      paddingHorizontal: 12,
      paddingVertical: 7,
      borderRadius: tv.radius.md,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
      backgroundColor: C.bgRaised,
    },
    quickInboxRowActive: {
      backgroundColor: C.brandWash,
    },
    quickInboxIcon: {
      width: 28,
      height: 28,
      borderRadius: 9,
      backgroundColor: C.fillControl,
      alignItems: 'center',
      justifyContent: 'center',
    },
    quickInboxText: {
      flex: 1,
      minWidth: 0,
    },
    quickInboxTitle: {
      color: C.text,
      fontSize: tv.type.sm,
      fontWeight: '600',
    },
    quickInboxMeta: {
      color: C.textTertiary,
      fontSize: tv.type.micro,
      marginTop: 1,
    },
    quickInboxChevron: {
      color: C.textTertiary,
      fontSize: 18,
    },
    buddySection: {
      marginTop: 6,
      marginBottom: 6,
    },
    buddySectionEmpty: {
      marginBottom: 2,
    },
    sessionSection: {
      marginTop: 4,
    },
    sectionHead: {
      flexDirection: 'row',
      alignItems: 'center',
      justifyContent: 'space-between',
      paddingHorizontal: 8,
      paddingBottom: 5,
      minHeight: 32,
    },
    sectionHeadLeft: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: 6,
    },
    sectionTitle: {
      color: C.textTertiary,
      fontSize: tv.type.xs,
      fontWeight: '600',
      letterSpacing: 0.4,
    },
    sectionCount: {
      color: C.textTertiary,
      fontSize: tv.type.micro,
      fontVariant: ['tabular-nums'],
    },
    screensLinkBtn: {
      backgroundColor: C.brandWash,
    },
    screensLinkDot: {
      width: 6,
      height: 6,
      borderRadius: 3,
    },
    screensLinkText: {
      color: C.brand,
      fontWeight: '600',
    },
    liveScreenBanner: {
      overflow: 'hidden',
      flexDirection: 'row',
      alignItems: 'center',
      gap: 9,
      minHeight: 48,
      borderRadius: tv.radius.md,
      backgroundColor: C.bgRaised,
      paddingHorizontal: 12,
      paddingVertical: 8,
    },
    liveScreenBannerText: {
      flex: 1,
      minWidth: 0,
      justifyContent: 'center',
    },
    liveScreenChevron: {
      color: C.textTertiary,
      fontSize: 16,
      fontWeight: '500',
    },
    sessionList: {
      flex: 1,
    },
    sessionListContent: {
      paddingHorizontal: 12,
      paddingBottom: 14,
    },
    sessionGroup: {
      gap: SESSION_GAP,
    },
    sessionRow: {
      overflow: 'hidden',
      borderRadius: tv.radius.md,
      backgroundColor: C.bgRaised,
      paddingHorizontal: 10,
      paddingVertical: 5,
    },
    sessionRowActive: {
      backgroundColor: C.brandWash,
    },
    sessionItemRow: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: 2,
    },
    sessionItemMain: {
      flex: 1,
      minHeight: 54,
      justifyContent: 'center',
      marginLeft: -10,
      paddingLeft: 10,
      marginVertical: -5,
      paddingVertical: 5,
      paddingRight: 4,
    },
    sessionTitleRow: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: 7,
    },
    sessionDot: {
      width: 7,
      height: 7,
      borderRadius: 3.5,
      flexShrink: 0,
    },
    sessionTitle: {
      flex: 1,
      color: C.text,
      fontSize: tv.type.sm,
      fontWeight: '600',
    },
    sessionTitleActive: {
      color: C.brand,
    },
    sessionMeta: {
      color: C.textTertiary,
      fontSize: tv.type.micro,
      marginTop: 2,
      marginLeft: 14,
    },
    stackedRowTitle: {
      color: C.text,
      fontSize: tv.type.sm,
      fontWeight: '600',
    },
    stackedRowMeta: {
      color: C.textTertiary,
      fontSize: tv.type.micro,
      marginTop: 2,
    },
    sectionActionPill: {
      backgroundColor: C.fillControl,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
    },
    buddyRowMain: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: 10,
    },
    buddyRowText: {
      flex: 1,
      minWidth: 0,
      justifyContent: 'center',
    },
    moreActionBtn: {
      minHeight: 44,
      minWidth: 44,
      borderRadius: tv.radius.sm,
      alignItems: 'center',
      justifyContent: 'center',
      flexShrink: 0,
    },
    moreActionGlyph: {
      color: C.textTertiary,
      fontSize: 18,
      fontWeight: '700',
      includeFontPadding: false,
      textAlignVertical: 'center',
    },
    renameSavePill: {
      backgroundColor: C.brandWash,
    },
    renameSaveText: {
      color: C.brand,
      fontWeight: '600',
    },
    renameCancelPill: {
      backgroundColor: C.fillControl,
    },
    inlineActionPrimary: {
      color: C.brand,
      fontWeight: '600',
    },
    inlineActionMuted: {
      color: C.textTertiary,
      fontWeight: '500',
    },
    menuBackdrop: {
      flex: 1,
      justifyContent: 'flex-end',
    },
    menuSheet: {
      backgroundColor: C.surfaceElevated,
      borderTopLeftRadius: tv.radius.xl + 4,
      borderTopRightRadius: tv.radius.xl + 4,
      borderTopWidth: StyleSheet.hairlineWidth,
      borderColor: C.borderStrong,
      paddingHorizontal: tv.space.lg,
      paddingTop: tv.space.sm + 2,
      gap: 6,
      shadowColor,
      shadowOpacity: tv.isDark ? 0.4 : 0.16,
      shadowRadius: 18,
      shadowOffset: { width: 0, height: -4 },
    },
    menuHandle: {
      alignSelf: 'center',
      width: 36,
      height: 4,
      borderRadius: 2,
      backgroundColor: C.borderStrong,
      marginBottom: 6,
    },
    menuTitle: {
      color: C.text,
      fontSize: tv.type.base,
      fontWeight: '700',
    },
    menuMeta: {
      color: C.textTertiary,
      fontSize: tv.type.xs,
      marginBottom: 6,
    },
    menuActionList: {
      gap: 8,
    },
    menuActionRow: {
      overflow: 'hidden',
      minHeight: 48,
      borderRadius: tv.radius.md,
      backgroundColor: C.bgRaised,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
      paddingHorizontal: 16,
      justifyContent: 'center',
      alignItems: 'center',
    },
    menuActionPrimary: {
      ...capsuleTextStyle(tv.type.sm + 0.5),
      color: C.brand,
      fontWeight: '600',
    },
    menuActionDanger: {
      ...capsuleTextStyle(tv.type.sm + 0.5),
      color: C.danger,
      fontWeight: '600',
    },
    menuCancelRow: {
      minHeight: 46,
      borderRadius: tv.radius.md,
      backgroundColor: C.fillControl,
      paddingHorizontal: 16,
      justifyContent: 'center',
      alignItems: 'center',
      marginTop: 2,
    },
    menuCancelText: {
      ...capsuleTextStyle(tv.type.sm),
      color: C.textSecondary,
      fontWeight: '600',
    },
    renameRow: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: 4,
      paddingVertical: 2,
    },
    renameInput: {
      flex: 1,
      minHeight: 38,
      backgroundColor: C.surfaceElevated,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.borderStrong,
      borderRadius: tv.radius.xs,
      color: C.text,
      fontSize: tv.type.xs,
      paddingHorizontal: 8,
      paddingVertical: 6,
    },
    footerWrap: {
      borderTopWidth: StyleSheet.hairlineWidth,
      borderTopColor: C.border,
      backgroundColor: C.bg,
      flexDirection: 'row',
      alignItems: 'center',
      justifyContent: 'space-between',
      paddingHorizontal: 12,
      paddingTop: 8,
      gap: 8,
    },
    settingsEntry: {
      overflow: 'hidden',
      minHeight: 46,
      borderRadius: 14,
      flexDirection: 'row',
      alignItems: 'center',
      gap: 10,
      paddingHorizontal: 6,
      paddingRight: 12,
    },
    settingsCircle: {
      width: 32,
      height: 32,
      borderRadius: 16,
      backgroundColor: C.fillControl,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
      alignItems: 'center',
      justifyContent: 'center',
    },
    settingsLabel: {
      color: C.text,
      fontSize: tv.type.sm + 0.5,
      fontWeight: '600',
    },
    statusPill: {
      backgroundColor: C.fillControl,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
    },
    statusDot: {
      width: 6,
      height: 6,
      borderRadius: 3,
    },
    statusText: {
      fontWeight: '500',
    },
    muted: {
      opacity: 0.48,
    },
    // 只在手绘风格里用到的位置
    brandMark: { left: -4, right: 0, top: '50%', height: 13, marginTop: 2 },
    chosenEdge: { position: 'absolute', left: -3, top: 9, bottom: 9, width: 5, height: undefined },
    rowRule: { position: 'absolute', left: 6, right: 6, top: -SESSION_GAP / 2 - 2 },
    sectionRule: { marginHorizontal: 2, marginBottom: 6 },
    footerRule: { position: 'absolute', left: 8, right: 8, top: -2 },
  });
}
