import React, { createContext, useCallback, useContext, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { Animated, StyleSheet, type StyleProp, type ViewStyle } from 'react-native';
import { decelerate, MOTION, useMotionPreference } from '../design/motion';
import { useTheme } from '../design/theme';

export interface UiMotionScalar {
  value: number;
}

type ReanimatedModule = typeof import('react-native-reanimated');

function loadReanimated(): ReanimatedModule | null {
  try {
    // eslint-disable-next-line @typescript-eslint/no-var-requires
    const mod = require('react-native-reanimated') as Partial<ReanimatedModule> | null;
    return typeof mod?.useAnimatedStyle === 'function' && Boolean(mod?.default?.View)
      ? (mod as ReanimatedModule)
      : null;
  } catch {
    return null;
  }
}

const REANIMATED = loadReanimated();
const ReanimatedView: any = REANIMATED?.default?.View ?? null;

const NavigationInput = createContext<() => boolean>(() => true);

export function useNavigationInput() {
  return useContext(NavigationInput);
}

/**
 * Creating the views of a new page takes the UI thread 20-40 ms. An animation already running then
 * loses its first and fastest frames, so a page that slides in starts to move once it is drawn.
 */
export const ENTER_DELAY_MS = 16;

export function navigationTiming(offset: Animated.Value, toValue: number, duration: number = MOTION.navigation, delay = 0) {
  return Animated.timing(offset, { toValue, duration, delay, easing: decelerate, useNativeDriver: true });
}

/**
 * The part of a long page below its first screen. It is rendered once the page has slid in, so that
 * it does not hold back the start of the slide. Without animations it is there from the start.
 */
export function AfterEnter({ immediately = false, children }: { immediately?: boolean; children: React.ReactNode }) {
  const reduced = useMotionPreference();
  const [entered, setEntered] = useState(false);
  const shown = entered || immediately || reduced;
  useEffect(() => {
    if (shown) {
      setEntered(true);
      return;
    }
    const timer = setTimeout(() => setEntered(true), ENTER_DELAY_MS + MOTION.navigation + 120);
    return () => clearTimeout(timer);
  }, [shown]);
  return shown ? <>{children}</> : null;
}

export interface NavigationPaneProps {
  active: boolean;
  acceptsInput?: () => boolean;
  width: number;
  offset?: Animated.Value;
  coverOffset?: Animated.Value;
  /**
   * Animate on the UI thread. Must not change while the pane is mounted: the two modes render
   * different component types, so switching would remount the page. Offsets come and go as the
   * page moves through the stack, so they must not decide the mode.
   */
  uiThread?: boolean;
  uiOffset?: UiMotionScalar;
  uiCoverOffset?: UiMotionScalar;
  layoutStyle?: StyleProp<ViewStyle>;
  testID?: string;
  children: React.ReactNode;
}

function UiThreadNavigationPane({
  active,
  ownsInput,
  width,
  uiOffset,
  uiCoverOffset,
  bgColor,
  layoutStyle,
  testID,
  children,
}: {
  active: boolean;
  ownsInput: () => boolean;
  width: number;
  uiOffset?: UiMotionScalar;
  uiCoverOffset?: UiMotionScalar;
  bgColor?: string;
  layoutStyle?: StyleProp<ViewStyle>;
  testID?: string;
  children: React.ReactNode;
}) {
  const safeWidth = Math.max(width, 1);
  const animatedStyle = REANIMATED!.useAnimatedStyle(() => {
    'worklet';
    let tx = 0;
    if (uiCoverOffset) {
      const clamped = Math.max(0, Math.min(1, uiCoverOffset.value));
      const parallax = Math.min(safeWidth * 0.08, 24);
      tx = -parallax * (1 - clamped);
    } else if (uiOffset) {
      tx = uiOffset.value * safeWidth;
    }
    return { transform: [{ translateX: tx }] };
  }, [safeWidth, uiCoverOffset, uiOffset]);

  return (
    <ReanimatedView
      style={[StyleSheet.absoluteFillObject, { backgroundColor: bgColor }, animatedStyle, layoutStyle]}
      pointerEvents={active ? 'auto' : 'none'}
      onStartShouldSetResponderCapture={() => !ownsInput()}
      accessibilityElementsHidden={!active}
      importantForAccessibility={active ? 'auto' : 'no-hide-descendants'}
      testID={testID}
    >
      <NavigationInput.Provider value={ownsInput}>{children}</NavigationInput.Provider>
    </ReanimatedView>
  );
}

function NavigationPaneInner({
  active,
  acceptsInput,
  width,
  offset,
  coverOffset,
  uiThread = false,
  uiOffset,
  uiCoverOffset,
  layoutStyle,
  testID,
  children,
}: NavigationPaneProps) {
  const tv = useTheme();
  const parentAcceptsInput = useNavigationInput();
  const input = useRef({ active, parentAcceptsInput, acceptsInput });
  useLayoutEffect(() => {
    input.current = { active, parentAcceptsInput, acceptsInput };
    return () => { input.current.active = false; };
  }, [active, parentAcceptsInput, acceptsInput]);
  const ownsInput = useCallback(() => {
    const current = input.current;
    return current.active && current.parentAcceptsInput() && (current.acceptsInput?.() ?? true);
  }, []);

  const translateX = useMemo(() => {
    const safeWidth = Math.max(width, 1);
    if (coverOffset) {
      return coverOffset.interpolate({ inputRange: [0, 1], outputRange: [-Math.min(safeWidth * 0.08, 24), 0], extrapolate: 'clamp' });
    }
    return offset ? offset.interpolate({ inputRange: [0, 1], outputRange: [0, safeWidth] }) : 0;
  }, [coverOffset, offset, width]);

  if (REANIMATED && uiThread) {
    return (
      <UiThreadNavigationPane
        active={active}
        ownsInput={ownsInput}
        width={width}
        uiOffset={uiOffset}
        uiCoverOffset={uiCoverOffset}
        bgColor={tv.colors.bg}
        layoutStyle={layoutStyle}
        testID={testID}
      >
        {children}
      </UiThreadNavigationPane>
    );
  }

  return (
    <Animated.View
      style={[StyleSheet.absoluteFillObject, { backgroundColor: tv.colors.bg, transform: [{ translateX }] }, layoutStyle]}
      pointerEvents={active ? 'auto' : 'none'}
      onStartShouldSetResponderCapture={() => !ownsInput()}
      accessibilityElementsHidden={!active}
      importantForAccessibility={active ? 'auto' : 'no-hide-descendants'}
      testID={testID}
    >
      <NavigationInput.Provider value={ownsInput}>{children}</NavigationInput.Provider>
    </Animated.View>
  );
}

export const NavigationPane =
  typeof React.memo === 'function' ? React.memo(NavigationPaneInner) : NavigationPaneInner;
