import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import {loadSource} from './support/component-harness.mjs';
import {backupPasswordProblem, backupSummary} from '../src/core/backupSummary.ts';
const read = name => fs.readFileSync(new URL('../' + name, import.meta.url), 'utf8');

test('file library preserves native provenance, file size and relative path', async () => {
  const row = {relativePath: 'notes/today.md', name: 'today.md', kind: 'file', sizeBytes: 23};
  let selected;
  const {localConfiguration: client} = loadSource('core/localConfiguration.ts', {'react-native': {NativeModules: {OutpostAgent: {
    listOutputs: async () => JSON.stringify([row]), previewOutput: async path => (selected = path, JSON.stringify({text: 'sample'})),
  }}}, '../design/haptics': {}});
  assert.equal(JSON.stringify(await client.outputs()), JSON.stringify([row]));
  assert.equal((await client.preview(row.relativePath)).text, 'sample'); assert.equal(selected, row.relativePath);
});
test('restore applies verified appearance through the active theme and haptic stores', async () => {
  const applied = []; const style = JSON.stringify({theme: 'dark', haptics: false, intensity: 'gentle'});
  const {localConfiguration: client} = loadSource('core/localConfiguration.ts', {'react-native': {NativeModules: {OutpostAgent: {
    pendingAppearance: async () => style, appliedAppearance: async raw => applied.push(raw),
  }}}, '../design/haptics': {setHapticEnabled: async v => applied.push(v), setHapticIntensity: async v => applied.push(v)}});
  await client.applyAppearance(v => applied.push(v)); assert.deepEqual(applied, [false, 'gentle', 'dark', style]);
});
test('batch push updates current progress without waiting for polling or duplicating snapshots', () => {
  const {applyStreamEvent} = loadSource('core/agentStream.ts', {});
  const batchEvent = {seq: 3, type: 'batch_progress', detail: '{}', at: 1};
  const prev = {runId: 'r', phase: 'running', step: 1, events: []};
  const push = {runId: 'r', phase: 'running', step: 1, batchEvent};
  const first = applyStreamEvent(prev, push);
  assert.equal(first.events[0], batchEvent);
  assert.equal(applyStreamEvent(first, push).events.length, 1);
});
test('settings and batch actions use the live bridge and themed controls', () => {
  const panel = read('src/components/LocalConfigurationPanel.tsx');
  for (const part of ['config.setPaused', 'config.transfer', 'useDialog', 'ThemedTextInput', 'switchColors', 'secureTextEntry']) assert.ok(panel.includes(part));
  const card = read('src/components/BatchProgressCard.tsx'); assert.match(card, /batch_progress/); assert.match(card, /onPress={stop}/);
});

test('migration uses encrypted transfers and recovery, and rejects app-owned document providers', () => {
  const base = 'android/app/src/main/java/com/dshpocket/agent/';
  const restore = read(base + 'LocalConfiguration.kt');
  const picker = read(base + 'BackupDocuments.kt');
  assert.match(picker, /runtime[.]exportBackup/);
  assert.match(picker, /runtime[.]restoreBackup/);
  assert.match(restore, /EncryptedConfiguration[.]seal\(out, password\)/);
  assert.match(restore, /atomicWriteBytes\(journal.toPath\(\), settings.encrypt/);
  assert.match(restore, /settings.decrypt\(saved\)/);
  for (const file of ['BackupDocuments.kt', 'MiniAppDocuments.kt', 'LinuxSandboxModule.kt', 'SpeechSettingsModule.kt', 'PersonaDocuments.kt']) {
    assert.ok(read(base + file).includes('externalDocument('), file);
  }
  assert.match(read(base + 'ExternalDocument.kt'), /provider.applicationInfo.uid != applicationInfo.uid/);
});

test('the backup result says what was saved, and that keys and old backups are different', () => {
  assert.equal(backupSummary(true, { chats: 12, partners: 3, files: 48 }), '已存入：12 段聊天、3 位伙伴、48 个附件和照片、大部分设置。请记住口令，忘记后无法打开。');
  assert.equal(backupSummary(true, { chats: 0, partners: 0, files: 0 }), '已存入：大部分设置。请记住口令，忘记后无法打开。');
  assert.match(backupSummary(false, { chats: 1, partners: 0, files: 0 }), /^已恢复：1 段聊天、大部分设置。模型和 API Key、审批档位、系统权限不在备份里/);
  assert.match(backupSummary(false, { old: true }), /旧版备份，里面没有聊天和伙伴/);
});

test('a backup passphrase is long enough and typed twice the same', () => {
  assert.match(backupPasswordProblem('1', '1'), /至少 8 位/);
  assert.match(backupPasswordProblem('correct horse', ''), /再输一次/);
  assert.match(backupPasswordProblem('correct horse', 'correct hosre'), /不一样/);
  assert.equal(backupPasswordProblem('correct horse', 'correct horse'), null);
  // An older backup may have a shorter one, so restoring takes what is typed.
  assert.match(read('android/app/src/main/java/com/dshpocket/agent/' + 'BackupDocuments.kt'), /if \(export\) 8 else 1/);
});
