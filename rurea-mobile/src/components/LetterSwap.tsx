/**
 * 文字换语言时的过场：旧字从左到右一个个虚化消失，新字再一个个由虚变实。
 * 平时就是一段普通文字；真正的文字一直在底下占位，所以过场前后行高和换行都不动。
 */
import React, { useEffect, useMemo, useState } from 'react';
import { Animated, Easing, StyleSheet, type StyleProp, type TextStyle, View, type ViewStyle } from 'react-native';
import { useMotionPreference } from '../design/motion';
import { Text } from '../i18n/native';

export const LETTERS_OUT_MS = 200;
const LETTERS_IN_MS = 420;
/** 每个字自己的过场占整段时间的多少；其余时间用来错开先后。 */
const LETTER_SHARE = 0.5;

type Phase = 'still' | 'out' | 'in';

/** 宽度正好贴合一行的文字，系统报的换行会多出一行；实际占了几行，以高度为准。 */
export function lettersByLine(lines: readonly { text: string; height: number }[], height: number): string[][] {
  const single = lines.length > 1 && height < lines[0].height * 1.5;
  return (single ? [lines.map(line => line.text).join('')] : lines.map(line => line.text)).map(line => Array.from(line));
}

/** 量不到换行时最多等这么久，然后直接显示新字。 */
const LINES_WAIT_MS = 120;

export function LetterSwap({ text, leaving, style, containerStyle }: {
  text: string;
  /** 马上要换语言：先让现在的字散去。 */
  leaving: boolean;
  style: StyleProp<TextStyle>;
  containerStyle?: StyleProp<ViewStyle>;
}) {
  const reduced = useMotionPreference();
  const [shown, setShown] = useState(text);
  const [phase, setPhase] = useState<Phase>('still');
  if (shown !== text) {
    setShown(text);
    setPhase(reduced ? 'still' : 'in');
  } else if (leaving && phase !== 'out' && !reduced) {
    setPhase('out');
  }
  const progress = useMemo(() => new Animated.Value(0), [phase, shown]);
  // 照着底下那段文字的实际换行来排，过场前后每个字都在原位。
  const [measured, setMeasured] = useState<readonly { text: string; height: number }[]>([]);
  const [height, setHeight] = useState(0);
  const ready = height > 0 && measured.map(line => line.text).join('') === shown;
  const lines = useMemo(() => (ready ? lettersByLine(measured, height) : []), [height, measured, ready]);

  useEffect(() => {
    if (phase === 'still') return;
    if (!ready) {
      const timer = setTimeout(() => setPhase('still'), LINES_WAIT_MS);
      return () => clearTimeout(timer);
    }
    const animation = Animated.timing(progress, {
      toValue: 1, duration: phase === 'out' ? LETTERS_OUT_MS : LETTERS_IN_MS, easing: Easing.linear, useNativeDriver: true,
    });
    animation.start(({ finished }) => { if (finished && phase === 'in') setPhase('still'); });
    return () => animation.stop();
  }, [phase, progress, ready]);

  const total = lines.reduce((sum, line) => sum + line.length, 0);
  let index = 0;
  return (
    <View style={containerStyle}>
      <Text raw style={[style, phase !== 'still' && styles.hidden]}
        onLayout={({ nativeEvent }) => setHeight(nativeEvent.layout.height)}
        onTextLayout={({ nativeEvent }) => setMeasured(nativeEvent.lines)}>
        {shown}
      </Text>
      {phase === 'still' || !ready ? null : (
        // 换一段字就换一批新的视图：动画指令比界面更新先到，沿用旧视图会让旧字闪回来。
        <View key={phase + shown} pointerEvents="none" importantForAccessibility="no-hide-descendants" style={styles.letters}>
          {lines.map((line, lineIndex) => (
            <View key={lineIndex} style={styles.line}>
              {line.map((letter, letterIndex) => {
                const start = total > 1 ? (index / (total - 1)) * (1 - LETTER_SHARE) : 0;
                index += 1;
                return <Letter key={letterIndex} letter={letter} style={style} progress={progress} start={start} entering={phase === 'in'} />;
              })}
            </View>
          ))}
        </View>
      )}
    </View>
  );
}

/** 模糊效果第一次出现时要准备一下；趁菜单开着先画一个几乎看不见的，真正切换时就不顿。 */
export function LetterBlurWarmUp() {
  return (
    <View pointerEvents="none" importantForAccessibility="no-hide-descendants" style={styles.warmUp}>
      <View style={styles.blurred}><Text raw>A</Text></View>
    </View>
  );
}

/** 清晰的字和虚化的字叠在一起，只改透明度：虚化本身是固定的，不用逐帧重算。 */
function Letter({ letter, style, progress, start, entering }: {
  letter: string; style: StyleProp<TextStyle>; progress: Animated.Value; start: number; entering: boolean;
}) {
  const at = (from: number, middle: number, to: number) => progress.interpolate({
    inputRange: [start, start + LETTER_SHARE / 2, start + LETTER_SHARE], outputRange: [from, middle, to], extrapolate: 'clamp',
  });
  return (
    <View>
      <Animated.View style={{ opacity: entering ? at(0, 0.25, 1) : at(1, 0.25, 0) }}>
        <Text raw style={style}>{letter}</Text>
      </Animated.View>
      <Animated.View style={[styles.blurred, { opacity: at(0, 0.8, 0) }]}>
        <Text raw style={style}>{letter}</Text>
      </Animated.View>
    </View>
  );
}

const styles = StyleSheet.create({
  hidden: { opacity: 0 },
  letters: { position: 'absolute', left: 0, top: 0 },
  line: { flexDirection: 'row' },
  warmUp: { position: 'absolute', left: 0, bottom: 0, width: 24, height: 24, opacity: 0.02 },
  blurred: { ...StyleSheet.absoluteFillObject, filter: [{ blur: 3 }] },
});
