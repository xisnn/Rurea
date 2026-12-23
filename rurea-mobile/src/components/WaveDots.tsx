import React, { useEffect, useRef } from 'react';
import { Animated, Easing, StyleSheet, View } from 'react-native';

import { useTheme } from '../design/theme';

const CYCLE_MS = 1200;
const DIM = 0.3;
const LIT = 0.95;
/** 三个点依次亮起：一轮进度 0→3，每个点占其中一格。 */
const WAVES = [
  { inputRange: [0, 0.5, 1, 3], outputRange: [DIM, LIT, DIM, DIM] },
  { inputRange: [0, 1, 1.5, 2, 3], outputRange: [DIM, DIM, LIT, DIM, DIM] },
  { inputRange: [0, 2, 2.5, 3], outputRange: [DIM, DIM, LIT, DIM] },
];

/**
 * 「进行中」的三个点。动画由原生驱动，不经过 React 状态，
 * 所以外面的步骤列表、正文不会跟着它反复重画。
 */
export const WaveDots = React.memo(function WaveDots({ size = 4.5, gap = 3, still = false }: {
  size?: number;
  gap?: number;
  /** 减少动态效果：三个点常亮。 */
  still?: boolean;
}) {
  const { colors } = useTheme();
  const phase = useRef(new Animated.Value(0)).current;

  useEffect(() => {
    if (still) return;
    phase.setValue(0);
    const loop = Animated.loop(Animated.timing(phase, {
      toValue: 3, duration: CYCLE_MS, easing: Easing.linear, useNativeDriver: true, isInteraction: false,
    }));
    loop.start();
    return () => loop.stop();
  }, [phase, still]);

  return (
    <View style={[styles.row, { gap }]} accessible={false}>
      {WAVES.map((wave, idx) => (
        <Animated.View
          key={idx}
          style={{
            width: size,
            height: size,
            borderRadius: size / 2,
            backgroundColor: idx === 1 ? colors.gold : colors.brand,
            opacity: still ? LIT : phase.interpolate(wave),
          }}
        />
      ))}
    </View>
  );
});

const styles = StyleSheet.create({
  row: { flexDirection: 'row', alignItems: 'center' },
});
