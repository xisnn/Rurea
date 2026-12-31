// 主题记忆页：看得到上次整理改了什么，撤回要先问一句，没连上模型时说清楚。
import assert from 'node:assert/strict';
import test from 'node:test';
import { componentHarness } from './support/component-harness.mjs';

const settle = async () => { for (let i = 0; i < 12; i++) await Promise.resolve(); };

function panel(memory, answers = {}) {
  const calls = [], dialogs = [];
  let now = memory;
  const agentClient = {
    async buddy(id, op) {
      calls.push(op);
      if (op === 'state') return { settings: { dream: true }, ...now };
      const answer = answers[op];
      if (answer instanceof Error) throw answer;
      if (answer?.then) now = answer.then;
      return answer ?? {};
    },
  };
  const screen = componentHarness('components/BuddyPanel.tsx', 'BuddyPanel',
    { session: { id: 'buddy-1', buddyId: 'buddy-1', title: '流云' }, initial: '主题记忆', onClose() {}, onSessions() {}, onDispatch() {} }, {
      '../core/agent': { agentClient }, '../core/brand': { nativeBridge: {} },
      './RureaDialog': { useDialog: () => (title, message, buttons) => dialogs.push({ title, message, buttons }) },
      './BuddyJournal': { BuddyJournal: 'BuddyJournal' },
      './BuddyAvatar': { BuddyAvatar: 'BuddyAvatar', builtinAvatars: [] }, './SlideSegmented': { SlideSegmented: 'SlideSegmented' },
      './SoulPersonaEditor': { SoulPersonaEditor: 'SoulPersonaEditor' }, './CollapsibleDrawer': { CollapsibleDrawer: 'CollapsibleDrawer' },
    });
  const open = async () => { screen.effects.forEach(run => run()); await settle(); screen.render(); };
  return { screen, calls, dialogs, open };
}

const cards = [{ title: '习惯与偏好', body: '- 饮品：美式', pin: '' }];

test('the page tells what the last tidy-up changed, and undo asks first', async () => {
  const { screen, calls, dialogs, open } = panel({ cards, summary: '新增「饮品」', canUndo: true },
    { undo: { then: { cards: [], summary: '已恢复整理前的主题卡', canUndo: false } } });
  assert.equal(screen.button('撤回上次整理'), undefined, 'nothing to undo before the state is known');
  await open();
  assert.match(screen.text(), /上次整理 · /);
  assert.ok(screen.nodes().some(node => node.type === 'Text' && node.children.includes('新增「饮品」')));

  screen.button('撤回上次整理').props.onPress();
  await settle();
  assert.ok(!calls.includes('undo'), 'asking does not undo yet');
  assert.equal(dialogs.length, 1);
  assert.match(dialogs[0].message, /以后也不会再从那段聊天里记/);
  const cancel = dialogs[0].buttons.find(button => button.style === 'cancel');
  assert.equal(cancel.onPress, undefined);

  dialogs[0].buttons.find(button => button.style === 'destructive').onPress();
  await settle();
  screen.render();
  assert.equal(calls.filter(op => op === 'undo').length, 1);
  assert.equal(calls.at(-1), 'state', 'the cards are read again');
  assert.equal(screen.button('撤回上次整理'), undefined, 'it can be undone once');
  assert.equal(screen.button('习惯与偏好.md'), undefined);
});

test('without anything to take back there is no undo button', async () => {
  const { screen, open } = panel({ cards, summary: '', canUndo: false });
  await open();
  assert.equal(screen.button('撤回上次整理'), undefined);
  assert.ok(screen.button('立即整理'));
  assert.doesNotMatch(screen.text(), /上次整理/);
});

test('a tidy-up that could not reach the model says that the chats are kept', async () => {
  const notice = '这次没连上模型，聊天先留着，稍后再整理';
  const { screen, open } = panel({ cards, summary: '', canUndo: false }, { dream: { notice } });
  await open();
  screen.button('立即整理').props.onPress();
  await settle();
  screen.render();
  assert.ok(screen.nodes().some(node => node.type === 'Text' && node.children.includes(notice)));
});

test('a failed undo shows why and keeps the cards', async () => {
  const { screen, dialogs, open } = panel({ cards, summary: '新增「饮品」', canUndo: true }, { undo: new Error('没有可恢复的快照') });
  await open();
  screen.button('撤回上次整理').props.onPress();
  dialogs[0].buttons.at(-1).onPress();
  await settle();
  screen.render();
  assert.ok(screen.nodes().some(node => node.type === 'Text' && node.children.includes('没有可恢复的快照')));
  assert.ok(screen.button('习惯与偏好.md'));
});
