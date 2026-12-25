// 手绘风格：默认不变、颜色看得清、图标齐全、装饰不压文字、要用户拿主意的卡片保持原样。
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import { loadSource } from './support/component-harness.mjs';
import { splitSource } from './support/split-source.mjs';

const read = (path) => fs.readFileSync(new URL(`../${path}`, import.meta.url), 'utf8');
const react = {
  createContext: (value) => ({ _currentValue: value, Provider: 'Provider' }),
  useContext: (context) => context._currentValue,
  createElement: (type, props, ...children) => ({ type, props: props ?? {}, children }),
  memo: (component) => component, useMemo: (fn) => fn(), useSyncExternalStore: (_, get) => get(),
};
react.default = react;
const native = (OS) => ({ Platform: { OS }, StyleSheet: { create: (value) => value }, Animated: {} });
const handLook = () => loadSource('design/handLook.ts', { react, 'react-native': native('android'), './theme': {}, '../core/interfaceLook': {} });

const luminance = (hex) => [1, 3, 5].map((at) => parseInt(hex.slice(at, at + 2), 16) / 255)
  .map((v) => (v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4))
  .reduce((sum, v, i) => sum + v * [0.2126, 0.7152, 0.0722][i], 0);
const contrast = (a, b) => {
  const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x);
  return (hi + 0.05) / (lo + 0.05);
};

test('the look starts as standard, is kept, and anything unknown falls back to standard', async () => {
  const stored = new Map();
  const storage = { __esModule: true, default: {
    getItem: async (key) => stored.get(key) ?? null,
    setItem: async (key, value) => { stored.set(key, value); },
    removeItem: async (key) => { stored.delete(key); },
  } };
  const open = (OS = 'android') => loadSource('core/interfaceLook.ts', { 'react-native': native(OS), '@react-native-async-storage/async-storage': storage });
  const first = open();
  assert.equal(first.getInterfaceLookSnapshot(), 'standard');
  await first.setInterfaceLook('hand');
  assert.equal(first.getInterfaceLookSnapshot(), 'hand');
  const again = open();
  await again.hydrateInterfaceLook();
  assert.equal(again.getInterfaceLookSnapshot(), 'hand', 'kept after a restart');
  const elsewhere = open('ios');
  await elsewhere.hydrateInterfaceLook();
  assert.equal(elsewhere.getInterfaceLookSnapshot(), 'standard', 'only Android can draw it');
  for (const key of stored.keys()) stored.set(key, 'crayon');
  const odd = open();
  await odd.hydrateInterfaceLook();
  assert.equal(odd.getInterfaceLookSnapshot(), 'standard');
});

test('words and lines stay readable in every theme of both brands', () => {
  const { handLookOf, mixColors } = handLook();
  const { brandPalettes } = loadSource('design/tokens.ts');
  assert.equal(mixColors('#000000', '#FFFFFF', 0.5), '#808080');
  assert.equal(mixColors('#102030', '#FFFFFF', 0), '#102030');
  for (const [brand, modes] of Object.entries(brandPalettes)) for (const [mode, colors] of Object.entries(modes)) {
    const look = handLookOf({ colors, brand, isDark: mode === 'dark' });
    for (const [name, value] of Object.entries(look)) if (name !== 'isDark') assert.match(value, /^#[0-9a-f]{6}$/i, `${brand} ${mode} ${name}`);
    const pairs = [
      ['ink', look.ink, 'paper', look.paper, 7], ['ink', look.ink, 'card', look.card, 7],
      ['soft', look.soft, 'paper', look.paper, 4.5], ['soft', look.soft, 'card', look.card, 4.5],
      ['text', colors.text, 'bubble', look.bubble, 7], ['text', colors.text, 'wash', look.wash, 7],
      ['name', look.brand, 'paper', look.paper, 3], ['ink', look.ink, 'mark', look.mark, 4.5],
      ['ink', look.ink, 'wash', look.wash, 4.5], ['soft', look.soft, 'wash', look.wash, 3], ['edge', look.edge, 'paper', look.paper, 3],
    ];
    for (const [a, front, b, back, least] of pairs) {
      const got = contrast(front, back);
      assert.ok(got >= least, `${brand} ${mode}: ${a} on ${b} is ${got.toFixed(2)}, needs ${least}`);
    }
  }
});

test('every line icon has strokes that stay in its 24 grid', () => {
  const { handIconStrokes } = loadSource('design/handIcons.ts');
  const { LINE_ICONS } = loadSource('design/lineIcons.ts');
  for (const name of [...Object.keys(LINE_ICONS), 'arrowUp', 'arrowDown', 'chevronDown', 'close']) {
    const strokes = handIconStrokes(name);
    assert.ok(strokes.length > 0, name);
    for (const [use, ...points] of strokes) {
      assert.ok(use === 0 || use === 1, `${name}: ${use}`);
      assert.ok(points.length >= 4 && points.length % 2 === 0, `${name}: ${points.length} numbers`);
      assert.ok(points.every((v) => Number.isFinite(v) && v >= 0 && v <= 24), `${name} leaves the grid: ${points}`);
    }
  }
});

test('the twig only shows while there is free paper below the words', () => {
  const twig = { width: 220, height: 140, root: 22 };
  const { createHandRoom } = loadSource('components/HandDecor.tsx', {
    react, 'react-native': native('android'), '../design/motion': {}, '../design/handLook': {}, './Ink': { TWIG: twig },
  });
  const room = createHandRoom();
  const heard = [];
  const stop = room.subscribe(() => heard.push(room.isFree()));
  room.set({ viewport: 600 });
  assert.equal(room.isFree(), false, 'nothing is drawn before the content is measured');
  room.set({ end: 300 });
  room.set({ end: 320 });
  assert.deepEqual(heard, [true], 'told once');
  room.set({ end: 480 });
  assert.equal(room.isFree(), false, 'a long chat takes the space back');
  room.set({ end: 300 });
  room.set({ viewport: 380 });
  assert.equal(room.isFree(), false, 'so does the keyboard');
  stop();
  room.set({ viewport: 600 });
  assert.deepEqual(heard, [true, false, true, false]);
  const kotlin = read('android/agent-core/src/main/kotlin/com/dshpocket/agent/core/InkScenes.kt');
  const [, w, h] = read('src/components/Ink.tsx').match(/TWIG = \{ width: (\d+), height: (\d+)/);
  assert.deepEqual([Number(w), Number(h)], [twig.width, twig.height]);
  assert.match(kotlin, new RegExp(`TWIG_WIDTH = ${w}f`));
  assert.match(kotlin, new RegExp(`TWIG_HEIGHT = ${h}f`));
});

test('cards that ask for a decision, and everything opened over the chat, keep the plain look', () => {
  const feed = read('src/screens/AgentButlerFeed.tsx');
  const from = feed.indexOf('<HandScope value={null}>');
  const to = feed.indexOf('</HandScope>', from);
  assert.ok(from > 0 && to > from);
  const plain = feed.slice(from, to);
  assert.match(plain, /\{pending \? \(/);
  assert.match(plain, /停止/);
  const screen = read('src/screens/AgentButlerScreen.tsx');
  const open = screen.indexOf('<HandScope value={hand}>');
  const inside = screen.slice(open, screen.indexOf('</HandScope>', open));
  assert.ok(open > 0);
  for (const part of ['<AgentButlerTopBar', '<AgentButlerFeed', '<AgentButlerComposer']) assert.ok(inside.includes(part), part);
  assert.doesNotMatch(inside, /<(Modal|Sheet|\w*Sheet|\w*Drawer|\w*Dialog)\b/);
});

test('the side menu and the settings pages are drawn, first-run setup and pop-ups are not', () => {
  const settings = read('src/screens/AgentSettingsScreen.tsx');
  const setup = settings.indexOf('if (guided) return');
  const scope = settings.indexOf('<HandScope value={hand}>');
  assert.ok(setup > 0 && scope > setup, 'first-run setup returns before the drawn pages');
  assert.match(settings.slice(scope), /<SettingsPageNavigator/);
  const menu = splitSource('src/components/AgentSidebarDrawer.tsx');
  assert.match(menu, /<HandScope value=\{hand\}>/);
  for (const at of [...menu.matchAll(/<(Modal|MotionModal)\b/g)].map((m) => m.index)) {
    assert.ok(menu.lastIndexOf('<HandScope value={null}>', at) > menu.lastIndexOf('<HandScope value={hand}>', at), 'a pop-up of the side menu stays plain');
  }
});

test('changing the look neither hides what a card holds nor squares its corners', () => {
  const flatten = (style) => Object.assign({}, ...[style].flat(Infinity).filter(Boolean));
  const { HAND_CLEAR } = handLook();
  const { splitCardStyle } = loadSource('components/HandCard.tsx', {
    react, 'react-native': { StyleSheet: { flatten } }, '../design/handLook': { HAND_CLEAR }, './Ink': {},
  });
  const style = [{ marginHorizontal: 16, borderRadius: 22, padding: 16, backgroundColor: '#FFFFFF', borderWidth: 1, borderColor: '#EEEEEE' }, { marginTop: 8 }];
  const plain = splitCardStyle(style, false);
  const drawn = splitCardStyle(style, true);
  assert.deepEqual({ ...plain[0], ...plain[1] }, flatten(style), 'the standard look keeps every style');
  assert.deepEqual({ ...drawn[0] }, { marginHorizontal: 16, marginTop: 8 });
  // 原生那边：不写宽度会把内容整块裁掉；全 0 的透明色会让后来的底色丢圆角。
  assert.equal(drawn[1].borderWidth, 0);
  assert.equal(drawn[1].backgroundColor, HAND_CLEAR);
  assert.match(HAND_CLEAR, /^#(?!000000)[0-9A-F]{6}00$/);
  for (const file of ['components/AgentButlerStyles.ts', 'components/AgentSidebarDrawerStyles.ts', 'components/AgentWelcomeCanvas.tsx', 'components/ChatComposer.tsx',
    'components/ChatSearch.tsx', 'components/Header.tsx', 'components/JumpToBottomFab.tsx', 'components/SettingsRows.tsx', 'components/VoiceHoldButton.tsx', 'screens/AgentSettingsStyles.tsx']) {
    const source = read(`src/${file}`);
    assert.match(source, /HAND_CLEAR/, file);
    assert.doesNotMatch(source, /hand \? 'transparent'|(bare|clear)\b[^\n]*'transparent'/, file);
  }
});

test('the handwriting font ships with its licence, and long words never use it', () => {
  const licence = read('android/app/src/main/assets/licenses/rurea-hand.txt');
  assert.match(licence, /SIL OPEN FONT LICENSE/i);
  assert.ok(fs.statSync(new URL('../android/app/src/main/res/font/rurea_hand.ttf', import.meta.url)).size > 1_000_000);
  assert.match(read('android/app/src/main/java/com/dshpocket/MainApplication.kt'), /"Rurea Hand", R\.font\.rurea_hand/);
  for (const file of ['MarkdownText.tsx', 'ToolOutputViewer.tsx']) {
    const path = `src/components/${file}`;
    if (fs.existsSync(new URL(`../${path}`, import.meta.url))) assert.doesNotMatch(read(path), /handFace/);
  }
});
