/** 界面语言和字号：进程内一份，写进 AsyncStorage。RureaApp 负责转告原生层（通知、悬浮胶囊）。 */
import AsyncStorage from '@react-native-async-storage/async-storage';
import { NativeModules } from 'react-native';
import { createTranslator, type Message, type UiLanguage } from './translate';

export type { UiLanguage } from './translate';
export type TextSize = 'standard' | 'large' | 'extra';

export const UI_LANGUAGES: readonly { id: UiLanguage; name: string }[] = [
  { id: 'zh', name: '简体中文' }, { id: 'ja', name: '日本語' }, { id: 'en', name: 'English' },
];
export const TEXT_SCALE: Record<TextSize, number> = { standard: 1, large: 1.15, extra: 1.3 };

const LANGUAGE_KEY = 'rurea_language_v1';
const TEXT_SIZE_KEY = 'rurea_text_size_v1';

export interface UiSettings { language: UiLanguage; textSize: TextSize }

export function languageForLocale(locale: string | null | undefined): UiLanguage {
  const code = String(locale ?? '').toLowerCase();
  if (!code || code.startsWith('zh')) return 'zh';
  return code.startsWith('ja') ? 'ja' : 'en';
}

function systemLanguage(): UiLanguage {
  const manager = NativeModules?.I18nManager;
  return languageForLocale(manager?.localeIdentifier ?? manager?.getConstants?.()?.localeIdentifier);
}

let current: UiSettings = { language: systemLanguage(), textSize: 'standard' };
const listeners = new Set<() => void>();
const translators: Partial<Record<UiLanguage, (text: string) => string>> = {};

export const getUiSettings = () => current;
export function subscribeUiSettings(listener: () => void) {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
}

function translator(language: UiLanguage) {
  if (language === 'zh') return (text: string) => text;
  // 中文用户不需要词表，用到时才载入。
  return translators[language] ??= createTranslator(require('./messages.json') as Message[], language);
}

export const translateTo = (language: UiLanguage, text: string) => translator(language)(text);
/** 组件之外（读屏标签、发给模型的示例任务等）取当前语言的文案。 */
export const tr = (text: string) => translateTo(current.language, text);

function apply(next: Partial<UiSettings>) {
  const merged = { ...current, ...next };
  if (merged.language === current.language && merged.textSize === current.textSize) return;
  current = merged;
  for (const listener of [...listeners]) listener();
}

export async function hydrateUiSettings() {
  const [language, textSize] = await Promise.all([
    AsyncStorage.getItem(LANGUAGE_KEY), AsyncStorage.getItem(TEXT_SIZE_KEY),
  ]).catch(() => [null, null]);
  apply({
    ...(UI_LANGUAGES.some(item => item.id === language) ? { language: language as UiLanguage } : null),
    ...(textSize && textSize in TEXT_SCALE ? { textSize: textSize as TextSize } : null),
  });
}

export async function setUiLanguage(language: UiLanguage) {
  apply({ language });
  await AsyncStorage.setItem(LANGUAGE_KEY, language);
}

export async function setTextSize(textSize: TextSize) {
  apply({ textSize });
  await AsyncStorage.setItem(TEXT_SIZE_KEY, textSize);
}
