/**
 * 带文字的基础组件，全 App 从这里引入，不直接用 react-native 的同名组件。
 * 语言和字号都在这里生效：切换时每个文字各自更新，不需要重启或整页重建。
 *
 * 用户自己写的、AI 写的内容（消息、对话标题、记忆、文件名……）加 raw，永远原样显示。
 */
import React, { forwardRef, useSyncExternalStore } from 'react';
import {
  PixelRatio, Pressable as RNPressable, StyleSheet, Switch as RNSwitch, Text as RNText, TextInput as RNTextInput,
  type PressableProps, type SwitchProps, type TextInputProps, type TextProps as RNTextProps, type TextStyle, type View,
} from 'react-native';
import { getUiSettings, subscribeUiSettings, TEXT_SCALE, translateTo } from './uiSettings';
import type { UiLanguage } from './translate';

export { tr } from './uiSettings';

export type TextProps = RNTextProps & {
  raw?: boolean;
  /** 格子大小固定的单行标签：换了语言或放大字号后放不下时缩小一点，不截断。 */
  fit?: boolean;
};
export type Text = RNText;
export type TextInput = RNTextInput;

export const useUiSettings = () => useSyncExternalStore(subscribeUiSettings, getUiSettings, getUiSettings);

/** 系统字号和 App 字号叠加后的上限；再大就没有页面放得下了。 */
const MAX_TOTAL_SCALE = 1.7;
const HEADLINE = 22;

/** 大标题本来就看得清，只放大一半，免得挤掉旁边的内容。 */
export function scaledTextStyle(style: TextStyle | undefined, scale: number): TextStyle | undefined {
  if (!style || scale === 1) return undefined;
  const { fontSize, lineHeight } = style;
  if (typeof fontSize !== 'number' && typeof lineHeight !== 'number') return undefined;
  const factor = (fontSize ?? 0) >= HEADLINE ? 1 + (scale - 1) / 2 : scale;
  const next: TextStyle = {};
  if (typeof fontSize === 'number') next.fontSize = Math.round(fontSize * factor * 10) / 10;
  if (typeof lineHeight === 'number') next.lineHeight = Math.round(lineHeight * factor * 10) / 10;
  return next;
}

export function appTextScale(size: keyof typeof TEXT_SCALE, systemScale = PixelRatio.getFontScale()): number {
  return Math.max(1, Math.min(TEXT_SCALE[size], MAX_TOTAL_SCALE / Math.max(1, systemScale)));
}

/** 需要自己算行高的地方（输入框）用。 */
export const useAppTextScale = () => appTextScale(useUiSettings().textSize);

const isPlain = (child: unknown) => child === null || child === undefined || typeof child !== 'object';
const plainText = (children: unknown[]) =>
  children.map(child => (typeof child === 'string' || typeof child === 'number' ? String(child) : '')).join('');

/** 相邻的文字先拼成一句再查表：「已用 {n} 次」在 JSX 里是三段。 */
export function translateChildren(children: React.ReactNode, language: UiLanguage): React.ReactNode[] {
  const list = Array.isArray(children) ? (children as unknown[]).flat(Infinity) : [children];
  const out: React.ReactNode[] = [];
  let run: unknown[] = [];
  const flush = () => {
    if (run.length === 0) return;
    out.push(translateTo(language, plainText(run)));
    run = [];
  };
  for (const child of list) {
    if (isPlain(child)) run.push(child);
    else { flush(); out.push(child as React.ReactNode); }
  }
  flush();
  return out;
}

/** 内置的宋体没有假名；日语界面改用系统衬线体，免得一句话里两种字体。 */
const READING_FACE = 'Rurea Reading';

function useScaled(style: TextInputProps['style'], fixed: boolean) {
  const { language, textSize } = useUiSettings();
  const scale = fixed ? 1 : appTextScale(textSize);
  if (scale === 1 && language !== 'ja') return style;
  const flat = StyleSheet.flatten(style) as TextStyle | undefined;
  const extra = scaledTextStyle(flat, scale);
  const face = language === 'ja' && flat?.fontFamily === READING_FACE ? { fontFamily: 'serif' } : undefined;
  return extra || face ? [style, extra, face] : style;
}

/** 读屏标签跟着界面语言走。 */
export function useUiLabels<P extends { accessibilityLabel?: string; accessibilityHint?: string; accessibilityValue?: { text?: string } }>(props: P): P {
  const { language } = useUiSettings();
  if (language === 'zh') return props;
  const { accessibilityLabel, accessibilityHint, accessibilityValue } = props;
  if (!accessibilityLabel && !accessibilityHint && !accessibilityValue?.text) return props;
  return {
    ...props,
    ...(accessibilityLabel ? { accessibilityLabel: translateTo(language, accessibilityLabel) } : null),
    ...(accessibilityHint ? { accessibilityHint: translateTo(language, accessibilityHint) } : null),
    ...(accessibilityValue?.text
      ? { accessibilityValue: { ...accessibilityValue, text: translateTo(language, accessibilityValue.text) } } : null),
  };
}

const SHRINK = { numberOfLines: 1, adjustsFontSizeToFit: true, minimumFontScale: 0.72 } as const;

export const Text = forwardRef<RNText, TextProps>(function Text({ raw, fit, ...given }, ref) {
  const { language, textSize } = useUiSettings();
  const { children, style, ...props } = useUiLabels(given);
  const scaled = useScaled(style, props.allowFontScaling === false);
  if (fit && (language !== 'zh' || TEXT_SCALE[textSize] > 1)) Object.assign(props, SHRINK);
  if (raw || language === 'zh') return <RNText {...props} ref={ref} style={scaled}>{children}</RNText>;
  return React.createElement(RNText, { ...props, ref, style: scaled }, ...translateChildren(children, language));
});

export const TextInput = forwardRef<RNTextInput, TextInputProps>(function TextInput(given, ref) {
  const { language } = useUiSettings();
  const { style, placeholder, ...props } = useUiLabels(given);
  const scaled = useScaled(style, props.allowFontScaling === false);
  return <RNTextInput {...props} ref={ref} style={scaled}
    placeholder={placeholder && language !== 'zh' ? translateTo(language, placeholder) : placeholder} />;
});

export const Pressable = forwardRef<View, PressableProps>(function Pressable(props, ref) {
  return <RNPressable {...useUiLabels(props)} ref={ref} />;
});

export const Switch = forwardRef<RNSwitch, SwitchProps>(function Switch(props, ref) {
  return <RNSwitch {...useUiLabels(props)} ref={ref} />;
});
