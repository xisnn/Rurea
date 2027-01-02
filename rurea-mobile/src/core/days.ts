/** 要记住的日子：原生算好日期、金额和说法，这里只有它们的样子。 */
export type DayRepeat = 'ONCE' | 'WEEK' | 'MONTH' | 'QUARTER' | 'HALF' | 'YEAR';

export interface DayForm {
  id: string;
  name: string;
  repeat: DayRepeat;
  /** 下一次是哪天，YYYY-MM-DD */
  first: string;
  lunar: boolean;
  /** 「25 元」；没有就是空的 */
  amount: string;
  ahead: number;
  onTheDay: boolean;
  teller: string;
  only: boolean;
  /** 几点，HH:MM；没有就是空的 */
  at: string;
  /** 单独跳过的那几次，YYYY-MM-DD */
  skip: string[];
  /** 每天几点提醒，HH:MM；只用来说明，不会存 */
  tell?: string;
}

export interface DayTeller {id: string; name: string}

export interface DayOfferItem {
  id: string;
  /** moved：改过了，后面有一张新的 */
  state: 'open' | 'kept' | 'declined' | 'moved';
  remove: boolean;
  name: string;
  icon: string;
  line: string;
  before: string;
  next: string;
  skipped: string;
  telling: string;
  teller: string;
  only: boolean;
  unheard: string;
  after: string;
  form: DayForm;
}

export type DayCardData =
  | {kind: 'offer'; run: string; tellers: DayTeller[]; offers: DayOfferItem[]}
  | {
      kind: 'told';
      run: string;
      seen: boolean;
      groups: {date: string; left: string; rows: {name: string; icon: string; money: string; more: string}[]}[];
      total: string;
      after: string;
      gift: string;
    };

/** 画面上的一块地方，都是占整张图的几分之几。 */
export interface DayPlace {x: number; y: number; w: number; h: number}
export interface DayCell extends DayPlace {day: string; kind: 'page' | 'days' | 'nothing' | 'past'; label: string}
export interface DayMonth {
  on: boolean;
  minutes: number;
  /** 提醒的时间落在安静时段里 */
  quiet: boolean;
  /** 系统允许 Rurea 发通知 */
  notified: boolean;
  today: string;
  month: string;
  pages: number;
  earlier: boolean;
  later: boolean;
  image: string;
  cells: DayCell[];
  tellers: DayTeller[];
}
export interface DayOpened {
  day: string;
  page: boolean;
  words: string;
  ring: DayPlace & {image: string};
  note: DayPlace & {image: string};
  touches: (DayPlace & {id: string; label: string})[];
}

export const DAY_REPEATS: readonly {value: DayRepeat; label: string; most: number}[] = [
  {value: 'ONCE', label: '只这一次', most: 30},
  {value: 'WEEK', label: '每周', most: 3},
  {value: 'MONTH', label: '每月', most: 14},
  {value: 'QUARTER', label: '每 3 个月', most: 30},
  {value: 'HALF', label: '每半年', most: 30},
  {value: 'YEAR', label: '每年', most: 30},
];

const AHEAD = [0, 1, 3, 7, 14];

/** 可以选的提前天数；原来不在里面的也留着。 */
export function aheadChoices(repeat: DayRepeat, now: number): number[] {
  const most = DAY_REPEATS.find(item => item.value === repeat)?.most ?? 30;
  return [...new Set([...AHEAD, now])].filter(days => days <= most).sort((a, b) => a - b);
}

/** 换了多久一次，提前的天数跟着收回来；提前说和当天说至少留一个。 */
export function settleForm(form: DayForm): DayForm {
  const most = DAY_REPEATS.find(item => item.value === form.repeat)?.most ?? 30;
  const ahead = Math.min(form.ahead, most);
  return {...form, ahead, onTheDay: form.onTheDay || ahead === 0, lunar: form.lunar && form.repeat === 'YEAR', skip: form.repeat === 'ONCE' ? [] : form.skip};
}

/** 当天说的时候这件事已经开始了。 */
export const toldTooLate = (form: DayForm) => Boolean(form.at && form.tell && form.onTheDay && form.at <= form.tell);

export function blankForm(first: string, teller: string, tell: string): DayForm {
  return {id: '', name: '', repeat: 'ONCE', first, lunar: false, amount: '', ahead: 1, onTheDay: true, teller, only: false, at: '', skip: [], tell};
}

/** 前后几个月：'2027-01' 加 -1 是 '2026-12'。 */
export function shiftMonth(month: string, by: number): string {
  const [year, number] = month.split('-').map(Number);
  const at = year * 12 + number - 1 + by;
  return `${Math.floor(at / 12)}-${String((at % 12) + 1).padStart(2, '0')}`;
}
