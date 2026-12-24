/**
 * 设置里的一张卡片。
 *
 * 平时就是调用方给的样式；手绘风格时底色和边框不画了，换成 Ink 画的细线框。
 * 外层只管位置（外边距、层级），里层管底色、圆角和裁切：框线要画到卡片外面一点，
 * 里面的行按下时又要收在圆角里。两种风格的层次一样，切换时里面的内容不会重新挂载。
 */
import React, { useId, useMemo } from 'react';
import { StyleSheet, View, type StyleProp, type ViewProps, type ViewStyle } from 'react-native';
import { HAND_CLEAR, useHand } from '../design/handLook';
import { InkBox, inkSeed } from './Ink';

const PLACE = new Set(['alignSelf', 'flex', 'flexGrow', 'flexShrink', 'flexBasis', 'width', 'maxWidth', 'position', 'left', 'right', 'top', 'bottom', 'zIndex', 'opacity']);
const isPlace = (key: string) => key.startsWith('margin') || PLACE.has(key);
/** 底色和边框由 Ink 画，卡片自己的清空。 */
const bare = ([key, value]: [string, unknown]) =>
  key === 'backgroundColor' ? [key, HAND_CLEAR] : /^border.*Width$/.test(key) ? [key, 0] : [key, value];

export function splitCardStyle(style: StyleProp<ViewStyle>, drawn: boolean): [ViewStyle, ViewStyle] {
  const entries = Object.entries(StyleSheet.flatten(style) ?? {});
  return [
    Object.fromEntries(entries.filter(([key]) => isPlace(key))),
    Object.fromEntries(entries.filter(([key]) => !isPlace(key)).map((entry) => (drawn ? bare(entry) : entry))),
  ];
}

export function HandCard({ style, line, shade, over = false, children, ...props }: ViewProps & {
  /** 框线和垫色；不给就是设置页通用的浅墨 */
  line?: string;
  shade?: string;
  /** 里面有铺满整张卡片的画时，框线要画在它上面 */
  over?: boolean;
}) {
  const hand = useHand();
  const id = useId();
  const [place, body] = splitCardStyle(style, Boolean(hand));
  const radius = typeof body.borderRadius === 'number' ? body.borderRadius : 16;
  const frame = useMemo(() => ({ seed: inkSeed(id), radius, stroke: 1.2, over: 11, slip: 2.1 }), [id, radius]);
  const ink = line ?? hand?.edge;
  return (
    <View {...props} style={place}>
      {hand ? <InkBox {...frame} line={over ? 'transparent' : ink} shade={shade} /> : null}
      <View style={body}>{children}</View>
      {hand && over ? <InkBox {...frame} line={ink} fill="transparent" shade="transparent" /> : null}
    </View>
  );
}
