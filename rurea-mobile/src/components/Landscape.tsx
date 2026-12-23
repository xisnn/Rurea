/**
 * 设置页预览区底部的小风景：换语言时从分隔线后面一层层升起，停一会儿再沉下去。
 * 中文是山水和祈年殿，日语是富士山和鸟居，英语是伦敦；图都是自己画的。
 */
import React, { useEffect, useMemo, useState } from 'react';
import { AppState, Animated, Easing, Image, type ImageSourcePropType, StyleSheet, View } from 'react-native';
import { useMotionPreference } from '../design/motion';
import type { UiLanguage } from '../i18n/uiSettings';

/** 画布 320 × 128；每层只存有内容的那一块，box 是它在画布上的位置。 */
const CANVAS = { width: 320, height: 128 };
const LAYERS: Record<UiLanguage, { image: ImageSourcePropType; box: [number, number, number, number] }[]> = {
  zh: [
    { image: require('./landscapes/zh-0.webp'), box: [69, 27, 34, 34] },
    { image: require('./landscapes/zh-1.webp'), box: [0, 53, 320, 75] },
    { image: require('./landscapes/zh-2.webp'), box: [0, 83, 320, 45] },
    { image: require('./landscapes/zh-3.webp'), box: [204, 35, 94, 93] },
    { image: require('./landscapes/zh-4.webp'), box: [0, 40, 320, 88] },
  ],
  ja: [
    { image: require('./landscapes/ja-0.webp'), box: [73, 31, 38, 38] },
    { image: require('./landscapes/ja-1.webp'), box: [82, 29, 238, 99] },
    { image: require('./landscapes/ja-2.webp'), box: [0, 101, 320, 27] },
    { image: require('./landscapes/ja-3.webp'), box: [125, 70, 70, 58] },
    { image: require('./landscapes/ja-4.webp'), box: [0, 53, 320, 75] },
  ],
  en: [
    { image: require('./landscapes/en-0.webp'), box: [0, 74, 320, 54] },
    { image: require('./landscapes/en-1.webp'), box: [69, 27, 86, 101] },
    { image: require('./landscapes/en-2.webp'), box: [170, 91, 88, 37] },
    { image: require('./landscapes/en-3.webp'), box: [248, 0, 40, 128] },
    { image: require('./landscapes/en-4.webp'), box: [0, 42, 320, 86] },
  ],
};
const RISE_MS = 850;
const STAGGER_MS = 70;
const STAY_MS = 4000;
const SINK_MS = 500;
const PETALS = [{ x: 262, y: 14, delay: 0 }, { x: 236, y: 6, delay: 0.18 }, { x: 292, y: 20, delay: 0.34 }];

export const landscapeHeight = (width: number) => Math.round((width * CANVAS.height) / CANVAS.width);

/** run 每加一就重新演一遍。 */
export function Landscape({ language, run, width, dark }: { language: UiLanguage; run: number; width: number; dark: boolean }) {
  const reduced = useMotionPreference();
  const [gone, setGone] = useState(false);
  const stage = useMemo(() => ({
    layers: LAYERS[language].map(() => new Animated.Value(0)), petals: new Animated.Value(0),
  }), [language, run]);
  const scale = width / CANVAS.width;

  useEffect(() => {
    if (!width) return;
    setGone(false);
    if (reduced) {
      // 减少动态效果时直接摆在那里，不升不落。
      stage.layers.forEach(value => value.setValue(1));
      return;
    }
    const rise = Animated.stagger(STAGGER_MS, stage.layers.map(value => Animated.timing(value, {
      toValue: 1, duration: RISE_MS, easing: Easing.bezier(0.16, 1, 0.3, 1), useNativeDriver: true, isInteraction: false,
    })));
    const drift = Animated.timing(stage.petals, {
      toValue: 1, duration: RISE_MS + STAY_MS, easing: Easing.linear, useNativeDriver: true, isInteraction: false,
    });
    const sink = Animated.parallel(stage.layers.map(value => Animated.timing(value, {
      toValue: 0, duration: SINK_MS, easing: Easing.bezier(0.5, 0, 0.8, 0.4), useNativeDriver: true, isInteraction: false,
    })));
    rise.start();
    drift.start();
    const leave = setTimeout(() => sink.start(({ finished }) => { if (finished) setGone(true); }), RISE_MS + STAY_MS);
    // 切到后台就收场，回来时不接着演半截。
    const state = AppState.addEventListener('change', next => { if (next !== 'active') setGone(true); });
    return () => { clearTimeout(leave); state.remove(); rise.stop(); drift.stop(); sink.stop(); };
  }, [reduced, stage, width]);

  if (!width || gone) return null;
  const height = landscapeHeight(width);
  return (
    <View
      pointerEvents="none"
      accessible={false}
      importantForAccessibility="no-hide-descendants"
      needsOffscreenAlphaCompositing={dark}
      style={[styles.stage, { height, opacity: dark ? 0.8 : 1 }]}
    >
      {LAYERS[language].map(({ image, box: [x, y, w, h] }, index) => (
        <Animated.View
          key={`${language}-${index}`}
          style={[styles.layer, {
            left: x * scale, top: y * scale, width: w * scale, height: h * scale,
            transform: [{ translateY: stage.layers[index]!.interpolate({ inputRange: [0, 1], outputRange: [(CANVAS.height - y) * scale + 2, 0] }) }],
          }]}
        >
          <Image source={image} fadeDuration={0} style={styles.image} />
        </Animated.View>
      ))}
      {language === 'ja' && !reduced ? PETALS.map(({ x, y, delay }) => (
        <Animated.View
          key={x}
          style={[styles.petal, {
            left: x * scale, top: y * scale, width: 6 * scale, height: 4 * scale, borderRadius: 3 * scale,
            opacity: stage.petals.interpolate({ inputRange: [delay, delay + 0.08, delay + 0.5, delay + 0.6], outputRange: [0, 1, 1, 0], extrapolate: 'clamp' }),
            transform: [
              { translateX: stage.petals.interpolate({ inputRange: [delay, delay + 0.6], outputRange: [0, -34 * scale], extrapolate: 'clamp' }) },
              { translateY: stage.petals.interpolate({ inputRange: [delay, delay + 0.6], outputRange: [0, 96 * scale], extrapolate: 'clamp' }) },
              { rotate: stage.petals.interpolate({ inputRange: [delay, delay + 0.6], outputRange: ['-20deg', '160deg'], extrapolate: 'clamp' }) },
            ],
          }]}
        />
      )) : null}
    </View>
  );
}

const styles = StyleSheet.create({
  stage: { position: 'absolute', left: 0, right: 0, bottom: 0, overflow: 'hidden' },
  layer: { position: 'absolute' },
  image: { width: '100%', height: '100%' },
  petal: { position: 'absolute', backgroundColor: '#EFA6B8' },
});
