import test from 'node:test';
import assert from 'node:assert/strict';
import { MODEL_PROVIDER_PRESETS, chooseDefaultModel } from '../src/core/agentUi.ts';
import { cleanApiKey, maskApiKey, recognizeApiKey } from '../src/core/apiKeys.ts';
import { asksForAccessibility, classifyAgentFailure } from '../src/core/agentRecovery.ts';
import { modelAddressProblem, tidyModelAddress } from '../src/core/modelAddress.ts';
import { readsOneWindow } from '../src/core/settingsPreflight.ts';
import { sheetColumnWidths } from '../src/core/sheetColumns.ts';
import { addSharedText } from '../src/core/sharedComposer.ts';
import { getModelThinkingSpec } from '../src/core/modelThinking.ts';
import { componentHarness } from './support/component-harness.mjs';

const turn = () => new Promise(resolve => setTimeout(resolve, 0));
const plain = 'sk-0123456789abcdef0123456789abcdef';
const claude = 'sk-ant-api03-ABCDEFGHIJKLMNOPQRSTUVWX';

test('a key is recognised however it was copied, and ordinary text never is', () => {
  for (const raw of [plain, `  ${plain}\n`, `"${plain}"`, `Bearer ${plain}`, `Authorization: Bearer ${plain}`, `DEEPSEEK_API_KEY=${plain}`, `export OPENAI_API_KEY="${plain}"`, `API Key：${plain}`]) {
    assert.equal(cleanApiKey(raw), plain, raw);
    assert.deepEqual(recognizeApiKey(raw), { key: plain, providerId: null });
  }
  assert.equal(recognizeApiKey(claude).providerId, 'anthropic');
  assert.equal(recognizeApiKey(`sk-or-v1-${'a'.repeat(64)}`).providerId, 'openrouter');
  assert.equal(recognizeApiKey(`sk-proj-${'a'.repeat(40)}`).providerId, 'openai');
  assert.equal(recognizeApiKey(`AIza${'b'.repeat(35)}`).providerId, 'gemini');
  assert.equal(recognizeApiKey(`${'0a'.repeat(16)}.AbCdEfGhIjKlMnOp`).providerId, 'zhipu');
  for (const text of ['', '晚上吃什么', '验证码 482913', 'https://platform.deepseek.com/api_keys', 'sk-short', `今天的 key 是 ${plain} 别外传`]) {
    assert.equal(recognizeApiKey(text), null, text);
  }
  assert.equal(maskApiKey(plain), 'sk-012…cdef');
});

test('every provider says where to get a key and starts with a model it still offers', () => {
  for (const preset of MODEL_PROVIDER_PRESETS) {
    if (preset.id === 'custom') continue;
    assert.match(preset.keyUrl, /^https:\/\//, preset.id);
    assert.ok(preset.keySteps, preset.id);
    assert.ok(preset.family.test(preset.defaultModel), `${preset.id} default is in its own family`);
  }
  const preset = id => MODEL_PROVIDER_PRESETS.find(item => item.id === id);
  assert.equal(chooseDefaultModel(preset('deepseek'), ['deepseek-v4-pro', 'deepseek-flash'], 'deepseek-chat'), 'deepseek-flash', 'a retired name is replaced');
  assert.equal(chooseDefaultModel(preset('openai'), ['gpt-6-cyber', 'gpt-6.9-sol', 'gpt-7-sol', 'gpt-6.10-sol', 'gpt-7-sol-search'], ''), 'gpt-7-sol', 'names newer than this app');
  assert.equal(chooseDefaultModel(preset('anthropic'), ['claude-sonnet-6', 'claude-sonnet-6-1', 'claude-haiku-9'], ''), 'claude-sonnet-6-1');
  assert.equal(chooseDefaultModel(preset('custom'), ['b', 'a'], 'a'), 'a');
  assert.equal(chooseDefaultModel(preset('custom'), ['b', 'a'], ''), 'b');
});

test('thinking levels follow what the current models accept', () => {
  assert.deepEqual(getModelThinkingSpec('OPENAI_COMPAT', 'deepseek-flash').tiers, ['auto', 'low', 'high']);
  assert.ok(!getModelThinkingSpec('ANTHROPIC', 'claude-sonnet-5-6').tiers.includes('off'));
  assert.ok(getModelThinkingSpec('ANTHROPIC', 'claude-opus-4-7').tiers.includes('off'));
  assert.equal(getModelThinkingSpec('ANTHROPIC', 'claude-sonnet-4-20250514').mode, 'budget');
  assert.equal(getModelThinkingSpec('GEMINI', 'gemini-4-neon').mode, 'budget_no_off');
});

test('an empty account is not reported as a bad key or a network fault', () => {
  const plan = classifyAgentFailure({ source: 'action', code: 'http-402', raw: 'Insufficient Balance' });
  assert.match(plan.title, /余额不足/);
  assert.match(plan.hint, /充值/);
});

async function openGuide(clipboard, opened, initialBundle = null, guided = true) {
  const listeners = [];
  const h = componentHarness('screens/AgentSettingsModelPage.tsx', 'AgentSettingsModelPage', {
    guided, styles: {}, initialBundle, onModelVerified() {}, onSummaryChange() {},
  }, {
    'react-native': {
      Linking: { openURL: async url => { opened.push(url); } },
      AppState: { addEventListener: (_, listener) => { listeners.push(listener); return { remove() {} }; } },
      Text: 'Text', View: 'View',
    },
    '../components/clipboard': { readTextFromClipboard: async () => { clipboard.reads += 1; return clipboard.text; } },
    '../components/RureaDialog': { useDialog: () => () => {} },
    '../components/AgentRecoveryCard': { AgentRecoveryCard: 'AgentRecoveryCard' },
    '../components/MotionPressable': { MotionPressable: 'Pressable' },
    '../components/CollapsibleDrawer': { CollapsibleDrawer: 'CollapsibleDrawer' },
    '../components/SlideSegmented': { SlideSegmented: 'SlideSegmented' },
    '../components/ThemedTextInput': { ThemedTextInput: 'TextInput' },
    '../components/ui': { SectionLabel: 'SectionLabel' },
    '../nav/NavigationPane': { AfterEnter: 'AfterEnter' },
  });
  h.effects.forEach(run => run());
  h.render();
  const back = async () => { listeners.forEach(listener => listener('active')); await new Promise(resolve => setTimeout(resolve, 450)); await turn(); h.render(); };
  const field = () => h.nodes().find(node => node.type === 'TextInput' && node.props.accessibilityLabel === '模型 API Key');
  return { h, back, field };
}

test('coming back from the key page offers the copied key, and only then looks at the clipboard', async () => {
  const clipboard = { text: claude, reads: 0 };
  const opened = [];
  const { h, back, field } = await openGuide(clipboard, opened);
  h.button('选择服务商 DeepSeek').props.onPress();
  h.render();
  await back();
  assert.equal(clipboard.reads, 0, 'returning for any other reason leaves the clipboard alone');

  h.button('去 DeepSeek 官网领取 API Key').props.onPress();
  assert.deepEqual(opened, ['https://platform.deepseek.com/api_keys']);
  await back();
  assert.equal(clipboard.reads, 1);
  assert.equal(field().props.value, '', 'nothing is filled in without a tap');
  assert.ok(!h.text().includes(claude), 'the full key is never shown');
  h.button('切换到 Claude 并填入').props.onPress();
  h.render();
  assert.equal(field().props.value, claude);
  assert.ok(h.button('去 Claude 官网领取 API Key'), 'the provider follows the key');
});

test('paste cleans the key and says so when there is none', async () => {
  const clipboard = { text: '晚上 7 点见', reads: 0 };
  const { h, field } = await openGuide(clipboard, []);
  h.button('选择服务商 DeepSeek').props.onPress();
  h.render();
  h.button('粘贴 API Key').props.onPress();
  await turn(); await turn(); h.render();
  assert.match(h.text(), /没有找到 API Key/);
  assert.equal(field().props.value, '');
  clipboard.text = `Bearer ${plain}\n`;
  h.button('粘贴 API Key').props.onPress();
  await turn(); await turn(); h.render();
  assert.equal(field().props.value, plain);
});

test('a new provider shows nothing of the one in use', async () => {
  const profile = (id, more) => ({ id, name: id, protocol: 'OPENAI_COMPAT', model: 'mine-1', baseUrl: 'https://mine.example/v1', hasKey: true, enabledModels: ['mine-1'], availableModels: ['mine-1'], ...more });
  const bundle = { revision: 1, settings: null, searchCfg: null, stepCfg: null, profiles: {
    activeProfileId: 'mine', thinkingEffort: 'auto', profiles: [profile('mine'), profile('bare', { hasKey: false, model: 'bare-1', baseUrl: 'https://bare.example/v1', enabledModels: [], availableModels: [] })] } };
  const { h } = await openGuide({ text: '', reads: 0 }, [], bundle, false);
  const values = () => h.nodes().filter(node => node.type === 'TextInput').map(node => node.props.value);
  assert.match(h.text(), /已加密保存在本机/);
  assert.ok(values().includes('https://mine.example/v1'));

  h.button('新建模型方案').props.onPress();
  h.render();
  assert.match(h.text(), /未保存/);
  assert.doesNotMatch(h.text(), /已加密保存在本机/);
  assert.ok(!values().some(value => /mine/.test(value ?? '')), `nothing of the old one: ${values()}`);

  // A service of one's own begins with an empty address, not with DeepSeek's.
  const address = () => h.nodes().find(node => node.type === 'TextInput' && node.props.accessibilityLabel === '模型服务地址')?.props.value;
  for (const first of ['DeepSeek', 'OpenAI']) {
    h.button(`选择服务商 ${first}`).props.onPress(); h.render();
    h.button('选择服务商 自定义').props.onPress(); h.render();
    assert.equal(address(), '', `after ${first}`);
    assert.doesNotMatch(h.nodes().find(node => node.type === 'TextInput' && node.props.accessibilityLabel === '模型服务地址').props.placeholder, /deepseek|openai/, 'and the grey words in it do not name one either');
    assert.ok(!values().some(value => /deepseek|gpt/.test(value ?? '')), `no model of ${first} either: ${values()}`);
  }
  h.button('连接并自动拉取可用模型').props.onPress(); await turn(); h.render();
  assert.match(h.text(), /请先填写服务地址/);
  h.nodes().find(node => node.type === 'TextInput' && node.props.accessibilityLabel === '模型服务地址').props.onChangeText('https://own.example/v1'); h.render();
  h.button('选择服务商 自定义').props.onPress(); h.render();
  assert.equal(address(), 'https://own.example/v1', 'what was typed stays');
});

test('an entry that is there already keeps its address when it is changed by hand', async () => {
  const bundle = { revision: 1, settings: null, searchCfg: null, stepCfg: null, profiles: { activeProfileId: 'mine', thinkingEffort: 'auto', profiles: [
    { id: 'mine', name: 'mine', protocol: 'OPENAI_COMPAT', model: 'deepseek-flash', baseUrl: 'https://api.deepseek.com/v1', hasKey: true, enabledModels: ['deepseek-flash'], availableModels: ['deepseek-flash'] }] } };
  const { h } = await openGuide({ text: '', reads: 0 }, [], bundle, false);
  h.button('选择服务商 自定义').props.onPress(); h.render();
  assert.equal(h.nodes().find(node => node.type === 'TextInput' && node.props.accessibilityLabel === '模型服务地址').props.value, 'https://api.deepseek.com/v1');
});

test('an address typed with Chinese punctuation is put right, and a wrong one is called by its name', () => {
  for (const typed of ['https：//api.deepseek.com/v1', 'https：／／api。deepseek。com／v1', ' https:、、api.deepseek.com、v1 ']) {
    assert.equal(tidyModelAddress(typed), 'https://api.deepseek.com/v1', typed);
  }
  assert.equal(modelAddressProblem('https://api.deepseek.com/v1'), null);
  assert.equal(modelAddressProblem('http://127.0.0.1:8080/v1'), null);
  assert.match(modelAddressProblem(''), /请先填写/);
  assert.match(modelAddressProblem('api.deepseek.com/v1'), /https:\/\/ 开头/);
  assert.match(modelAddressProblem('https://'), /打不开/);
  assert.match(modelAddressProblem('http://api.deepseek.com'), /必须使用 HTTPS/);
});

test('shared text goes into the draft, and only a text too long for it is attached as well', () => {
  assert.deepEqual(addSharedText('帮我总结', ' 一段文字 ', 100), { draft: '帮我总结\n一段文字', whole: true });
  assert.deepEqual(addSharedText('', '一二三四五', 3), { draft: '一二三', whole: false });
  assert.deepEqual(addSharedText('草稿', '  ', 3), { draft: '草稿', whole: true });
});

test('the button for accessibility comes when it is off and her answer is about it', () => {
  const said = { role: 'assistant', text: '要先打开无障碍，我才能看到屏幕。' };
  assert.equal(asksForAccessibility(false, said), true);
  assert.equal(asksForAccessibility(true, said), false);
  assert.equal(asksForAccessibility(undefined, said), false);
  assert.equal(asksForAccessibility(false, { role: 'user', text: '无障碍是什么' }), false);
  assert.equal(asksForAccessibility(false, { role: 'assistant', text: '好了' }), false);
});

test('a column is as wide as its longest words, within reason', () => {
  const [name, price, note] = sheetColumnWidths([['项目', '金额', '备注'], ['有机牛奶和两盒草莓', '12.00', '很'.repeat(80)], ['合计']], 130, 13);
  assert.ok(name >= 9 * 13, String(name));
  assert.equal(price, 120);
  assert.equal(note, 260);
  assert.deepEqual(sheetColumnWidths([], 360, 13), [120]);
});

test('reading one window of another app starts with Android 14', () => {
  assert.deepEqual([31, 33, 34, 36].map(readsOneWindow), [false, false, true, true]);
});
