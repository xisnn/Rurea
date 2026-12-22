/**
 * 崩溃捕获的 JS 侧入口。
 *
 * 这里只负责把错误同步交给原生模块。脱敏和条数限制都在 Kotlin 的 CrashRecords.kt，
 * 写盘只有那一条路，JS 不自己落盘，也不打印错误内容。
 *
 * 本文件在其他模块之前加载，别的模块坏了它也得能用，所以只依赖 react-native。
 */
import { NativeModules, Platform } from 'react-native';

export interface CrashLogNative {
  record(
    name: string | null,
    message: string | null,
    stack: string | null,
    componentStack: string | null,
    fatal: boolean,
  ): boolean;
  list(): Promise<string>;
  clear(): Promise<boolean>;
}

type GlobalHandler = (error: unknown, isFatal?: boolean) => void;

interface ErrorUtilsLike {
  getGlobalHandler(): GlobalHandler | undefined;
  setGlobalHandler(handler: GlobalHandler): void;
}

export function crashLogNative(): CrashLogNative | undefined {
  return Platform.OS === 'android' ? (NativeModules.RureaCrashLog as CrashLogNative | undefined) : undefined;
}

const textOrNull = (value: unknown): string | null => (typeof value === 'string' ? value : null);

/**
 * 记录一个 JS 错误。componentStack 不为 null 表示来自界面渲染。
 * 记录本身出错时静默返回 false，不能再制造一次崩溃。
 */
export function recordJsError(error: unknown, fatal: boolean, componentStack: string | null = null): boolean {
  try {
    const source = (error ?? {}) as { name?: unknown; message?: unknown; stack?: unknown };
    return (
      crashLogNative()?.record(
        textOrNull(source.name),
        textOrNull(source.message),
        textOrNull(source.stack),
        componentStack,
        fatal,
      ) ?? false
    );
  } catch {
    return false;
  }
}

const wrapped = new WeakSet<GlobalHandler>();

/** 先记录，再原样交给 React Native 自己的处理器；系统的崩溃流程不变。 */
export function installGlobalErrorCapture(
  errorUtils: ErrorUtilsLike | undefined = (globalThis as { ErrorUtils?: ErrorUtilsLike }).ErrorUtils,
): void {
  if (!errorUtils) return;
  const previous = errorUtils.getGlobalHandler();
  if (previous && wrapped.has(previous)) return;
  const handler: GlobalHandler = (error, isFatal) => {
    recordJsError(error, isFatal === true);
    previous?.(error, isFatal);
  };
  wrapped.add(handler);
  errorUtils.setGlobalHandler(handler);
}
