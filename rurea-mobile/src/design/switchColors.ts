import { brandAlphaColor } from '../core/gesturePhysics';
import { mixColor } from './mixColor';
import type { Palette } from './tokens';

/** 开：主色圆点配明显带色的滑轨；关：灰圆点配浅灰滑轨。圆点压在滑轨上，必须不透明。 */
export function switchColors(colors: Palette, enabled: boolean) {
  return {
    trackColor: { false: brandAlphaColor(colors.textFaint, 0.3), true: brandAlphaColor(colors.brand, 0.5) },
    thumbColor: enabled ? colors.brand : mixColor(colors.textFaint, colors.surfaceElevated, 0.6),
  };
}
