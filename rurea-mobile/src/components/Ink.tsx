/**
 * 手绘风格的几样东西：框、圆、线、图标、标题下的笔痕、梅枝、花瓣、远山和纸。
 *
 * 都由原生的 `RureaInkView` 画，形状在 `InkScenes` 里算。线条是静止的，画一次就留着；
 * 同一个 seed 每次画出来都一样，换一个 seed 就是另一张手画的。
 * 它们垫在内容后面，不接触摸，也不进读屏。
 */
import React, { useMemo } from 'react';
import { Platform, processColor, requireNativeComponent, StyleSheet, View, type StyleProp, type ViewProps, type ViewStyle } from 'react-native';
import { handIconStrokes, type HandIconName } from '../design/handIcons';
import { useHand, type HandLook } from '../design/handLook';

interface NativeInkProps extends ViewProps {
  kind: string;
  seed?: number;
  /** 框和圆的四周留出这么多，给出头的线用 */
  pad?: number;
  /** 圆角、线粗、收笔越过多少、垫色向右错多少、向下错多少、垫色是否另垫一层、有没有气泡尖 */
  look?: readonly number[];
  icon?: readonly number[][];
  tones: Record<string, number>;
  fade?: boolean;
}

const NativeInk =
  Platform?.OS === 'android' && typeof requireNativeComponent === 'function'
    ? requireNativeComponent<NativeInkProps>('RureaInk')
    : null;

const PAD = 8;

interface InkColors {
  line?: string;
  fill?: string;
  shade?: string;
  accent?: string;
}

const toneSets = new WeakMap<HandLook, Map<string, Record<string, number>>>();

/** 原生那边的每种颜色。同样的一组只算一次，重渲染时原生不会以为颜色变了。 */
function tonesOf(hand: HandLook, { line = hand.ink, fill = hand.card, shade = hand.shade, accent = hand.brand }: InkColors) {
  const sets = toneSets.get(hand) ?? new Map<string, Record<string, number>>();
  toneSets.set(hand, sets);
  const key = [line, fill, shade, accent].join();
  let tones = sets.get(key);
  if (!tones) {
    const colors = {
      INK: line, FILL: fill, SHADE: shade, ACCENT: accent, PAPER: hand.paper, SOFT: hand.soft,
      PETAL: hand.petal, PETAL_ALT: hand.petalAlt, HEART: hand.heart, BARK: hand.bark, HILL: hand.mark,
    };
    tones = Object.fromEntries(Object.entries(colors).map(([name, color]) => [name, Number(processColor(color) ?? 0)]));
    sets.set(key, tones);
  }
  return tones;
}

function InkView({ colors = {}, style, ...props }: Omit<NativeInkProps, 'tones'> & { colors?: InkColors }) {
  const hand = useHand();
  if (!hand || !NativeInk) return null;
  return (
    <NativeInk
      {...props}
      tones={tonesOf(hand, colors)}
      pointerEvents="none"
      accessible={false}
      importantForAccessibility="no-hide-descendants"
      style={style}
    />
  );
}

/** 从文字算一个 seed：不同的消息有不同的框，同一条每次都一样。 */
export function inkSeed(text: string): number {
  let seed = text.length;
  for (let i = 0; i < Math.min(text.length, 12); i++) seed = (seed * 31 + text.charCodeAt(i)) % 9973;
  return seed + 1;
}

interface InkFrameProps extends InkColors {
  seed?: number;
  stroke?: number;
  /** 垫色错开多少 */
  slip?: number;
  /** true：卡片下面另垫一层；false：只有一层垫色，和线条错开 */
  lifted?: boolean;
}

/** 垫满父级的框。父级自己不要再有底色和边框。 */
export const InkBox = React.memo(function InkBox({ seed = 1, radius, stroke = 1.5, over = 15, slip = 3, lifted = true, tail = false, ...colors }: InkFrameProps & {
  radius: number;
  over?: number;
  tail?: boolean;
}) {
  const look = useMemo(() => [radius, stroke, over, slip, slip * 1.1, Number(lifted), Number(tail)], [lifted, over, radius, slip, stroke, tail]);
  return <InkView kind="box" seed={seed} pad={PAD} look={look} colors={colors} style={styles.around} />;
});

/** 垫在圆形按钮后面的圆：直径是父级的宽，四周再收进 inset。 */
export const InkRound = React.memo(function InkRound({ seed = 1, stroke = 1.5, slip = 2.6, lifted = true, inset = 0, ...colors }: InkFrameProps & { inset?: number }) {
  const look = useMemo(() => [0, stroke, 0, slip, slip, Number(lifted), 0], [lifted, slip, stroke]);
  return <InkView kind="round" seed={seed} pad={PAD + inset} look={look} colors={colors} style={styles.around} />;
});

export const InkIcon = React.memo(function InkIcon({ name, size, color, stroke, style }: {
  name: HandIconName;
  size: number;
  color: string;
  stroke?: number;
  style?: StyleProp<ViewStyle>;
}) {
  const width = stroke ?? Math.max(1.3, size * 0.078);
  const look = useMemo(() => [0, width, 0, 0, 0, 0, 0], [width]);
  return <InkView kind="icon" seed={name.length * 13 + 5} look={look} icon={handIconStrokes(name)} colors={{ line: color }} style={[{ width: size, height: size, flexShrink: 0 }, style]} />;
});

export const InkStar = ({ size, color }: { size: number; color: string }) =>
  <InkView kind="star" seed={4} colors={{ accent: color }} style={{ width: size, height: size }} />;

/** 标题下面的一道马克笔痕；放在哪、多高由 style 决定。 */
export const InkMark = ({ seed = 1, style }: { seed?: number; style: StyleProp<ViewStyle> }) =>
  <InkView kind="mark" seed={seed} style={[styles.free, style]} />;

/** 一条线，顺着父级给的长边走：横着是行间的细线，竖着是选中那一行左边的一笔。 */
export const InkLine = React.memo(function InkLine({ seed = 1, stroke = 0.9, color, style }: { seed?: number; stroke?: number; color: string; style?: StyleProp<ViewStyle> }) {
  const look = useMemo(() => [0, stroke, 0, 0, 0, 0, 0], [stroke]);
  return <InkView kind="line" seed={seed} look={look} colors={{ line: color }} style={[{ height: 4 }, style]} />;
});

/** 从左边进来的一整张纸，右边是手裁的边。垫满父级，父级自己不要底色，也不要裁切。 */
export const InkPanel = ({ radius, stroke }: { radius: number; stroke: number }) => {
  const look = useMemo(() => [radius, stroke, 0, 0, 0, 0, 0], [radius, stroke]);
  return <InkView kind="panel" seed={6} pad={PAD} look={look} colors={{ fill: 'transparent' }} style={[styles.free, { left: 0, right: -PAD, top: 0, bottom: 0 }]} />;
};

/** 落在空白处的几片花瓣。 */
export const InkPetals = ({ style }: { style?: StyleProp<ViewStyle> }) =>
  <InkView kind="petals" seed={5} style={[styles.free, { width: PETALS.width, height: PETALS.height }, style]} />;

export const InkTwig = ({ style }: { style?: StyleProp<ViewStyle> }) =>
  <InkView kind="twig" seed={7} style={[styles.free, { width: TWIG.width, height: TWIG.height }, style]} />;

export const InkHills = ({ style }: { style?: StyleProp<ViewStyle> }) =>
  <InkView kind="hills" seed={3} style={[styles.free, style]} />;

/**
 * 垫满父级的纸。`sheet` 是整页那一张，每页只有一张；其余的都从它上面裁，纹理接得上。
 * `fade` 让纸向下淡出，盖住滚到头像后面的文字。
 */
export const InkPaper = ({ sheet = false, fade, style }: { sheet?: boolean; fade?: boolean; style?: StyleProp<ViewStyle> }) =>
  <InkView kind={sheet ? 'sheet' : 'paper'} fade={fade} style={style ?? StyleSheet.absoluteFill} />;

/** 梅枝的大小；最下面的 root 藏在输入框后面。与原生 `InkScenes` 里的一致。 */
export const TWIG = { width: 220, height: 140, root: 22 } as const;

export const PETALS = { width: 78, height: 80 } as const;

const styles = StyleSheet.create({
  around: { position: 'absolute', left: -PAD, right: -PAD, top: -PAD, bottom: -PAD },
  free: { position: 'absolute' },
});

/** 手绘风格里小头像外面的一圈线。 */
export function HandRing({ children }: { children: React.ReactNode }) {
  const hand = useHand();
  if (!hand) return <>{children}</>;
  return <View style={{ padding: 2, margin: -2 }}><InkRound seed={8} stroke={1.1} slip={0} lifted={false} line={hand.brand} fill="transparent" />{children}</View>;
}
