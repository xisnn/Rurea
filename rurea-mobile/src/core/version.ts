/**
 * 当前 App 版本号。
 *
 * 优先级：
 *   1. Android 原生 `OutpostAgent.appVersionName`（来自 `BuildConfig.VERSION_NAME` / `PackageInfo.versionName`，
 *      保证与实际安装的 APK 版本号 100% 一致，杜绝 `package.json` 未同步时更新检查陷入循环）；
 *   2. 回退 `rurea-mobile/package.json` 的 `version`（用于纯 Node 单测或非原生环境）；
 *   3. 均不可读时兜底 `"0.0.0"`，绝不阻塞模块加载。
 */

const SEMVER_LIKE = /^\d+\.\d+(?:\.\d+)?(?:[-+][0-9A-Za-z.-]+)?$/;

export function normalizeAppVersion(raw: unknown): string | null {
  if (typeof raw !== 'string') return null;
  const cleaned = raw.trim().replace(/^v/i, '');
  if (!cleaned || !SEMVER_LIKE.test(cleaned)) return null;
  return cleaned;
}

export function resolveAppVersion(params: {
  nativeVersion?: unknown;
  packageVersion?: unknown;
}): string {
  return (
    normalizeAppVersion(params.nativeVersion) ??
    normalizeAppVersion(params.packageVersion) ??
    '0.0.0'
  );
}

function readNativeAppVersion(): string | undefined {
  try {
    // eslint-disable-next-line @typescript-eslint/no-var-requires
    const { getOutpostAgentNative } = require('./outpostBridge') as {
      getOutpostAgentNative?: () => {
        appVersionName?: unknown;
        getConstants?: () => { appVersionName?: unknown };
      } | undefined;
    };
    const mod = getOutpostAgentNative?.();
    if (!mod) return undefined;
    const direct = mod.appVersionName;
    if (typeof direct === 'string' && direct.trim()) return direct;
    const fromGetter = typeof mod.getConstants === 'function' ? mod.getConstants()?.appVersionName : undefined;
    return typeof fromGetter === 'string' && fromGetter.trim() ? fromGetter : undefined;
  } catch {
    return undefined;
  }
}

function readPackageAppVersion(): string | undefined {
  try {
    // eslint-disable-next-line @typescript-eslint/no-var-requires
    const pkg = require('../../package.json') as { version?: unknown };
    return typeof pkg?.version === 'string' ? pkg.version : undefined;
  } catch {
    return undefined;
  }
}

/** 纯版本号，如 "0.19.4" */
export const APP_VERSION = resolveAppVersion({
  nativeVersion: readNativeAppVersion(),
  packageVersion: readPackageAppVersion(),
});

/** 展示用，如 "v0.19.4" */
export const APP_VERSION_LABEL = `v${APP_VERSION}`;
