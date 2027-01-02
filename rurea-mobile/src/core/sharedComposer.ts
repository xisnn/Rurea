export interface AttachmentDraft {
  kind: 'image' | 'file';
  /** 相册/文件选择器给的临时 URI，可能重启后失效 */
  uri: string;
  name: string;
  size?: number;
  mime?: string;
}

export interface SharedMessage {
  id: string;
  receivedAt: number;
  text: string;
  files: AttachmentDraft[];
  textFile?: AttachmentDraft;
  skipped: string[];
}

/**
 * 分享进来的文字接到草稿后面。整段放得下就不再另附一份 txt：两份都发，模型会把同一段话读两遍。
 */
export function addSharedText(draft: string, shared: string, max: number): { draft: string; whole: boolean } {
  const text = shared.trim();
  if (!text) return { draft, whole: true };
  const next = draft ? `${draft}\n${text}` : text;
  return { draft: next.slice(0, max), whole: next.length <= max };
}
