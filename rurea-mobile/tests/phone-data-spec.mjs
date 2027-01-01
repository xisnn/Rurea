import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import {summarizeApprovalAction} from '../src/core/agentUi.ts';

const read = file => fs.readFileSync(new URL('../' + file, import.meta.url), 'utf8');
test('calendar approval shows title, both local times and location in the visible card', () => {
  const args = {endMs: 1700003600000, location: 'Taipei', title: 'Meeting', startMs: 1700000000000};
  const summary = summarizeApprovalAction({toolName: 'phone_calendar_create', arguments: args, risk: 'write'});
  assert.equal(summary.toolTitle, '创建日程');
  assert.equal(summary.riskLabel, '写入系统日历');
  assert.deepEqual(summary.previewArgs.map(row => row.value), [args.title, new Date(args.startMs).toLocaleString(),
    new Date(args.endMs).toLocaleString(), args.location]);
  const written = summarizeApprovalAction({toolName: 'phone_calendar_create', arguments: {title: 'Meeting', start: '2027-01-08 15:00', end: '2027-01-08 16:00', location: 'Taipei'}, risk: 'write'});
  assert.deepEqual(written.previewArgs.map(row => row.value), ['Meeting', '2027-01-08 15:00', '2027-01-08 16:00', 'Taipei']);
  const reminded = minutes => summarizeApprovalAction({toolName: 'phone_calendar_create', arguments: {...args, remindMinutes: minutes}, risk: 'write'}).previewArgs.at(-1);
  assert.deepEqual([0, 30, 120, 2880].map(minutes => reminded(minutes).value), ['开始时提醒', '提前 30 分钟', '提前 2 小时', '提前 2 天']);
  assert.equal(reminded(30).label, '提醒');
  assert.match(read('src/components/AgentApprovalCard.tsx'), /summary\.previewArgs\.map/);
});
test('phone data grants originate only in the settings button and reflect limited photo access', () => {
  const settings = read('src/screens/AgentSettingsScreen.tsx');
  const panel = read('src/components/PhoneDataPermissions.tsx');
  // R27.14：手机数据权限独立成页（门控 phoneData），不再是「手机与副屏」页里的一段。
  assert.match(settings, /currentPage === 'phoneData'[\s\S]*?<PhoneDataPermissions status=\{phone\?\.phoneData\}/);
  assert.match(panel, /onPress=\{row.ready \? settings : \(\) => void request\(row.perms\)/);
  assert.doesNotMatch(panel, /useEffect|Alert\.alert/);
  for (const text of ['READ_CALENDAR', 'WRITE_CALENDAR', 'READ_CONTACTS', 'READ_MEDIA_IMAGES', 'READ_EXTERNAL_STORAGE',
    'READ_MEDIA_VISUAL_USER_SELECTED', '部分照片', 'Linking.openSettings', 'useDialog', 'MotionPressable']) assert.ok(panel.includes(text));
});

test('the card of a browser request says what Enter does', () => {
  const card = args => summarizeApprovalAction({toolName: 'browser_type', risk: 'write', arguments: {ref: 'r1', tabId: 't1', ...args}, argumentLabels: {text: '输入内容', submit: '打完之后'}}).previewArgs;
  assert.deepEqual(card({text: '你好', submit: true}), [{label: '输入内容', value: '你好'}, {label: '打完之后', value: '按回车，文字马上交出去；在聊天里就是发送', ours: true}]);
  assert.deepEqual(card({text: '你好', submit: false}), [{label: '输入内容', value: '你好'}]);
});
