/**
 * R26.3 右侧竖排可拖动「小书架」。
 *
 * 行为：
 *   - 跨对话共用，只在聊天页显示；未收纳任何文档时零占位（返回 null，不拦截任何触摸）；
 *   - 平时只是贴着屏幕边的一条细条，不挡聊天里的按钮；点一下展开成竖排文件，点别处或打开文件后收回；
 *   - 刚收进一份文件时自动展开一会儿，让人看到它去了哪里；
 *   - 默认靠屏幕右侧，可上下及跨边拖动、松手滑到边上并记住位置；
 *   - 给输入框 / 键盘（viewport.bottom）、顶栏（viewport.top）、侧栏返回手势（左缘）与副屏小窗让位；
 *   - 每份文件是一张按类型分颜色的小纸页；小屏同时露出 5 本，第六本起在架内滚动找到，绝不淘汰已收纳的文档；
 *   - 长按报文件名；按住上下划过多本时书脊向内微弹 + 轻触感 + 气泡切换当前书名；
 *     抬手落在某本上才打开；滑出架子覆盖区域再松手彻底取消，普通触碰同样容错。
 */
import React, { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import {
  Animated,
  PanResponder,
  ScrollView,
  StyleSheet,
  View,
  Platform,
  requireNativeComponent,
  type GestureResponderEvent,
  type ViewProps,
} from 'react-native';
import { Text, tr } from '../i18n/native';

import { registerShelfLayout } from '../core/useDocumentViewer';
import { docKindOf, type DocKind } from '../core/docx';
import { FilePageGlyph } from './VectorGlyphs';
import { useTheme } from '../design/theme';
import { haptic } from '../design/haptics';
import { continuity, MOTION, useMotionPreference } from '../design/motion';
import { subscribeTouchStart } from '../core/tapPoint';
import {
  SHELF_BOOK_GAP,
  SHELF_BOOK_HEIGHT,
  SHELF_BOOK_WIDTH,
  SHELF_EDGE_MARGIN,
  SHELF_LONG_PRESS_MS,
  SHELF_PADDING,
  SHELF_PEEK_MS,
  SHELF_STRIP_TOUCH_WIDTH,
  SHELF_STRIP_WIDTH,
  SHELF_VISIBLE_SLOTS,
  SHELF_WIDTH,
  bookRectInShelf,
  enterShelfLongPress,
  initialShelfGesture,
  SHELF_LONG_PRESS_SLOP,
  shelfHitIndex,
  shelfBookTop,
  shelfContentHeight,
  shelfStripHeight,
  shelfStripRect,
  shelfVisibleHeight,
  snapShelf,
  type ShelfEntry,
  type ShelfGestureState,
  type ShelfRect,
  type ShelfSide,
  type ShelfViewport,
} from '../core/documentShelf';

/** 垫在细条和架子下面：从屏幕边横着拖它们时，别被系统当成侧滑返回而退出 App。 */
const EdgeDragArea =
  Platform?.OS === 'android' && typeof requireNativeComponent === 'function'
    ? requireNativeComponent<ViewProps>('RureaEdgeDragArea')
    : null;

export interface DocumentShelfProps {
  entries: readonly ShelfEntry[];
  /** 上次收纳的文件是否已经读出来；读出来之前数量变多不算「刚收进一份」 */
  ready?: boolean;
  viewport: ShelfViewport;
  side: ShelfSide;
  /** 记住的纵向偏移（dp，相对可用范围顶部） */
  offsetY: number;
  onOpen: (entry: ShelfEntry, from: ShelfRect) => void;
  /** 用户主动把架子拖到另一边或换了高度 */
  onPlacementChange: (side: ShelfSide, offsetY: number) => void;
  /** 当前打开中的文档 key（在架上高亮） */
  activeKey?: string | null;
  /** 副屏小窗当前占位：架子让位，不与它重叠 */
  avoidRect?: { x: number; y: number; width: number; height: number } | null;
}

export function DocumentShelf({
  entries,
  ready = true,
  viewport,
  side,
  offsetY,
  onOpen,
  onPlacementChange,
  activeKey,
  avoidRect,
}: DocumentShelfProps) {
  const tv = useTheme();
  const reduceMotion = useMotionPreference();
  const styles = useMemo(() => makeStyles(tv), [tv]);

  const count = entries.length;
  const visibleHeight = Math.min(shelfContentHeight(Math.max(1, count)), shelfVisibleHeight());
  const contentHeight = shelfContentHeight(count);

  // ── 位置：跟随停靠边 + 记住的偏移；拖拽期间用 Animated 驱动，零每帧 setState ──
  const baseRect = useMemo<ShelfRect>(() => {
    const range = {
      top: Math.max(10, viewport.top + 10),
      bottom: Math.max(0, viewport.height - viewport.bottom - 10),
    };
    const height = Math.min(visibleHeight, Math.max(0, range.bottom - range.top));
    const y = Math.min(Math.max(range.top + offsetY, range.top), Math.max(range.top, range.bottom - height));
    const x = side === 'start' ? 10 : Math.max(10, viewport.width - SHELF_WIDTH - 10);
    return { x, y, width: SHELF_WIDTH, height };
  }, [offsetY, side, viewport.bottom, viewport.height, viewport.top, viewport.width, visibleHeight]);

  const [dragging, setDragging] = useState(false);

  // 架子与副屏小窗同侧且纵向重叠时，纵向让位（把小窗下方的空间留给小窗）。
  const finalY = useMemo(() => {
    if (!avoidRect) return baseRect.y;
    const shelfLeft = baseRect.x;
    const shelfRight = baseRect.x + baseRect.width;
    const horizontalOverlap = shelfLeft < avoidRect.x + avoidRect.width && shelfRight > avoidRect.x;
    if (!horizontalOverlap) return baseRect.y;
    const shelfTop = baseRect.y;
    const shelfBottom = baseRect.y + baseRect.height;
    const verticalOverlap = shelfTop < avoidRect.y + avoidRect.height && shelfBottom > avoidRect.y;
    if (!verticalOverlap) return baseRect.y;
    // 向上让位；若上方空间不够就向下让位。
    const up = avoidRect.y - baseRect.height - 8;
    const down = avoidRect.y + avoidRect.height + 8;
    const rangeTop = Math.max(10, viewport.top + 10);
    const rangeBottom = Math.max(rangeTop, viewport.height - viewport.bottom - 10);
    if (up >= rangeTop) return up;
    if (down + baseRect.height <= rangeBottom) return down;
    return baseRect.y;
  }, [avoidRect, baseRect, viewport.bottom, viewport.height, viewport.top]);

  const moving = useRef<'scroll' | 'drag' | null>(null);
  const baseRectRef = useRef(baseRect);
  baseRectRef.current = baseRect;
  const finalYRef = useRef(finalY);
  finalYRef.current = finalY;

  // 屏幕位置只由这两个值决定：拖动时跟手，松手或让位时从当前位置滑到该去的地方。
  const posX = useRef(new Animated.Value(baseRect.x)).current;
  const posY = useRef(new Animated.Value(finalY)).current;
  const [released, setReleased] = useState(0);
  const placed = useRef(false);
  useLayoutEffect(() => {
    if (moving.current === 'drag') return;
    if (!placed.current || reduceMotion) {
      placed.current = true;
      posX.setValue(baseRect.x);
      posY.setValue(finalY);
      return;
    }
    const spring = { stiffness: 320, damping: 32, mass: 0.85, overshootClamping: true, useNativeDriver: true };
    const glide = Animated.parallel([
      Animated.spring(posX, { toValue: baseRect.x, ...spring }),
      Animated.spring(posY, { toValue: finalY, ...spring }),
    ]);
    glide.start();
    return () => glide.stop();
  }, [baseRect.x, finalY, posX, posY, reduceMotion, released]);

  // ── 展开与收起 ──
  const [open, setOpen] = useState(false);
  const openRef = useRef(open);
  openRef.current = open;
  const unfold = useRef(new Animated.Value(0)).current;
  useEffect(() => {
    if (reduceMotion) {
      unfold.setValue(open ? 1 : 0);
      return;
    }
    const animation = Animated.timing(unfold, {
      toValue: open ? 1 : 0,
      duration: open ? MOTION.page : MOTION.enter,
      easing: continuity,
      useNativeDriver: true,
    });
    animation.start();
    return () => animation.stop();
  }, [open, reduceMotion, unfold]);

  // 手指落在架子以外就收起；只旁听，不拦截那一下触摸。
  useEffect(() => {
    if (!open) return;
    return subscribeTouchStart(({ x, y }) => {
      const rect = baseRectRef.current;
      const inside = x >= rect.x && x < rect.x + rect.width && y >= finalYRef.current && y < finalYRef.current + rect.height;
      if (!inside) setOpen(false);
    });
  }, [open]);

  // 刚收进一份文件：展开一会儿再收回；这期间手指碰到架子就由人来决定。
  const peekTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const endPeek = useCallback(() => {
    if (peekTimer.current) clearTimeout(peekTimer.current);
    peekTimer.current = null;
  }, []);
  const seenCount = useRef<number | null>(ready ? count : null);
  useEffect(() => {
    if (!ready) return;
    const added = seenCount.current !== null && count > seenCount.current;
    seenCount.current = count;
    if (!added || openRef.current) return;
    setOpen(true);
    peekTimer.current = setTimeout(() => {
      peekTimer.current = null;
      setOpen(false);
    }, SHELF_PEEK_MS);
  }, [count, ready]);
  useEffect(() => endPeek, [endPeek]);

  // ── 长按 + 竖向滑选状态 ──
  const gesture = useRef<ShelfGestureState>(initialShelfGesture);
  const [hover, setHover] = useState<{ index: number | null; y: number; outside: boolean; name: string | null } | null>(null);
  const bubbleY = useRef(new Animated.Value(0)).current;
  const longPressTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const scrollRef = useRef<ScrollView>(null);
  const scrollY = useRef(0);
  const scrollStart = useRef(0);
  const viewportRef = useRef(viewport);
  viewportRef.current = viewport;
  const sideRef = useRef(side);
  sideRef.current = side;
  const entriesRef = useRef(entries);
  entriesRef.current = entries;
  const onOpenRef = useRef(onOpen);
  onOpenRef.current = onOpen;
  const onPlacementRef = useRef(onPlacementChange);
  onPlacementRef.current = onPlacementChange;

  const clearLongPressTimer = useCallback(() => {
    if (longPressTimer.current) {
      clearTimeout(longPressTimer.current);
      longPressTimer.current = null;
    }
  }, []);

  useEffect(() => clearLongPressTimer, [clearLongPressTimer]);

  useEffect(() => registerShelfLayout(index => {
    const rect = { ...baseRectRef.current, y: finalYRef.current };
    if (!openRef.current) return shelfStripRect(rect, sideRef.current, entriesRef.current.length);
    const height = Math.min(shelfVisibleHeight(), shelfContentHeight(Math.max(entriesRef.current.length, index + 1)));
    const top = shelfBookTop(index);
    const next = Math.max(0, Math.min(top - SHELF_PADDING,
      Math.max(scrollY.current, top + SHELF_BOOK_HEIGHT + SHELF_PADDING - height)));
    scrollY.current = next;
    scrollRef.current?.scrollTo({ y: next, animated: false });
    return bookRectInShelf(rect, index, next);
  }), []);

  const panResponder = useMemo(() => {
    const point = (event: GestureResponderEvent) => {
      const locationX = event.nativeEvent.pageX - baseRectRef.current.x;
      const locationY = event.nativeEvent.pageY - finalYRef.current;
      const index = shelfHitIndex(locationX, locationY, baseRectRef.current.height,
        scrollY.current, entriesRef.current.length);
      return { index, y: locationY, outside: index === null,
        name: index === null ? null : entriesRef.current[index].name };
    };
    const openFile = (index: number) => {
      onOpenRef.current(entriesRef.current[index],
        bookRectInShelf({ ...baseRectRef.current, y: finalYRef.current }, index, scrollY.current));
      setOpen(false);
    };
    const reset = () => {
      clearLongPressTimer();
      gesture.current = initialShelfGesture;
      moving.current = null;
      setHover(null);
      setDragging(false);
    };
    // 拖动结束：位置由上面的 effect 接手，从手指松开的地方滑到边上。
    const glide = () => setReleased(value => value + 1);
    return PanResponder.create({
      onStartShouldSetPanResponder: () => true,
      onPanResponderTerminationRequest: () => false,
      onPanResponderGrant: event => {
        reset();
        endPeek();
        gesture.current = { ...initialShelfGesture, phase: 'pressing' };
        scrollStart.current = scrollY.current;
        const hit = point(event);
        longPressTimer.current = setTimeout(() => {
          if (!openRef.current) {
            // 按住细条：先展开，手指再滑到要看的那份上。
            gesture.current = enterShelfLongPress(gesture.current, 0);
            setOpen(true);
            haptic('longPress');
            return;
          }
          gesture.current = { ...enterShelfLongPress(gesture.current, 0), hoverIndex: hit.index };
          bubbleY.setValue(Math.max(0, Math.min(hit.y - 20, baseRectRef.current.height - 34)));
          setHover(hit);
          haptic('longPress');
        }, SHELF_LONG_PRESS_MS);
      },
      onPanResponderMove: (event, g) => {
        if (gesture.current.phase === 'longpress') {
          const hit = point(event);
          if (hit.index !== null && hit.index !== gesture.current.hoverIndex) haptic('tick');
          bubbleY.setValue(Math.max(0, Math.min(hit.y - 20, baseRectRef.current.height - 34)));
          if (hit.index !== gesture.current.hoverIndex || hit.outside !== gesture.current.outside) setHover(hit);
          gesture.current = { ...gesture.current, hoverIndex: hit.index, outside: hit.outside };
          return;
        }
        if (!moving.current) {
          if (Math.hypot(g.dx, g.dy) <= SHELF_LONG_PRESS_SLOP) return;
          clearLongPressTimer();
          const overflow = openRef.current && shelfContentHeight(entriesRef.current.length) > baseRectRef.current.height;
          moving.current = overflow && Math.abs(g.dy) > Math.abs(g.dx) ? 'scroll' : 'drag';
          if (moving.current === 'drag') {
            posX.stopAnimation();
            posY.stopAnimation();
            setDragging(true);
          }
        }
        if (moving.current === 'scroll') {
          const max = shelfContentHeight(entriesRef.current.length) - baseRectRef.current.height;
          scrollY.current = Math.min(max, Math.max(0, scrollStart.current - g.dy));
          scrollRef.current?.scrollTo({ y: scrollY.current, animated: false });
        } else {
          posX.setValue(baseRectRef.current.x + g.dx);
          posY.setValue(finalYRef.current + g.dy);
        }
      },
      onPanResponderRelease: (event, g) => {
        if (moving.current === 'drag') {
          const snapped = snapShelf({ x: baseRectRef.current.x + g.dx, y: finalYRef.current + g.dy,
            startSide: sideRef.current, viewport: viewportRef.current });
          onPlacementRef.current(snapped.side, Math.max(0, snapped.rect.y - Math.max(10, viewportRef.current.top + 10)));
          haptic('tick');
          glide();
        } else if (moving.current === null) {
          const { index } = point(event);
          if (!openRef.current) {
            haptic('tick');
            setOpen(true);
          } else if (index !== null) openFile(index);
        }
        reset();
      },
      onPanResponderTerminate: () => {
        if (moving.current === 'drag') glide();
        reset();
      },
    });
  }, [clearLongPressTimer, endPeek, posX, posY]);

  if (count === 0) return null;

  // 展开时从停靠的那条边滑出来，收起时滑回去。
  const outward = side === 'end' ? 1 : -1;
  const stripHeight = shelfStripHeight(count);

  return (
    <Animated.View
      pointerEvents="box-none"
      style={[
        styles.anchor,
        { height: baseRect.height, transform: [{ translateX: posX }, { translateY: posY }] },
      ]}
    >
      {EdgeDragArea ? (
        <EdgeDragArea
          pointerEvents="none"
          style={open
            ? { position: 'absolute', left: SHELF_EDGE_MARGIN, top: 0, width: SHELF_WIDTH, height: baseRect.height }
            : [
                styles.strip,
                side === 'end' ? styles.stripEnd : styles.stripStart,
                { top: (baseRect.height - stripHeight) / 2, height: stripHeight },
              ]}
        />
      ) : null}
      <Animated.View
        pointerEvents={open ? 'auto' : 'none'}
        accessibilityElementsHidden={!open}
        importantForAccessibility={open ? 'auto' : 'no-hide-descendants'}
        accessibilityLabel={tr(`小书架，已收纳 ${count} 份文档`)}
        style={[
          styles.shelf,
          { width: baseRect.width, height: baseRect.height, opacity: unfold },
          reduceMotion ? null : { transform: [{ translateX: unfold.interpolate({ inputRange: [0, 1], outputRange: [outward * 32, 0] }) }] },
          dragging ? styles.shelfDragging : null,
        ]}
      >
      <View style={styles.touchArea}>
        <ScrollView
          ref={scrollRef}
          style={styles.scroll}
          contentContainerStyle={{ height: contentHeight }}
          showsVerticalScrollIndicator={false}
          scrollEnabled={false}

        >
          {entries.map((entry, index) => {
            const isHover = hover?.index === index;
            const isActive = activeKey != null && entry.key === activeKey;
            return (
              <View
                key={entry.key}
                style={[
                  styles.bookSlot,
                  // 选中的纸页向架子内侧探出，不被手指挡住。
                  isHover && !reduceMotion ? { transform: [{ translateX: side === 'end' ? -6 : 6 }] } : null,
                  { top: shelfBookTop(index), height: SHELF_BOOK_HEIGHT },
                  index === count - 1 ? { marginBottom: 0 } : null,
                ]}
                accessible
                accessibilityRole="button"
                accessibilityLabel={tr(`书架文档 ${entry.name}`)}
                onAccessibilityTap={() => {
                  onOpen(entry, bookRectInShelf({ ...baseRect, y: finalY }, index, scrollY.current));
                  setOpen(false);
                }}
                accessibilityHint={tr('轻点打开，长按后上下滑动可在多本之间选择')}
              >
                <FilePageGlyph
                  kind={docKindOf(entry.name)}
                  color={pageColor(tv, docKindOf(entry.name))}
                  surface={tv.colors.surfaceElevated}
                  active={isActive || isHover}
                />
              </View>
            );
          })}
        </ScrollView>
        <View {...panResponder.panHandlers} style={StyleSheet.absoluteFill} accessible={false} collapsable={false} />
      </View>
      </Animated.View>

      <Animated.View
        {...panResponder.panHandlers}
        testID="document-shelf-strip"
        collapsable={false}
        pointerEvents={open ? 'none' : 'auto'}
        accessible={!open}
        importantForAccessibility={open ? 'no-hide-descendants' : 'yes'}
        accessibilityRole="button"
        accessibilityLabel={tr(`展开小书架，已收纳 ${count} 份文档`)}
        accessibilityState={{ expanded: open }}
        onAccessibilityTap={() => {
          endPeek();
          setOpen(true);
        }}
        style={[
          styles.strip,
          side === 'end' ? styles.stripEnd : styles.stripStart,
          {
            top: (baseRect.height - stripHeight) / 2,
            height: stripHeight,
            opacity: unfold.interpolate({ inputRange: [0, 1], outputRange: [1, 0] }),
          },
          reduceMotion ? null : { transform: [{ translateX: unfold.interpolate({ inputRange: [0, 1], outputRange: [0, outward * 12] }) }] },
        ]}
      >
        <View style={[styles.stripBar, side === 'end' ? styles.stripBarEnd : styles.stripBarStart]}>
          {entries.slice(0, SHELF_VISIBLE_SLOTS).map(entry => (
            <View key={entry.key} style={[styles.stripMark, { backgroundColor: pageColor(tv, docKindOf(entry.name)) }]} />
          ))}
        </View>
      </Animated.View>

      {/* 长按文件名气泡：跟随手指，不挡手指（放在架子内侧） */}
      {hover && hover.name ? (
        <Animated.View
          pointerEvents="none"
          style={[
            styles.bubbleSlot,
            side === 'end' ? styles.bubbleEnd : styles.bubbleStart,
            { width: Math.min(210, viewport.width - SHELF_WIDTH - 30),
              top: 0, transform: [{translateY: bubbleY}] },
          ]}
          accessibilityLiveRegion="polite"
        >
          <View style={styles.bubble}>
            <Text raw style={styles.bubbleText} numberOfLines={1} ellipsizeMode="middle">
              {hover.name}
            </Text>
          </View>
        </Animated.View>
      ) : null}
    </Animated.View>
  );
}

/** 表格绿、文档用品牌色、文本蓝，其余中性色；都取自主题，深色和换品牌时自动跟随。 */
function pageColor(tv: ReturnType<typeof useTheme>, kind: DocKind): string {
  const C = tv.colors;
  return kind === 'sheet' ? C.success : kind === 'docx' ? C.brand : kind === 'unsupported' ? C.textTertiary : C.blue;
}

function makeStyles(tv: ReturnType<typeof useTheme>) {
  const C = tv.colors;
  return StyleSheet.create({
    // 两边各多出边距，一直盖到屏幕边：安卓会把超出父容器的拖动分给下面的聊天列表。
    anchor: { position: 'absolute', left: -SHELF_EDGE_MARGIN, top: 0, width: SHELF_WIDTH + SHELF_EDGE_MARGIN * 2, overflow: 'visible' },
    // 细条的触控区比看得见的部分宽，一直贴到屏幕边。
    strip: { position: 'absolute', width: SHELF_STRIP_TOUCH_WIDTH },
    stripEnd: { right: 0, alignItems: 'flex-end' },
    stripStart: { left: 0, alignItems: 'flex-start' },
    stripBar: {
      width: SHELF_STRIP_WIDTH,
      height: '100%',
      alignItems: 'center',
      justifyContent: 'center',
      gap: 4,
      backgroundColor: C.surfaceElevated,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.borderStrong,
    },
    stripBarEnd: { borderTopLeftRadius: 7, borderBottomLeftRadius: 7, borderRightWidth: 0 },
    stripBarStart: { borderTopRightRadius: 7, borderBottomRightRadius: 7, borderLeftWidth: 0 },
    stripMark: { width: 4, height: 10, borderRadius: 2 },
    shelf: {
      position: 'absolute',
      left: SHELF_EDGE_MARGIN,
      top: 0,
      borderRadius: SHELF_WIDTH / 2,
      backgroundColor: C.surfaceElevated,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
      elevation: tv.isDark ? 0 : 2,
      shadowColor: tv.isDark ? '#09070E' : '#2E243B',
      shadowOpacity: tv.isDark ? 0 : 0.08,
      shadowRadius: 10,
      shadowOffset: { width: 0, height: 3 },
      overflow: 'visible',
    },
    shelfDragging: {
      shadowOpacity: tv.isDark ? 0.18 : 0.18,
      elevation: 6,
    },
    touchArea: { flex: 1 },
    scroll: { flex: 1 },
    bookSlot: {
      position: 'absolute',
      left: 0,
      width: SHELF_BOOK_WIDTH,
      height: SHELF_BOOK_HEIGHT,
      justifyContent: 'center',
      alignItems: 'center',
    },
    // 定宽的透明外框只负责定位；里面的气泡按文件名长短收放，始终贴着架子。
    bubbleSlot: { position: 'absolute' },
    bubble: {
      maxWidth: '100%',
      minHeight: 32,
      paddingHorizontal: 12,
      paddingVertical: 7,
      borderRadius: 10,
      backgroundColor: C.bgCard,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.borderStrong,
      justifyContent: 'center',
    },
    // 气泡放在架子内侧，不遮住手指所在的纸页。
    bubbleEnd: { right: SHELF_WIDTH + 8, alignItems: 'flex-end' },
    bubbleStart: { left: SHELF_WIDTH + 8, alignItems: 'flex-start' },
    bubbleText: { color: C.text, fontSize: 12, fontWeight: '600' },
  });
}

export { SHELF_BOOK_GAP };
