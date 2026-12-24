// 展开、图标、日期选择、省电动画这一批界面改动的行为用例。
import assert from 'node:assert/strict';
import fs from 'node:fs';
import test from 'node:test';
import { componentHarness, loadSource } from './support/component-harness.mjs';

const read = file => fs.readFileSync(new URL('../src/' + file, import.meta.url), 'utf8');
const flat = style => Object.assign({}, ...[style].flat(Infinity).filter(Boolean));
const wait = ms => new Promise(resolve => setTimeout(resolve, ms));

test('every line icon draws something inside its own box, at any size', () => {
  const { LINE_ICONS, layoutLineIcon } = loadSource('design/lineIcons.ts');
  const names = Object.keys(LINE_ICONS);
  assert.ok(names.length > 60);
  for (const name of names) for (const size of [15, 19, 24]) {
    const parts = layoutLineIcon(name, size, '#123456');
    assert.ok(parts.length > 0, name);
    for (const part of parts) {
      const { left, top, width, height } = flat(part);
      for (const value of [left, top, width, height]) assert.ok(Number.isFinite(value), `${name} ${JSON.stringify(part)}`);
      assert.ok(width > 0 && height > 0, name);
      // 弧线是一整个圆，只有一边描了颜色，看不见的部分可以伸到框外。
      if (Object.values(flat(part)).includes('transparent')) continue;
      assert.ok(left >= -1 && top >= -1 && left + width <= size + 1 && top + height <= size + 1, `${name} leaves its box at ${size}`);
    }
  }
});

test('tool, settings and health tables only name icons that exist', () => {
  const { LINE_ICONS } = loadSource('design/lineIcons.ts');
  const tokens = loadSource('design/tokens.ts');
  const { SETTINGS_HOME_ROWS, HOME_ROWS, HOME_MASTER_SWITCH } = loadSource('core/settingsHome.ts');
  const used = [
    HOME_MASTER_SWITCH.icon,
    ...(SETTINGS_HOME_ROWS ?? HOME_ROWS).map(row => row.icon),
    ...['read_screen', 'tap', 'web_search', 'some_unknown_tool'].map(name => tokens.toolMeta(name).icon),
  ];
  for (const name of used) assert.ok(name in LINE_ICONS, String(name));
});

test('the running dots are one native animation and never re-render what is around them', () => {
  for (const file of ['AgentExecutionTimeline', 'AgentThinkingAccordion', 'AgentStreamingBubble']) {
    const source = read(`components/${file}.tsx`);
    assert.match(source, /<WaveDots\b/, file);
    assert.doesNotMatch(source, /setInterval\(\(\) => \{?\s*setDot/, file);
  }
  const started = [], stopped = [], timings = [];
  const mount = still => componentHarness('components/WaveDots.tsx', 'WaveDots', { still }, {
    'react-native': { Animated: {
      timing: (_value, config) => { timings.push(config); return {}; },
      loop: () => ({ start: () => started.push(1), stop: () => stopped.push(1) }),
    } },
  });
  const h = mount(false);
  const cleanup = h.effects.map(fn => fn()).filter(Boolean);
  assert.equal(h.nodes().filter(node => node.type === 'Animated.View').length, 3);
  assert.equal(started.length, 1);
  assert.equal(timings[0].useNativeDriver, true);
  cleanup.forEach(fn => fn());
  assert.equal(stopped.length, 1);

  mount(true).effects.forEach(fn => fn());
  assert.equal(started.length, 1, 'reduced motion keeps the dots still');
});

test('the chat avatar rests when nobody touches the page, and wakes at a touch or when a task starts', async () => {
  const motion = loadSource('core/rureaAvatarMotion.ts');
  assert.ok(motion.RUREA_AVATAR_TIMING.idleRestMs >= 10_000);
  const listeners = new Set();
  const h = componentHarness('components/RureaLiveAvatar.tsx', 'RureaLiveAvatar', { variant: 'hero', reduceMotionOverride: false }, {
    '../core/rureaAvatarMotion': { ...motion, RUREA_AVATAR_TIMING: { ...motion.RUREA_AVATAR_TIMING, idleRestMs: 30 } },
    '../core/tapPoint': { subscribeTouchStart: fn => { listeners.add(fn); return () => listeners.delete(fn); } },
    'react-native': { Animated: { Value: class { setValue() {} interpolate() { return 0; } stopAnimation(cb) { cb?.(0.4); } } } },
  });
  const faces = () => h.nodes().filter(node => node.type === 'Image').length;
  // 只跑头像图层自己的 effect（淡出后卸载）；父组件的计时不能每次渲染都重来。
  const settle = () => { for (let i = 0; i < 2; i += 1) { h.render(); h.effects.length = 0; h.nodes(); h.effects.splice(0).forEach(fn => fn()); } h.render(); };
  h.nodes();
  const moving = faces();
  h.effects.splice(0).forEach(fn => fn());
  assert.equal(listeners.size, 1);
  await wait(60);
  settle();
  assert.equal(faces(), moving - 1, 'the animated picture is gone, only the still one is left');

  [...listeners].at(-1)({ x: 1, y: 1 });
  h.render();
  assert.equal(faces(), moving, 'a touch brings it back');

  await wait(60);
  settle();
  h.render({ active: true });
  assert.equal(faces(), moving, 'it never rests while a task runs');
});

test('the sketch avatar is a choice: off by default, kept, and never in place of a picture somebody picked', async () => {
  const pref = loadSource('core/chatAvatarPreference.ts');
  assert.equal(pref.getSketchAvatarSnapshot(), false);
  await pref.setSketchAvatarEnabled(true);
  const restarted = loadSource('core/chatAvatarPreference.ts');
  assert.equal(await restarted.hydrateSketchAvatar(), true);

  const identity = { brand: 'rurea', customName: null, customIcon: null };
  const art = loadSource('core/brandArt.ts');
  const avatar = (props = {}, sketch = true) => componentHarness('components/RureaLiveAvatar.tsx', 'RureaLiveAvatar', { variant: 'hero', reduceMotionOverride: false, ...props }, {
    './chatAvatarPreference': { subscribeSketchAvatar: () => () => {}, getSketchAvatarSnapshot: () => sketch },
    './brand': { getBrandSnapshot: () => identity, subscribeBrand: () => () => {}, resolveDisplayName: () => 'Rurea' },
    './brandArt': art, '../core/brandArt': art,
    'react-native': { requireNativeComponent: name => name },
  });
  const stage = h => h.find(node => node.type === 'RureaAvatarStage').props;
  const pictures = h => h.nodes().filter(node => node.type === 'Image').map(node => node.props.source);

  for (const brand of ['rurea', 'hotaru']) {
    identity.brand = brand;
    assert.equal(stage(avatar()).sketch, brand);
    assert.deepEqual(pictures(avatar()), [art.brandArt[brand].avatarSketch], 'the still sketch waits under the moving one');
    assert.deepEqual(pictures(avatar({ variant: 'compact' })), [art.brandArt[brand].avatarSketchSmall], 'small avatars show a still face');
    assert.equal(stage(avatar({}, false)).sketch, undefined);
    assert.equal(pictures(avatar({}, false))[0], art.brandArt[brand].avatar);
  }
  identity.brand = 'rurea';
  assert.equal(stage(avatar({ avatarValue: 'hotaru' })).sketch, 'hotaru', 'a companion with an official avatar follows, whatever the theme');
  assert.deepEqual(pictures(avatar({ avatarValue: 'hotaru', variant: 'compact' })), [art.brandArt.hotaru.avatarSketchSmall]);
  assert.equal(stage(avatar({ avatarValue: 'hotaru' }, false)).sketch, undefined);
  assert.equal(pictures(avatar({ avatarValue: 'hotaru' }, false))[0], art.brandArt.hotaru.avatar);
  assert.equal(stage(avatar({ avatarValue: 'moon' })).sketch, undefined, 'an old emoji avatar stays');
  assert.equal(stage(avatar({ avatarValue: 'file:///cat.png' })).sketch, undefined, 'so does a picture picked for a companion');
  identity.customIcon = 'file:///my.png';
  assert.equal(stage(avatar()).sketch, undefined, 'and one the user picked');
  assert.equal(stage(avatar({ avatarValue: 'hotaru' })).sketch, 'hotaru', 'which says nothing about the companion');

  // The small round picture in lists, panels and beside replies.
  const small = (value, size, sketch = true) => componentHarness('components/BuddyAvatar.tsx', 'BuddyAvatar', { value, size }, {
    './chatAvatarPreference': { subscribeSketchAvatar: () => () => {}, getSketchAvatarSnapshot: () => sketch },
    './brandArt': art, '../core/brandArt': art,
  });
  const image = h => h.nodes().find(node => node.type === 'Image')?.props;
  assert.equal(image(small('hotaru', 28)).source, art.brandArt.hotaru.avatarSketchSmall);
  assert.equal(image(small('rurea', 42)).source, art.brandArt.rurea.avatarSketch);
  assert.equal(image(small('hotaru', 28)).style.backgroundColor, art.brandArt.hotaru.sketchPaper.light[1], 'the drawing is see-through and needs its paper');
  assert.equal(image(small('hotaru', 28, false)).source, art.brandArt.hotaru.avatar);
  assert.equal(image(small('file:///cat.png', 28)).source.uri, 'file:///cat.png');
  assert.equal(image(small('moon', 28)), undefined);

  const panel = read('components/BrandSettingsPanel.tsx');
  assert.match(panel, /testID="chat-sketch-avatar"/);
});

test('the avatar shows what is going on, and each tap reaches the native stage', () => {
  const { resolveAvatarMood } = loadSource('core/rureaAvatarMotion.ts');
  const mood = (waiting, replying, running, completed = false) => resolveAvatarMood({ waiting, replying, running, completed });
  assert.equal(mood(false, false, false), 'idle');
  assert.equal(mood(false, false, true), 'thinking');
  assert.equal(mood(false, true, true), 'replying');
  assert.equal(mood(true, true, true), 'waiting', 'what the user has to answer comes first');
  assert.equal(mood(false, false, false, true), 'done', 'only a finished answer is celebrated');
  assert.equal(mood(false, true, false, true), 'replying', 'and not before the last words are there');
  assert.match(read('screens/AgentButlerFeed.tsx'), /waiting: Boolean\(pending \|\| handoff\) \|\| phase === 'waiting_user',\s*replying: streamingBubble\.mode === 'streaming',\s*running,\s*completed: phase === 'completed',/);

  let opened = 0;
  const h = componentHarness('components/RureaLiveAvatar.tsx', 'RureaLiveAvatar', { variant: 'hero', mood: 'waiting', reduceMotionOverride: false, onTap: () => { opened += 1; } }, {
    'react-native': { requireNativeComponent: name => name },
  });
  const stage = () => h.find(node => node.type === 'RureaAvatarStage').props;
  assert.equal(stage().mood, 'waiting');
  assert.equal(stage().ringColor, h.theme.colors.gold);
  const before = stage().taps;
  h.find(node => node.type === 'Pressable').props.onPress();
  h.render();
  assert.equal(stage().taps, before + 1);
  assert.equal(opened, 1);
  h.render({ mood: 'done' });
  assert.equal(stage().ringColor, h.theme.colors.brand, 'finished looks like idle');
  h.render({ mood: undefined, visible: false });
  assert.deepEqual([stage().mood, stage().paused], ['idle', true], 'a covered page draws nothing');
  h.render({ visible: true, reduceMotionOverride: true });
  assert.deepEqual([stage().animated, stage().paused], [false, false]);
});

test('date and time texts: only real days, a sensible default, months starting on Monday', () => {
  const time = loadSource('core/dateTimeFields.ts');
  assert.equal(time.parseDateText('2026-02-30'), null);
  assert.equal(time.parseDateText('2026-2-3'), null);
  assert.equal(time.toDateText(time.parseDateText('2028-02-29')), '2028-02-29');
  assert.equal(time.parseTimeText('24:00'), null);
  assert.deepEqual({ ...time.parseTimeText('08:05') }, { hour: 8, minute: 5 });

  const now = new Date(2026, 11, 23, 23, 58, 20).getTime();
  const next = new Date(time.defaultOnceAt(now));
  assert.equal(`${time.toDateText(next)} ${time.toTimeText(next)}`, '2026-12-24 00:05');
  assert.ok(next.getTime() - now >= 5 * 60_000);

  const february = time.monthCells(2027, 1); // 2027-02-01 是周一，正好四行。
  assert.equal(february.length, 28);
  assert.equal(february[0], '2027-02-01');
  const december = time.monthCells(2026, 11);
  assert.deepEqual([...december.slice(0, 2)], [null, '2026-12-01']);
  assert.equal(december.length % 7, 0);
  assert.equal(december.filter(Boolean).length, 31);

  const today = new Date(2026, 11, 31);
  assert.equal(time.describeDate('2026-12-31', today), '今天 12月31日');
  assert.equal(time.describeDate('2027-01-01', today), '明天 1月1日');
  assert.equal(time.describeDate('2027-01-02', today), '2027年1月2日 周六');
  assert.equal(time.nudgeMinute('08:59', 1), '08:00');
  assert.equal(time.nudgeMinute('08:00', -1), '08:59');
});

test('picking a day closes the calendar, picking a time stays open; past days are off', () => {
  const { toDateText } = loadSource('core/dateTimeFields.ts');
  const now = new Date();
  const picked = [];
  const field = (key, kind, value) => ({ key, kind, label: kind === 'date' ? '日期' : '时刻', value, onChange: next => picked.push([key, next]) });
  const h = componentHarness('components/DateTimeFields.tsx', 'DateTimeFields', {
    fields: [field('date', 'date', toDateText(now)), field('time', 'time', '09:00')],
  });
  const openers = () => h.nodes().filter(node => node.props.accessibilityState && 'expanded' in node.props.accessibilityState);
  assert.equal(openers().length, 2);
  assert.equal(h.button('下个月'), undefined);

  openers()[0].props.onPress(); h.render();
  assert.equal(openers()[0].props.accessibilityState.expanded, true);
  assert.equal(h.button('上个月').props.disabled, true, 'there is nothing to pick before this month');
  h.button('下个月').props.onPress(); h.render();
  const days = h.nodes().filter(node => node.type === 'Pressable' && /月\d+日/.test(node.props.accessibilityLabel ?? '') && !('expanded' in node.props.accessibilityState));
  assert.ok(days.length >= 28 && days.every(node => !node.props.disabled));
  days[4].props.onPress(); h.render();
  const target = new Date(now.getFullYear(), now.getMonth() + 1, 5);
  assert.deepEqual(picked, [['date', toDateText(target)]]);
  assert.equal(h.button('下个月'), undefined, 'the calendar closes once a day is chosen');

  openers()[1].props.onPress(); h.render();
  h.button('21 点').props.onPress(); h.render();
  h.button('35 分').props.onPress(); h.render();
  h.button('晚 1 分钟').props.onPress(); h.render();
  assert.deepEqual(picked.slice(1), [['time', '21:00'], ['time', '09:35'], ['time', '09:01']]);
  assert.ok(h.button('21 点'), 'hour and minute can be chosen one after the other');
});

test('a new plan is saved with the day and time that were tapped, nothing typed', async () => {
  const saved = [];
  const h = componentHarness('components/AgentScheduledTasksPanel.tsx', 'AgentScheduledTasksPanel', { visible: true }, {
    '../core/agent': { agentClient: {
      quietHours: async () => ({ enabled: true, start: '22:00', end: '07:00' }),
      listScheduledTasks: async () => [],
      updateScheduledTask: async (op, value) => { saved.push([op, value]); },
    } },
  });
  h.button('新建计划').props.onPress(); h.render();
  const field = label => h.nodes().find(node => node.props.accessibilityState && 'expanded' in node.props.accessibilityState && node.props.accessibilityLabel.startsWith(label));
  h.button('标题').props.onChangeText('喝水');
  h.nodes(); field('日期').props.onPress();
  h.nodes(); h.button('下个月').props.onPress();
  const day = h.nodes().find(node => /月15日/.test(node.props.accessibilityLabel ?? '') && node.type === 'Pressable' && 'selected' in node.props.accessibilityState);
  day.props.onPress();
  field('时刻').props.onPress();
  h.button('18 点').props.onPress();
  h.button('30 分').props.onPress();
  h.button('保存计划').props.onPress();
  await wait(5);
  assert.equal(saved.length, 1);
  const [op, value] = saved[0];
  const now = new Date();
  assert.equal(op, 'create');
  assert.equal(value.title, '喝水');
  assert.deepEqual({ ...value.schedule }, { type: 'once', at: new Date(now.getFullYear(), now.getMonth() + 1, 15, 18, 30).getTime() });
});

/** 只有删除组件需要的那几样：带 key 的子元素，以及「渲染途中改状态会马上重来一遍」。 */
function removable(exported, props = {}, reduced = false) {
  const row = key => ({ type: 'Text', props: { key }, children: [key] });
  const away = [], moves = [];
  let done;
  const h = componentHarness('components/RemovableRows.tsx', exported, { ...props, children: ['a', 'b', 'c'].map(row) }, {
    '../design/motion': { useMotionPreference: () => reduced },
    './useReveal': {
      useCollapseAway: (height, gap, onDone) => { away.push([height, gap]); done = onDone; return { View: 'Away', style: {} }; },
      useMoveAway: (dx, dy, fade, onDone) => { moves.push([dx, dy, fade]); if (fade) done = onDone; return { View: 'Moving', style: {} }; },
    },
  }, react => Object.assign(react, {
    isValidElement: node => Boolean(node?.type),
    Children: { toArray: kids => [kids].flat(Infinity).filter(Boolean).map(node => ({ ...node, key: node.props.key })) },
  }));
  const settle = () => { h.effects.splice(0).forEach(fn => fn()); };
  const layout = () => h.nodes().filter(node => node.props.onLayout).forEach((node, index) =>
    node.props.onLayout({ nativeEvent: { layout: { x: (index % 2) * 100, y: Math.floor(index / 2) * 60, height: 50 + index } } }));
  const show = keys => { h.render({ children: keys.map(row) }); h.render(); };
  const order = () => h.nodes().filter(node => node.type === 'Text').map(node => node.children[0]);
  layout(); settle();
  return { h, show, order, away, moves, finish: () => { done(); h.render(); } };
}

test('one row leaving is told apart from a search, a reorder or an addition', () => {
  const { removedIndex } = loadSource('components/RemovableRows.tsx', {
    react: { default: {} }, 'react-native': { StyleSheet: { create: x => x } }, '../design/motion': {}, './useReveal': {},
  });
  const abc = ['a', 'b', 'c'];
  assert.deepEqual([['b', 'c'], ['a', 'c'], ['a', 'b']].map(after => removedIndex(abc, after)), [0, 1, 2]);
  assert.equal(removedIndex(['a'], []), 0);
  for (const after of [['a'], ['c', 'a'], ['a', 'd'], abc, ['a', 'b', 'c', 'd'], []]) assert.equal(removedIndex(abc, after), -1);
});

test('a deleted row stays until it has folded away, at its own height and with the list gap', () => {
  const list = removable('RemovableRows', { gap: 6 });
  list.show(['a', 'c']);
  assert.deepEqual(list.order(), ['a', 'b', 'c'], 'still in its old place');
  const leaving = list.h.find(node => node.type === 'Away');
  assert.equal(leaving.props.pointerEvents, 'none');
  assert.deepEqual(list.away.at(-1), [51, 6]);
  list.finish();
  assert.deepEqual(list.order(), ['a', 'c']);

  // 欢迎卡片是划走的，内容已经在屏幕外，只收空位。
  const swiped = removable('RemovableRows', { gap: 12, swipedAway: true });
  swiped.show(['b', 'c']);
  assert.deepEqual(swiped.order(), ['b', 'c']);
  assert.ok(swiped.h.find(node => node.type === 'Away'));

  const calm = removable('RemovableRows', {}, true);
  calm.show(['a', 'c']);
  assert.equal(calm.h.find(node => node.type === 'Away'), undefined, 'reduced motion removes it at once');
  const searched = removable('RemovableRows');
  searched.show(['c']);
  assert.deepEqual(searched.order(), ['c']);
});

test('a deleted card fades while the next ones slide into the place before them', () => {
  const grid = removable('RemovableCells', { style: { width: '50%' } });
  grid.show(['a', 'c']);
  grid.moves.length = 0;
  assert.deepEqual(grid.order(), ['a', 'b', 'c']);
  // 自己原地淡出；第二行第一格滑到第一行右边。
  assert.deepEqual(grid.moves, [[0, 0, true], [100, -60, false]]);
  // 途中列表刷新（内容一样）不会打断。
  grid.show(['a', 'c']);
  assert.deepEqual(grid.order(), ['a', 'b', 'c']);
  grid.finish();
  assert.deepEqual(grid.order(), ['a', 'c']);
  assert.equal(grid.h.find(node => node.type === 'Moving'), undefined, 'no container that carries an offset is kept');
});

test('holding a message only listens: moving, lifting or a second finger calls it off', async () => {
  const react = { useRef: value => ({ current: value }), useMemo: fn => fn(), useEffect: () => undefined };
  react.default = react;
  const { useHold } = loadSource('components/useHold.ts', { react });
  const seen = [];
  const touch = (x, y, count = 1) => ({ nativeEvent: { pageX: x, pageY: y, touches: Array(count).fill({}) } });
  const make = () => useHold(point => seen.push([point.x, point.y]));
  const still = make(), moved = make(), lifted = make(), pinched = make();
  still.onTouchStart(touch(50, 60)); still.onTouchMove(touch(54, 63));
  moved.onTouchStart(touch(1, 1)); moved.onTouchMove(touch(1, 30));
  lifted.onTouchStart(touch(2, 2)); lifted.onTouchEnd();
  pinched.onTouchStart(touch(3, 3)); pinched.onTouchStart(touch(9, 9, 2));
  await wait(470);
  assert.deepEqual(seen, [[50, 60]]);
  // Pressable 会抢走文字自己的手势，按住就选不了字了。
  const rows = read('components/AgentThreadMessageRow.tsx');
  assert.doesNotMatch(rows, /onLongPress/);
  assert.match(rows, /<View \{\.\.\.hold\}><MarkdownView/);
});

test('the bar next to the finger stays on the page, copies or deletes, and leaves at a touch elsewhere', () => {
  const listeners = new Set(), copied = [];
  const openRef = { current: null };
  const h = componentHarness('components/MessageMenu.tsx', 'MessageMenu', { openRef }, {
    '../core/tapPoint': { subscribeTouchStart: fn => { listeners.add(fn); return () => listeners.delete(fn); } },
    '../design/haptics': { haptic() {} },
    './clipboard': { copyTextToClipboard: text => { copied.push(text); return true; } },
  });
  h.nodes()[0].props.onLayout({ nativeEvent: { layout: { width: 360, height: 600 } } });
  h.nodes()[0].props.ref.current = { measure: done => done(0, 0, 360, 600, 0, 40) };
  const bar = () => h.find(node => node.type === 'Animated.View');
  const open = (y, extra = {}) => { openRef.current({ text: '你好', x: 350, y, ...extra }); h.render(); };
  let deleted = 0;

  const settle = () => h.effects.splice(0).map(fn => fn());
  settle();
  assert.equal(bar(), undefined);
  open(300, { onDelete: () => { deleted += 1; } });
  bar().props.onLayout({ nativeEvent: { layout: { width: 200 } } }); h.render();
  const place = flat(bar().props.style);
  assert.equal(place.left, 360 - 200 - 12, 'it does not run off the right edge');
  assert.equal(place.top, 300 - 40 + 48, 'below the finger, counted from the top of the chat');
  h.button('复制全文').props.onPress(); h.render();
  assert.deepEqual(copied, ['你好']);
  h.button('删除这条消息').props.onPress(); h.render();
  assert.equal(deleted, 1);
  assert.equal(bar(), undefined);

  open(300);
  assert.equal(h.button('删除这条消息'), undefined);
  settle();
  const pressed = () => [...listeners].at(-1)({ x: 1, y: 1 });
  bar().props.onTouchStart(); pressed(); h.render();
  assert.ok(bar(), 'touching the bar itself keeps it');
  pressed(); h.render();
  assert.equal(bar(), undefined);

  const { messageMenuTop } = loadSource('components/MessageMenu.tsx', {
    react: h.react, 'react-native': { StyleSheet: { create: x => x }, Animated: {}, Easing: {} },
    '../design/theme': {}, '../design/motion': {}, '../design/haptics': {}, './clipboard': {}, './MotionPressable': {}, './LineIcon': {},
  });
  assert.ok(messageMenuTop(20, 600) - 20 > messageMenuTop(200, 600) - 200, 'right under the header the system bar flips below the text, so leave room');
  for (const y of [0, 47, 48, 169, 400, 560, 600]) {
    const top = messageMenuTop(y, 600);
    assert.ok(top >= 12 && top + 44 <= 600, `y=${y} top=${top}`);
  }
});

test('sizes that change on every frame reach the page once, after they have come to rest', async () => {
  const { createSettledPatch } = loadSource('core/settledPatch.ts');
  const seen = [];
  const settled = createSettledPatch(patch => seen.push({ ...patch }), 30);
  for (let frame = 0; frame < 12; frame++) {
    settled.push({ composer: 112 + frame });
    settled.push({ chat: 600 - frame });
    await wait(4);
  }
  assert.deepEqual(seen, [], 'nothing while it is still moving');
  await wait(60);
  assert.deepEqual(seen, [{ composer: 123, chat: 589 }]);
  settled.push({ composer: 112 });
  await wait(60);
  assert.deepEqual(seen.slice(1), [{ composer: 112 }], 'an old value is not repeated');
  settled.push({ composer: 130, chat: 580 });
  settled.flush({ chat: 300 });
  assert.deepEqual(seen.slice(2), [{ composer: 130, chat: 300 }], 'the keyboard does not wait, and what was pending goes along');
  settled.push({ composer: 1 });
  settled.cancel();
  await wait(60);
  assert.equal(seen.length, 3);
});

test('the chat page does not re-render on every frame of the tool drawer', () => {
  const screen = read('screens/AgentButlerScreen.tsx');
  const body = name => screen.match(new RegExp(`const ${name} = useCallback\\([\\s\\S]*?\\n  \\}, \\[`))?.[0] ?? '';
  for (const name of ['handleChatBoundsChange', 'handleComposerHeightChange']) {
    assert.match(body(name), /settled\.push\(/, name);
    assert.doesNotMatch(body(name), /setLayout\(/, name);
  }
  assert.match(screen, /onImeOverlapChange=[\s\S]{0,200}keyboardMovedRef\.current = true/);
  const composer = read('components/ChatComposer.tsx');
  assert.match(composer, /onToolsOpenChange\?\.\(true\);\s*return \(\) => onToolsOpenChange\?\.\(false\);/);
});
