/** 把 [color] 按比例调进 [base]，得到不透明的浅色；深色主题下 base 是深色表面，结果自然变暗。 */
export function mixColor(color: string, base: string, amount: number): string {
  const parse = (hex: string) => (/^#[0-9a-f]{6}$/i.test(hex) ? [1, 3, 5].map((at) => parseInt(hex.slice(at, at + 2), 16)) : null);
  const a = parse(color);
  const b = parse(base);
  if (!a || !b) return color;
  return `#${a.map((v, i) => Math.round(v * amount + b[i] * (1 - amount)).toString(16).padStart(2, '0')).join('')}`;
}
