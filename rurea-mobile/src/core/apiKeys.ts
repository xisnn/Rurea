import type { ModelProviderPresetId } from './agentUi';

export interface FoundApiKey {
  key: string;
  /** Null when several providers use this shape, as with a plain `sk-…`. */
  providerId: ModelProviderPresetId | null;
}

/** What people really paste: line breaks, quotes, `Bearer …`, `DEEPSEEK_API_KEY=…`. */
export function cleanApiKey(raw: string): string {
  const flat = raw.replace(/[\s\u200b\ufeff]+/g, ' ').trim();
  const found = /^(?:export )?(?:[\w-]*(?:api[_ -]?key|token)\w* ?[:=：] ?|authorization ?: ?)?(?:bearer )?["'`“‘]?([^\s"'`“”‘’]+)["'`”’]?[;,]?$/i.exec(flat);
  return found ? found[1] : flat;
}

const KEY_SHAPES: ReadonlyArray<readonly [RegExp, ModelProviderPresetId | null]> = [
  [/^sk-ant-[\w-]{20,}$/, 'anthropic'],
  [/^sk-or-[\w-]{20,}$/, 'openrouter'],
  [/^sk-(?:proj|svcacct)-[\w-]{20,}$/, 'openai'],
  [/^AIza[\w-]{30,}$/, 'gemini'],
  [/^[0-9a-f]{32}\.[A-Za-z0-9]{16}$/, 'zhipu'],
  [/^sk-[\w-]{20,}$/, null],
];

/** Null for anything that does not look like a key: the clipboard may hold private text. */
export function recognizeApiKey(text: string): FoundApiKey | null {
  if (text.length > 400) return null;
  const key = cleanApiKey(text);
  const shape = KEY_SHAPES.find(([pattern]) => pattern.test(key));
  return shape ? { key, providerId: shape[1] } : null;
}

export function maskApiKey(key: string): string {
  return `${key.slice(0, 6)}…${key.slice(-4)}`;
}
