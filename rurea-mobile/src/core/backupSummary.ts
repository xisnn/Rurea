/** [old]: a backup of an earlier Rurea, which holds the settings only. */
export type BackupCounts = {chats?: number; partners?: number; files?: number; old?: boolean};

export function backupSummary(save: boolean, counts: BackupCounts): string {
  const parts = [
    counts.chats ? `${counts.chats} 段聊天` : '',
    counts.partners ? `${counts.partners} 位伙伴` : '',
    counts.files ? `${counts.files} 个附件和照片` : '',
  ].filter(Boolean);
  const content = [...parts, '大部分设置'].join('、');
  if (save) return `已存入：${content}。请记住口令，忘记后无法打开。`;
  if (counts.old) return '设置、记忆、技能、计划和小工具已恢复。这是旧版备份，里面没有聊天和伙伴。';
  return `已恢复：${content}。模型和 API Key、审批档位、系统权限不在备份里，要在这台手机上重新设。`;
}

export const MIN_BACKUP_PASSWORD = 8;

/** 导出前检查口令：太短等于没锁，只输一次又输错，备份就再也打不开。恢复不查，旧备份的口令可能更短 */
export function backupPasswordProblem(password: string, again: string): string | null {
  if (password.length < MIN_BACKUP_PASSWORD) return `口令至少 ${MIN_BACKUP_PASSWORD} 位，用几个词连起来就好记`;
  if (password !== again) return again ? '两次输入的口令不一样' : '请把口令再输一次';
  return null;
}
