import { useCallback, useEffect, useRef, useState } from 'react';
import {
  AppState,
  Dimensions,
  Keyboard,
  Platform,
  type NativeScrollEvent,
  type NativeSyntheticEvent,
  type ScrollView,
} from 'react-native';
import {
  AUTO_SCROLL_MS,
  computeViewportShrinkScrollAction,
  followDistance,
  resolveNextNearBottom,
} from '../core/chatKeyboardLift';
import {
  distanceFromBottom,
  NEAR_BOTTOM_PX,
  RETURN_TO_BOTTOM_PX,
  shouldShowJumpToBottom,
} from '../core/scrollFollow';

export interface ButlerScrollUiState {
  showJumpFab: boolean;
  hasNewBelow: boolean;
  reading: boolean;
}

const isAppForeground = () => AppState.currentState === 'active';

// Android may still have the old height when it is told to go to the end, because the list reports a new
// row before the row is laid out. Go there again once it is; the second time is for a busy phone.
const SETTLE_MS = [50, 250];

export function useAgentButlerScroll(params: {
  visible: boolean;
  reduceMotion: boolean;
  hasAndroidImeInsets: boolean;
  showWelcome: boolean;
  searchWindowActive: boolean;
  clearSearchWindow: () => void;
  onKeyboardHeightChange: (height: number) => void;
  followDeps: readonly unknown[];
}) {
  const {
    visible,
    reduceMotion,
    hasAndroidImeInsets,
    showWelcome,
    searchWindowActive,
    clearSearchWindow,
    onKeyboardHeightChange,
    followDeps,
  } = params;

  const [scrollUi, setScrollUi] = useState<ButlerScrollUiState>({
    showJumpFab: false,
    hasNewBelow: false,
    reading: false,
  });
  const scrollUiRef = useRef(scrollUi);
  scrollUiRef.current = scrollUi;

  const scrollRef = useRef<ScrollView>(null);
  const nearBottomRef = useRef(true);
  const scrollOffsetRef = useRef(0);
  const scrollContentHeightRef = useRef(0);
  const scrollViewportHeightRef = useRef(0);
  const reportedViewportRef = useRef(0);
  const userDraggingRef = useRef(false);
  const userMomentumRef = useRef(false);
  const kbLiftTimersRef = useRef<Array<ReturnType<typeof setTimeout>>>([]);
  const attentionCardYRef = useRef({ approval: 0, handoff: 0 });

  const settleTimersRef = useRef<Array<ReturnType<typeof setTimeout>>>([]);

  const autoScrollUntilRef = useRef(0);

  // Every scroll to the newest message goes through here, so it never counts as scrolling away.
  const scrollToLatest = useCallback((animated: boolean) => {
    if (!userDraggingRef.current) autoScrollUntilRef.current = Date.now() + AUTO_SCROLL_MS;
    scrollRef.current?.scrollToEnd({ animated });
  }, []);

  const setFollowing = useCallback((follow: boolean) => {
    if (!follow) autoScrollUntilRef.current = 0;
    if (nearBottomRef.current === follow) return;
    nearBottomRef.current = follow;
    setScrollUi((prev) => (prev.reading === !follow ? prev : { ...prev, reading: !follow }));
  }, []);

  const resetScrollForSessionSwitch = useCallback(() => {
    setFollowing(true);
    userDraggingRef.current = false;
    userMomentumRef.current = false;
    setScrollUi((prev) => ({ ...prev, hasNewBelow: false, showJumpFab: false }));
  }, [setFollowing]);

  const markFollowingStartOfSend = useCallback(() => {
    // A search hit shows a slice of old messages; the one being sent would not be in it.
    clearSearchWindow();
    setFollowing(true);
    setScrollUi((prev) => ({ ...prev, hasNewBelow: false, showJumpFab: false }));
  }, [clearSearchWindow, setFollowing]);

  const handleStreamAdvance = useCallback(() => {
    if (!nearBottomRef.current) {
      setScrollUi((prev) => (prev.hasNewBelow ? prev : { ...prev, hasNewBelow: true }));
    }
  }, []);

  const scrollToHighlight = useCallback(
    (y: number) => scrollRef.current?.scrollTo({ y: Math.max(0, y - 16), animated: false }),
    [],
  );

  const jumpToBottom = useCallback(() => {
    clearSearchWindow();
    setFollowing(true);
    setScrollUi((prev) => ({ ...prev, hasNewBelow: false, showJumpFab: false }));
    if (!searchWindowActive) scrollToLatest(!reduceMotion);
  }, [clearSearchWindow, reduceMotion, scrollToLatest, searchWindowActive, setFollowing]);

  useEffect(() => {
    if (!visible || searchWindowActive) return;
    if (nearBottomRef.current) {
      const timer = setTimeout(() => {
        // Never a glide here: Android does not stop one for a plain scroll, so a row that arrives
        // meanwhile would stay hidden behind the composer.
        if (isAppForeground() && nearBottomRef.current) scrollToLatest(false);
      }, 60);
      return () => clearTimeout(timer);
    }
    setScrollUi((prev) => (prev.hasNewBelow ? prev : { ...prev, hasNewBelow: true }));
    return undefined;
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [visible, searchWindowActive, ...followDeps]);

  const clearKbLiftTimers = useCallback(() => {
    for (const t of kbLiftTimersRef.current) clearTimeout(t);
    kbLiftTimersRef.current = [];
  }, []);

  useEffect(() => {
    if (!visible) {
      clearKbLiftTimers();
      if (Platform.OS !== 'android') onKeyboardHeightChange(0);
      return;
    }
    let alive = true;
    if (Platform.OS !== 'android') {
      onKeyboardHeightChange(Math.max(0, Keyboard.metrics?.()?.height ?? 0));
    }
    const onShow = Keyboard.addListener('keyboardDidShow', (event) => {
      if (!alive) return;
      if (Platform.OS !== 'android') {
        onKeyboardHeightChange(Math.max(0, event.endCoordinates?.height ?? 0));
      }
      if (!hasAndroidImeInsets && nearBottomRef.current && !searchWindowActive) {
        clearKbLiftTimers();
        kbLiftTimersRef.current = [
          setTimeout(() => {
            if (alive && nearBottomRef.current) {
              scrollToLatest(!reduceMotion);
            }
          }, 40),
          setTimeout(() => {
            if (alive && nearBottomRef.current) scrollToLatest(false);
          }, 150),
        ];
      }
    });
    const onHide = Keyboard.addListener('keyboardDidHide', () => {
      if (!alive) return;
      clearKbLiftTimers();
      if (Platform.OS !== 'android') onKeyboardHeightChange(0);
      if (!hasAndroidImeInsets && nearBottomRef.current && !searchWindowActive) {
        kbLiftTimersRef.current = [
          setTimeout(() => {
            if (alive && nearBottomRef.current) scrollToLatest(false);
          }, 40),
        ];
      }
    });
    let screen = Dimensions.get('screen');
    let windowWidth = Dimensions.get('window').width;
    const dimSub =
      Platform.OS === 'android'
        ? Dimensions.addEventListener('change', (next) => {
            const resized =
              next.screen.width !== screen.width ||
              next.screen.height !== screen.height ||
              next.window.width !== windowWidth;
            screen = next.screen;
            windowWidth = next.window.width;
            if (resized && alive && Keyboard.isVisible()) Keyboard.dismiss();
          })
        : undefined;
    return () => {
      alive = false;
      clearKbLiftTimers();
      onShow.remove();
      onHide.remove();
      dimSub?.remove();
    };
  }, [clearKbLiftTimers, hasAndroidImeInsets, onKeyboardHeightChange, reduceMotion, scrollToLatest, searchWindowActive, visible]);

  const handleViewportLayout = useCallback(
    (nextViewportHeight: number) => {
      const prevViewportHeight = scrollViewportHeightRef.current;
      scrollViewportHeightRef.current = nextViewportHeight;
      if (showWelcome || searchWindowActive || prevViewportHeight <= 0) return;
      const action = computeViewportShrinkScrollAction({
        prevViewportHeight,
        nextViewportHeight,
        contentHeight: scrollContentHeightRef.current,
        offsetY: scrollOffsetRef.current,
        nearBottom: nearBottomRef.current,
        preserveFirstVisible: true,
        userDragging: userDraggingRef.current || userMomentumRef.current,
      });
      if (action.kind === 'scrollToEnd') {
        scrollOffsetRef.current = action.targetY;
        scrollToLatest(!hasAndroidImeInsets && !reduceMotion);
      } else if (action.kind === 'compensate') {
        scrollOffsetRef.current = action.targetY;
        scrollRef.current?.scrollTo({ y: action.targetY, animated: false });
      }
    },
    [hasAndroidImeInsets, reduceMotion, scrollToLatest, searchWindowActive, showWelcome],
  );

  const onScrollBeginDrag = useCallback(() => {
    userDraggingRef.current = true;
    userMomentumRef.current = false;
    autoScrollUntilRef.current = 0;
  }, []);

  const onMomentumScrollBegin = useCallback(() => {
    userMomentumRef.current = !nearBottomRef.current;
  }, []);

  const onScroll = useCallback(
    (event: NativeSyntheticEvent<NativeScrollEvent>) => {
      const { contentSize, contentOffset, layoutMeasurement } = event.nativeEvent;
      const userInteracting = userDraggingRef.current || userMomentumRef.current;
      const stableLayout = Math.abs(scrollContentHeightRef.current - contentSize.height) < 1;
      const resized = Math.abs(reportedViewportRef.current - layoutMeasurement.height) >= 1;
      scrollOffsetRef.current = contentOffset.y;
      scrollContentHeightRef.current = contentSize.height;
      scrollViewportHeightRef.current = layoutMeasurement.height;
      reportedViewportRef.current = layoutMeasurement.height;
      // The keyboard or the composer changed the height of the list. A taller list is clamped to its end
      // before the chat view puts it back, and only the first of the two positions is reported: it says
      // nothing about where the reader is, so keep what we knew.
      if (resized && !userInteracting) return;
      const dist = followDistance({
        distance: distanceFromBottom({
          contentHeight: contentSize.height,
          offsetY: contentOffset.y,
          viewportHeight: layoutMeasurement.height,
        }),
        following: nearBottomRef.current,
        userInteracting,
        now: Date.now(),
        autoScrollUntil: autoScrollUntilRef.current,
      });
      const nextNearBottom = resolveNextNearBottom({
        distance: dist,
        nearBottomThreshold: NEAR_BOTTOM_PX,
        prevNearBottom: nearBottomRef.current,
        userInteracting: userInteracting || stableLayout,
      });
      setFollowing(nextNearBottom);
      const currentUi = scrollUiRef.current;
      const nextJumpFabFast = shouldShowJumpToBottom(dist, currentUi.showJumpFab);
      const nextNewBelowFast = dist < RETURN_TO_BOTTOM_PX ? false : currentUi.hasNewBelow;
      if (currentUi.showJumpFab === nextJumpFabFast && currentUi.hasNewBelow === nextNewBelowFast) {
        return;
      }
      setScrollUi((prev) => {
        const nextJumpFab = shouldShowJumpToBottom(dist, prev.showJumpFab);
        const nextNewBelow = dist < RETURN_TO_BOTTOM_PX ? false : prev.hasNewBelow;
        if (prev.showJumpFab === nextJumpFab && prev.hasNewBelow === nextNewBelow) return prev;
        const updated = { ...prev, showJumpFab: nextJumpFab, hasNewBelow: nextNewBelow };
        scrollUiRef.current = updated;
        return updated;
      });
    },
    [setFollowing],
  );

  // The last onScroll of a gesture may have been dropped: read the final position here.
  const onScrollEndDrag = useCallback(
    (event: NativeSyntheticEvent<NativeScrollEvent>) => {
      onScroll(event);
      userDraggingRef.current = false;
    },
    [onScroll],
  );

  const onMomentumScrollEnd = useCallback(
    (event: NativeSyntheticEvent<NativeScrollEvent>) => {
      onScroll(event);
      userMomentumRef.current = false;
    },
    [onScroll],
  );

  const onContentSizeChange = useCallback(
    (_w: number, contentHeight: number) => {
      scrollContentHeightRef.current = contentHeight;
      if (visible && !searchWindowActive && nearBottomRef.current && isAppForeground()) {
        scrollToLatest(false);
        for (const timer of settleTimersRef.current) clearTimeout(timer);
        settleTimersRef.current = SETTLE_MS.map((ms) => setTimeout(() => {
          if (nearBottomRef.current && !userDraggingRef.current && isAppForeground()) scrollToLatest(false);
        }, ms));
      }
    },
    [scrollToLatest, searchWindowActive, visible],
  );
  useEffect(() => () => {
    for (const timer of settleTimersRef.current) clearTimeout(timer);
  }, [searchWindowActive, visible]);

  return {
    scrollUi,
    // A search hit is not the end of the chat, even when scrolled all the way down.
    showJumpFab: scrollUi.showJumpFab || searchWindowActive,
    scrollRef,
    scrollOffsetRef,
    attentionCardYRef,
    setFollowing,
    resetScrollForSessionSwitch,
    markFollowingStartOfSend,
    handleStreamAdvance,
    scrollToHighlight,
    jumpToBottom,
    handleViewportLayout,
    onScrollBeginDrag,
    onScrollEndDrag,
    onMomentumScrollBegin,
    onMomentumScrollEnd,
    onScroll,
    onContentSizeChange,
  };
}
