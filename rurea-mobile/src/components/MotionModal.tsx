import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  Animated,
  Easing,
  Modal,
  PanResponder,
  Platform,
  ScrollView,
  StyleSheet,
  requireNativeComponent,
  type ColorValue,
  type LayoutChangeEvent,
  type ModalProps,
  type NativeScrollEvent,
  type NativeSyntheticEvent,
  type ScrollViewProps,
  type ViewProps,
} from 'react-native';
import {
  canStartSheetDrag,
  SHEET_DISMISS_RATIO,
  SHEET_DISMISS_VELOCITY,
  SHEET_DRAG_START_DY,
  sheetDragOffset,
  sheetExitDuration,
  sheetScrimOpacity,
  shouldDismissSheet,
} from '../core/gesturePhysics';
import { haptic } from '../design/haptics';
import { continuity, MOTION, useMotionPreference } from '../design/motion';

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
      typeof mod?.withTiming === 'function' &&
      typeof mod?.withSpring === 'function' &&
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
    return typeof mod?.Gesture?.Pan === 'function' &&
      Boolean(mod?.GestureDetector) &&
      Boolean(mod?.GestureHandlerRootView)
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
const UI_THREAD_MODAL = Boolean(REANIMATED && RNGH);

const uiCancelAnimation = REANIMATED?.cancelAnimation;
const uiWithTiming = REANIMATED?.withTiming;
const uiWithSpring = REANIMATED?.withSpring;
const uiScheduleOnRN = WORKLETS?.scheduleOnRN;
const uiRunOnJS = REANIMATED?.runOnJS;
const ReanimatedView: any = REANIMATED?.default?.View ?? null;
const ReanimatedScrollView: any = REANIMATED?.default?.ScrollView ?? null;
const GestureDetectorComp: any = RNGH?.GestureDetector ?? null;
const GestureHandlerRootViewComp: any = RNGH?.GestureHandlerRootView ?? null;

type MotionModalProps = ModalProps & { sheet?: boolean; onAfterClose?: () => void };

interface SheetDragState {
  dragY: Animated.Value;
  scrimFactor: Animated.Value;
  uiProgress?: UiScalar;
  uiDragY?: UiScalar;
  uiScrimFactor?: UiScalar;
  requestClose: () => void;
}

interface NestedScrollOffsetRef {
  current: number | null;
  uiValue?: UiScalar;
}

const SheetProgress = React.createContext<Animated.Value | null>(null);
const SheetDragContext = React.createContext<SheetDragState | null>(null);
const NestedScrollOffset = React.createContext<NestedScrollOffsetRef | null>(null);

function usePanelStyle(dialog = false) {
  const progress = React.useContext(SheetProgress);
  const drag = React.useContext(SheetDragContext);
  const reduced = useMotionPreference();
  if (!progress) return undefined;
  if (reduced) {
    const opacity =
      !dialog && drag && typeof Animated.multiply === 'function'
        ? Animated.multiply(progress, drag.scrimFactor)
        : progress;
    return { opacity, transform: [] };
  }
  if (dialog) {
    return {
      opacity: progress,
      transform: [{ scale: progress.interpolate({ inputRange: [0, 1], outputRange: [0.95, 1] }) }],
    };
  }
  const enterY = progress.interpolate({ inputRange: [0, 1], outputRange: [28, 0] });
  const translateY =
    drag && typeof Animated.add === 'function' ? Animated.add(enterY, drag.dragY) : enterY;
  return {
    opacity: progress,
    transform: [
      { translateY },
      { scale: progress.interpolate({ inputRange: [0, 1], outputRange: [0.97, 1] }) },
    ],
  };
}

function useSheetDragGesture(scrollOffsetRef: NestedScrollOffsetRef, captureTopZone = false) {
  const drag = React.useContext(SheetDragContext);
  const reduced = useMotionPreference();
  const sheetHeightRef = useRef(360);
  const panelTopRef = useRef(0);
  const panelWidthRef = useRef(0);
  const dragRef = useRef(drag);
  dragRef.current = drag;
  const reducedRef = useRef(reduced);
  reducedRef.current = reduced;
  const activeRef = useRef(false);
  const handleStartRef = useRef(false);
  const lastDyRef = useRef(0);
  const runningRef = useRef<Animated.CompositeAnimation | null>(null);

  useEffect(
    () => () => {
      runningRef.current?.stop();
    },
    [],
  );

  const pan = useMemo(() => {
    if (UI_THREAD_MODAL || !PanResponder?.create) return null;
    return PanResponder.create({
      onStartShouldSetPanResponder: (event?: { nativeEvent: { locationY: number; pageX?: number } }) => {
        if (!dragRef.current) return false;
        const locationY = event?.nativeEvent.locationY ?? 999;
        const pageX = event?.nativeEvent.pageX ?? 0;
        const handleStart = captureTopZone && locationY <= 64 &&
          (panelWidthRef.current <= 0 || pageX <= panelWidthRef.current - 56);
        handleStartRef.current = handleStart;
        return handleStart || scrollOffsetRef.current === null;
      },
      onStartShouldSetPanResponderCapture: () => false,
      onMoveShouldSetPanResponderCapture: (evt, g) => {
        if (!dragRef.current) return false;
        if (handleStartRef.current) return canStartSheetDrag(g.dx, g.dy, 0);
        const offset = scrollOffsetRef.current ?? 0;
        if (captureTopZone) {
          const startY = evt.nativeEvent.pageY - g.dy;
          const inHandleZone =
            panelTopRef.current > 0
              ? startY <= panelTopRef.current + 64
              : (evt.nativeEvent.locationY ?? 999) <= 64;
          if (inHandleZone && Math.abs(g.dy) >= SHEET_DRAG_START_DY && Math.abs(g.dy) > Math.abs(g.dx) * 1.25) {
            handleStartRef.current = true;
            activeRef.current = true;
            return true;
          }
        }
        if (offset > 0) return false;
        return canStartSheetDrag(g.dx, g.dy, offset);
      },
      onMoveShouldSetPanResponder: (_evt, g) => {
        if (!dragRef.current) return false;
        if (handleStartRef.current) return canStartSheetDrag(g.dx, g.dy, 0);
        const offset = scrollOffsetRef.current ?? 0;
        if (scrollOffsetRef.current === null && g.dy < -SHEET_DRAG_START_DY && Math.abs(g.dy) > Math.abs(g.dx) * 1.25) {
          return true;
        }
        return canStartSheetDrag(g.dx, g.dy, offset);
      },
      onPanResponderTerminationRequest: () => false,
      onPanResponderGrant: () => {
        runningRef.current?.stop();
        if (!handleStartRef.current) activeRef.current = true;
        lastDyRef.current = 0;
      },
      onPanResponderMove: (_evt, g) => {
        const currentDrag = dragRef.current;
        if (!currentDrag) return;
        if (handleStartRef.current) {
          if (!canStartSheetDrag(g.dx, g.dy, 0)) return;
          activeRef.current = true;
        }
        if (!activeRef.current) return;
        const offset = sheetDragOffset(g.dy, sheetHeightRef.current);
        lastDyRef.current = offset;
        if (!reducedRef.current) {
          currentDrag.dragY.setValue(offset);
        }
        currentDrag.scrimFactor.setValue(sheetScrimOpacity(offset, sheetHeightRef.current));
      },
      onPanResponderRelease: (_evt, g) => {
        const currentDrag = dragRef.current;
        if (!currentDrag) return;
        if (!activeRef.current) {
          handleStartRef.current = false;
          return;
        }
        activeRef.current = false;
        const handleStart = handleStartRef.current;
        handleStartRef.current = false;
        if (handleStart && !canStartSheetDrag(g.dx, g.dy, 0)) {
          currentDrag.dragY.setValue(0);
          currentDrag.scrimFactor.setValue(1);
          return;
        }
        const height = sheetHeightRef.current;
        if (shouldDismissSheet(lastDyRef.current, g.vy, height)) {
          haptic('tick');
          if (reducedRef.current) {
            currentDrag.scrimFactor.setValue(0);
            currentDrag.requestClose();
            return;
          }
          const exit = {
            duration: sheetExitDuration(height + 48 - lastDyRef.current, g.vy),
            easing: Easing.out(Easing.quad),
            useNativeDriver: true,
          };
          const anim = Animated.parallel([
            Animated.timing(currentDrag.dragY, { toValue: height + 48, ...exit }),
            Animated.timing(currentDrag.scrimFactor, { toValue: 0, ...exit }),
          ]);
          runningRef.current = anim;
          anim.start(({ finished }) => {
            if (finished) currentDrag.requestClose();
          });
          return;
        }

        if (Math.abs(lastDyRef.current) < 0.5) {
          currentDrag.dragY.setValue(0);
          currentDrag.scrimFactor.setValue(1);
          return;
        }
        if (reducedRef.current) {
          currentDrag.dragY.setValue(0);
          currentDrag.scrimFactor.setValue(1);
          return;
        }
        const snap = Animated.parallel([
          Animated.spring(currentDrag.dragY, {
            toValue: 0,
            stiffness: 360,
            damping: 34,
            mass: 0.85,
            overshootClamping: true,
            useNativeDriver: true,
          }),
          Animated.timing(currentDrag.scrimFactor, {
            toValue: 1,
            duration: 160,
            easing: continuity,
            useNativeDriver: true,
          }),
        ]);
        runningRef.current = snap;
        snap.start();
      },
      onPanResponderTerminate: () => {
        const currentDrag = dragRef.current;
        if (!activeRef.current || !currentDrag) return;
        activeRef.current = false;
        handleStartRef.current = false;
        if (Math.abs(lastDyRef.current) < 0.5) {
          currentDrag.dragY.setValue(0);
          currentDrag.scrimFactor.setValue(1);
          return;
        }
        if (reducedRef.current) {
          currentDrag.dragY.setValue(0);
          currentDrag.scrimFactor.setValue(1);
          return;
        }
        const snap = Animated.parallel([
          Animated.spring(currentDrag.dragY, {
            toValue: 0,
            stiffness: 360,
            damping: 34,
            mass: 0.85,
            overshootClamping: true,
            useNativeDriver: true,
          }),
          Animated.timing(currentDrag.scrimFactor, {
            toValue: 1,
            duration: 160,
            easing: continuity,
            useNativeDriver: true,
          }),
        ]);
        runningRef.current = snap;
        snap.start();
      },
    });
  }, [captureTopZone, scrollOffsetRef]);

  const onMeasureLayout = (event: LayoutChangeEvent) => {
    const { height, y, width } = event.nativeEvent.layout;
    if (height > 0) sheetHeightRef.current = height;
    if (width > 0) panelWidthRef.current = width;
    if (y >= 0) panelTopRef.current = y;
  };

  return { panHandlers: pan?.panHandlers, onMeasureLayout };
}

function UiThreadSheetPanel({
  style,
  onLayout,
  children,
  drag,
  reduced,
  ...props
}: ViewProps & { drag: SheetDragState; reduced: boolean }) {
  const uiScrollY = REANIMATED!.useSharedValue(-1);
  const sheetHeight = REANIMATED!.useSharedValue(360);
  const panelWidth = REANIMATED!.useSharedValue(0);
  const reducedFlag = REANIMATED!.useSharedValue(reduced ? 1 : 0);
  const touchStartX = REANIMATED!.useSharedValue(0);
  const touchStartY = REANIMATED!.useSharedValue(0);
  const inHandle = REANIMATED!.useSharedValue(0);
  reducedFlag.value = reduced ? 1 : 0;

  const scrollOffset = useMemo<NestedScrollOffsetRef>(
    () => ({ current: null, uiValue: uiScrollY }),
    [uiScrollY],
  );

  const triggerDismissHaptic = useMemo(() => () => haptic('tick'), []);
  const triggerRequestClose = useMemo(() => () => drag.requestClose(), [drag]);

  const uiProgress = drag.uiProgress!;
  const uiDragY = drag.uiDragY!;
  const uiScrimFactor = drag.uiScrimFactor!;

  const panGesture = useMemo(() => {
    const cancelAnim = uiCancelAnimation;
    const withTiming = uiWithTiming!;
    const withSpring = uiWithSpring!;
    const schedule = uiScheduleOnRN;
    const runOnJS = uiRunOnJS;
    const startDy = SHEET_DRAG_START_DY;
    const dismissVel = SHEET_DISMISS_VELOCITY;
    const dismissRatio = SHEET_DISMISS_RATIO;
    const exitDuration = sheetExitDuration;
    const exitEasing = REANIMATED!.Easing.out(REANIMATED!.Easing.quad);
    const activeState = RNGH!.State.ACTIVE;

    return RNGH!.Gesture.Pan()
      .manualActivation(true)
      .onTouchesDown((e, manager) => {
        'worklet';
        // 激活后触摸回调仍会触发；起手判定只在激活前有效，否则拖动中手指一偏就会被掐断。
        if (e.state === activeState) return;
        if (e.numberOfTouches !== 1) {
          manager.fail();
          return;
        }
        const t = e.allTouches[0];
        if (!t) {
          manager.fail();
          return;
        }
        touchStartX.value = t.absoluteX;
        touchStartY.value = t.absoluteY;
        const closeGuard = panelWidth.value <= 0 || t.x <= panelWidth.value - 56;
        inHandle.value = t.y <= 64 && closeGuard ? 1 : 0;
      })
      .onTouchesMove((e, manager) => {
        'worklet';
        if (e.state === activeState) return;
        const t = e.allTouches[0];
        if (!t) return;
        const dx = t.absoluteX - touchStartX.value;
        const dy = t.absoluteY - touchStartY.value;
        if (Math.abs(dx) > Math.abs(dy) * 1.1 && Math.abs(dx) > 8) {
          manager.fail();
          return;
        }
        if (inHandle.value) {
          if (Math.abs(dy) >= startDy && Math.abs(dy) > Math.abs(dx) * 1.25) {
            manager.activate();
          }
          return;
        }
        const scrollY = uiScrollY.value;
        if (scrollY > 1) {
          manager.fail();
          return;
        }
        if (dy >= startDy && dy > Math.abs(dx) * 1.25) {
          manager.activate();
        } else if (scrollY >= 0 && dy < -startDy && Math.abs(dy) > Math.abs(dx) * 1.25) {
          manager.fail();
        } else if (scrollY < 0 && dy < -startDy && Math.abs(dy) > Math.abs(dx) * 1.25) {
          manager.activate();
        }
      })
      .onStart(() => {
        'worklet';
        if (cancelAnim) {
          cancelAnim(uiDragY as never);
          cancelAnim(uiScrimFactor as never);
        }
      })
      .onUpdate((e) => {
        'worklet';
        const h = sheetHeight.value > 0 ? sheetHeight.value : 360;
        const dy = e.translationY;
        let offset = dy;
        if (dy < 0) {
          const limit = h * 0.24 > 68 ? h * 0.24 : 68;
          const abs = -dy;
          offset = -((1 - 1 / ((abs * 0.36) / limit + 1)) * limit);
        }
        if (!reducedFlag.value) {
          uiDragY.value = offset;
        }
        const span = h > 240 ? h : 240;
        const scrim = offset <= 0 ? 1 : Math.max(0, Math.min(1, 1 - offset / span));
        uiScrimFactor.value = scrim;
      })
      .onEnd((e, success) => {
        'worklet';
        const h = sheetHeight.value > 0 ? sheetHeight.value : 360;
        // 减弱动效时面板不位移（uiDragY 恒为 0），关闭判定必须看手指位移。
        const dy = e.translationY;
        const vy = e.velocityY / 1000;
        const threshold = Math.max(72, Math.min(160, h * dismissRatio));
        // 被系统取消（success=false）的拖动只回弹，绝不关闭。
        const shouldClose = success && dy > 0 && ((vy >= dismissVel && dy > 18) || dy >= threshold);
        if (shouldClose) {
          if (schedule) schedule(triggerDismissHaptic);
          else if (runOnJS) runOnJS(triggerDismissHaptic)();
          if (reducedFlag.value) {
            uiScrimFactor.value = 0;
            if (schedule) schedule(triggerRequestClose);
            else if (runOnJS) runOnJS(triggerRequestClose)();
            return;
          }
          const target = h + 48;
          const exit = { duration: exitDuration(target - dy, vy), easing: exitEasing };
          uiScrimFactor.value = withTiming(0, exit) as unknown as number;
          uiDragY.value = withTiming(
            target,
            exit,
            (finished?: boolean) => {
              'worklet';
              if (finished) {
                if (schedule) schedule(triggerRequestClose);
                else if (runOnJS) runOnJS(triggerRequestClose)();
              }
            },
          ) as unknown as number;
          return;
        }
        if (reducedFlag.value || Math.abs(uiDragY.value) < 0.5) {
          uiDragY.value = 0;
          uiScrimFactor.value = 1;
          return;
        }
        uiDragY.value = withSpring(0, {
          stiffness: 360,
          damping: 34,
          mass: 0.85,
          overshootClamping: true,
        }) as unknown as number;
        uiScrimFactor.value = withTiming(1, { duration: 160 }) as unknown as number;
      });
  }, [
    inHandle,
    panelWidth,
    reducedFlag,
    sheetHeight,
    touchStartX,
    touchStartY,
    triggerDismissHaptic,
    triggerRequestClose,
    uiDragY,
    uiScrimFactor,
    uiScrollY,
  ]);

  const panelAnimatedStyle = REANIMATED!.useAnimatedStyle(() => {
    'worklet';
    const p = uiProgress.value;
    if (reducedFlag.value) {
      return { opacity: p * uiScrimFactor.value, transform: [] };
    }
    const enterY = (1 - p) * 28;
    const scale = 0.97 + p * 0.03;
    return {
      opacity: p,
      transform: [{ translateY: enterY + uiDragY.value }, { scale }],
    };
  }, [reducedFlag, uiDragY, uiProgress, uiScrimFactor]);

  return (
    <GestureDetectorComp gesture={panGesture}>
      <ReanimatedView
        {...props}
        onLayout={(event: LayoutChangeEvent) => {
          const { height, width } = event.nativeEvent.layout;
          if (height > 0) sheetHeight.value = height;
          if (width > 0) panelWidth.value = width;
          onLayout?.(event);
        }}
        style={[style, panelAnimatedStyle]}
      >
        <NestedScrollOffset.Provider value={scrollOffset}>{children}</NestedScrollOffset.Provider>
      </ReanimatedView>
    </GestureDetectorComp>
  );
}

export function SheetPanel({ style, onLayout, children, ...props }: ViewProps) {
  const drag = React.useContext(SheetDragContext);
  const reduced = useMotionPreference();
  const panelStyle = usePanelStyle();
  const scrollOffset = useRef<number | null>(null);
  const { panHandlers, onMeasureLayout } = useSheetDragGesture(scrollOffset, true);
  if (UI_THREAD_MODAL && drag?.uiProgress && drag.uiDragY && drag.uiScrimFactor) {
    return (
      <UiThreadSheetPanel style={style} onLayout={onLayout} drag={drag} reduced={reduced} {...props}>
        {children}
      </UiThreadSheetPanel>
    );
  }
  return (
    <Animated.View
      {...props}
      {...panHandlers}
      onLayout={(event) => {
        onMeasureLayout(event);
        onLayout?.(event);
      }}
      style={[style, panelStyle]}
    >
      <NestedScrollOffset.Provider value={scrollOffset}>{children}</NestedScrollOffset.Provider>
    </Animated.View>
  );
}

export function SheetContentScrollView({ onScroll, scrollEventThrottle = 16, ...props }: ScrollViewProps & { ref?: React.Ref<ScrollView> }) {
  const offset = React.useContext(NestedScrollOffset);
  React.useLayoutEffect(() => {
    if (!offset) return;
    offset.current = 0;
    if (offset.uiValue) offset.uiValue.value = 0;
    return () => {
      offset.current = null;
      if (offset.uiValue) offset.uiValue.value = -1;
    };
  }, [offset]);
  return (
    <ScrollView
      {...props}
      scrollEventThrottle={scrollEventThrottle}
      onScroll={(event) => {
        const y = event.nativeEvent.contentOffset.y;
        if (offset) {
          offset.current = y;
          if (offset.uiValue) offset.uiValue.value = y;
        }
        onScroll?.(event);
      }}
    />
  );
}

function UiThreadDialogPanel({ style, drag, reduced, ...props }: ViewProps & { drag: SheetDragState; reduced: boolean }) {
  const uiProgress = drag.uiProgress!;
  const reducedFlag = REANIMATED!.useSharedValue(reduced ? 1 : 0);
  reducedFlag.value = reduced ? 1 : 0;
  const animatedStyle = REANIMATED!.useAnimatedStyle(() => {
    'worklet';
    const p = uiProgress.value;
    if (reducedFlag.value) return { opacity: p, transform: [] };
    return { opacity: p, transform: [{ scale: 0.95 + p * 0.05 }] };
  }, [reducedFlag, uiProgress]);
  return <ReanimatedView {...props} style={[style, animatedStyle]} />;
}

export function DialogPanel({ style, ...props }: ViewProps) {
  const drag = React.useContext(SheetDragContext);
  const reduced = useMotionPreference();
  const panelStyle = usePanelStyle(true);
  if (UI_THREAD_MODAL && drag?.uiProgress) {
    return <UiThreadDialogPanel style={style} drag={drag} reduced={reduced} {...props} />;
  }
  return <Animated.View {...props} style={[style, panelStyle]} />;
}

function UiThreadSheetScrollPanel({
  style,
  onLayout,
  onScroll,
  scrollEventThrottle,
  drag,
  reduced,
  ...props
}: ScrollViewProps & { drag: SheetDragState; reduced: boolean }) {
  const uiScrollY = REANIMATED!.useSharedValue(0);
  const sheetHeight = REANIMATED!.useSharedValue(360);
  const reducedFlag = REANIMATED!.useSharedValue(reduced ? 1 : 0);
  const touchStartX = REANIMATED!.useSharedValue(0);
  const touchStartY = REANIMATED!.useSharedValue(0);
  reducedFlag.value = reduced ? 1 : 0;

  const triggerDismissHaptic = useMemo(() => () => haptic('tick'), []);
  const triggerRequestClose = useMemo(() => () => drag.requestClose(), [drag]);

  const uiProgress = drag.uiProgress!;
  const uiDragY = drag.uiDragY!;
  const uiScrimFactor = drag.uiScrimFactor!;

  const composedGesture = useMemo(() => {
    const cancelAnim = uiCancelAnimation;
    const withTiming = uiWithTiming!;
    const withSpring = uiWithSpring!;
    const schedule = uiScheduleOnRN;
    const runOnJS = uiRunOnJS;
    const startDy = SHEET_DRAG_START_DY;
    const dismissVel = SHEET_DISMISS_VELOCITY;
    const dismissRatio = SHEET_DISMISS_RATIO;
    const exitDuration = sheetExitDuration;
    const exitEasing = REANIMATED!.Easing.out(REANIMATED!.Easing.quad);
    const activeState = RNGH!.State.ACTIVE;

    const nativeScroll = RNGH!.Gesture.Native();
    const pan = RNGH!.Gesture.Pan()
      .manualActivation(true)
      .onTouchesDown((e, manager) => {
        'worklet';
        // 激活后触摸回调仍会触发；起手判定只在激活前有效，否则拖动中手指一偏就会被掐断。
        if (e.state === activeState) return;
        if (e.numberOfTouches !== 1) {
          manager.fail();
          return;
        }
        const t = e.allTouches[0];
        if (!t) {
          manager.fail();
          return;
        }
        touchStartX.value = t.absoluteX;
        touchStartY.value = t.absoluteY;
      })
      .onTouchesMove((e, manager) => {
        'worklet';
        if (e.state === activeState) return;
        if (uiScrollY.value > 1) {
          manager.fail();
          return;
        }
        const t = e.allTouches[0];
        if (!t) return;
        const dx = t.absoluteX - touchStartX.value;
        const dy = t.absoluteY - touchStartY.value;
        if (Math.abs(dx) > Math.abs(dy) * 1.1 && Math.abs(dx) > 8) {
          manager.fail();
          return;
        }
        if (dy >= startDy && dy > Math.abs(dx) * 1.25) {
          manager.activate();
        } else if (dy < -startDy) {
          manager.fail();
        }
      })
      .onStart(() => {
        'worklet';
        if (cancelAnim) {
          cancelAnim(uiDragY as never);
          cancelAnim(uiScrimFactor as never);
        }
      })
      .onUpdate((e) => {
        'worklet';
        const h = sheetHeight.value > 0 ? sheetHeight.value : 360;
        const dy = e.translationY;
        const offset = dy >= 0 ? dy : 0;
        if (!reducedFlag.value) {
          uiDragY.value = offset;
        }
        const span = h > 240 ? h : 240;
        uiScrimFactor.value = offset <= 0 ? 1 : Math.max(0, Math.min(1, 1 - offset / span));
      })
      .onEnd((e, success) => {
        'worklet';
        const h = sheetHeight.value > 0 ? sheetHeight.value : 360;
        // 减弱动效时面板不位移（uiDragY 恒为 0），关闭判定必须看手指位移。
        const dy = e.translationY;
        const vy = e.velocityY / 1000;
        const threshold = Math.max(72, Math.min(160, h * dismissRatio));
        // 被系统取消（success=false）的拖动只回弹，绝不关闭。
        const shouldClose = success && dy > 0 && ((vy >= dismissVel && dy > 18) || dy >= threshold);
        if (shouldClose) {
          if (schedule) schedule(triggerDismissHaptic);
          else if (runOnJS) runOnJS(triggerDismissHaptic)();
          if (reducedFlag.value) {
            uiScrimFactor.value = 0;
            if (schedule) schedule(triggerRequestClose);
            else if (runOnJS) runOnJS(triggerRequestClose)();
            return;
          }
          const target = h + 48;
          const exit = { duration: exitDuration(target - dy, vy), easing: exitEasing };
          uiScrimFactor.value = withTiming(0, exit) as unknown as number;
          uiDragY.value = withTiming(
            target,
            exit,
            (finished?: boolean) => {
              'worklet';
              if (finished) {
                if (schedule) schedule(triggerRequestClose);
                else if (runOnJS) runOnJS(triggerRequestClose)();
              }
            },
          ) as unknown as number;
          return;
        }
        if (reducedFlag.value || Math.abs(uiDragY.value) < 0.5) {
          uiDragY.value = 0;
          uiScrimFactor.value = 1;
          return;
        }
        uiDragY.value = withSpring(0, {
          stiffness: 360,
          damping: 34,
          mass: 0.85,
          overshootClamping: true,
        }) as unknown as number;
        uiScrimFactor.value = withTiming(1, { duration: 160 }) as unknown as number;
      });
    return RNGH!.Gesture.Simultaneous(nativeScroll, pan);
  }, [
    reducedFlag,
    sheetHeight,
    touchStartX,
    touchStartY,
    triggerDismissHaptic,
    triggerRequestClose,
    uiDragY,
    uiScrimFactor,
    uiScrollY,
  ]);

  const panelAnimatedStyle = REANIMATED!.useAnimatedStyle(() => {
    'worklet';
    const p = uiProgress.value;
    if (reducedFlag.value) {
      return { opacity: p * uiScrimFactor.value, transform: [] };
    }
    const enterY = (1 - p) * 28;
    const scale = 0.97 + p * 0.03;
    return {
      opacity: p,
      transform: [{ translateY: enterY + uiDragY.value }, { scale }],
    };
  }, [reducedFlag, uiDragY, uiProgress, uiScrimFactor]);

  const ScrollComp = ReanimatedScrollView ?? ScrollView;
  return (
    <GestureDetectorComp gesture={composedGesture}>
      <ScrollComp
        {...props}
        scrollEventThrottle={scrollEventThrottle ?? 16}
        onLayout={(event: LayoutChangeEvent) => {
          const { height } = event.nativeEvent.layout;
          if (height > 0) sheetHeight.value = height;
          onLayout?.(event);
        }}
        onScroll={(event: NativeSyntheticEvent<NativeScrollEvent>) => {
          uiScrollY.value = event.nativeEvent.contentOffset.y;
          onScroll?.(event);
        }}
        style={[style, panelAnimatedStyle]}
      />
    </GestureDetectorComp>
  );
}

export function SheetScrollPanel({
  style,
  onLayout,
  onScroll,
  scrollEventThrottle,
  ...props
}: ScrollViewProps) {
  const drag = React.useContext(SheetDragContext);
  const reduced = useMotionPreference();
  const scrollOffsetRef = useRef<number | null>(0);
  const panelStyle = usePanelStyle();
  const { panHandlers, onMeasureLayout } = useSheetDragGesture(scrollOffsetRef, false);
  if (UI_THREAD_MODAL && drag?.uiProgress && drag.uiDragY && drag.uiScrimFactor) {
    return (
      <UiThreadSheetScrollPanel
        style={style}
        onLayout={onLayout}
        onScroll={onScroll}
        scrollEventThrottle={scrollEventThrottle}
        drag={drag}
        reduced={reduced}
        {...props}
      />
    );
  }
  return (
    <Animated.ScrollView
      {...props}
      {...panHandlers}
      scrollEventThrottle={scrollEventThrottle ?? 16}
      onLayout={(event) => {
        onMeasureLayout(event);
        onLayout?.(event);
      }}
      onScroll={(event: NativeSyntheticEvent<NativeScrollEvent>) => {
        scrollOffsetRef.current = event.nativeEvent.contentOffset.y;
        onScroll?.(event);
      }}
      style={[style, panelStyle]}
    />
  );
}

function UiThreadSheetScrim({ color, drag }: { color?: ColorValue; drag: SheetDragState }) {
  const uiProgress = drag.uiProgress!;
  const uiScrimFactor = drag.uiScrimFactor!;
  const scrimStyle = REANIMATED!.useAnimatedStyle(() => {
    'worklet';
    return { opacity: uiProgress.value * uiScrimFactor.value };
  }, [uiProgress, uiScrimFactor]);
  return (
    <ReanimatedView
      pointerEvents="none"
      accessible={false}
      style={[StyleSheet.absoluteFill, { backgroundColor: color }, scrimStyle]}
    />
  );
}

export function SheetScrim({ color }: { color?: ColorValue }) {
  const progress = React.useContext(SheetProgress);
  const drag = React.useContext(SheetDragContext);
  if (UI_THREAD_MODAL && drag?.uiProgress && drag.uiScrimFactor) {
    return <UiThreadSheetScrim color={color} drag={drag} />;
  }
  const opacity =
    progress && drag && typeof Animated.multiply === 'function'
      ? Animated.multiply(progress, drag.scrimFactor)
      : (progress ?? 1);
  return (
    <Animated.View
      pointerEvents="none"
      accessible={false}
      style={[StyleSheet.absoluteFill, { backgroundColor: color, opacity }]}
    />
  );
}

const NativeKeyboardRoom =
  Platform?.OS === 'android' && Number(Platform.Version) >= 35 && typeof requireNativeComponent === 'function'
    ? requireNativeComponent<ViewProps>('RureaKeyboardRoom')
    : null;

/** From Android 15 on, a pop-up drawn behind the status bar no longer makes room for the keyboard by itself. */
function KeyboardRoom({ modal }: { modal: ModalProps }) {
  if (!NativeKeyboardRoom || !(modal.statusBarTranslucent || modal.navigationBarTranslucent)) return null;
  return <NativeKeyboardRoom pointerEvents="none" style={{ position: 'absolute', width: 0, height: 0 }} />;
}

const NativePopupEscape =
  Platform?.OS === 'android' && Number(Platform.Version) >= 28 && typeof requireNativeComponent === 'function'
    ? requireNativeComponent<ViewProps>('RureaPopupEscape')
    : null;

/** What every pop-up needs inside its own window. */
function PopupWindowHelpers({ modal }: { modal: ModalProps }) {
  return (
    <>
      <KeyboardRoom modal={modal} />
      {NativePopupEscape ? <NativePopupEscape pointerEvents="none" style={{ position: 'absolute', width: 0, height: 0 }} /> : null}
    </>
  );
}

/** Full-screen viewers retain native presentation; overlays share a reversible fade. */
export function MotionModal({ sheet, onAfterClose, ...props }: MotionModalProps) {
  const reduced = useMotionPreference();
  if (props.transparent && props.animationType !== 'none') return <FadingModal sheet={sheet} onAfterClose={onAfterClose} {...props} />;
  return (
    <Modal {...props} animationType={reduced ? 'none' : props.animationType}>
      {props.children}
      <PopupWindowHelpers modal={props} />
    </Modal>
  );
}

function FadingModal({ sheet, visible = true, children, onShow, onRequestClose, onAfterClose, ...props }: MotionModalProps) {
  const reduced = useMotionPreference();
  const [presented, setPresented] = useState(visible);
  const opacity = useRef(new Animated.Value(0)).current;
  const dragY = useRef(new Animated.Value(0)).current;
  const scrimFactor = useRef(new Animated.Value(1)).current;
  const uiProgress: UiScalar | undefined = UI_THREAD_MODAL ? REANIMATED!.useSharedValue(0) : undefined;
  const uiDragY: UiScalar | undefined = UI_THREAD_MODAL ? REANIMATED!.useSharedValue(0) : undefined;
  const uiScrimFactor: UiScalar | undefined = UI_THREAD_MODAL ? REANIMATED!.useSharedValue(1) : undefined;
  const shown = useRef(false);
  const presentedOnce = useRef(false);
  const closeNotified = useRef(false);
  const requested = useRef(visible);
  // The panel was pulled off the screen: there is nothing left to animate when it closes.
  const swipedAway = useRef(false);
  const generation = useRef(0);
  const running = useRef<Animated.CompositeAnimation | null>(null);
  const retained = useRef(children);
  const reducedRef = useRef(reduced);
  reducedRef.current = reduced;
  const closeRef = useRef(onRequestClose);
  closeRef.current = onRequestClose;
  requested.current = visible;
  if (visible) retained.current = children;
  if (visible) presentedOnce.current = true;

  const dragContext = useMemo<SheetDragState>(
    () => ({
      dragY,
      scrimFactor,
      uiProgress,
      uiDragY,
      uiScrimFactor,
      requestClose: () => {
        if (!requested.current) return;
        // With reduced motion the panel stays where it is, so it still gets its short fade.
        swipedAway.current = !reducedRef.current;
        closeRef.current?.({} as never);
      },
    }),
    [dragY, scrimFactor, uiDragY, uiProgress, uiScrimFactor],
  );

  const enter = () => {
    swipedAway.current = false;
    running.current?.stop();
    dragY.setValue(0);
    scrimFactor.setValue(1);
    if (UI_THREAD_MODAL && uiProgress && uiDragY && uiScrimFactor) {
      uiCancelAnimation?.(uiProgress as never);
      uiCancelAnimation?.(uiDragY as never);
      uiCancelAnimation?.(uiScrimFactor as never);
      uiDragY.value = 0;
      uiScrimFactor.value = 1;
      if (reducedRef.current && !sheet) {
        uiProgress.value = 1;
        opacity.setValue(1);
        return;
      }
      const duration = reducedRef.current ? MOTION.reducedFade : sheet ? MOTION.sheetEnter : MOTION.enter;
      const easing = sheet
        ? REANIMATED!.Easing.bezier(0.32, 0.72, 0, 1)
        : REANIMATED!.Easing.out(REANIMATED!.Easing.cubic);
      uiProgress.value = uiWithTiming!(1, { duration, easing }) as unknown as number;
      if (!sheet) {
        running.current = Animated.timing(opacity, {
          toValue: 1,
          duration,
          easing: Easing.out(Easing.cubic),
          useNativeDriver: true,
        });
        running.current.start();
      }
      return;
    }
    if (reducedRef.current && !sheet) { opacity.setValue(1); return; }
    running.current = Animated.timing(opacity, {
      toValue: 1, duration: reducedRef.current ? MOTION.reducedFade : sheet ? MOTION.sheetEnter : MOTION.enter, easing: sheet ? continuity : Easing.out(Easing.cubic), useNativeDriver: true,
    });
    running.current.start();
  };

  useEffect(() => {
    const current = ++generation.current;
    running.current?.stop();
    if (UI_THREAD_MODAL && uiProgress) {
      uiCancelAnimation?.(uiProgress as never);
    }
    if (visible) {
      setPresented(true);
      if (shown.current) enter();
    } else {
      const finish = () => {
        if (generation.current !== current || requested.current) return;
        shown.current = false;
        setPresented(false);
        opacity.setValue(0);
        dragY.setValue(0);
        scrimFactor.setValue(1);
        if (uiProgress) uiProgress.value = 0;
        if (uiDragY) uiDragY.value = 0;
        if (uiScrimFactor) uiScrimFactor.value = 1;
      };
      if ((reduced && !sheet) || !shown.current || swipedAway.current) finish();
      else if (UI_THREAD_MODAL && sheet && uiProgress) {
        const duration = reduced ? MOTION.reducedFade : MOTION.sheetExit;
        const easing = REANIMATED!.Easing.bezier(0.32, 0.72, 0, 1);
        const schedule = uiScheduleOnRN;
        const runOnJS = uiRunOnJS;
        uiProgress.value = uiWithTiming!(0, { duration, easing }, (finished?: boolean) => {
          'worklet';
          if (finished) {
            if (schedule) schedule(finish);
            else if (runOnJS) runOnJS(finish)();
          }
        }) as unknown as number;
      } else {
        running.current = Animated.timing(opacity, {
          toValue: 0, duration: reduced ? MOTION.reducedFade : sheet ? MOTION.sheetExit : MOTION.exit, easing: sheet ? continuity : Easing.in(Easing.cubic), useNativeDriver: true,
        });
        running.current.start(({ finished }) => { if (finished) finish(); });
      }
    }
    return () => {
      generation.current += 1;
      running.current?.stop();
      if (UI_THREAD_MODAL && uiProgress) uiCancelAnimation?.(uiProgress as never);
    };
  }, [visible, reduced, opacity, sheet, dragY, scrimFactor, uiDragY, uiProgress, uiScrimFactor]);

  useEffect(() => {
    if (presented || visible || !presentedOnce.current || closeNotified.current) return;
    closeNotified.current = true;
    onAfterClose?.();
  }, [presented, visible, onAfterClose]);

  if (!presented) return null;
  const content = visible ? children : retained.current;
  const inner = (
    <Animated.View
      style={{ flex: 1, opacity: sheet ? 1 : opacity }}
      pointerEvents={visible ? 'auto' : 'none'}
      importantForAccessibility={visible ? 'auto' : 'no-hide-descendants'}
      accessibilityElementsHidden={!visible}
    >
      {sheet ? (
        <SheetProgress.Provider value={opacity}>
          <SheetDragContext.Provider value={dragContext}>
            {content}
          </SheetDragContext.Provider>
        </SheetProgress.Provider>
      ) : (
        content
      )}
    </Animated.View>
  );

  return (
    <Modal
      {...props}
      visible
      animationType="none"
      onRequestClose={event => { if (requested.current) onRequestClose?.(event); }}
      onShow={event => {
        shown.current = true;
        presentedOnce.current = true;
        closeNotified.current = false;
        if (requested.current) { enter(); onShow?.(event); }
        else { shown.current = false; setPresented(false); }
      }}
    >
      {UI_THREAD_MODAL && sheet && GestureHandlerRootViewComp ? (
        <GestureHandlerRootViewComp style={{ flex: 1 }}>{inner}</GestureHandlerRootViewComp>
      ) : (
        inner
      )}
      <PopupWindowHelpers modal={props} />
    </Modal>
  );
}
