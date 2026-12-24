/**
 * 顶栏：标题 + 可选返回 / 右侧操作。
 *
 * 视觉：背景与内容同色，靠底部细描边分隔；安全区自动适配。
 */
import React, { useMemo } from 'react';
import { StyleSheet, View } from 'react-native';
import { Text } from '../i18n/native';
import { MotionPressable as Pressable } from './MotionPressable';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { HAND_CLEAR, useHand, type HandLook } from '../design/handLook';
import { useTheme } from '../design/theme';
import { handFace, typography } from '../design/typography';
import { useNav } from '../nav/NavHost';
import { InkMark, InkPaper } from './Ink';
import { LineIcon } from './LineIcon';

export function Header({
  title,
  subtitle,
  metadata,
  right,
  showBack,
  onBack,
  compact,
}: {
  title: string;
  subtitle?: string;
  metadata?: React.ReactNode;
  right?: React.ReactNode;
  showBack?: boolean;
  /** 自己接管返回（例如设置内部多层页面）；不给就走导航栈 */
  onBack?: () => void;
  compact?: boolean;
}) {
  const tv = useTheme();
  const insets = useSafeAreaInsets();
  const nav = useNav();
  const back = showBack ?? (onBack ? true : nav.canGoBack);
  const hand = useHand();
  const styles = useMemo(() => makeStyles(tv, hand), [hand, tv]);
  const goBack = onBack ?? nav.pop;

  return (
    <View style={[styles.wrap, { paddingTop: insets.top + (compact ? 4 : 8) }]}>
      <View style={styles.row}>
        {back ? (
          <Pressable
            onPress={goBack}
            accessibilityRole="button"
            accessibilityLabel="返回上一页"
            feedback="icon"
            style={styles.backBtn}
            hitSlop={12}
          >
            {hand ? <LineIcon name="back" size={24} color={hand.brand} /> : <Text style={styles.backIcon}>‹</Text>}
          </Pressable>
        ) : null}

        <View style={styles.titleGroup}>
          {hand ? <InkMark seed={2} style={styles.mark} /> : null}
          <Text fit accessibilityRole="header" style={[styles.title, compact && styles.titleCompact]} numberOfLines={1}>
            {title}
          </Text>
          {subtitle ? (
            <Text style={styles.subtitle} numberOfLines={1}>
              {subtitle}
            </Text>
          ) : null}
          {metadata}
        </View>

        {right ? <View style={styles.right}>{right}</View> : null}
      </View>
      {/* 往上滚的内容在标题下面淡进纸里，不用一条线切开。 */}
      {hand ? <InkPaper fade style={styles.fade} /> : null}
    </View>
  );
}

/** 标题下面那段渐隐的高度；页面内容要让出 `HAND_HEADER_ROOM`，停在顶上时才不会被盖住。 */
const FADE = 16;
export const HAND_HEADER_ROOM = 18;

function makeStyles(tv: ReturnType<typeof useTheme>, hand: HandLook | null) {
  const { colors, layout, radius, space, type } = tv;
  return StyleSheet.create({
    wrap: {
      backgroundColor: colors.bg,
      paddingBottom: space.sm,
      borderBottomWidth: StyleSheet.hairlineWidth,
      borderBottomColor: colors.border,
      ...(hand ? { backgroundColor: HAND_CLEAR, borderBottomWidth: 0, paddingBottom: 0, zIndex: 1 } : null),
    },
    fade: { position: 'absolute', left: 0, right: 0, bottom: -FADE, height: FADE },
    mark: { left: -5, right: -6, bottom: 1, height: 12 },
    row: {
      minHeight: layout.controlHeight,
      flexDirection: 'row',
      alignItems: 'center',
      gap: space.xs,
      paddingHorizontal: layout.screenPadding,
    },
    backBtn: {
      width: layout.controlHeight,
      height: layout.controlHeight,
      marginLeft: -space.md,
      borderRadius: radius.pill,
      alignItems: 'center',
      justifyContent: 'center',
    },
    backIcon: { color: colors.brand, fontSize: 30, marginTop: -4 },
    // 手绘时标题只占自己那么宽，笔痕才跟得上字。
    titleGroup: hand ? { flexShrink: 1, minWidth: 0, marginRight: 'auto' } : { flex: 1, minWidth: 0 },
    title: { ...typography.heading, color: colors.text, ...(hand ? { ...handFace, color: hand.ink, fontSize: 22 } : null) },
    titleCompact: { ...typography.reading },
    subtitle: { color: colors.textSecondary, fontSize: type.xs, marginTop: 1 },
    right: { maxWidth: '48%', flexShrink: 0, alignItems: 'flex-end', justifyContent: 'center' },
  });
}
