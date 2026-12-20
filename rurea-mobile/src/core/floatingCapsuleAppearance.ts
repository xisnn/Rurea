/**
 * Floating capsule v3 visual appearance model shared by Settings UI and native bridge.
 * Transparently maps legacy v1/v2 style keys (`orb`, `star_core`, `edge_tab`, `liquid_drop`,
 * `glass_cloud`, `origami_feather`) to the new default `dot_matrix`, while preserving `avatar`.
 */
import {
  BRAND_PEEK_STYLE_OPTIONS,
  type BrandPeekStyleId,
} from './brandCapsuleStyles';

export type CapsuleStyleId = 'dot_matrix' | BrandPeekStyleId | 'peek_cat' | 'avatar';
export type CapsuleSizeId = 'small' | 'medium' | 'large';

export interface FloatingCapsuleAppearance {
  style: CapsuleStyleId;
  size: CapsuleSizeId;
  autoFade: boolean;
}

export const DEFAULT_CAPSULE_APPEARANCE: FloatingCapsuleAppearance = {
  style: 'dot_matrix',
  size: 'medium',
  autoFade: true,
};

export interface CapsuleStyleOption {
  id: CapsuleStyleId;
  title: string;
  subtitle: string;
  featured?: boolean;
  edgeDocked?: boolean;
}

export const CAPSULE_STYLE_OPTIONS: readonly CapsuleStyleOption[] = [
  {
    id: 'dot_matrix',
    title: '玉瓷点阵',
    subtitle: '贴边四态弹性变形 · 休眠/运行/收集篮/语音',
    featured: true,
    edgeDocked: true,
  },
  ...BRAND_PEEK_STYLE_OPTIONS.map((item) => ({
    id: item.id,
    title: item.title,
    subtitle: item.subtitle,
    edgeDocked: true,
  })),
  {
    id: 'peek_cat',
    title: '云灵猫扒边',
    subtitle: '软萌猫爪 · 星芒提醒',
    edgeDocked: true,
  },
  {
    id: 'avatar',
    title: '伙伴头像球',
    subtitle: '轻透月白玻璃环',
    edgeDocked: false,
  },
] as const;

export interface CapsuleSizeOption {
  id: CapsuleSizeId;
  label: string;
  hint: string;
  dp: number;
}

export const CAPSULE_SIZE_OPTIONS: readonly CapsuleSizeOption[] = [
  { id: 'small', label: '精巧', hint: '小巧克制', dp: 36 },
  { id: 'medium', label: '标准', hint: '均衡手感', dp: 44 },
  { id: 'large', label: '醒目', hint: '清晰易触', dp: 52 },
] as const;

const LEGACY_STYLE_ALIASES: Record<string, CapsuleStyleId> = {
  orb: 'dot_matrix',
  star_core: 'dot_matrix',
  edge_tab: 'dot_matrix',
  liquid_drop: 'dot_matrix',
  glass_cloud: 'dot_matrix',
  origami_feather: 'dot_matrix',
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
