/**
 * 手绘风格的颜色。
 *
 * 颜色从当前主题推出来：墨线是正文色掺一点品牌色，垫色是纸色掺一点品牌的淡彩，
 * 所以浅色、暖白、深色和两套品牌都各有一套，不用另写色板。
 */
import React, { createContext, useContext, useMemo, useSyncExternalStore } from 'react';
import { getInterfaceLookSnapshot, subscribeInterfaceLook } from '../core/interfaceLook';
import { useTheme, type Theme } from './theme';

export interface HandLook {
  /** 纸 */
  paper: string;
  /** 主要的墨线 */
  ink: string;
  /** 次要的字和图标 */
  soft: string;
  /** 设置页的框线：框多，用浅一点的墨 */
  edge: string;
  /** 行与行之间的细线 */
  rule: string;
  brand: string;
  /** 卡片的底色 */
  card: string;
  /** 卡片下面错开的一层 */
  shade: string;
  /** 用户气泡的垫色 */
  bubble: string;
  /** 小圆和胶囊的垫色 */
  wash: string;
  /** 标题下的马克笔痕迹、远山 */
  mark: string;
  petal: string;
  petalAlt: string;
  heart: string;
  bark: string;
  isDark: boolean;
}

/**
 * 手绘时清掉的底色。不能写 'transparent'：原生视图一开始是全透明的 0，后来再上色就丢了圆角；
 * 边框也一样，要写成 0，不能不写，不然换风格时里面的内容会被整块裁掉（React Native 0.81）。
 */
export const HAND_CLEAR = '#FFFFFF00';

const channels = (hex: string) => [1, 3, 5].map((at) => parseInt(hex.slice(at, at + 2), 16));

/** a 里掺进 share 这么多的 b；两个都是 #RRGGBB。 */
export function mixColors(a: string, b: string, share: number): string {
  const [from, to] = [channels(a), channels(b)];
  return `#${from.map((value, i) => Math.round(value + (to[i] - value) * share).toString(16).padStart(2, '0')).join('').toUpperCase()}`;
}

export function handLookOf({ colors: C, brand, isDark }: Pick<Theme, 'colors' | 'brand' | 'isDark'>): HandLook {
  const plum = brand === 'rurea';
  const tint = isDark ? (plum ? '#8E7BB8' : '#B0708E') : plum ? '#B9A2E0' : '#E39CB9';
  const paperWith = (share: number) => mixColors(C.bg, tint, share);
  const ink = mixColors(C.text, C.brand, isDark ? 0.3 : 0.28);
  return {
    paper: C.bg,
    ink,
    soft: mixColors(C.textSecondary, C.brand, 0.35),
    edge: mixColors(ink, C.bg, 0.34),
    rule: mixColors(C.bg, C.brand, isDark ? 0.42 : 0.38),
    brand: C.brand,
    card: isDark ? paperWith(0.12) : C.surfaceElevated,
    shade: paperWith(isDark ? 0.28 : 0.36),
    bubble: paperWith(isDark ? 0.3 : 0.28),
    wash: paperWith(isDark ? 0.32 : 0.3),
    mark: paperWith(isDark ? 0.45 : 0.47),
    petal: isDark ? (plum ? '#C9A9D8' : '#D9A0B8') : plum ? '#E7B3CB' : '#F0B3C6',
    petalAlt: tint,
    heart: C.gold,
    bark: isDark ? mixColors(mixColors(C.text, C.brand, 0.5), C.bg, 0.25) : mixColors(C.text, C.brand, 0.6),
    isDark,
  };
}

const HandContext = createContext<HandLook | null>(null);

/** 这一块要不要画成手绘；要的话给出颜色。 */
export const useHand = (): HandLook | null => useContext(HandContext);

/** 手绘只在这里面生效。审批、付款这些要看清楚的卡片用 value={null} 包起来，保持原样。 */
export function HandScope({ value, children }: { value: HandLook | null; children: React.ReactNode }) {
  return React.createElement(HandContext.Provider, { value }, children);
}

/** 用户选了手绘时，当前主题下的颜色。 */
export function useHandLook(): HandLook | null {
  const theme = useTheme();
  const look = useSyncExternalStore(subscribeInterfaceLook, getInterfaceLookSnapshot, getInterfaceLookSnapshot);
  const { colors, brand, isDark } = theme;
  return useMemo(() => (look === 'hand' ? handLookOf({ colors, brand, isDark }) : null), [brand, colors, isDark, look]);
}
