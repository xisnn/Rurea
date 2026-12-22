/**
 * R26.3 精致矢量几何图标：抽屉四张常用功能小卡 + 小书架书本。
 *
 * 为什么自己画而不是引图标库：
 *   - 项目里没有 react-native-svg，多一个原生依赖不值得当；
 *   - 这些图标全是直线 / 圆角矩形 / 圆弧，用 View + 边框 + 变换就能精确构成，
 *     任何字号下都清晰，并且颜色直接吃主题 token（浅/暗双品牌自动跟随）。
 *
 * 每个图标都画在 24×24 的逻辑栅格里，由调用方给 size 与颜色。
 */
import React from 'react';
import { StyleSheet, View, type ViewStyle } from 'react-native';

import type { DocKind } from '../core/docx';

type IconProps = { size?: number; color: string; style?: ViewStyle };

/** 以 size 为基准换算 dp，避免每个图标里重复写比例。 */
function unit(size: number, value: number) {
  return (size / 24) * value;
}

/** 设置总开关：24 栅格上的两条等线宽圆头竖线，不使用平台 emoji。 */
export function PauseGlyph({ size = 18, color, style }: IconProps) {
  const stroke = Math.max(1.4, unit(size, 1.8));
  const bar = (left: number) => ({
    position: 'absolute' as const,
    left: unit(size, left),
    top: unit(size, 4),
    width: stroke,
    height: unit(size, 16),
    borderRadius: stroke / 2,
    backgroundColor: color,
  });
  return (
    <View style={[{ width: size, height: size }, style]}>
      <View style={bar(6.5)} />
      <View style={bar(15.5)} />
    </View>
  );
}

/** 内置浏览器：圆角屏框 + 顶部地址条 + 中心准星。 */
export function BrowserGlyph({ size = 22, color, style }: IconProps) {
  const stroke = Math.max(1.4, unit(size, 1.7));
  const r = unit(size, 5);
  return (
    <View style={[{ width: size, height: size }, style]}>
      <View
        style={{
          position: 'absolute',
          left: unit(size, 3),
          top: unit(size, 4),
          width: unit(size, 18),
          height: unit(size, 16),
          borderRadius: r,
          borderWidth: stroke,
          borderColor: color,
        }}
      />
      <View
        style={{
          position: 'absolute',
          left: unit(size, 3),
          top: unit(size, 9),
          width: unit(size, 18),
          height: stroke,
          backgroundColor: color,
        }}
      />
      <View
        style={{
          position: 'absolute',
          left: unit(size, 6.5),
          top: unit(size, 6.2),
          width: unit(size, 2.2),
          height: unit(size, 2.2),
          borderRadius: unit(size, 1.1),
          backgroundColor: color,
        }}
      />
    </View>
  );
}

/** 小工具：四宫格，其中一格错位抬高，暗示「可拼装」。 */
export function MiniAppsGlyph({ size = 22, color, style }: IconProps) {
  const stroke = Math.max(1.4, unit(size, 1.7));
  const cell = unit(size, 7.5);
  const gap = unit(size, 2.4);
  const start = unit(size, 3.4);
  const radius = unit(size, 2.2);
  const cellStyle = (left: number, top: number): ViewStyle => ({
    position: 'absolute',
    left,
    top,
    width: cell,
    height: cell,
    borderRadius: radius,
    borderWidth: stroke,
    borderColor: color,
  });
  return (
    <View style={[{ width: size, height: size }, style]}>
      <View style={cellStyle(start, start)} />
      <View style={cellStyle(start + cell + gap, start)} />
      <View style={cellStyle(start, start + cell + gap)} />
      <View
        style={{
          position: 'absolute',
          left: start + cell + gap,
          top: start + cell + gap,
          width: cell,
          height: cell,
          borderRadius: radius,
          backgroundColor: color,
        }}
      />
    </View>
  );
}

/** 文件库：文件夹页签 + 内部两行文字条。 */
export function FilesGlyph({ size = 22, color, style }: IconProps) {
  const stroke = Math.max(1.4, unit(size, 1.7));
  return (
    <View style={[{ width: size, height: size }, style]}>
      {/* 页签 */}
      <View
        style={{
          position: 'absolute',
          left: unit(size, 3),
          top: unit(size, 4.5),
          width: unit(size, 7.5),
          height: unit(size, 4),
          borderTopLeftRadius: unit(size, 2.2),
          borderTopRightRadius: unit(size, 1.4),
          borderWidth: stroke,
          borderBottomWidth: 0,
          borderColor: color,
        }}
      />
      {/* 主体 */}
      <View
        style={{
          position: 'absolute',
          left: unit(size, 3),
          top: unit(size, 7.5),
          width: unit(size, 18),
          height: unit(size, 12.5),
          borderRadius: unit(size, 2.6),
          borderWidth: stroke,
          borderColor: color,
        }}
      />
      <View
        style={{
          position: 'absolute',
          left: unit(size, 7),
          top: unit(size, 12.4),
          width: unit(size, 10),
          height: stroke,
          borderRadius: stroke / 2,
          backgroundColor: color,
        }}
      />
      <View
        style={{
          position: 'absolute',
          left: unit(size, 7),
          top: unit(size, 15.6),
          width: unit(size, 6.4),
          height: stroke,
          borderRadius: stroke / 2,
          backgroundColor: color,
          opacity: 0.62,
        }}
      />
    </View>
  );
}

/** 定时任务：表盘圆环 + 两根指针 + 顶部定时冠。 */
export function RemindersGlyph({ size = 22, color, style }: IconProps) {
  const stroke = Math.max(1.4, unit(size, 1.7));
  const ring = unit(size, 16.4);
  return (
    <View style={[{ width: size, height: size }, style]}>
      <View
        style={{
          position: 'absolute',
          left: unit(size, 3.8),
          top: unit(size, 5.2),
          width: ring,
          height: ring,
          borderRadius: ring / 2,
          borderWidth: stroke,
          borderColor: color,
        }}
      />
      {/* 定时冠 */}
      <View
        style={{
          position: 'absolute',
          left: unit(size, 10.4),
          top: unit(size, 2.2),
          width: unit(size, 3.2),
          height: stroke * 1.15,
          borderRadius: stroke / 2,
          backgroundColor: color,
        }}
      />
      {/* 分针（竖） */}
      <View
        style={{
          position: 'absolute',
          left: unit(size, 12) - stroke / 2,
          top: unit(size, 8.6),
          width: stroke,
          height: unit(size, 5),
          borderRadius: stroke / 2,
          backgroundColor: color,
        }}
      />
      {/* 时针（横） */}
      <View
        style={{
          position: 'absolute',
          left: unit(size, 12),
          top: unit(size, 13.4) - stroke / 2,
          width: unit(size, 4.2),
          height: stroke,
          borderRadius: stroke / 2,
          backgroundColor: color,
        }}
      />
    </View>
  );
}

/** 把 [color] 按比例调进 [base]，得到不透明的浅色；深色主题下 base 是深色表面，结果自然变暗。 */
export function mixColor(color: string, base: string, amount: number): string {
  const parse = (hex: string) => (/^#[0-9a-f]{6}$/i.test(hex) ? [1, 3, 5].map((at) => parseInt(hex.slice(at, at + 2), 16)) : null);
  const a = parse(color);
  const b = parse(base);
  if (!a || !b) return color;
  return `#${a.map((v, i) => Math.round(v * amount + b[i] * (1 - amount)).toString(16).padStart(2, '0')).join('')}`;
}

const PAGE_WIDTH = 28;
const PAGE_HEIGHT = 36;
const PAGE_FOLD = 9;

/** 小书架上的一份文件：带折角的小纸页，表格画格线、文档画段落、文本画短行，颜色按类型区分。 */
export function FilePageGlyph({ kind, color, surface, active = false }: {
  kind: DocKind;
  /** 文件类型的颜色 */
  color: string;
  /** 架子的底色，纸页颜色由它调出来 */
  surface: string;
  /** 打开中或长按选中时颜色加深 */
  active?: boolean;
}) {
  const paper = mixColor(color, surface, active ? 0.36 : 0.18);
  const line = (top: number, width: number, left = 6) => (
    <View key={`${top}-${left}`} style={[styles.pageLine, { top, left, width, backgroundColor: color }]} />
  );
  return (
    <View style={styles.page}>
      <View style={[styles.pageTop, { backgroundColor: paper }]} />
      <View style={[styles.pageBody, { backgroundColor: paper }]} />
      <View style={[styles.pageFold, { borderLeftColor: mixColor(color, surface, active ? 0.8 : 0.55) }]} />
      {kind === 'sheet' ? (
        <>
          <View style={[styles.pageGrid, { borderColor: color }]} />
          <View style={[styles.pageLine, { top: 22, left: 6, width: 16, backgroundColor: color }]} />
          <View style={[styles.pageColumn, { backgroundColor: color }]} />
        </>
      ) : kind === 'docx' ? [line(15, 16), line(20, 16), line(25, 10)]
        : kind === 'unsupported' ? <View style={[styles.pageDot, { backgroundColor: color }]} />
          : [line(17, 16), line(22, 11)]}
    </View>
  );
}

/** 抽屉小卡用的统一图标出口：按 key 渲染对应矢量图标。 */
export function ShortcutGlyph({ kind, size, color }: { kind: 'browser' | 'miniApps' | 'files' | 'reminders'; size: number; color: string }) {
  switch (kind) {
    case 'browser':
      return <BrowserGlyph size={size} color={color} />;
    case 'miniApps':
      return <MiniAppsGlyph size={size} color={color} />;
    case 'files':
      return <FilesGlyph size={size} color={color} />;
    default:
      return <RemindersGlyph size={size} color={color} />;
  }
}

const styles = StyleSheet.create({
  page: { width: PAGE_WIDTH, height: PAGE_HEIGHT },
  // 右上角留空，折角由下面的三角形补上，这样不需要裁剪或额外的图片。
  pageTop: { position: 'absolute', left: 0, top: 0, width: PAGE_WIDTH - PAGE_FOLD, height: PAGE_FOLD + 1, borderTopLeftRadius: 4 },
  pageBody: {
    position: 'absolute', left: 0, right: 0, top: PAGE_FOLD - 0.5, bottom: 0, borderBottomLeftRadius: 4, borderBottomRightRadius: 4,
  },
  pageFold: {
    position: 'absolute', left: PAGE_WIDTH - PAGE_FOLD, top: 0, width: 0, height: 0,
    borderLeftWidth: PAGE_FOLD, borderTopWidth: PAGE_FOLD, borderTopColor: 'transparent',
  },
  pageLine: { position: 'absolute', height: 1.5, borderRadius: 1 },
  pageGrid: { position: 'absolute', left: 6, top: 15, width: 16, height: 15, borderWidth: 1.5, borderRadius: 2 },
  pageColumn: { position: 'absolute', left: 12.5, top: 15, width: 1.5, height: 15 },
  pageDot: { position: 'absolute', left: 11, top: 18, width: 6, height: 6, borderRadius: 2 },
});
