import React, { useLayoutEffect, useRef, useState } from 'react';
import { StyleSheet, View, type StyleProp, type ViewStyle } from 'react-native';
import { Text } from '../i18n/native';
import { HIG_ROW_MIN_HEIGHT, HIG_ROW_PADDING_H, HIG_ROW_TITLE_SIZE } from '../design/higLayout';
import { useTheme } from '../design/theme';
import { MotionPressable } from './MotionPressable';
import { useReveal } from './useReveal';

export function CollapsibleDrawer({ title, subtitle, header, headerStyle, accessibilityLabel, accessibilityHint, testID, open, onToggle, disabled = false, plain = false, overlay, style, children }: {
  title?: string;
  header?: React.ReactNode;
  headerStyle?: StyleProp<ViewStyle>;
  accessibilityHint?: string;
  testID?: string;
  subtitle?: string;
  accessibilityLabel?: string;
  open: boolean;
  onToggle: () => void;
  disabled?: boolean;
  /** 展开后不垫底色，只在按住时有反馈。底色是半透明的，抽屉套抽屉会越叠越深。 */
  plain?: boolean;
  overlay?: React.ReactNode;
  style?: StyleProp<ViewStyle>;
  children: React.ReactNode;
}) {
  const { colors } = useTheme();
  const reveal = useReveal(open);
  const { visible, natural, View: RevealView } = reveal;
  const [pressed, setPressed] = useState(false);
  // 关闭时上层可能已经清空预览，保留内容到退出结束。
  const lastBody = useRef<React.ReactNode>(null);
  useLayoutEffect(() => {
    if (open || !visible) lastBody.current = open ? children : null;
  }, [children, open, visible]);

  return (
    <View style={[styles.clip, style, ((visible && !plain) || pressed) && { backgroundColor: pressed ? colors.fillControl : colors.brandWash }]}>
      {overlay}
      <MotionPressable accessibilityRole="button" accessibilityLabel={accessibilityLabel ?? title}
        testID={testID} accessibilityHint={accessibilityHint}
        accessibilityState={{ expanded: open, disabled }} feedback="none" disabled={disabled}
        onPressIn={() => setPressed(true)} onPressOut={() => setPressed(false)} onPress={onToggle}
        style={[styles.header, headerStyle, disabled && { opacity: 0.5 }]}>
        {header ?? <View style={styles.heading}>
          <Text style={[styles.title, { color: colors.text }]}>{title}</Text>
          {!!subtitle && <Text style={[styles.subtitle, { color: colors.textTertiary }]}>{subtitle}</Text>}
        </View>}
        <RevealView accessible={false} style={reveal.chevronStyle}>
          <View style={[styles.chevron, { borderColor: colors.textSecondary }]} />
        </RevealView>
      </MotionPressable>
      {visible && (
        <RevealView key={natural ? 'natural' : 'clipped'} pointerEvents={open ? 'auto' : 'none'} accessibilityElementsHidden={!open}
          importantForAccessibility={open ? 'auto' : 'no-hide-descendants'}
          style={[styles.clip, reveal.clipStyle]}>
          <View collapsable={false} style={!natural && styles.measure} onLayout={reveal.onLayout}>
            <RevealView style={reveal.shiftStyle}>
              {open ? children : lastBody.current}
            </RevealView>
          </View>
        </RevealView>
      )}
    </View>
  );
}

const styles = StyleSheet.create({
  clip: { overflow: 'hidden' },
  header: { minHeight: HIG_ROW_MIN_HEIGHT, paddingHorizontal: HIG_ROW_PADDING_H, paddingVertical: 12, flexDirection: 'row', alignItems: 'center', gap: 12 },
  heading: { flex: 1, gap: 4 },
  title: { fontSize: HIG_ROW_TITLE_SIZE, fontWeight: '500' },
  subtitle: { fontSize: 12, lineHeight: 17 },
  chevron: { width: 9, height: 9, marginHorizontal: 3, borderRadius: 1, borderRightWidth: 1.6, borderBottomWidth: 1.6, transform: [{ translateY: -2 }, { rotate: '45deg' }] },
  measure: { position: 'absolute', top: 0, left: 0, right: 0 },
});
