/**
 * Floating capsule visual appearance model shared by Settings UI and native bridge.
 */

export type CapsuleStyleId = 'orb' | 'edge_tab' | 'avatar' | 'glass_cloud';
export type CapsuleSizeId = 'small' | 'medium' | 'large';

export interface FloatingCapsuleAppearance {
  style: CapsuleStyleId;
  size: CapsuleSizeId;
  autoFade: boolean;
}

export const DEFAULT_CAPSULE_APPEARANCE: FloatingCapsuleAppearance = {
  style: 'orb',
  size: 'medium',
  autoFade: true,
};

export interface CapsuleStyleOption {
  id: CapsuleStyleId;
  title: string;
  subtitle: string;
}

export const CAPSULE_STYLE_OPTIONS: readonly CapsuleStyleOption[] = [
  { id: 'orb', title: '温润光环', subtitle: '经典同心环' },
  { id: 'edge_tab', title: '侧边隐形条', subtitle: '贴边防遮挡' },
  { id: 'avatar', title: '伙伴头像球', subtitle: '轻陪伴光环' },
  { id: 'glass_cloud', title: '流云徽章', subtitle: '磨砂玻璃珠' },
] as const;

export interface CapsuleSizeOption {
  id: CapsuleSizeId;
  label: string;
  dp: number;
}

export const CAPSULE_SIZE_OPTIONS: readonly CapsuleSizeOption[] = [
  { id: 'small', label: '精巧', dp: 40 },
  { id: 'medium', label: '标准', dp: 48 },
  { id: 'large', label: '醒目', dp: 56 },
] as const;

const VALID_STYLES = new Set<string>(CAPSULE_STYLE_OPTIONS.map((o) => o.id));
const VALID_SIZES = new Set<string>(CAPSULE_SIZE_OPTIONS.map((o) => o.id));

export function normalizeCapsuleAppearance(raw: unknown): FloatingCapsuleAppearance {
  if (!raw || typeof raw !== 'object') {
    return { ...DEFAULT_CAPSULE_APPEARANCE };
  }
  const record = raw as Record<string, unknown>;
  const rawStyle = typeof record.style === 'string' ? record.style.trim().toLowerCase() : '';
  const rawSize = typeof record.size === 'string' ? record.size.trim().toLowerCase() : '';
  const style: CapsuleStyleId = VALID_STYLES.has(rawStyle)
    ? (rawStyle as CapsuleStyleId)
    : DEFAULT_CAPSULE_APPEARANCE.style;
  const size: CapsuleSizeId = VALID_SIZES.has(rawSize)
    ? (rawSize as CapsuleSizeId)
    : DEFAULT_CAPSULE_APPEARANCE.size;
  const autoFade = typeof record.autoFade === 'boolean' ? record.autoFade : DEFAULT_CAPSULE_APPEARANCE.autoFade;
  return { style, size, autoFade };
}

export function capsuleStyleMeta(style: CapsuleStyleId): CapsuleStyleOption {
  return CAPSULE_STYLE_OPTIONS.find((item) => item.id === style) ?? CAPSULE_STYLE_OPTIONS[0];
}

export function capsuleSizeMeta(size: CapsuleSizeId): CapsuleSizeOption {
  return CAPSULE_SIZE_OPTIONS.find((item) => item.id === size) ?? CAPSULE_SIZE_OPTIONS[1];
}
