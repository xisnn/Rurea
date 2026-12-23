/** 崩溃记录的读取、清空和导出。记录在写盘前已经脱敏，这里只负责展示。 */
import { errorCodes, isErrorWithCode, saveDocuments } from '@react-native-documents/picker';
import { Platform } from 'react-native';
import ReactNativeBlobUtil from 'react-native-blob-util';
import { crashLogNative } from './crashLog';
import { APP_VERSION } from './version';
import { tr } from '../i18n/uiSettings';

export const CRASH_KIND_LABELS = {
  js: '脚本错误',
  render: '界面渲染出错',
  kotlin: '应用崩溃',
  native_signal: '底层组件崩溃',
  anr: '长时间无响应',
  low_memory: '内存不足，被系统结束',
  startup: '启动失败',
  resource_limit: '占用资源过多，被系统结束',
  killed: '被系统强制结束',
} as const;

export type CrashKind = keyof typeof CRASH_KIND_LABELS;

export interface CrashEntry {
  time: number;
  kind: CrashKind;
  type: string;
  hint?: string;
  frames: string[];
  components: string[];
  fatal: boolean;
  mainThread?: boolean;
  foreground?: boolean;
  memoryMb?: number;
  pid: number;
  appVersion: string;
}

export async function listCrashes(): Promise<CrashEntry[]> {
  const native = crashLogNative();
  return native ? (JSON.parse(await native.list()) as CrashEntry[]) : [];
}

export async function clearCrashes(): Promise<void> {
  const cleared = await crashLogNative()?.clear();
  if (cleared === false) throw new Error('部分记录没有删掉');
}

/** 一条记录的说明行，页面和导出文件共用。 */
export function crashFacts(entry: CrashEntry): string[] {
  // 系统补记的退出原因没有异常类型，type 与 kind 相同，标题已经说清楚了。
  const type = entry.type === entry.kind ? '' : entry.type;
  const facts = [[type, entry.hint].filter(Boolean).join('：')].filter(Boolean);
  const state = [
    entry.fatal ? null : '已拦截，应用没有退出',
    entry.foreground === undefined ? null : entry.foreground ? '当时在前台' : '当时在后台',
    entry.mainThread === undefined ? null : entry.mainThread ? '主线程' : '后台线程',
    entry.memoryMb ? `占用内存 ${entry.memoryMb} MB` : null,
    entry.appVersion ? `版本 ${entry.appVersion}` : null,
  ].filter(Boolean);
  if (state.length) facts.push(state.join(' · '));
  return facts;
}

/** 导出的文件用界面语言。 */
const lines = (items: string[]) => items.map(tr).join('\n');

export function formatCrashReport(entries: readonly CrashEntry[], now: Date = new Date()): string {
  const sections = entries.map((entry, index) =>
    lines([
      `【${index + 1}】${CRASH_KIND_LABELS[entry.kind] ?? entry.kind}`,
      `时间：${new Date(entry.time).toLocaleString()}`,
      ...crashFacts(entry),
      ...(entry.frames.length ? ['代码位置：', ...entry.frames.map((frame) => `  ${frame}`)] : []),
      ...(entry.components.length ? [`所在组件：${entry.components.join(' < ')}`] : []),
    ]),
  );
  return `${lines([
    'Rurea 崩溃记录',
    `导出时间：${now.toLocaleString()}`,
    `当前版本：${APP_VERSION} · Android API ${Platform.Version}`,
    '只含错误类型和代码位置，不含错误原文、对话、联系人或密钥。',
  ])}\n\n${sections.join('\n\n')}\n`;
}

/** 由用户在系统文件选择器里决定存到哪里；取消返回 false。 */
export async function exportCrashReport(entries: readonly CrashEntry[]): Promise<boolean> {
  const { fs } = ReactNativeBlobUtil;
  const path = `${fs.dirs.CacheDir}/rurea-crash-report.txt`;
  try {
    await fs.writeFile(path, formatCrashReport(entries), 'utf8');
    const [saved] = await saveDocuments({
      sourceUris: [`file://${path}`],
      mimeType: 'text/plain',
      fileName: `Rurea-crash-${new Date().toISOString().slice(0, 10)}.txt`,
    });
    if (saved.error) throw new Error('文件没有写入成功');
    return true;
  } catch (error) {
    if (isErrorWithCode(error) && error.code === errorCodes.OPERATION_CANCELED) return false;
    throw error;
  } finally {
    await fs.unlink(path).catch(() => undefined);
  }
}
