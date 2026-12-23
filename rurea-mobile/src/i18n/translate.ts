/**
 * 界面文案的换语言。源码和保存的数据一律是中文，只在显示的那一刻查表：
 * 用中文做的判断、已存的记录、原生层传来的状态文字都不受影响。
 *
 * 词条是 [中文, English, 日本語]。中文里的 {0} {1} 是会变的部分；
 * 英文里 {0:s} 表示「不是 1 就加 s」，{0:is|are} 表示单数 | 复数。
 */
export type UiLanguage = 'zh' | 'ja' | 'en';
export type Message = readonly [zh: string, en: string, ja: string];

const CJK = /[\u3400-\u9fff\u3040-\u30ff]/;
const CJK_PAIR = /[\u3400-\u9fff]{2}/;
const BARE_WORD = /^[\u3400-\u9fff]{2}$/;
const SENTENCE = /[，。；！？\n]/;
const LEADING_MARK = /^[·，。；：、]\s*/;
const SLOT = /\{(\d)(?::([^}]*))?\}/g;
const SLOT_TEST = /\{\d\}/;
const DOT = ' · ';
const CACHE_LIMIT = 4000;
const LIST = ['、', ', ', '、'] as const;
/** 整句查不到时按这些分隔拆开。 */
const SEPARATORS: readonly (readonly [string, string, string])[] = [
  ['\n', '\n', '\n'], [' · ', ' · ', ' · '], [' / ', ' / ', ' / '], ['；', '; ', '；'],
  ['。', '. ', '。'], ['，', ', ', '、'], ['：', ': ', '：'], [' ', ' ', ' '],
];

interface Pattern {
  regex: RegExp; anchor: string; weight: number; out: string; slots: number[];
  /** 「{0} 步」「任务{0}」这样只剩一两个字的句式太容易撞上别的内容，变量必须认得出来。 */
  strict: boolean;
  /** 「删除 {0}」这样的短句式只配名字，配不上一整句话。 */
  brief: boolean;
  /** 句式自己带着「 · 」。 */
  dotted: boolean;
}

const escape = (text: string) => text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

function compile(zh: string, out: string): Pattern {
  const slots: number[] = [];
  let source = '', from = 0;
  for (const match of zh.matchAll(SLOT)) {
    source += escape(zh.slice(from, match.index)) + '([\\s\\S]*?)';
    slots.push(Number(match[1]));
    from = match.index! + match[0].length;
  }
  const literal = zh.replace(SLOT, '');
  const pieces = zh.split(SLOT).filter((_, index) => index % 3 === 0);
  return {
    regex: new RegExp(`^${source}${escape(zh.slice(from))}$`),
    anchor: pieces.reduce((best, piece) => (piece.length > best.length ? piece : best), ''),
    weight: literal.length,
    out, slots, strict: !CJK_PAIR.test(zh.replace(SLOT, ' ')) || BARE_WORD.test(literal),
    brief: (literal.match(/[\u3400-\u9fff]/g) ?? []).length < 4,
    dotted: literal.includes(DOT),
  };
}

export function fill(out: string, values: readonly string[]): string {
  return out.replace(SLOT, (_, index: string, forms?: string) => {
    const value = values[Number(index)] ?? '';
    if (forms === undefined) return value;
    const one = value.trim() === '1';
    const [single, many] = forms.includes('|') ? forms.split('|') : ['', forms];
    return one ? single : many;
  });
}

export function createTranslator(messages: readonly Message[], language: 'ja' | 'en') {
  const column = language === 'en' ? 1 : 2;
  const exact = new Map<string, string>();
  const patterns: Pattern[] = [];
  const add = (zh: string, out: string) => {
    if (SLOT_TEST.test(zh)) patterns.push(compile(zh, out));
    else if (!exact.has(zh)) exact.set(zh, out);
  };
  for (const message of messages) add(message[0], message[column]);
  // 「· 已压缩」这类接在后面的半句，单独出现时也要认得。
  for (const message of messages) {
    if (LEADING_MARK.test(message[0])) add(message[0].replace(LEADING_MARK, ''), message[column].replace(/^[·,.;:、。]\s*/, ''));
  }
  patterns.sort((a, b) => b.weight - a.weight);
  const cache = new Map<string, string | null>();

  /** 逐段都认识才算数。 */
  function split(text: string, separator: readonly [string, string, string], depth: number): string | null {
    if (!text.includes(separator[0])) return null;
    const done: string[] = [];
    for (const piece of text.split(separator[0])) {
      const next = part(piece.trim(), depth + 1);
      if (next === null) return null;
      done.push(next);
    }
    return done.join(separator[column]).trimEnd();
  }

  /** 查不到返回 null。完全认得的说法优先，变量里有陌生内容（名字、文件名）的排在最后。 */
  function look(text: string, depth: number): string | null {
    const known = exact.get(text);
    if (known !== undefined) return known;
    if (depth > 4) return null;
    const list = split(text, LIST, depth);
    if (list !== null) return list;
    let loose: string | null = null, short: string | null = null;
    const joined = text.includes(DOT);
    for (const pattern of patterns) {
      if (pattern.anchor && !text.includes(pattern.anchor)) continue;
      const match = pattern.regex.exec(text);
      if (!match) continue;
      const values: string[] = [];
      let complete = true, fits = !pattern.strict;
      pattern.slots.forEach((slot, index) => {
        const captured = match[index + 1], next = part(captured, depth + 1);
        if (next === null) {
          complete = false;
          if (pattern.brief && SENTENCE.test(captured)) fits = false;
        }
        values[slot] = next ?? captured;
      });
      if (complete) {
        // 「3 页 · 2 项编辑」要逐段翻，不能让「{0} 项编辑」把前一段也吞进去。
        if (!joined || !pattern.brief || pattern.dotted) return fill(pattern.out, values);
        short ??= fill(pattern.out, values);
        continue;
      }
      if (fits) loose ??= fill(pattern.out, values);
    }
    for (const separator of SEPARATORS) {
      const done = split(text, separator, depth);
      if (done !== null) return done;
    }
    return short ?? loose;
  }
  const part = (text: string, depth: number) => (CJK.test(text) ? look(text.trim(), depth) : text);

  return (text: string): string => {
    if (!CJK.test(text)) return text;
    let result = cache.get(text);
    if (result === undefined) {
      const inner = text.trim();
      const found = look(inner, 0);
      result = found === null ? null : text.replace(inner, () => found);
      if (cache.size >= CACHE_LIMIT) cache.clear();
      cache.set(text, result);
    }
    return result ?? text;
  };
}
