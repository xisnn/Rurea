/**
 * Built-in brand-scoped mascot style descriptors for the global floating capsule.
 * Kept inside the `brand*` module boundary so generic capsule UI remains brand-decoupled.
 */

export const PEEK_RUREA_STYLE_ID = 'peek_rurea' as const;
export const PEEK_HOTARU_STYLE_ID = 'peek_hotaru' as const;

export type BrandPeekStyleId = typeof PEEK_RUREA_STYLE_ID | typeof PEEK_HOTARU_STYLE_ID;

export interface BrandPeekStyleMeta {
  id: BrandPeekStyleId;
  title: string;
  subtitle: string;
  accentHex: string;
}

export const BRAND_PEEK_STYLE_OPTIONS: readonly BrandPeekStyleMeta[] = [
  { id: PEEK_RUREA_STYLE_ID, title: 'Rurea 扒边', subtitle: '探头微笑 · 捧星提醒', accentHex: '#9C88C8' },
  { id: PEEK_HOTARU_STYLE_ID, title: 'Hotaru 扒边', subtitle: '樱花探头 · 捧花微光', accentHex: '#E597B0' },
] as const;
