/**
 * 读取品牌身份的 React 钩子：当前品牌、显示名与头像。
 *
 * 品牌身份由 core/brand 的外部订阅驱动，切换品牌/改名/换头像后
 * 所有订阅组件立即重渲染，无需重启。
 */
import { useSyncExternalStore } from 'react';
import type { ImageSourcePropType } from 'react-native';
import { getBrandSnapshot, resolveDisplayName, subscribeBrand, type BrandIdentity } from './brand';
import { brandArt, customIconSource } from './brandArt';
import { getSketchAvatarSnapshot, subscribeSketchAvatar } from './chatAvatarPreference';
import type { BrandId } from '../design/tokens';

export function useBrandIdentity(): BrandIdentity {
  return useSyncExternalStore(subscribeBrand, getBrandSnapshot, getBrandSnapshot);
}

/** 当前生效的软件显示名（自定义名优先，否则品牌默认名） */
export function useDisplayName(): string {
  return resolveDisplayName(useBrandIdentity());
}

export interface BrandAvatar {
  source: ImageSourcePropType;
  /** 34dp 以下的小头像用这张 */
  small: ImageSourcePropType;
  live: ImageSourcePropType;
  blink: ImageSourcePropType | null;
  custom: boolean;
  /** 正在用简笔画时是哪一位；`source` 为透明底，后面要垫 `brandArt[sketch].sketchPaper` */
  sketch: BrandId | null;
}

/** 「简笔画头像」是否打开 */
export function useSketchAvatar(): boolean {
  return useSyncExternalStore(subscribeSketchAvatar, getSketchAvatarSnapshot, getSketchAvatarSnapshot);
}

/** 一位姑娘的官方简笔画头像 */
export function sketchAvatarOf(brand: BrandId): BrandAvatar {
  const art = brandArt[brand];
  return { source: art.avatarSketch, small: art.avatarSketchSmall, live: art.avatarSketch, blink: null, custom: false, sketch: brand };
}

/** 当前生效的头像：用户自选图片优先，其次是打开了的简笔画，否则品牌官方头像 */
export function useBrandAvatar(): BrandAvatar {
  const identity = useBrandIdentity();
  const sketch = useSketchAvatar();
  const art = brandArt[identity.brand];
  const custom = customIconSource(identity.customIcon);
  if (custom) return { source: custom, small: custom, live: custom, blink: null, custom: true, sketch: null };
  if (sketch) return sketchAvatarOf(identity.brand);
  return { source: art.avatar, small: art.avatar, live: art.avatarLive, blink: art.avatarBlink, custom: false, sketch: null };
}
