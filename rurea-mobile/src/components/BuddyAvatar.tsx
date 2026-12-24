import React from 'react';
import { Image, View } from 'react-native';
import { Text } from '../i18n/native';
import {useTheme} from '../design/theme';
import {brandArt, sketchPaperFor} from '../core/brandArt';
import {sketchAvatarOf, useSketchAvatar, type BrandAvatar} from '../core/useBrand';

export const avatars: Record<string, string> = {leaf: '🌿', moon: '🌙', sun: '☀️', flower: '🌼'};

/** 官方伙伴头像。旧伙伴保存的四种表情值仍由 `avatars` 兼容渲染。 */
export const builtinAvatars = [
  {id: 'rurea', label: 'Rurea'},
  {id: 'hotaru', label: 'Hotaru'},
] as const;

/** 伙伴的头像图片：自己选的图片不变；用官方头像的跟着「简笔画头像」开关走；旧表情头像返回 null。 */
export function useBuddyAvatar(value?: string): BrandAvatar | null {
  const sketch = useSketchAvatar();
  if (value?.startsWith('file:')) {
    const picked = {uri: value};
    return {source: picked, small: picked, live: picked, blink: null, custom: true, sketch: null};
  }
  const official = builtinAvatars.find(item => item.id === value)?.id;
  if (!official) return null;
  if (sketch) return sketchAvatarOf(official);
  const painted = brandArt[official].avatar;
  return {source: painted, small: painted, live: painted, blink: null, custom: false, sketch: null};
}

export function BuddyAvatar({value, size = 34}: {value?: string; size?: number}) {
  const {colors, isDark} = useTheme();
  const avatar = useBuddyAvatar(value);
  if (avatar) {
    return (
      <Image
        source={size <= 34 ? avatar.small : avatar.source}
        resizeMode="cover"
        style={{width: size, height: size, borderRadius: size / 2, backgroundColor: sketchPaperFor(avatar.sketch, isDark)?.[1] ?? colors.brandWash}}
      />
    );
  }
  return <View style={{width: size, height: size, borderRadius: size / 2, alignItems: 'center', justifyContent: 'center', backgroundColor: colors.brandWash}}>
    <Text style={{fontSize: size * .54, color: colors.text}}>{avatars[value ?? 'leaf'] ?? avatars.leaf}</Text></View>;
}
