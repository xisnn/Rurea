/**
 * 线条图标表：每个图标由几条线、圆、圆角框拼成，坐标都在 24×24 的格子里。
 *
 * 以前设置行、执行步骤、菜单用的是 ◎ ▤ ☷ 这类文字符号，粗细大小跟着手机字体走，
 * 换一部手机样子就变。这里统一成一套线条，由 LineIcon 画出来，颜色跟随主题。
 */
type Side = 't' | 'r' | 'b' | 'l';

export type LineIconShape =
  /** 圆头直线 x1 y1 x2 y2 */
  | readonly ['line', number, number, number, number]
  /** 空心圆 cx cy r */
  | readonly ['ring', number, number, number]
  /** 实心点 cx cy r */
  | readonly ['dot', number, number, number]
  /** 圆角框 x y 宽 高 圆角；sides 只画其中几条边 */
  | readonly ['box', number, number, number, number, number, (readonly Side[])?]
  /** 实心圆角块 x y 宽 高 圆角 */
  | readonly ['fill', number, number, number, number, number]
  /** 斜放的圆角框 cx cy 宽 高 圆角 角度 */
  | readonly ['tilt', number, number, number, number, number, number]
  /** 圆弧 cx cy r：sides 各代表四分之一圈，再整体转一个角度 */
  | readonly ['arc', number, number, number, readonly Side[], number];

const TRAY = ['r', 'b', 'l'] as const;
const LID = ['t', 'r', 'l'] as const;

export const LINE_ICONS = {
  // 设置
  sliders: [['line', 4, 8, 20, 8], ['dot', 9, 8, 2.7], ['line', 4, 16, 20, 16], ['dot', 15, 16, 2.7]],
  chip: [['box', 5.5, 5.5, 13, 13, 3], ['dot', 12, 12, 2.2], ['line', 9, 2.8, 9, 5.5], ['line', 15, 2.8, 15, 5.5], ['line', 9, 18.5, 9, 21.2], ['line', 15, 18.5, 15, 21.2]],
  phone: [['box', 6.3, 2.6, 11.4, 18.8, 3], ['line', 10.6, 18, 13.4, 18]],
  cards: [['box', 3.8, 4.2, 16.4, 6.8, 2.2], ['dot', 7.6, 7.6, 1.1], ['box', 3.8, 13, 16.4, 6.8, 2.2], ['dot', 7.6, 16.4, 1.1]],
  toolbox: [['box', 3.4, 7.8, 17.2, 12, 2.6], ['box', 8.4, 4, 7.2, 4.6, 2, LID], ['line', 3.4, 13, 20.6, 13]],
  key: [['ring', 8, 15.8, 4.2], ['line', 11.2, 12.6, 19.8, 4], ['line', 16, 7.8, 18.6, 10.4]],
  person: [['ring', 12, 7.8, 4], ['arc', 12, 20.8, 7.4, ['t'], 0], ['arc', 12, 20.8, 7.4, ['t'], -28], ['arc', 12, 20.8, 7.4, ['t'], 28]],
  people: [['ring', 9, 8.4, 3.4], ['arc', 9, 20.4, 6.4, ['t'], -28], ['arc', 9, 20.4, 6.4, ['t'], 28], ['arc', 15.6, 8.4, 3.4, ['r'], 0], ['arc', 15, 20.4, 6.4, ['t'], 42]],
  shield: [['box', 4.8, 3.8, 14.4, 7.6, 2.6, LID], ['arc', 12, 11.6, 7.2, ['b'], 0], ['arc', 12, 11.6, 7.2, ['b'], 45], ['arc', 12, 11.6, 7.2, ['b'], -45], ['line', 9, 11.4, 11.2, 13.6], ['line', 11.2, 13.6, 15.2, 9.2]],
  palette: [['ring', 12, 12, 8.8], ['dot', 8.2, 10, 1.3], ['dot', 12, 7.6, 1.3], ['dot', 15.8, 10, 1.3]],
  archive: [['box', 3.4, 4.4, 17.2, 4.8, 1.8], ['box', 5, 9.2, 14, 10.8, 2.4, TRAY], ['line', 10, 13, 14, 13]],
  info: [['ring', 12, 12, 8.8], ['dot', 12, 8, 1.2], ['line', 12, 11.6, 12, 16.2]],
  pause: [['line', 8.4, 5, 8.4, 19], ['line', 15.6, 5, 15.6, 19]],
  bookmark: [['box', 6.2, 3.6, 11.6, 13, 2.6, LID], ['line', 6.2, 16.6, 6.2, 20], ['line', 17.8, 16.6, 17.8, 20], ['line', 6.2, 20, 12, 15.8], ['line', 12, 15.8, 17.8, 20]],
  clock: [['ring', 12, 12, 8.8], ['line', 12, 7.2, 12, 12], ['line', 12, 12, 15.4, 14]],
  book: [['box', 4.8, 3.6, 14.4, 16.8, 2.6], ['line', 8.8, 3.6, 8.8, 20.4], ['line', 12, 8.4, 15.8, 8.4]],
  accessibility: [['dot', 12, 4.6, 2], ['line', 5, 9.2, 19, 9.2], ['line', 12, 9.2, 12, 14], ['line', 12, 14, 8.4, 20.4], ['line', 12, 14, 15.6, 20.4]],
  monitor: [['box', 3.2, 4, 17.6, 12.2, 2.6], ['line', 12, 16.2, 12, 20.2], ['line', 8.4, 20.2, 15.6, 20.2]],
  list: [['dot', 5, 7, 1.2], ['line', 9, 7, 19.6, 7], ['dot', 5, 12, 1.2], ['line', 9, 12, 19.6, 12], ['dot', 5, 17, 1.2], ['line', 9, 17, 19.6, 17]],
  capsule: [['box', 2.8, 7.6, 18.4, 8.8, 4.4], ['dot', 7.4, 12, 1.9]],
  note: [['dot', 8, 17.2, 2.8], ['line', 10, 17, 10, 5.4], ['line', 10, 5.4, 17.6, 3.8], ['line', 17.6, 3.8, 17.6, 15.2], ['dot', 15.6, 15.4, 2.8]],
  refresh: [['arc', 12, 12.6, 7.8, ['r', 'b', 'l'], 45], ['arc', 12, 12.6, 7.8, ['l'], 45], ['line', 12.4, 4.8, 9.6, 2], ['line', 12.4, 4.8, 9.6, 7.6]],
  check: [['line', 5.4, 12.6, 10, 17], ['line', 10, 17, 18.6, 7.4]],
  bell: [['box', 6, 4, 12, 12.6, 6, LID], ['line', 4, 16.6, 20, 16.6], ['line', 10.4, 20, 13.6, 20]],
  battery: [['box', 2.6, 7.4, 16.6, 9.2, 2.6], ['line', 21.4, 10.6, 21.4, 13.4], ['fill', 5.4, 10.2, 7, 3.6, 1]],
  // 执行步骤
  scan: [['box', 4, 4, 5, 5, 2.4, ['t', 'l']], ['box', 15, 4, 5, 5, 2.4, ['t', 'r']], ['box', 4, 15, 5, 5, 2.4, ['b', 'l']], ['box', 15, 15, 5, 5, 2.4, ['b', 'r']], ['line', 7.6, 12, 16.4, 12]],
  image: [['box', 3.2, 4.4, 17.6, 15.2, 2.8], ['dot', 8.4, 9.4, 1.6], ['line', 6, 16.4, 11, 12.4], ['line', 11, 12.4, 13.4, 14.4], ['line', 13.4, 14.4, 16, 11.8], ['line', 16, 11.8, 18.2, 14]],
  apps: [['box', 3.8, 3.8, 7, 7, 2.2], ['box', 13.2, 3.8, 7, 7, 2.2], ['box', 3.8, 13.2, 7, 7, 2.2], ['box', 13.2, 13.2, 7, 7, 2.2]],
  miniapp: [['box', 3.8, 3.8, 7, 7, 2.2], ['box', 13.2, 3.8, 7, 7, 2.2], ['box', 3.8, 13.2, 7, 7, 2.2], ['fill', 13.2, 13.2, 7, 7, 2.2]],
  open: [['line', 6.8, 17.2, 17.2, 6.8], ['line', 9, 6.8, 17.2, 6.8], ['line', 17.2, 6.8, 17.2, 15]],
  tap: [['ring', 12, 12, 8.4], ['dot', 12, 12, 3]],
  scroll: [['line', 12, 4, 12, 20], ['line', 12, 4, 8.6, 7.4], ['line', 12, 4, 15.4, 7.4], ['line', 12, 20, 8.6, 16.6], ['line', 12, 20, 15.4, 16.6]],
  pen: [['tilt', 13.2, 10.2, 5.4, 14.4, 2, 45], ['line', 4.6, 18.8, 7.2, 16.2], ['line', 12.4, 20.2, 20, 20.2]],
  keyboard: [['box', 2.8, 6, 18.4, 12, 2.8], ['dot', 7.4, 10.2, 1.1], ['dot', 12, 10.2, 1.1], ['dot', 16.6, 10.2, 1.1], ['line', 8.4, 14.2, 15.6, 14.2]],
  sun: [['ring', 12, 12, 4], ['line', 12, 2.8, 12, 4.8], ['line', 12, 19.2, 12, 21.2], ['line', 2.8, 12, 4.8, 12], ['line', 19.2, 12, 21.2, 12], ['line', 5.5, 5.5, 6.9, 6.9], ['line', 17.1, 17.1, 18.5, 18.5], ['line', 18.5, 5.5, 17.1, 6.9], ['line', 6.9, 17.1, 5.5, 18.5]],
  clipboard: [['box', 5, 5, 14, 15.6, 2.6], ['fill', 8.8, 3, 6.4, 3.8, 1.6], ['line', 9, 11.6, 15, 11.6], ['line', 9, 15.4, 12.8, 15.4]],
  share: [['line', 12, 3.6, 12, 14.4], ['line', 12, 3.6, 8.2, 7.4], ['line', 12, 3.6, 15.8, 7.4], ['box', 4.4, 11.6, 15.2, 8.8, 2.6, TRAY]],
  download: [['line', 12, 3.6, 12, 14.4], ['line', 12, 14.4, 8.2, 10.6], ['line', 12, 14.4, 15.8, 10.6], ['box', 4.4, 14.4, 15.2, 6, 2.6, TRAY]],
  alarm: [['ring', 12, 13, 7.6], ['line', 12, 9, 12, 13], ['line', 12, 13, 14.8, 14.8], ['line', 3.6, 6.4, 6.6, 3.8], ['line', 20.4, 6.4, 17.4, 3.8]],
  calendar: [['box', 3.6, 5, 16.8, 15.2, 2.8], ['line', 3.6, 10, 20.4, 10], ['line', 8.2, 2.9, 8.2, 6.6], ['line', 15.8, 2.9, 15.8, 6.6]],
  file: [['box', 5, 3.4, 14, 17.2, 2.8], ['line', 8.8, 8.6, 15.2, 8.6], ['line', 8.8, 12.2, 15.2, 12.2], ['line', 8.8, 15.8, 12.4, 15.8]],
  folder: [['box', 3.2, 4.6, 7.6, 4, 2, LID], ['box', 3.2, 7.6, 17.6, 12, 2.6]],
  play: [['box', 3.2, 3.2, 17.6, 17.6, 5], ['line', 9.8, 8.2, 9.8, 15.8], ['line', 9.8, 8.2, 16, 12], ['line', 9.8, 15.8, 16, 12]],
  search: [['ring', 10.6, 10.6, 6.6], ['line', 15.4, 15.4, 20, 20]],
  table: [['box', 3.6, 4.4, 16.8, 15.2, 2.8], ['line', 3.6, 9.6, 20.4, 9.6], ['line', 3.6, 14.6, 20.4, 14.6], ['line', 10, 9.6, 10, 19.6]],
  slides: [['box', 3.2, 4, 17.6, 11.6, 2.6], ['line', 12, 15.6, 8.4, 20.4], ['line', 12, 15.6, 15.6, 20.4], ['line', 8.4, 11.8, 8.4, 10], ['line', 12, 11.8, 12, 7.8], ['line', 15.6, 11.8, 15.6, 9]],
  terminal: [['box', 2.8, 4.2, 18.4, 15.6, 2.8], ['line', 7, 9, 10, 12], ['line', 10, 12, 7, 15], ['line', 12.6, 15, 16.8, 15]],
  globe: [['ring', 12, 12, 8.8], ['line', 3.2, 12, 20.8, 12], ['box', 7.8, 3.2, 8.4, 17.6, 4.2]],
  browser: [['box', 2.8, 4, 18.4, 16, 3.4], ['line', 2.8, 9.2, 21.2, 9.2], ['dot', 6.6, 6.6, 1.1]],
  target: [['ring', 12, 12, 6], ['line', 12, 2.8, 12, 6], ['line', 12, 18, 12, 21.2], ['line', 2.8, 12, 6, 12], ['line', 18, 12, 21.2, 12]],
  chart: [['line', 6, 19, 6, 12.6], ['line', 12, 19, 12, 5], ['line', 18, 19, 18, 9.4]],
  home: [['line', 3.4, 11.4, 12, 3.8], ['line', 12, 3.8, 20.6, 11.4], ['box', 5.8, 9.6, 12.4, 10.6, 2.4, TRAY]],
  chat: [['box', 3.2, 4, 17.6, 12.8, 4], ['line', 8, 16.8, 8, 20.6], ['line', 8, 20.6, 12, 16.8], ['line', 8, 10.4, 16, 10.4]],
  node: [['ring', 6, 12, 2.8], ['ring', 18, 5.8, 2.8], ['ring', 18, 18.2, 2.8], ['line', 8.6, 10.7, 15.4, 7.1], ['line', 8.6, 13.3, 15.4, 16.9]],
  dot: [['dot', 12, 12, 2.6]],
  // 菜单与工具栏
  menu: [['line', 4.6, 7, 19.4, 7], ['line', 4.6, 12, 19.4, 12], ['line', 4.6, 17, 19.4, 17]],
  plus: [['line', 12, 5, 12, 19], ['line', 5, 12, 19, 12]],
  plusCircle: [['ring', 12, 12, 8.8], ['line', 12, 8, 12, 16], ['line', 8, 12, 16, 12]],
  back: [['line', 14.8, 5.6, 8.4, 12], ['line', 8.4, 12, 14.8, 18.4]],
  forward: [['line', 9.2, 5.6, 15.6, 12], ['line', 15.6, 12, 9.2, 18.4]],
  more: [['dot', 5.6, 12, 1.6], ['dot', 12, 12, 1.6], ['dot', 18.4, 12, 1.6]],
  wand: [['line', 4.4, 19.6, 13.4, 10.6], ['line', 16.6, 3.6, 16.6, 8.4], ['line', 14.2, 6, 19, 6], ['line', 19.6, 12.6, 19.6, 15.4], ['line', 18.2, 14, 21, 14], ['line', 9, 3.8, 9, 6.2], ['line', 7.8, 5, 10.2, 5]],
  restore: [['arc', 12, 12.6, 7.8, ['r', 'b', 'l'], -45], ['line', 11.6, 4.8, 14.4, 2], ['line', 11.6, 4.8, 14.4, 7.6]],
  clear: [['box', 3.2, 5.8, 17.6, 12.4, 3], ['line', 9.6, 9.6, 14.4, 14.4], ['line', 14.4, 9.6, 9.6, 14.4]],
  trash: [['line', 4.2, 6.8, 19.8, 6.8], ['box', 6.2, 6.8, 11.6, 13.6, 2.6, TRAY], ['box', 9, 3.6, 6, 3.2, 1.4, LID], ['line', 10.2, 11, 10.2, 16], ['line', 13.8, 11, 13.8, 16]],
  inbox: [['box', 3.2, 4.2, 17.6, 15.6, 3], ['line', 3.2, 13, 8.2, 13], ['line', 15.8, 13, 20.8, 13], ['box', 8.2, 13, 7.6, 3.2, 1.6, TRAY]],
  mic: [['box', 8.8, 2.8, 6.4, 11.4, 3.2], ['box', 5.4, 9.4, 13.2, 8.6, 6.6, TRAY], ['line', 12, 18, 12, 21.2]],
  wave: [['line', 4, 10, 4, 14], ['line', 8, 7, 8, 17], ['line', 12, 4, 12, 20], ['line', 16, 7.6, 16, 16.4], ['line', 20, 10.4, 20, 13.6]],
  volume: [['line', 4, 9.4, 7.6, 9.4], ['line', 4, 9.4, 4, 14.6], ['line', 4, 14.6, 7.6, 14.6], ['line', 7.6, 9.4, 12.4, 5], ['line', 7.6, 14.6, 12.4, 19], ['line', 12.4, 5, 12.4, 19], ['arc', 12.4, 12, 4, ['r'], 0], ['arc', 12.4, 12, 7.8, ['r'], 0]],
  volumeOff: [['line', 4, 9.4, 7.6, 9.4], ['line', 4, 9.4, 4, 14.6], ['line', 4, 14.6, 7.6, 14.6], ['line', 7.6, 9.4, 12.4, 5], ['line', 7.6, 14.6, 12.4, 19], ['line', 12.4, 5, 12.4, 19], ['line', 16, 9.6, 20.8, 14.4], ['line', 20.8, 9.6, 16, 14.4]],
  expand: [['line', 14, 4.6, 19.4, 4.6], ['line', 19.4, 4.6, 19.4, 10], ['line', 19.4, 4.6, 13.6, 10.4], ['line', 10, 19.4, 4.6, 19.4], ['line', 4.6, 19.4, 4.6, 14], ['line', 4.6, 19.4, 10.4, 13.6]],
  collapse: [['line', 13.6, 5, 13.6, 10.4], ['line', 13.6, 10.4, 19, 10.4], ['line', 13.6, 10.4, 19.6, 4.4], ['line', 10.4, 19, 10.4, 13.6], ['line', 10.4, 13.6, 5, 13.6], ['line', 10.4, 13.6, 4.4, 19.6]],
  alert: [['ring', 12, 12, 8.8], ['line', 12, 7.4, 12, 12.6], ['dot', 12, 16, 1.2]],
  swap: [['line', 4, 8.4, 19.6, 8.4], ['line', 19.6, 8.4, 16.2, 5], ['line', 20, 15.6, 4.4, 15.6], ['line', 4.4, 15.6, 7.8, 19]],
} satisfies Record<string, readonly LineIconShape[]>;

export type LineIconName = keyof typeof LINE_ICONS;

export interface LineIconPart {
  position: 'absolute';
  left: number;
  top: number;
  width: number;
  height: number;
  backgroundColor?: string;
  borderRadius?: number;
  borderTopLeftRadius?: number;
  borderTopRightRadius?: number;
  borderBottomLeftRadius?: number;
  borderBottomRightRadius?: number;
  borderTopWidth?: number;
  borderRightWidth?: number;
  borderBottomWidth?: number;
  borderLeftWidth?: number;
  borderTopColor?: string;
  borderRightColor?: string;
  borderBottomColor?: string;
  borderLeftColor?: string;
  transform?: [{ rotate: string }];
}

const ALL_SIDES = ['t', 'r', 'b', 'l'] as const;

function frame(size: number, stroke: number, x: number, y: number, w: number, h: number) {
  const k = size / 24;
  // 坐标给的是线的中心，边框往里画，所以外扩半条线宽。
  return { position: 'absolute' as const, left: x * k - stroke / 2, top: y * k - stroke / 2, width: w * k + stroke, height: h * k + stroke };
}

function layoutShape(shape: LineIconShape, size: number, stroke: number, color: string): LineIconPart {
  const k = size / 24;
  switch (shape[0]) {
    case 'line': {
      const [, x1, y1, x2, y2] = shape;
      if (x1 === x2 || y1 === y2) {
        const part = frame(size, stroke, Math.min(x1, x2), Math.min(y1, y2), Math.abs(x2 - x1), Math.abs(y2 - y1));
        return { ...part, borderRadius: stroke / 2, backgroundColor: color };
      }
      const length = Math.hypot(x2 - x1, y2 - y1);
      const part = frame(size, stroke, (x1 + x2 - length) / 2, (y1 + y2) / 2, length, 0);
      const angle = (Math.atan2(y2 - y1, x2 - x1) * 180) / Math.PI;
      return { ...part, borderRadius: stroke / 2, backgroundColor: color, transform: [{ rotate: `${angle}deg` }] };
    }
    case 'dot': {
      const [, cx, cy, r] = shape;
      return { position: 'absolute', left: (cx - r) * k, top: (cy - r) * k, width: 2 * r * k, height: 2 * r * k, borderRadius: r * k, backgroundColor: color };
    }
    case 'fill': {
      const [, x, y, w, h, r] = shape;
      return { ...frame(size, stroke, x, y, w, h), borderRadius: r * k + stroke / 2, backgroundColor: color };
    }
    case 'ring':
    case 'arc': {
      const [, cx, cy, r] = shape;
      const sides = shape[0] === 'arc' ? shape[4] : ALL_SIDES;
      const ink = (side: Side) => (sides.includes(side) ? color : 'transparent');
      return {
        ...frame(size, stroke, cx - r, cy - r, 2 * r, 2 * r),
        borderRadius: r * k + stroke / 2,
        borderTopWidth: stroke, borderRightWidth: stroke, borderBottomWidth: stroke, borderLeftWidth: stroke,
        borderTopColor: ink('t'), borderRightColor: ink('r'), borderBottomColor: ink('b'), borderLeftColor: ink('l'),
        ...(shape[0] === 'arc' && shape[5] ? { transform: [{ rotate: `${shape[5]}deg` }] as [{ rotate: string }] } : null),
      };
    }
    default: {
      const tilt = shape[0] === 'tilt';
      const [, a, b, w, h, r] = shape;
      const sides: readonly Side[] = (shape[0] === 'box' && shape[6]) || ALL_SIDES;
      const width = (side: Side) => (sides.includes(side) ? stroke : 0);
      const corner = (one: Side, two: Side) => (sides.includes(one) && sides.includes(two) ? r * k + stroke / 2 : 0);
      return {
        ...frame(size, stroke, tilt ? a - w / 2 : a, tilt ? b - h / 2 : b, w, h),
        borderTopWidth: width('t'), borderRightWidth: width('r'), borderBottomWidth: width('b'), borderLeftWidth: width('l'),
        borderTopColor: color, borderRightColor: color, borderBottomColor: color, borderLeftColor: color,
        borderTopLeftRadius: corner('t', 'l'), borderTopRightRadius: corner('t', 'r'),
        borderBottomLeftRadius: corner('b', 'l'), borderBottomRightRadius: corner('b', 'r'),
        ...(shape[0] === 'tilt' ? { transform: [{ rotate: `${shape[6]}deg` }] as [{ rotate: string }] } : null),
      };
    }
  }
}

/** 把一个图标换算成一组绝对定位的小块；线宽随大小变化，但不会细到看不清。 */
export function layoutLineIcon(name: LineIconName, size: number, color: string): LineIconPart[] {
  const stroke = Math.max(1.4, (size / 24) * 1.7);
  return LINE_ICONS[name].map((shape) => layoutShape(shape as LineIconShape, size, stroke, color));
}
