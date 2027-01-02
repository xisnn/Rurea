/**
 * Rurea C1 增量流式输出正文（CDS 无框编辑体）：
 * - 打字机增量文本 + 陶土品牌色光标（尊重 reduceMotion，无障碍时不闪烁）；
 * - 顶部状态行采用 CDS 三点安静脉冲与柔和无边框「停止」按钮，随时可中断在途流式响应；
 * - 完成落盘前的 `settling` 过渡态与 `AssistantBubble` 视觉齐平，消除完成瞬间闪烁。
 */
import React, { useEffect, useMemo, useState } from 'react';
import { StyleSheet, View, type TextStyle } from 'react-native';
import { Text } from '../i18n/native';

import { MotionPressable as Pressable } from './MotionPressable';
import { MarkdownView } from './MarkdownView';
import { RureaLiveAvatar } from './RureaLiveAvatar';
import { WaveDots } from './WaveDots';
import { HAND_CLEAR, useHand, type HandLook } from '../design/handLook';
import { useTheme } from '../design/theme';
import { HandRing, InkBox } from './Ink';
import type { StreamingBubbleMode } from '../core/agentStream';

import { handFace, typography } from '../design/typography';

export const STREAM_CURSOR = '▍';
const CURSOR_BLINK_MS = 530;
const ReplyMarkdown = React.memo(MarkdownView);

/** 光标自己闪，不带着整段正文一起重渲染。 */
function StreamCursor({ still, style, offStyle }: { still: boolean; style: TextStyle; offStyle: TextStyle }) {
  const [on, setOn] = useState(true);
  useEffect(() => {
    setOn(true);
    if (still) return;
    const timer = setInterval(() => setOn((prev) => !prev), CURSOR_BLINK_MS);
    return () => clearInterval(timer);
  }, [still]);
  return <Text accessible={false} style={[style, on ? null : offStyle]}>{STREAM_CURSOR}</Text>;
}

export function AgentStreamingBubble({
  mode,
  statusLabel,
  text,
  checking = false,
  showCursor,
  canStop,
  stopDisabled = false,
  reduceMotion = false,
  avatarValue,
  onStop,
}: {
  mode: Exclude<StreamingBubbleMode, 'hidden'>;
  statusLabel: string;
  text: string;
  /** 这段话没通过核对，正在重来：淡着显示，别让人当成定论。 */
  checking?: boolean;
  showCursor: boolean;
  canStop: boolean;
  stopDisabled?: boolean;
  reduceMotion?: boolean;
  avatarValue?: string;
  onStop?: () => void;
}) {
  const tv = useTheme();
  const hand = useHand();
  const styles = useMemo(() => makeStyles(tv, hand), [hand, tv]);

  if (mode === 'settling') {
    return (
      <View style={styles.row}>
        <View style={styles.editorialWrap}>
          <View style={styles.settledHeader}>
            <HandRing>
              <RureaLiveAvatar
                variant="compact"
                size={18}
                avatarValue={avatarValue}
                reduceMotionOverride={reduceMotion}
              />
            </HandRing>
            <Text style={styles.label}>{statusLabel}</Text>
          </View>
          <ReplyMarkdown text={text} inset={false} reply />
        </View>
      </View>
    );
  }

  return (
    <View style={styles.row}>
      <View style={styles.editorialWrap}>
        <View style={styles.headerRow}>
          <View style={styles.statusGroup}>
            <HandRing>
              <RureaLiveAvatar
                variant="compact"
                size={18}
                active={mode !== 'stopping'}
                avatarValue={avatarValue}
                reduceMotionOverride={reduceMotion}
              />
            </HandRing>
            <WaveDots gap={3.5} still={reduceMotion} />
            <Text style={styles.statusText} numberOfLines={1}>{statusLabel}</Text>
            {showCursor && text.length > 0 ? (
              <StreamCursor still={reduceMotion} style={styles.cursor} offStyle={styles.cursorOff} />
            ) : null}
          </View>
          {canStop && onStop ? (
            <Pressable
              onPress={onStop}
              disabled={stopDisabled}
              accessibilityRole="button"
              accessibilityLabel="停止当前回答"
              accessibilityState={{ disabled: stopDisabled }}
              hitSlop={6}
              style={[styles.stopBtn, stopDisabled ? styles.muted : null]}
            >
              {hand ? <InkBox seed={6} radius={14} stroke={1.1} over={8} slip={2} lifted={false} line={hand.soft} fill={hand.wash} /> : null}
              <View style={styles.stopDot} />
              <Text style={styles.stopText}>停止</Text>
            </Pressable>
          ) : null}
        </View>
        {text.length > 0 ? (
          <View accessibilityLiveRegion="polite" style={checking ? styles.muted : null}>
            <ReplyMarkdown text={text} inset={false} reply />
          </View>
        ) : null}
      </View>
    </View>
  );
}

function makeStyles(tv: ReturnType<typeof useTheme>, hand: HandLook | null) {
  const C = tv.colors;
  return StyleSheet.create({
    row: { paddingHorizontal: tv.layout.screenPadding, marginTop: tv.space.turnGap, alignItems: 'flex-start' },
    editorialWrap: {
      width: '100%',
      paddingHorizontal: tv.layout.assistantInset,
    },
    settledHeader: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: tv.space.sm,
      marginBottom: tv.space.sm,
    },
    label: {
      color: C.textSecondary,
      ...typography.meta,
      fontWeight: '500',
      ...(hand ? { ...handFace, color: hand.soft, fontSize: 14 } : null),
    },
    headerRow: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 10, marginBottom: tv.space.sm },
    statusGroup: { flexDirection: 'row', alignItems: 'center', gap: 8, flexShrink: 1 },
    statusText: { lineHeight: typography.meta.lineHeight, color: C.textSecondary, fontSize: tv.type.xs, fontWeight: '500', flexShrink: 1, ...(hand ? { ...handFace, color: hand.soft, fontSize: 13 } : null) },
    stopBtn: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: 5,
      minHeight: 28,
      marginVertical: -5,
      paddingHorizontal: 10,
      borderRadius: tv.radius.pill,
      backgroundColor: hand ? HAND_CLEAR : C.fillControl,
      borderWidth: hand ? 0 : StyleSheet.hairlineWidth,
      borderColor: C.border,
    },
    stopDot: { width: 6, height: 6, borderRadius: 1.5, backgroundColor: C.danger },
    stopText: { color: C.danger, fontSize: tv.type.xs, fontWeight: '600' },
    cursor: { ...typography.meta, color: C.brand, fontWeight: '700' },
    cursorOff: { opacity: 0 },
    muted: { opacity: 0.5 },
  });
}
