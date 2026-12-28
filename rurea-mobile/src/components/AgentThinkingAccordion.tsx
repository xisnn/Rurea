/**
 * Rurea × CDS 独立思考折叠面板：
 * - 始终只占一行：思考中显示轻微脉动与动态计时，不自动展开。聊天页贴着底部，每步一开一合整页都会跟着跳；
 * - 用户可随时手动展开/收起或一键复制；展开后高度固定，思考中自动跟到最新一句，手动上翻就停在原处；
 * - 零外露调试符号，全部遵循主题语义色与等宽字体。
 */
import React, { useMemo, useRef, useState } from 'react';
import { ScrollView, StyleSheet, View, type NativeScrollEvent, type NativeSyntheticEvent } from 'react-native';
import { Text } from '../i18n/native';

import { MotionPressable as Pressable } from './MotionPressable';
import { CollapsibleDrawer } from './CollapsibleDrawer';
import { copyTextToClipboard } from './clipboard';
import { WaveDots } from './WaveDots';
import { useMotionPreference } from '../design/motion';
import { useTheme } from '../design/theme';
import { formatThinkingDuration } from '../core/agentR4';
import { distanceFromBottom } from '../core/scrollFollow';

const AT_END_PX = 24;

export function AgentThinkingAccordion({
  thinkingText,
  live = false,
  durationMs,
}: {
  thinkingText: string | null | undefined;
  live?: boolean;
  durationMs?: number | null;
}) {
  const tv = useTheme();
  const styles = useMemo(() => makeStyles(tv), [tv]);
  const [expanded, setExpanded] = useState(false);
  const [copied, setCopied] = useState(false);
  const reduced = useMotionPreference();
  const bodyRef = useRef<ScrollView>(null);
  const followRef = useRef(true);
  // 思考中文字越来越多，框的高度先定死；两步之间停下来也不缩回去，展开着看不会推动下面的正文。
  const fixedRef = useRef(false);
  if (expanded && live) fixedRef.current = true;

  const cleanText = thinkingText?.trim() ?? '';
  if (!cleanText && !live) return null;

  const durationLabel = formatThinkingDuration(durationMs);

  const handleCopy = () => {
    if (!cleanText) return;
    copyTextToClipboard(cleanText);
    setCopied(true);
    setTimeout(() => setCopied(false), 1400);
  };

  const readPosition = ({ nativeEvent }: NativeSyntheticEvent<NativeScrollEvent>) => {
    followRef.current = distanceFromBottom({
      contentHeight: nativeEvent.contentSize.height,
      offsetY: nativeEvent.contentOffset.y,
      viewportHeight: nativeEvent.layoutMeasurement.height,
    }) < AT_END_PX;
  };

  return (
    <View style={styles.wrap}>
      <View style={styles.card}>
        <CollapsibleDrawer plain open={expanded} onToggle={() => {
          followRef.current = true;
          fixedRef.current = false;
          setExpanded(!expanded);
        }}
          accessibilityLabel={expanded ? '收起思考过程' : '展开思考过程'}
          headerStyle={styles.head}
          header={<>
            <View style={styles.headLeft}>
              {live ? (
                <WaveDots size={5} still={reduced} />
              ) : (
                <View style={[styles.doneDot, { backgroundColor: tv.colors.textTertiary }]} />
              )}
              <Text style={styles.title}>{live ? '正在思考' : '思考过程'}</Text>
              {durationLabel ? (
                <View style={styles.durationBadge}>
                  <Text style={styles.durationText}>{durationLabel}</Text>
                </View>
              ) : null}
            </View>
          </>}>
          <View style={styles.body}>
            <ScrollView
              ref={bodyRef}
              nestedScrollEnabled
              style={[styles.bodyScroll, fixedRef.current ? styles.bodyScrollFixed : null]}
              onScrollBeginDrag={() => { followRef.current = false; }}
              onScrollEndDrag={readPosition}
              onMomentumScrollEnd={readPosition}
              onContentSizeChange={() => {
                if (live && followRef.current) bodyRef.current?.scrollToEnd({ animated: false });
              }}
            >
              <Text raw={!!cleanText} selectable style={styles.bodyText}>
                {cleanText || '正在整理推理思路…'}
              </Text>
            </ScrollView>
            {cleanText ? (
              <View style={styles.footerRow}>
                <Pressable
                  onPress={handleCopy}
                  accessibilityRole="button"
                  accessibilityLabel="复制思考过程"
                  style={styles.copyBtn}
                >
                  <Text style={styles.copyBtnText}>{copied ? '✓ 已复制' : '复制'}</Text>
                </Pressable>
              </View>
            ) : null}
          </View>
        </CollapsibleDrawer>
      </View>
    </View>
  );
}

const makeStyles = (tv: ReturnType<typeof useTheme>) => {
  const C = tv.colors;
  return StyleSheet.create({
    wrap: {
      paddingHorizontal: tv.layout.screenPadding,
      marginTop: tv.space.md,
    },
    card: {
      borderRadius: tv.radius.lg,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
      backgroundColor: C.surfaceElevated,
      overflow: 'hidden',
    },
    head: {
      flexDirection: 'row',
      alignItems: 'center',
      justifyContent: 'space-between',
      paddingHorizontal: tv.space.md,
      paddingVertical: tv.space.sm,
      gap: tv.space.sm,
    },
    headLeft: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: tv.space.xs,
      flex: 1,
      minWidth: 0,
    },
    doneDot: {
      width: 6,
      height: 6,
      borderRadius: 3,
    },
    title: {
      color: C.textSecondary,
      fontSize: tv.type.xs,
      fontWeight: '600',
    },
    durationBadge: {
      paddingHorizontal: 6,
      paddingVertical: 1,
      borderRadius: tv.radius.pill,
      backgroundColor: C.bgCard,
      borderWidth: 1,
      borderColor: C.border,
    },
    durationText: {
      color: C.textTertiary,
      fontSize: tv.type.micro,
      fontFamily: 'monospace',
    },
    body: {
      borderTopWidth: StyleSheet.hairlineWidth,
      borderTopColor: C.border,
      paddingHorizontal: tv.space.md,
      paddingVertical: tv.space.sm,
      gap: tv.space.xs,
    },
    bodyScroll: {
      maxHeight: 190,
    },
    bodyScrollFixed: {
      height: 190,
    },
    bodyText: {
      color: C.textSecondary,
      fontSize: tv.type.xs,
      lineHeight: 19,
      fontFamily: 'monospace',
    },
    footerRow: {
      flexDirection: 'row',
      justifyContent: 'flex-end',
    },
    copyBtn: {
      paddingHorizontal: tv.space.sm,
      paddingVertical: 3,
      borderRadius: tv.radius.pill,
      backgroundColor: C.bgCard,
      borderWidth: 1,
      borderColor: C.border,
    },
    copyBtnText: {
      color: C.textSecondary,
      fontSize: tv.type.micro + 0.5,
      fontWeight: '600',
    },
  });
};
