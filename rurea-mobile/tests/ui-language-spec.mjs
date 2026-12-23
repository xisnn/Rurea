// 三种界面语言和三档字号：词表完整、前后端同一套规则、每句界面文字都有英文和日文。
import assert from 'node:assert/strict';
import fs from 'node:fs';
import test from 'node:test';
import { componentHarness, loadSource } from './support/component-harness.mjs';
import { readMessages, scanAll } from '../scripts/i18n-scan.mjs';
import { createTranslator, fill } from '../src/i18n/translate.ts';

const messages = readMessages();
const cases = JSON.parse(fs.readFileSync(new URL('./fixtures/ui-text-cases.json', import.meta.url), 'utf8'));
const english = createTranslator(messages, 'en');
const japanese = createTranslator(messages, 'ja');
const HAN = /[\u3400-\u9fff]/;
const slots = text => [...new Set([...text.matchAll(/\{(\d)/g)].map(match => match[1]))].sort().join();

test('the word table has every sentence once, with the same variables in each language', () => {
  assert.equal(new Set(messages.map(([zh]) => zh)).size, messages.length);
  for (const [zh, en, ja] of messages) {
    assert.ok(en.trim() && ja.trim(), zh);
    assert.equal(slots(en), slots(zh), `${zh} → ${en}`);
    assert.equal(slots(ja), slots(zh), `${zh} → ${ja}`);
    assert.doesNotMatch(en, /[\u3400-\u9fff\u3040-\u30ff]/, zh);
  }
});

test('every sentence reads back as its own translation', () => {
  const values = ['3', '5', '7', '9', '11', '13'];
  for (const [zh, en, ja] of messages) {
    assert.equal(english(fill(zh, values)), fill(en, values));
    assert.equal(japanese(fill(zh, values)), fill(ja, values));
  }
});

// UiTextTest.kt 用同一份用例核对 Kotlin 那一份实现。
test('shared cases: composed status lines, counts and names', () => {
  for (const [zh, en, ja] of cases) {
    assert.equal(english(zh), en);
    assert.equal(japanese(zh), ja);
  }
});

test('what people write is left alone', () => {
  for (const text of ['你好，我是小明，帮我查一下天气', '把第三方网页保存下来，明天发给我', '任务列表与刷新', '工具详情与附件名称',
    '本地视频只读取工作区内文件', '回复通过邮件发出去', '选择题太难了，帮我讲讲', 'https://example.com/设置']) {
    assert.equal(english(text), text);
    assert.equal(japanese(text), text);
  }
});

test('every text on the screens has an English and a Japanese version', () => {
  const known = new Set(messages.map(([zh]) => zh));
  const missing = [...scanAll()].filter(([text]) => !known.has(text)).map(([text, { files }]) => `${[...files][0]}: ${text}`);
  assert.deepEqual(missing, [], '新增的界面文字要在 src/i18n/messages.json 里补上英文和日文');
});

test('renaming a chat that has no name yet starts from the name on screen', () => {
  const persistence = { isDefaultTitle: title => !title || title === '新对话' || title === '默认对话' };
  const { titleForEditing } = loadSource('i18n/chatTitle.ts', { '../core/agentPersistence': persistence, './uiSettings': { tr: createTranslator(messages, 'en') } });
  assert.equal(titleForEditing('新对话'), 'New chat');
  assert.equal(titleForEditing('买菜清单'), '买菜清单');
});

test('a text kept as it is does not carry words of our own', () => {
  const mixed = [];
  for (const name of fs.readdirSync(new URL('../src/', import.meta.url), { recursive: true })) {
    if (!name.endsWith('.tsx')) continue;
    const code = fs.readFileSync(new URL('../src/' + name.replaceAll('\\', '/'), import.meta.url), 'utf8');
    for (const [, children] of code.matchAll(/<Text raw (?:[^<>]|=>)*>([^<]*)<\/Text>/g)) {
      if (HAN.test(children.replace(/tr\((?:[^()]|\([^()]*\))*\)/g, ''))) mixed.push(`${name}: ${children.trim()}`);
    }
  }
  assert.deepEqual(mixed, [], '用户的内容和界面文字在同一个 Text 里时，界面文字要包一层 tr()');
});

test('texts handed to notifications and overlays have translations', () => {
  const sink = /(?:uiText|uiFirstLine|label|button|explain|say|toast|actionPill|smallButton|pillButton)\((?:if \([^\n]*\) (?:"[^"\n]*" else )?)?$/;
  const missing = [];
  for (const [text, { files, before }] of scanAll({ kotlin: true })) {
    if (!before.some(code => sink.test(code))) continue;
    if (HAN.test(english(text.replace(/\{\d\}/g, '7')))) missing.push(`${[...files][0]}: ${text}`);
  }
  assert.deepEqual(missing, []);
});

function settings(locale, saved = {}) {
  const store = new Map(Object.entries(saved));
  const module = loadSource('i18n/uiSettings.ts', {
    'react-native': { NativeModules: { I18nManager: { localeIdentifier: locale } } },
    './messages.json': messages,
    '@react-native-async-storage/async-storage': { __esModule: true, default: {
      getItem: async key => store.get(key) ?? null, setItem: async (key, value) => { store.set(key, value); },
    } },
  });
  return { ...module, store };
}

test('the first start follows the phone, and English serves every other language', async () => {
  for (const [locale, language] of [['zh_CN', 'zh'], ['zh_TW_#Hant', 'zh'], ['ja_JP', 'ja'], ['en_US', 'en'], ['de_DE', 'en'], [undefined, 'zh']]) {
    const ui = settings(locale);
    await ui.hydrateUiSettings();
    assert.equal(ui.getUiSettings().language, language, String(locale));
    assert.equal(ui.getUiSettings().textSize, 'standard');
  }
});

test('a choice is saved, announced to the screens and wins over the phone', async () => {
  const ui = settings('zh_CN');
  let changes = 0;
  const stop = ui.subscribeUiSettings(() => { changes++; });
  assert.equal(ui.tr('设置'), '设置');
  await ui.setUiLanguage('ja');
  assert.equal(ui.tr('设置'), '設定');
  await ui.setTextSize('extra');
  await ui.setTextSize('extra');
  assert.equal(changes, 2);
  stop();
  const next = settings('en_US', Object.fromEntries(ui.store));
  await next.hydrateUiSettings();
  assert.equal(JSON.stringify(next.getUiSettings()), JSON.stringify({ language: 'ja', textSize: 'extra' }));
  assert.equal(JSON.stringify(next.TEXT_SCALE), JSON.stringify({ standard: 1, large: 1.15, extra: 1.3 }));
});

test('damaged saved values fall back to the phone language and the standard size', async () => {
  const ui = settings('ja_JP', { rurea_language_v1: 'xx', rurea_text_size_v1: 'huge' });
  await ui.hydrateUiSettings();
  assert.equal(JSON.stringify(ui.getUiSettings()), JSON.stringify({ language: 'ja', textSize: 'standard' }));
});

function panel(reduced) {
  const chosen = [];
  const uiSettings = {
    UI_LANGUAGES: [{ id: 'zh', name: '简体中文' }, { id: 'ja', name: '日本語' }, { id: 'en', name: 'English' }],
    setUiLanguage: async value => { chosen.push(value); }, setTextSize: async value => { chosen.push(value); },
  };
  const harness = componentHarness('components/LanguageTextPanel.tsx', 'LanguageTextPanel', {}, {
    '../i18n/uiSettings': uiSettings,
    '../core/useBrand': { useDisplayName: () => 'Rurea' },
    '../design/haptics': { haptic: () => undefined },
    '../design/motion': { useMotionPreference: () => reduced, MOTION: { enter: 1, exit: 1 } },
    './SettingsRows': { useFocusHighlight: () => ({ overlay: null }) },
    './SlideSegmented': { SlideSegmented: 'SlideSegmented' },
    './Landscape': { Landscape: 'Landscape', landscapeHeight: () => 90 },
    './LetterSwap': { LetterSwap: 'LetterSwap', LetterBlurWarmUp: 'LetterBlurWarmUp', LETTERS_OUT_MS: 5 },
    './LineIcon': { LineIcon: 'LineIcon' },
    'react-native': { BackHandler: { addEventListener: () => ({ remove() {} }) } },
  });
  return { ...harness, chosen };
}

test('the settings card: three sizes, three languages, the switch waits for the letters to leave', async () => {
  const { find, nodes, render, chosen } = panel(false);
  const sizes = find(node => node.type === 'SlideSegmented');
  assert.equal(sizes.props.options.map(option => option.value).join(), 'standard,large,extra');
  sizes.props.onChange('large');
  assert.deepEqual(chosen, ['large']);
  find(node => node.props?.accessibilityLabel === '语言 简体中文').props.onPress();
  render();
  nodes(); // the menu mounts itself on this pass
  const items = nodes().filter(node => node.props?.accessibilityRole === 'menuitem');
  assert.equal(items.map(item => item.props.accessibilityLabel).join(), '简体中文,日本語,English');
  items[1].props.onPress();
  render();
  assert.equal(find(node => node.type === 'LetterSwap').props.leaving, true);
  assert.deepEqual(chosen, ['large'], 'the app must not redraw while the letters are still visible');
  await new Promise(resolve => setTimeout(resolve, 40));
  render();
  assert.deepEqual(chosen, ['large', 'ja']);
  assert.equal(find(node => node.type === 'LetterSwap').props.leaving, false);
  assert.equal(find(node => node.type === 'Landscape').props.run, 1);
});

test('touching the settings page does not wake the avatar on the chat page behind it', () => {
  const taps = loadSource('core/tapPoint.ts', {});
  const heard = [];
  taps.subscribeTouchStart(() => heard.push('chat'));
  taps.subscribeSettingsTouch(() => heard.push('settings'));
  taps.noteSettingsTouch({ nativeEvent: { pageX: 1, pageY: 2 } });
  assert.deepEqual(heard, ['settings']);
  taps.noteTouchStart({ nativeEvent: { pageX: 1, pageY: 2 } });
  assert.deepEqual(heard, ['settings', 'chat']);
  const settings = fs.readFileSync(new URL('../src/screens/AgentSettingsScreen.tsx', import.meta.url), 'utf8');
  assert.match(settings, /onTouchStart=\{noteSettingsTouch\}/);
  assert.doesNotMatch(settings, /noteTouchStart/);
});

test('the letters of a language change stay on the lines the text really has', () => {
  const { lettersByLine } = loadSource('components/LetterSwap.tsx', {
    react: { useState() {}, useMemo() {}, useEffect() {} }, 'react/jsx-runtime': {},
    'react-native': { Animated: {}, Easing: {}, View: 'View', StyleSheet: { create: value => value, absoluteFillObject: {} } },
    '../design/motion': {}, '../i18n/native': {},
  });
  const lines = [{ text: '明日、傘は要', height: 24 }, { text: 'る？', height: 24 }];
  const read = height => Array.from(lettersByLine(lines, height), line => Array.from(line).join(''));
  assert.deepEqual(read(24.3), ['明日、傘は要る？']);
  assert.deepEqual(read(48), ['明日、傘は要', 'る？']);
});

test('with reduced motion the language changes at once', () => {
  const { find, nodes, render, chosen } = panel(true);
  find(node => node.props?.accessibilityLabel === '语言 简体中文').props.onPress();
  render();
  nodes();
  nodes().filter(node => node.props?.accessibilityRole === 'menuitem')[2].props.onPress();
  assert.deepEqual(chosen, ['en']);
});
