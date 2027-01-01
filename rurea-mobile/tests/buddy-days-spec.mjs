// 「日子」：月历翻月、点开一天、记和改一个日子、提醒开关，以及聊天里的卡片。
import assert from 'node:assert/strict';
import test from 'node:test';
import { componentHarness, loadSource } from './support/component-harness.mjs';

const plain = value => JSON.parse(JSON.stringify(value ?? null));
const settle = async () => { for (let i = 0; i < 14; i++) await Promise.resolve(); };
const days = loadSource('core/days.ts');
const cell = (day, kind, label = day) => ({ day, kind, label, x: 0.1, y: 0.2, w: 0.13, h: 0.1 });
const tellers = [{ id: 'buddy-1', name: '小禾' }, { id: 'buddy-2', name: '流云' }];
const month = (over = {}) => ({
  on: true, minutes: 600, quiet: false, notified: true, today: '2027-01-19', month: '2027-01', pages: 2, earlier: true, later: true,
  image: 'file:///cache/month/a%20b.jpg', cells: [cell('2027-01-18', 'page'), cell('2027-01-22', 'days'), cell('2027-01-25', 'nothing')], tellers, ...over,
});
const opened = { day: '2027-01-22', page: false, words: '两笔扣款', ring: { x: 0.5, y: 0.6, w: 0.2, h: 0.15, image: 'file:///ring.png' }, note: { x: 0.2, y: 0.2, w: 0.7, h: 0.4, image: 'file:///note.png' }, touches: [{ id: 'd1', label: '视频会员', x: 0.3, y: 0.3, w: 0.5, h: 0.05 }] };
const form = (over = {}) => ({ id: 'd1', name: '视频会员', repeat: 'MONTH', first: '2027-01-22', lunar: false, amount: '25 元', ahead: 3, onTheDay: false, teller: 'buddy-1', only: false, at: '', skip: [], tell: '10:00', ...over });

function mount(file, name, props, answers = {}, outcome = { ok: true, where: '相册' }) {
  const calls = [], saved = [];
  const agentClient = {
    async buddy(id, op, input) {
      calls.push([id, op, plain(input ?? {})]);
      const answer = typeof answers[op] === 'function' ? answers[op](plain(input ?? {})) : answers[op];
      if (answer instanceof Error) throw answer;
      return answer;
    },
  };
  const parts = Object.fromEntries(['BuddyJournal', 'CollapsibleDrawer', 'DateTimeFields', 'DayEditor', 'HandCard', 'ImageViewer', 'LineIcon', 'MonthPicture'].filter(part => part !== name).map(part => [`./${part}`, { [part]: part }]));
  const screen = componentHarness(file, name, props, {
    '../core/agent': { agentClient }, '../core/days': days, '../core/fileSave': { saveImageToGallery: async (path, as) => { saved.push([path, as]); return outcome; } }, ...parts,
  });
  const open = async () => { screen.effects.forEach(run => run()); await settle(); screen.render(); };
  const press = async node => { (typeof node === 'string' ? screen.button(node) : node).props.onPress(); await settle(); screen.render(); };
  const find = type => screen.nodes().find(node => node.type === type);
  const shows = text => screen.nodes().some(node => node.type === 'Text' && node.children.flat().join('').includes(text));
  const act = async run => { run(); await settle(); screen.render(); };
  return { screen, calls, saved, open, press, find, shows, act };
}
const page = (answers, props = {}, outcome) => mount('components/BuddyDays.tsx', 'BuddyDays', { id: 'buddy-1', journal: true, ...props }, answers, outcome);

test('months turn one by one, over the end of a year too', async () => {
  const { screen, calls, open, press } = page({ dayMonth: input => month({ month: input.month ?? '2027-01', later: input.month !== '2027-02' }) });
  await open();
  await press('下个月');
  assert.deepEqual(calls.at(-1), ['buddy-1', 'dayMonth', { month: '2027-02' }]);
  assert.equal(screen.button('下个月').props.disabled, true);
  await press('上个月'); await press('上个月');
  assert.deepEqual(calls.at(-1), ['buddy-1', 'dayMonth', { month: '2026-12' }]);
  assert.equal(days.shiftMonth('2026-12', 1), '2027-01');
  assert.equal(days.shiftMonth('2027-01', -13), '2025-12');
});

test('a day with something opens, an empty one starts a new day on that date', async () => {
  const { calls, open, find, act } = page({ dayMonth: month(), dayOpen: opened, dayForm: form() });
  await open();
  await act(() => find('MonthPicture').props.onCell(cell('2027-01-22', 'days')));
  assert.deepEqual(calls.at(-1), ['buddy-1', 'dayOpen', { day: '2027-01-22' }]);
  assert.equal(find('MonthPicture').props.opened, opened);
  await act(() => find('MonthPicture').props.onTouch('d1'));
  assert.deepEqual(calls.at(-1), ['buddy-1', 'dayForm', { id: 'd1' }]);
  assert.equal(find('DayEditor').props.form.name, '视频会员');
  await act(() => find('DayEditor').props.onClose());
  await act(() => find('MonthPicture').props.onClose());
  assert.equal(find('MonthPicture').props.opened, null);
  const before = calls.length;
  await act(() => find('MonthPicture').props.onCell(cell('2027-01-25', 'nothing')));
  assert.equal(calls.length, before, 'nothing is asked or saved yet');
  assert.deepEqual(plain(find('DayEditor').props.form), { id: '', name: '', repeat: 'ONCE', first: '2027-01-25', lunar: false, amount: '', ahead: 1, onTheDay: true, teller: 'buddy-1', only: false, at: '', skip: [], tell: '10:00' });
  assert.equal(find('DayEditor').props.onRemove, undefined);
});

test('what comes next may be in another month', async () => {
  const { calls, open, find, act } = page({ dayMonth: input => month({ month: input.month ?? '2027-01' }), dayOpen: opened });
  await open();
  await act(() => find('MonthPicture').props.onCell(cell('2027-03-02', 'days')));
  assert.deepEqual(calls.slice(-2), [['buddy-1', 'dayMonth', { month: '2027-03' }], ['buddy-1', 'dayOpen', { day: '2027-03-02' }]]);
});

test('a written page opens whole, and the way back is the calendar', async () => {
  const { open, find, act } = page({ dayMonth: month(), dayOpen: { ...opened, day: '2027-01-18', page: true, touches: [{ id: '', label: '看整页', x: 0, y: 0, w: 1, h: 1 }] } });
  await open();
  await act(() => find('MonthPicture').props.onCell(cell('2027-01-18', 'page')));
  await act(() => find('MonthPicture').props.onTouch(''));
  assert.deepEqual([find('BuddyJournal').props.view, find('BuddyJournal').props.day], ['page', '2027-01-18']);
  await act(() => find('BuddyJournal').props.onBack());
  assert.ok(find('MonthPicture'));
  assert.equal(find('BuddyJournal').props.view, 'settings');
  await act(() => find('BuddyJournal').props.onWritten('2027-01-19'));
  assert.equal(find('BuddyJournal').props.day, '2027-01-19');
});

// Found by the user: back from the whole page, the calendar took no more taps.
test('back from a whole page the calendar is closed at once, however long the month takes', async () => {
  let asked = 0;
  const { open, find, act } = page({ dayMonth: () => (asked++ ? new Promise(() => {}) : month()), dayOpen: { ...opened, page: true } });
  await open();
  await act(() => find('MonthPicture').props.onCell(cell('2027-01-22', 'page')));
  await act(() => find('MonthPicture').props.onTouch(''));
  await act(() => find('BuddyJournal').props.onBack());
  assert.equal(find('MonthPicture').props.opened, null);
});

test('a note that is being put away does not grow again and never stays on the calendar', () => {
  // One value moves one way at a time: what starts last ends what ran before.
  const running = [];
  const animate = kind => value => ({
    start(done) { const before = value.now; value.now = { kind, done }; before?.done?.({ finished: false }); running.push(kind); },
    stop() {},
  });
  class Value { setValue(v) { this.at = v; Value.last = this; } interpolate() { return 0; } }
  const mounted = first => {
    running.length = 0;
    const screen = componentHarness('components/MonthPicture.tsx', 'MonthPicture', { data: month(), opened: first, busy: false, onCell() {}, onTouch() {}, onClose() {} }, {
      '../design/motion': { useMotionPreference: () => false, continuity: x => x },
      'react-native': { Animated: { Value, View: 'Animated.View', timing: animate('away'), spring: animate('grow') } },
    });
    const show = patch => { screen.render(patch); screen.effects.slice().forEach(run => run()); screen.render(); };
    const arrive = () => screen.nodes().filter(node => node.props?.onLoad).forEach(node => node.props.onLoad());
    const end = finished => { Value.last.now.done?.({ finished }); screen.render(); };
    const taps = () => screen.nodes().filter(node => node.props?.accessibilityRole === 'button').map(node => node.props.accessibilityLabel);
    return { show, arrive, end, taps };
  };
  const days = ['2027-01-18', '2027-01-22', '2027-01-25'];
  const late = mounted(opened);
  late.show({});
  late.show({ opened: null });
  late.arrive();
  assert.deepEqual(running, ['away'], 'the pictures came while it was being put away');
  late.end(true);
  assert.deepEqual(late.taps(), days);
  const cut = mounted(opened);
  cut.show({});
  cut.arrive();
  assert.deepEqual(running, ['grow']);
  cut.show({ opened: null });
  cut.end(false);
  assert.deepEqual(cut.taps(), days, 'a movement that was cut short leaves nothing behind either');
});

test('the notification leads straight to the newest page, an ordinary chat has no journal', async () => {
  const from = page({ dayMonth: month() }, { page: true });
  await from.open();
  assert.deepEqual([from.find('BuddyJournal').props.view, from.find('BuddyJournal').props.day], ['page', undefined]);
  const ordinary = page({ dayMonth: month({ pages: 0, tellers: [{ id: '', name: 'Rurea' }] }) }, { id: null, journal: false, page: true });
  await ordinary.open();
  assert.ok(ordinary.find('MonthPicture'));
  assert.equal(ordinary.find('BuddyJournal'), undefined);
  assert.equal(ordinary.screen.button('存成图片'), undefined, 'a month without pages is nothing to keep');
  await ordinary.press('记个日子');
  assert.equal(ordinary.find('DayEditor').props.form.teller, '');
});

test('a new day is saved and its month is shown', async () => {
  const { calls, open, press, find, act } = page({ dayMonth: input => month({ month: input.month ?? '2027-01' }), dayKeep: {} });
  await open();
  await press('记个日子');
  const next = form({ id: '', first: '2027-04-10' });
  await act(() => void find('DayEditor').props.onSave(next));
  assert.deepEqual(calls.slice(-2), [['buddy-1', 'dayKeep', plain(next)], ['buddy-1', 'dayMonth', { month: '2027-04' }]]);
  assert.equal(find('DayEditor'), undefined);
});

test('the picture to keep has none of the days, and says where it went', async () => {
  const { calls, saved, open, press, shows } = page({ dayMonth: month(), dayPicture: { image: 'file:///cache/month/a%20b-own.jpg' } });
  await open();
  assert.ok(shows('要记住的日子不会带上'));
  await press('存成图片');
  assert.deepEqual(calls.at(-1), ['buddy-1', 'dayPicture', { month: '2027-01' }]);
  assert.deepEqual(saved, [['/cache/month/a b-own.jpg', '手账-2027-01.jpg']]);
  assert.ok(shows('已存到相册'));
});

test('switch and time of the reminder, and why it may come late or silent', async () => {
  const { calls, open, find, shows, act } = page({ dayMonth: month(), daySettings: input => month({ ...input, quiet: true, notified: false }) });
  await open();
  assert.ok(!shows('安静时段里') && !shows('没有允许 Rurea 发通知'));
  await act(() => find('DateTimeFields').props.fields[0].onChange('23:30'));
  assert.deepEqual(calls.at(-1), ['buddy-1', 'daySettings', { on: true, minutes: 1410, month: '2027-01' }]);
  assert.ok(shows('会等安静时段过了再说') && shows('没有允许 Rurea 发通知'));
  await act(() => find('Switch').props.onValueChange(false));
  assert.deepEqual(calls.at(-1)[2], { on: false, minutes: 1410, month: '2027-01' });
  assert.equal(find('DateTimeFields'), undefined);
  assert.ok(shows('不替你付款'));
});

const editor = (first, props = {}) => {
  const sent = [];
  const view = mount('components/DayEditor.tsx', 'DayEditor', { form: first, tellers, onSave: async next => { sent.push(plain(next)); }, onClose() {}, ...props });
  const type = (label, text) => view.act(() => view.screen.nodes().find(node => node.props?.accessibilityLabel === label && node.props.onChangeText).props.onChangeText(text));
  const toggle = (label, on) => view.act(() => view.screen.nodes().find(node => node.type === 'Switch' && node.props.accessibilityLabel.startsWith(label)).props.onValueChange(on));
  return { ...view, sent, type, toggle };
};

test('the form keeps to what a repeat allows', async () => {
  const { screen, sent, press } = editor(form({ repeat: 'YEAR', ahead: 14, lunar: true, name: '妈妈生日', amount: '' }));
  screen.render();
  await press('每周');
  await press('记下');
  assert.deepEqual([sent[0].repeat, sent[0].ahead, sent[0].lunar], ['WEEK', 3, false], 'a week cannot be told 14 days ahead');
  assert.deepEqual(plain(days.aheadChoices('WEEK', 3)), [0, 1, 3]);
  assert.deepEqual(plain(days.aheadChoices('YEAR', 10)), [0, 1, 3, 7, 10, 14]);
  const other = editor(form());
  other.screen.render();
  await other.press('不提前');
  assert.equal(other.screen.nodes().find(node => node.type === 'Switch' && node.props.accessibilityLabel.startsWith('当天说一次')).props.value, true, 'told on the day at least');
  await other.press('1 天');
  await other.toggle('当天说一次', false);
  await other.press('流云');
  await other.toggle('只告诉', true);
  await other.type('名字', '  新名字 ');
  await other.press('记下');
  assert.deepEqual([other.sent[0].name, other.sent[0].ahead, other.sent[0].onTheDay, other.sent[0].teller, other.sent[0].only], ['新名字', 1, false, 'buddy-2', true]);
});

test('a time and single rounds that fall out are kept with the day', async () => {
  const lesson = form({ name: '吉他课', repeat: 'WEEK', first: '2027-01-20', amount: '', ahead: 0, onTheDay: true, skip: ['2027-02-03'] });
  const view = editor(lesson);
  view.screen.render();
  const fields = () => view.find('DateTimeFields').props.fields;
  assert.equal(fields().length, 1, 'no time until one is wanted');
  await view.toggle('写上几点', true);
  assert.ok(view.shows('10:00 才说'), 'nine is before the hour of the reminder');
  await view.act(() => fields()[1].onChange('19:00'));
  assert.ok(!view.shows('10:00 才说'));
  await view.toggle('跳过这一次', true);
  await view.press('记下');
  assert.deepEqual([view.sent[0].at, view.sent[0].skip], ['19:00', ['2027-02-03', '2027-01-20']]);

  const back = editor(lesson);
  back.screen.render();
  await back.press(back.screen.nodes().find(node => /2月3日/.test(node.props?.accessibilityLabel ?? '')));
  await back.press('记下');
  assert.deepEqual(back.sent[0].skip, []);
  const once = editor(lesson);
  once.screen.render();
  await once.press('只这一次');
  assert.equal(once.screen.nodes().find(node => node.props?.accessibilityLabel?.startsWith('跳过这一次')), undefined);
  await once.press('记下');
  assert.deepEqual(once.sent[0].skip, [], 'what comes once has no rounds to leave out');
});

test('a form without a name cannot be saved, an unreadable amount is said', async () => {
  const { screen, press, type, shows } = editor(form({ id: '', name: '' }), { onSave: async () => { throw new Error('金额没看懂，写成 25 或 1490 日元 这样'); } });
  screen.render();
  assert.equal(screen.button('记下').props.disabled, true);
  await type('名字', '视频会员');
  await type('多少钱（选填）', '不知道');
  await press('记下');
  assert.ok(shows('金额没看懂'));
  assert.equal(screen.button('记下').props.disabled, false);
  assert.equal(screen.button('删掉这个日子'), undefined, 'nothing to delete yet');
});

const offer = (over = {}) => ({
  id: 'd1', state: 'open', remove: false, name: '视频会员', icon: 'file:///video.png', line: '每月 22 号 · 25 元', before: '', next: '1 月 22 日 星期五', skipped: '', telling: '提前 3 天，说一次',
  teller: '小禾', only: false, unheard: '', after: '点了「记下」才会存', form: form(), ...over,
});
const card = (data, props = {}, answers = { dayCard: {} }) => mount('components/DayCard.tsx', 'DayCard', { session: 'chat-1', card: data, ...props }, answers);
const labels = view => view.screen.nodes().filter(node => node.props?.accessibilityRole === 'button').map(node => node.props.accessibilityLabel);

test('an offer is only saved by the button, and says what nobody said', async () => {
  const view = card({ kind: 'offer', run: 'run-1', tellers, offers: [offer({ unheard: '日期不是你原话里的，请对一下', before: '每月 22 号 · 15 元' })] });
  view.screen.render();
  assert.deepEqual(labels(view), ['记下', '改一改', '不用了']);
  assert.ok(view.shows('点了「记下」才会存') && view.shows('日期不是你原话里的') && view.shows('原来是 每月 22 号 · 15 元'));
  assert.deepEqual(view.calls, []);
  await view.press('记下');
  assert.deepEqual(view.calls, [['chat-1', 'dayCard', { run: 'run-1', id: 'd1', answer: 'yes' }]]);
  await view.press('改一改');
  assert.equal(view.calls.length, 1, 'looking at the form saves nothing');
  await view.act(() => void view.find('DayEditor').props.onSave(form({ amount: '30 元' })));
  assert.deepEqual(view.calls.at(-1)[2], { run: 'run-1', id: 'd1', answer: 'yes', form: form({ amount: '30 元' }) });
  assert.equal(view.find('DayEditor'), undefined);
});

test('answered offers have no buttons to save again, deleting asks the other way round', () => {
  const view = card({ kind: 'offer', run: 'run-1', tellers, offers: [offer({ state: 'kept', after: '记下了' }), offer({ id: 'd2', state: 'declined', after: '没有记' }), offer({ id: 'd3', remove: true, after: '点了「删掉」才会删' })] }, { onCalendar() {} });
  view.screen.render();
  assert.deepEqual(labels(view), ['看日历', '删掉', '留着']);
  assert.ok(view.shows('没有记'));
});

test('a card that was replaced has no buttons, a round left out is on the card', () => {
  const view = card({ kind: 'offer', run: 'run-1', tellers, offers: [offer({ state: 'moved', after: '改过了，看后面那张' }), offer({ id: 'd2', name: '吉他课', skipped: '1 月 6 日 星期三' })] });
  view.screen.render();
  assert.deepEqual(labels(view), ['记下', '改一改', '不用了']);
  assert.ok(view.shows('改过了，看后面那张') && view.shows('跳过') && view.shows('1 月 6 日 星期三'));
});

test('a reminder is closed with one tap; asking for ideas only fills in the words', async () => {
  const asked = [];
  const told = { kind: 'told', run: 'days-1', seen: false, total: '58 元', after: '这一轮不再提了', gift: '「妈妈生日」快到了，帮我想想送什么', groups: [{ date: '1 月 22 日 星期五', left: '还有 3 天', rows: [{ name: '视频会员', icon: 'file:///v.png', money: '25 元', more: '' }] }] };
  const view = card(told, { onAsk: text => asked.push(text), onCalendar() {} });
  view.screen.render();
  assert.deepEqual(labels(view), ['知道了', '帮我想想礼物', '看日历']);
  assert.ok(view.shows('还有 3 天') && view.shows('58 元') && !view.shows('这一轮不再提了'));
  await view.press('帮我想想礼物');
  assert.deepEqual(asked, ['「妈妈生日」快到了，帮我想想送什么']);
  assert.deepEqual(view.calls, []);
  await view.press('知道了');
  assert.deepEqual(view.calls, [['chat-1', 'dayCard', { run: 'days-1', id: '', answer: 'seen' }]]);
  const seen = card({ ...told, seen: true, gift: '' });
  seen.screen.render();
  assert.deepEqual(labels(seen), []);
  assert.ok(seen.shows('这一轮不再提了'));
});

test('the note grows out of the ring, and only what is on the note can be tapped while it is open', async () => {
  const picture = (day, over = {}) => mount('components/MonthPicture.tsx', 'MonthPicture', { data: month(), opened: day, busy: false, onCell() {}, onTouch() {}, onClose() {}, ...over });
  const closed = picture(null);
  closed.screen.render();
  assert.deepEqual(labels(closed), ['2027-01-18', '2027-01-22', '2027-01-25']);
  const taps = [];
  const open = picture(opened, { onTouch: id => taps.push(id) });
  open.screen.render();
  assert.deepEqual(labels(open), ['收起这一天', '视频会员']);
  await open.press('视频会员');
  assert.deepEqual(taps, ['d1']);
  const note = open.screen.nodes().map(node => [node.props?.style].flat(9).find(style => style?.transformOrigin)).find(Boolean);
  // Ring centre (0.6, 0.675) in a note that begins at (0.2, 0.2) and is 0.7 × 0.4.
  const [x, y, z] = note.transformOrigin;
  assert.ok(Math.abs(parseFloat(x) - 57.142857) < 0.01 && Math.abs(parseFloat(y) - 118.75) < 0.01 && z === 0, String(note.transformOrigin));
  assert.ok(x.endsWith('%') && y.endsWith('%'));
});

test('the picture in the middle of the chat leads to the days', () => {
  const seen = [];
  const sheet = session => componentHarness('components/AgentSessionInfoSheet.tsx', 'AgentSessionInfoSheet', {
    visible: true, session, running: false, configured: true, modelLabel: 'm', threadLength: 2, busy: false, downgradeBlocked: false,
    onClose: () => seen.push('closed'), onRename() {}, onOpenModelSheet() {}, onOpenSidebar() {}, onClearThread() {}, onOpenBuddyPanel: tab => seen.push(tab),
  }, { './RureaLiveAvatar': { RureaLiveAvatar: 'RureaLiveAvatar' }, '../core/useBrand': { useDisplayName: () => 'Rurea' }, '../core/agentPersistence': { isDefaultTitle: () => false, formatShortTime: () => '刚刚' }, '../i18n/chatTitle': { titleForEditing: title => title } });
  sheet({ id: 'b', buddyId: 'b', title: '小禾' }).button('打开伙伴的日子').props.onPress();
  assert.deepEqual(seen, ['closed', '日子']);
  assert.equal(sheet({ id: 'c', title: '买菜' }).button('打开伙伴的日子'), undefined, 'an ordinary chat has no companion');
});
