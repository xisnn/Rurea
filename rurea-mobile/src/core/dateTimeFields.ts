/** 日期时间选择的纯计算。日期用 YYYY-MM-DD、时刻用 HH:mm 的本地时间字符串，和计划保存的格式一致。 */

export const pad2 = (value: number) => String(value).padStart(2, '0');

export function toDateText(date: Date): string {
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())}`;
}

export function toTimeText(date: Date): string {
  return `${pad2(date.getHours())}:${pad2(date.getMinutes())}`;
}

/** 只接受真实存在的日期；2 月 30 日这种会被 Date 顺延，当作无效。 */
export function parseDateText(text: string): Date | null {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(text.trim());
  if (!match) return null;
  const date = new Date(Number(match[1]), Number(match[2]) - 1, Number(match[3]));
  return toDateText(date) === text.trim() ? date : null;
}

export function parseTimeText(text: string): { hour: number; minute: number } | null {
  const match = /^([01]\d|2[0-3]):([0-5]\d)$/.exec(text.trim());
  return match ? { hour: Number(match[1]), minute: Number(match[2]) } : null;
}

/** 新建一次性计划的默认时间：至少留 5 分钟，并进位到整 5 分。 */
export function defaultOnceAt(now: number): number {
  const step = 5 * 60_000;
  return Math.ceil((now + step) / step) * step;
}

/** 一个月的格子，周一开头；null 是月初、月末的空位。 */
export function monthCells(year: number, month: number): Array<string | null> {
  const lead = (new Date(year, month, 1).getDay() + 6) % 7;
  const days = new Date(year, month + 1, 0).getDate();
  const cells: Array<string | null> = Array.from({ length: lead }, () => null);
  for (let day = 1; day <= days; day += 1) cells.push(`${year}-${pad2(month + 1)}-${pad2(day)}`);
  while (cells.length % 7) cells.push(null);
  return cells;
}

const WEEKDAYS = ['周日', '周一', '周二', '周三', '周四', '周五', '周六'];

/** 「今天」「明天」最好认；其余写月日和星期，跨年才带年份。 */
export function describeDate(text: string, now: Date): string {
  const date = parseDateText(text);
  if (!date) return text || '选择日期';
  const today = new Date(now.getFullYear(), now.getMonth(), now.getDate());
  const days = Math.round((date.getTime() - today.getTime()) / 86_400_000);
  const base = `${date.getMonth() + 1}月${date.getDate()}日`;
  if (days === 0) return `今天 ${base}`;
  if (days === 1) return `明天 ${base}`;
  const year = date.getFullYear() === now.getFullYear() ? '' : `${date.getFullYear()}年`;
  return `${year}${base} ${WEEKDAYS[date.getDay()]}`;
}

/** 分钟微调到 0–59 之间循环，不牵动小时。 */
export function nudgeMinute(time: string, by: number): string {
  const parsed = parseTimeText(time) ?? { hour: 9, minute: 0 };
  return `${pad2(parsed.hour)}:${pad2((parsed.minute + by + 60) % 60)}`;
}
