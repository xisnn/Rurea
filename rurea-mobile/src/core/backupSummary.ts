/** [old]: a backup of an earlier Rurea, which holds the settings only. */
export type BackupCounts = {chats?: number; partners?: number; files?: number; old?: boolean};

export function backupSummary(save: boolean, counts: BackupCounts): string {
  const parts = [
    counts.chats ? `${counts.chats} 段聊天` : '',
    counts.partners ? `${counts.partners} 位伙伴` : '',
    counts.files ? `${counts.files} 个附件和照片` : '',
  ].filter(Boolean);
  const content = [...parts, '全部设置'].join('、');
  if (save) return `已存入：${content}。请记住口令，忘记后无法打开。`;
  if (counts.old) return '设置、记忆、技能、计划和小工具已恢复。这是旧版备份，里面没有聊天和伙伴。';
  return `已恢复：${content}。API Key 不在备份里，换了手机需要重新填写。`;
}
