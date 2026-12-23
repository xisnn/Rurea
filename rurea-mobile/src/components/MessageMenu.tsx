import React, { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { Animated, Easing, StyleSheet, View } from 'react-native';
import { Text } from '../i18n/native';

import { subscribeTouchStart } from '../core/tapPoint';
import { haptic } from '../design/haptics';
import { MOTION, useMotionPreference } from '../design/motion';
import { useTheme } from '../design/theme';
import { copyTextToClipboard } from './clipboard';
import { LineIcon } from './LineIcon';
import { MotionPressable as Pressable } from './MotionPressable';

export interface MessageMenuTarget {
  text: string;
  /** 手指按住的位置，即触摸事件的 pageX / pageY。 */
  x: number;
  y: number;
  onDelete?: () => void;
}

const HEIGHT = 44;
const EDGE = 12;
const LINGER_MS = 8000;
/** 手指下方留出选字手柄的位置；系统的「复制 / 全选」条在文字上方。 */
const BELOW_FINGER = 48;
/** 下方放不下时，挪到系统条的更上面。 */
const ABOVE_SYSTEM_BAR = 150;
/** 贴着聊天区顶部时系统条会翻到文字下方，浮条再让开一条的高度。 */
const TOP_ZONE = 48;

export function messageMenuTop(y: number, height: number): number {
  const below = y + BELOW_FINGER + (y < TOP_ZONE ? HEIGHT + EDGE * 2 : 0);
  return below + HEIGHT + EDGE <= height ? below : Math.max(EDGE, y - ABOVE_SYSTEM_BAR);
}

/**
 * 按住一条消息时，手指旁边的「复制全文 / 删除」。
 * 放在聊天区最上层：不改变消息高度，也不会落到屏幕外；碰一下别处就收起。
 */
export function MessageMenu({ openRef }: { openRef: React.MutableRefObject<((target: MessageMenuTarget) => void) | null> }) {
  const tv = useTheme();
  const reduced = useMotionPreference();
  const styles = useMemo(() => makeStyles(tv), [tv]);
  const host = useRef<View>(null);
  const fade = useRef(new Animated.Value(0)).current;
  const [target, setTarget] = useState<MessageMenuTarget | null>(null);
  const [copied, setCopied] = useState(false);
  const [size, setSize] = useState({ width: 0, height: 0 });
  const [barWidth, setBarWidth] = useState(0);
  /** 这次按下落在浮条自己身上。触摸先到子视图再到页面根，所以能赶在收起之前记下。 */
  const inside = useRef(false);

  useLayoutEffect(() => {
    openRef.current = (next) => {
      // 用 measure 的 page 坐标，和触摸事件同一个起点；measureInWindow 在 Android 上会少算一个状态栏。
      host.current?.measure((_x, _y, _width, _height, left, top) => {
        haptic('longPress');
        setCopied(false);
        setTarget({ ...next, x: next.x - left, y: next.y - top });
      });
    };
    return () => { openRef.current = null; };
  }, [openRef]);

  useEffect(() => {
    if (!target) return;
    fade.setValue(reduced ? 1 : 0);
    if (!reduced) {
      Animated.timing(fade, { toValue: 1, duration: MOTION.enter, easing: Easing.out(Easing.cubic), useNativeDriver: true }).start();
    }
    const stopListening = subscribeTouchStart(() => {
      if (inside.current) inside.current = false;
      else setTarget(null);
    });
    // 点系统的「复制 / 全选」条时页面收不到触摸，所以到点自己收起。
    const timer = setTimeout(() => setTarget(null), LINGER_MS);
    return () => { stopListening(); clearTimeout(timer); };
  }, [fade, reduced, target]);

  useEffect(() => {
    if (!copied) return;
    const timer = setTimeout(() => setTarget(null), 900);
    return () => clearTimeout(timer);
  }, [copied]);

  const canCopy = Boolean(target?.text.trim());
  const show = target && (canCopy || target.onDelete);
  return (
    <View ref={host} pointerEvents="box-none" style={StyleSheet.absoluteFill} collapsable={false}
      onLayout={({ nativeEvent: { layout } }) => setSize({ width: layout.width, height: layout.height })}>
      {show ? (
        <Animated.View
          onTouchStart={() => { inside.current = true; }}
          onLayout={({ nativeEvent: { layout } }) => setBarWidth(layout.width)}
          style={[styles.bar, {
            top: messageMenuTop(target.y, size.height),
            left: Math.min(Math.max(EDGE, target.x - barWidth / 2), Math.max(EDGE, size.width - barWidth - EDGE)),
            // 第一帧还不知道自己多宽，量好再露面。
            opacity: barWidth ? fade : 0,
            transform: [{ translateY: fade.interpolate({ inputRange: [0, 1], outputRange: [6, 0] }) }],
          }]}
        >
          {canCopy ? (
            <Pressable accessibilityRole="button" accessibilityLabel="复制全文" feedback="opacity" style={styles.item}
              onPress={() => { if (copyTextToClipboard(target.text)) setCopied(true); }}>
              <LineIcon name={copied ? 'check' : 'clipboard'} size={16} color={copied ? tv.colors.brand : tv.colors.text} />
              <Text style={[styles.label, copied && { color: tv.colors.brand }]}>{copied ? '已复制' : '复制全文'}</Text>
            </Pressable>
          ) : null}
          {canCopy && target.onDelete ? <View style={styles.divider} /> : null}
          {target.onDelete ? (
            <Pressable accessibilityRole="button" accessibilityLabel="删除这条消息" feedback="opacity" style={styles.item}
              onPress={() => { target.onDelete?.(); setTarget(null); }}>
              <LineIcon name="trash" size={16} color={tv.colors.danger} />
              <Text style={[styles.label, { color: tv.colors.danger }]}>删除</Text>
            </Pressable>
          ) : null}
        </Animated.View>
      ) : null}
    </View>
  );
}

function makeStyles(tv: ReturnType<typeof useTheme>) {
  const C = tv.colors;
  return StyleSheet.create({
    bar: {
      position: 'absolute', height: HEIGHT, flexDirection: 'row', alignItems: 'center', borderRadius: HEIGHT / 2, paddingHorizontal: 6,
      backgroundColor: C.surfaceElevated, borderWidth: StyleSheet.hairlineWidth, borderColor: C.borderStrong,
      shadowColor: '#1E172B', shadowOpacity: 0.16, shadowRadius: 14, shadowOffset: { width: 0, height: 5 }, elevation: 6,
    },
    item: { height: HEIGHT, flexDirection: 'row', alignItems: 'center', gap: 6, paddingHorizontal: 12 },
    label: { color: C.text, fontSize: tv.type.sm, fontWeight: '500' },
    divider: { width: StyleSheet.hairlineWidth, height: 18, backgroundColor: C.borderStrong },
  });
}
