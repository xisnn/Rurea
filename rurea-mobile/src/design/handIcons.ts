/**
 * 把线条图标表里的图形换成一笔一笔的线，交给原生的画笔去画。
 *
 * 每条线是一串数：第一个数 0 是画线、1 是涂满，后面是 24×24 格子里的 x、y。
 * 图标只有一份定义（lineIcons.ts），这里不另画一套。
 */
import { LINE_ICONS, type LineIconName, type LineIconShape } from './lineIcons';

type Side = 't' | 'r' | 'b' | 'l';
type Point = [number, number];

const LINE = 0;
const FILLED = 1;
const SIDES: readonly Side[] = ['t', 'r', 'b', 'l'];
/** 每条边（或每段圆弧）从哪个角度开始，都走四分之一圈。 */
const QUARTER_FROM: Record<Side, number> = { t: -135, r: -45, b: 45, l: 135 };

/** 只在手绘里用到的几个箭头和叉；平时它们是文字符号。 */
const EXTRA_ICONS = {
  arrowUp: [['line', 12, 19.6, 12, 4.8], ['line', 12, 4.8, 6, 11], ['line', 12, 4.8, 18, 11]],
  arrowDown: [['line', 12, 4.4, 12, 19.2], ['line', 12, 19.2, 6, 13], ['line', 12, 19.2, 18, 13]],
  chevronDown: [['line', 5.4, 8.6, 12, 15.4], ['line', 12, 15.4, 18.6, 8.6]],
  close: [['line', 6.2, 6.2, 17.8, 17.8], ['line', 17.8, 6.2, 6.2, 17.8]],
} satisfies Record<string, readonly LineIconShape[]>;

export type HandIconName = LineIconName | keyof typeof EXTRA_ICONS;

function arc(cx: number, cy: number, r: number, from: number, to: number): Point[] {
  const steps = Math.max(3, Math.ceil(Math.abs(to - from) / 15));
  return Array.from({ length: steps + 1 }, (_, i) => {
    const angle = ((from + ((to - from) * i) / steps) * Math.PI) / 180;
    return [cx + r * Math.cos(angle), cy + r * Math.sin(angle)];
  });
}

/** 相连的几条边合成一笔；四条边都有时从上边开始，绕一圈。 */
function runs(sides: readonly Side[]): Side[][] {
  if (sides.length === 4) return [[...SIDES]];
  return SIDES.flatMap((side, at) => {
    if (!sides.includes(side) || sides.includes(SIDES[(at + 3) % 4])) return [];
    const run: Side[] = [];
    for (let i = at; sides.includes(SIDES[i % 4]); i++) run.push(SIDES[i % 4]);
    return [run];
  });
}

function boxRun(run: Side[], x: number, y: number, w: number, h: number, r: number): Point[] {
  const corners: Record<Side, { from: Point; to: Point; turn: Point }> = {
    t: { from: [x, y], to: [x + w, y], turn: [x + w - r, y + r] },
    r: { from: [x + w, y], to: [x + w, y + h], turn: [x + w - r, y + h - r] },
    b: { from: [x + w, y + h], to: [x, y + h], turn: [x + r, y + h - r] },
    l: { from: [x, y + h], to: [x, y], turn: [x + r, y + r] },
  };
  const closed = run.length === 4;
  const points: Point[] = closed ? [[x + r + (w - 2 * r) * 0.2, y]] : [corners[run[0]].from];
  run.forEach((side, i) => {
    const { to, turn } = corners[side];
    if (closed || i < run.length - 1) points.push(...arc(turn[0], turn[1], r, QUARTER_FROM[side] + 45, QUARTER_FROM[side] + 135));
    else points.push(to);
  });
  // 收笔时越过起笔的地方一点。
  if (closed) points.push([x + r + (w - 2 * r) * 0.45, y - 0.2]);
  return points;
}

const turned = (points: Point[], cx: number, cy: number, degrees: number): Point[] => {
  const [sin, cos] = [Math.sin((degrees * Math.PI) / 180), Math.cos((degrees * Math.PI) / 180)];
  return points.map(([x, y]) => [cx + (x - cx) * cos - (y - cy) * sin, cy + (x - cx) * sin + (y - cy) * cos]);
};

const flat = (use: number, points: Point[]) => [use, ...points.flat().map((value) => Math.round(value * 100) / 100)];

function strokesOf(shape: LineIconShape): number[][] {
  switch (shape[0]) {
    case 'line':
      return [flat(LINE, [[shape[1], shape[2]], [shape[3], shape[4]]])];
    case 'dot':
      return [flat(FILLED, arc(shape[1], shape[2], shape[3], 0, 345))];
    case 'ring':
      return [flat(LINE, arc(shape[1], shape[2], shape[3], -75, 300))];
    case 'fill': {
      const [, x, y, w, h, r] = shape;
      return [flat(FILLED, boxRun([...SIDES], x, y, w, h, r).slice(0, -1))];
    }
    case 'arc': {
      const [, cx, cy, r, sides, turn] = shape;
      return runs(sides).map((run) => flat(LINE, arc(cx, cy, r, QUARTER_FROM[run[0]] + turn, QUARTER_FROM[run[0]] + run.length * 90 + turn)));
    }
    case 'tilt': {
      const [, cx, cy, w, h, r, turn] = shape;
      return [flat(LINE, turned(boxRun([...SIDES], cx - w / 2, cy - h / 2, w, h, r), cx, cy, turn))];
    }
    default: {
      const [, x, y, w, h, r, sides] = shape;
      return runs(sides ?? SIDES).map((run) => flat(LINE, boxRun(run, x, y, w, h, Math.min(r, w / 2, h / 2))));
    }
  }
}

const drawn = new Map<HandIconName, number[][]>();

export function handIconStrokes(name: HandIconName): number[][] {
  let strokes = drawn.get(name);
  if (!strokes) {
    const shapes: readonly LineIconShape[] = name in EXTRA_ICONS ? EXTRA_ICONS[name as keyof typeof EXTRA_ICONS] : LINE_ICONS[name as LineIconName];
    strokes = shapes.flatMap(strokesOf);
    drawn.set(name, strokes);
  }
  return strokes;
}
