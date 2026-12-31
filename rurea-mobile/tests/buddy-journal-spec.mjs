// 每日手账：开关和几点写在月历下面，整页里翻页、划掉几句、存成图片、删除前先问；通知点进来就到这一页。
import assert from 'node:assert/strict';
import test from 'node:test';
import { componentHarness, loadSource } from './support/component-harness.mjs';

const settle = async () => { for (let i = 0; i < 12; i++) await Promise.resolve(); };
const page = (day, hidden = false) => ({
  day, image: `file:///cache/journal/a%20b/${day}.jpg`,
  lines: [{ key: 'title', text: '三次都是火锅', hidden: false }, { key: '0', text: '想比耳机价格　有一家不让看', hidden }, { key: 'end', text: '明天再看看', hidden: false }],
});
const state = (over = {}) => ({ on: true, minutes: 1290, note: '', today: '2026-12-31', days: ['2026-12-31', '2026-12-30', '2026-12-28'], page: page('2026-12-31'), ...over });

function journal(answers, outcome = { ok: true, where: '相册' }, props = { view: 'page' }) {
  const calls = [], dialogs = [], saved = [];
  const agentClient = {
    async buddy(id, op, input) {
      calls.push([op, JSON.parse(JSON.stringify(input ?? {}))]);
      assert.equal(id, 'buddy-1');
      const answer = typeof answers[op] === 'function' ? answers[op](input) : answers[op];
      if (answer instanceof Error) throw answer;
      return answer;
    },
  };
  const screen = componentHarness('components/BuddyJournal.tsx', 'BuddyJournal', { id: 'buddy-1', ...props }, {
    '../core/agent': { agentClient },
    '../core/fileSave': { saveImageToGallery: async (path, name) => { saved.push([path, name]); return outcome; } },
    './RureaDialog': { useDialog: () => (title, message, buttons) => dialogs.push({ title, message, buttons }) },
    './CollapsibleDrawer': { CollapsibleDrawer: 'CollapsibleDrawer' }, './DateTimeFields': { DateTimeFields: 'DateTimeFields' },
    './ImageViewer': { ImageViewer: 'ImageViewer' }, './LineIcon': { LineIcon: 'LineIcon' },
  });
  const open = async () => { screen.effects.forEach(run => run()); await settle(); screen.render(); };
  const press = async node => { (typeof node === 'string' ? screen.button(node) : node).props.onPress(); await settle(); screen.render(); };
  const find = type => screen.nodes().find(node => node.type === type);
  const shows = text => screen.nodes().some(node => node.type === 'Text' && node.children.flat().join('').includes(text));
  return { screen, calls, dialogs, saved, open, press, find, shows };
}

test('off at first: no time, no old note, but a page can be written by hand', async () => {
  const opened = [];
  const { screen, calls, open, press, find, shows } = journal({
    journal: state({ on: false, days: [], page: undefined, note: '没连上模型，过一会儿再写' }),
    journalWrite: state({ on: false, days: ['2026-12-31'] }),
  }, undefined, { view: 'settings', onWritten: day => opened.push(day) });
  await open();
  assert.equal(find('Switch').props.value, false);
  assert.equal(find('DateTimeFields'), undefined);
  assert.ok(!shows('上次没写成'));
  assert.ok(shows('当天的对话会发给它'), 'the user is told where the chats go');
  assert.equal(screen.button('存成图片'), undefined);
  await press('现在就写今天这一页');
  assert.deepEqual(calls.at(-1), ['journalWrite', {}]);
  assert.deepEqual(opened, ['2026-12-31'], 'the page that was just written is shown');
  assert.ok(screen.button('重写今天这一页'));
});

test('switch and time are saved together', async () => {
  const { screen, calls, open, find } = journal({ journal: state(), journalSettings: input => state(input) }, undefined, { view: 'settings' });
  await open();
  const field = find('DateTimeFields').props.fields[0];
  assert.equal(field.value, '21:30');
  field.onChange('07:05');
  await settle();
  screen.render();
  assert.deepEqual(calls.at(-1), ['journalSettings', { on: true, minutes: 425 }]);
  find('Switch').props.onValueChange(false);
  await settle();
  assert.deepEqual(calls.at(-1), ['journalSettings', { on: false, minutes: 425 }]);
});

test('a page opened from the calendar starts with that day and leads back', async () => {
  let back = 0;
  const { calls, open, press, screen } = journal({ journal: input => state({ page: page(input.day) }) }, undefined, { view: 'page', day: '2026-12-28', onBack: () => { back++; } });
  await open();
  assert.deepEqual(calls, [['journal', { day: '2026-12-28' }]]);
  assert.equal(screen.button('重写今天这一页'), undefined, 'an old page is not where today is written');
  await press('回到月历');
  assert.equal(back, 1);
});

test('a page that could not be written is not shown as written', async () => {
  const opened = [];
  const { open, press, shows } = journal({ journal: state({ days: [], page: undefined }), journalWrite: state({ days: [], notice: '没连上模型，过一会儿再写' }) }, undefined, { view: 'settings', onWritten: day => opened.push(day) });
  await open();
  await press('现在就写今天这一页');
  assert.deepEqual(opened, []);
  assert.ok(shows('没连上模型，过一会儿再写'));
});

test('turning pages goes to the next day that has one', async () => {
  const { screen, calls, open, press } = journal({ journal: input => state({ page: page(input.day ?? '2026-12-31') }) });
  await open();
  assert.equal(screen.button('后一页').props.disabled, true);
  await press('前一页');
  assert.deepEqual(calls.at(-1), ['journal', { day: '2026-12-30' }]);
  await press('前一页');
  assert.deepEqual(calls.at(-1), ['journal', { day: '2026-12-28' }]);
  assert.equal(screen.button('前一页').props.disabled, true);
  await press('后一页');
  assert.deepEqual(calls.at(-1), ['journal', { day: '2026-12-30' }]);
});

test('a line is crossed out and brought back, and is not read aloud meanwhile', async () => {
  const { screen, calls, open, press, find } = journal({ journal: state(), journalHide: input => state({ page: page('2026-12-31', input.hidden) }) });
  await open();
  await press(screen.nodes().find(node => node.props?.accessibilityLabel === '想比耳机价格　有一家不让看'));
  assert.deepEqual(calls.at(-1), ['journalHide', { day: '2026-12-31', key: '0', hidden: true }]);
  assert.equal(find('Image').props.accessibilityLabel, '三次都是火锅，明天再看看');
  await press(screen.nodes().find(node => node.props?.accessibilityLabel === '想比耳机价格　有一家不让看'));
  assert.deepEqual(calls.at(-1), ['journalHide', { day: '2026-12-31', key: '0', hidden: false }]);
});

test('saving hands over the picture on the screen, and says where it went', async () => {
  const { saved, open, press, shows } = journal({ journal: state() });
  await open();
  await press('存成图片');
  assert.deepEqual(saved, [['/cache/journal/a b/2026-12-31.jpg', '手账-2026-12-31.jpg']]);
  assert.ok(shows('已存到相册'));
  const refused = journal({ journal: state() }, { ok: false, reason: '没有写入相册的权限' });
  await refused.open();
  await refused.press('存成图片');
  assert.ok(refused.shows('没有写入相册的权限'));
});

test('writing again and deleting ask first', async () => {
  const { calls, dialogs, open, press, shows } = journal({
    journal: state(), journalWrite: state({ notice: '没连上模型，过一会儿再写' }), journalDelete: state({ days: ['2026-12-30'], page: page('2026-12-30') }),
  });
  await open();
  await press('重写今天这一页');
  await press('删除这一页');
  assert.deepEqual(calls.map(([op]) => op), ['journal'], 'asking does nothing yet');
  for (const { buttons } of dialogs) assert.equal(buttons.find(button => button.style === 'cancel').onPress, undefined);
  dialogs[1].buttons.at(-1).onPress();
  await settle();
  assert.deepEqual(calls.at(-1), ['journalDelete', { day: '2026-12-31' }]);
  dialogs[0].buttons.at(-1).onPress();
  await settle();
  assert.deepEqual(calls.at(-1), ['journalWrite', {}]);
  await open();
  assert.ok(!shows('正在写…'));
});

test('an error is shown in words, and the page before it stays', async () => {
  const { dialogs, open, press, find, shows } = journal({ journal: state(), journalDelete: new Error('没能删除这一页') });
  await open();
  await press('删除这一页');
  dialogs[0].buttons.at(-1).onPress();
  await settle();
  await press('放大这一页');
  assert.ok(shows('没能删除这一页'));
  assert.ok(find('Image'));
  assert.equal(find('ImageViewer').props.visible, true);
});

test('every chat has the days, only a companion has a journal in it, and the notification opens the page', async () => {
  const tabs = (session, journal) => {
    const screen = componentHarness('components/BuddyPanel.tsx', 'BuddyPanel', { session, initial: '日子', journal, onClose() {}, onSessions() {}, onDispatch() {} }, {
      '../core/agent': { agentClient: { buddy: async () => ({}) } }, '../core/brand': { nativeBridge: {} },
      './RureaDialog': { useDialog: () => () => {} }, './BuddyDays': { BuddyDays: 'BuddyDays' },
      './BuddyAvatar': { BuddyAvatar: 'BuddyAvatar', builtinAvatars: [] }, './SlideSegmented': { SlideSegmented: 'SlideSegmented' },
      './SoulPersonaEditor': { SoulPersonaEditor: 'SoulPersonaEditor' }, './CollapsibleDrawer': { CollapsibleDrawer: 'CollapsibleDrawer' },
    });
    screen.render();
    const { id, journal: own, page: first } = screen.nodes().find(node => node.type === 'BuddyDays').props;
    return [id, own, first];
  };
  assert.deepEqual(tabs({ id: 'buddy-1', buddyId: 'buddy-1', title: '流云' }), ['buddy-1', true, false]);
  assert.deepEqual(tabs({ id: 'buddy-1', buddyId: 'buddy-1', title: '流云' }, true), ['buddy-1', true, true]);
  assert.deepEqual(tabs(null), [null, false, false]);

  let waiting = 'buddy-1';
  const native = { consumePendingJournal: async () => { const now = waiting; waiting = null; return now; } };
  const { agentClient } = loadSource('core/agent.ts', { 'react-native': { NativeModules: { OutpostAgent: native, DshAgent: native, Agent: native, AgentModule: native }, Platform: { OS: 'android' } } });
  assert.equal(await agentClient.consumePendingJournal(), 'buddy-1');
  assert.equal(await agentClient.consumePendingJournal(), null);
});
