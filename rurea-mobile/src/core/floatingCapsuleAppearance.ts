/**
 * Floating capsule v2 visual appearance model shared by Settings UI and native bridge.
 * Transparently maps legacy v1 style keys (`orb`, `edge_tab`, `glass_cloud`) to v2 successors.
 */

export type CapsuleStyleId = 'star_core' | 'liquid_drop' | 'origami_feather' | 'avatar';
export type CapsuleSizeId = 'small' | 'medium' | 'large';

export interface FloatingCapsuleAppearance {
  style: CapsuleStyleId;
  size: CapsuleSizeId;
  autoFade: boolean;
}

export const DEFAULT_CAPSULE_APPEARANCE: FloatingCapsuleAppearance = {
  style: 'star_core',
  size: 'medium',
  autoFade: true,
};

export interface CapsuleStyleOption {
  id: CapsuleStyleId;
  title: string;
  subtitle: string;
}

export const CAPSULE_STYLE_OPTIONS: readonly CapsuleStyleOption[] = [
  { id: 'star_core', title: '琉璃星核', subtitle: '切面宝石星芒' },
  { id: 'liquid_drop', title: '流体水滴', subtitle: '贴边液态琉璃' },
  { id: 'origami_feather', title: '折纸飞羽', subtitle: '月白鎏金折翼' },
  { id: 'avatar', title: '伙伴头像球', subtitle: '双层微光环' },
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

const LEGACY_STYLE_ALIASES: Record<string, CapsuleStyleId> = {
  orb: 'star_core',
  edge_tab: 'liquid_drop',
  glass_cloud: 'origami_feather',
};

const VALID_STYLES = new Set<string>(CAPSULE_STYLE_OPTIONS.map((o) => o.id));
const VALID_SIZES = new Set<string>(CAPSULE_SIZE_OPTIONS.map((o) => o.id));

export function normalizeCapsuleStyle(raw: unknown): CapsuleStyleId {
  if (typeof raw !== 'string') return DEFAULT_CAPSULE_APPEARANCE.style;
  const key = raw.trim().toLowerCase();
  if (VALID_STYLES.has(key)) return key as CapsuleStyleId;
  return LEGACY_STYLE_ALIASES[key] ?? DEFAULT_CAPSULE_APPEARANCE.style;
}

export function normalizeCapsuleAppearance(raw: unknown): FloatingCapsuleAppearance {
  if (!raw || typeof raw !== 'object') {
    return { ...DEFAULT_CAPSULE_APPEARANCE };
  }
  const record = raw as Record<string, unknown>;
  const style = normalizeCapsuleStyle(record.style);
  const rawSize = typeof record.size === 'string' ? record.size.trim().toLowerCase() : '';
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
