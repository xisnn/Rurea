/** 每列按里面最长的字给宽度：短列不占地方，长字不被切。[even] 是平分屏幕时每列的宽 */
export function sheetColumnWidths(rows: readonly (readonly string[])[], even: number, fontSize: number): number[] {
  const wide = (text: string) => [...text].reduce((sum, char) => sum + (char < '\u2e80' ? 0.6 : 1), 0) * fontSize + 16;
  const count = rows.reduce((most, row) => Math.max(most, row.length), 1);
  return Array.from({ length: count }, (_, column) => Math.ceil(rows.reduce((most, row) =>
    Math.max(most, Math.min(260, Math.max(...String(row[column] ?? '').split('\n').map(wide)))), Math.max(72, Math.min(even, 120)))));
}
