import React, { useMemo } from 'react';
import { StyleSheet, View, type StyleProp, type ViewStyle } from 'react-native';

import { useHand } from '../design/handLook';
import { layoutLineIcon, type LineIconName } from '../design/lineIcons';
import { InkIcon } from './Ink';

/** 统一的线条图标。含义由旁边的文字或按钮的读屏标签说明，图标本身不进读屏。 */
export const LineIcon = React.memo(function LineIcon({ name, size = 20, color, style }: {
  name: LineIconName;
  size?: number;
  color: string;
  style?: StyleProp<ViewStyle>;
}) {
  const hand = Boolean(useHand());
  const parts = useMemo(() => (hand ? [] : layoutLineIcon(name, size, color)), [color, hand, name, size]);
  if (hand) return <InkIcon name={name} size={size} color={color} style={style} />;
  return (
    <View
      accessible={false}
      importantForAccessibility="no-hide-descendants"
      pointerEvents="none"
      style={[styles.box, { width: size, height: size }, style]}
    >
      {parts.map((part, index) => <View key={index} style={part} />)}
    </View>
  );
});

const styles = StyleSheet.create({
  box: { flexShrink: 0 },
});
