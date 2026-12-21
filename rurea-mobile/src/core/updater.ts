/**
 * 应用内更新：检查 GitHub Releases 是否有新版本，支持多通道自动回退与下载安装。
 *
 * 流程：
 *   1. 按所选通道（自动 / 国内加速 / GitHub 直连）检查最新版本并拿到 APK 与 SHA256SUMS.txt 链接
 *   2. 比较版本号，比当前大就提示用户
 *   3. 用户确认后按通道顺序下载 APK 到缓存目录，强制校验 SHA-256（任何通道校验失败立即删包并尝试下一通道或拒装）
 *   4. 用系统安装器打开
 *
 * ## 签名前提（v0.16.7 起已变更）
 *
 * 更新包的签名必须和已安装的一致，否则 Android 会拒绝覆盖
 * （`INSTALL_FAILED_UPDATE_INCOMPATIBLE`）。
 *
 * **历史情况**：v0.16.3 及更早的正式包都用仓库里公开的 debug.keystore 签名。
 * **现在**：正式包改用私有 keystore。这意味着从旧版本升级上来的用户
 * **必须卸载重装**一次 —— 见 `signatureMismatchError()` 对这条路径的处理。
 *
 * 为什么这是必要的：用公开密钥签的包，任何拿到仓库的人都能伪造一个
 * Android 会接受的「更新」。宁可让现有用户重装一次，也不能继续发这种包。
 */
import { Linking, Platform } from 'react-native';
import ReactNativeBlobUtil from 'react-native-blob-util';
import { isNewer } from './semver';
import {
  DOWNLOAD_FIRST_BYTE_TIMEOUT_MS,
  DOWNLOAD_STALL_TIMEOUT_MS,
  DownloadCancelledError,
  buildDownloadEndpoints,
  checkForUpdateDetailedCore,
  fetchWithTimeout,
  formatUpdateError,
  runMonitoredDownloadTask,
  runWithChannelFallback,
  type DetailedUpdateCheckResult,
  type DownloadAbortSignalLike,
  type UpdateChannelMode,
  type UpdateEndpointKind,
} from './update-channels';
import {
  fileNameOfUrl,
  hashMatches,
  resolveExpectedHash,
} from './update-integrity';
import {
  getUpdateChannel,
  hydrateUpdateChannel,
  setLatestRelease,
} from './updateStore';

const OWNER = 'xisnn';
const REPO = 'Rurea';
const API = `https://api.github.com/repos/${OWNER}/${REPO}/releases/latest`;
export const RELEASE_PAGE_URL = `https://github.com/${OWNER}/${REPO}/releases/latest`;

// 保留 API 常量引用，确保直连基准与单测门禁一致
void API;

export interface ReleaseInfo {
  /** 例如 v0.2.0 */
  tag: string;
  /** 去掉 v 的版本号，例如 0.2.0 */
  version: string;
  notes: string;
  /** APK 直链 */
  apkUrl: string;
  apkSize?: number;
  publishedAt: string;
  /** SHA256SUMS.txt 的直链（缺失时为 undefined，见 verifyApkIntegrity 的说明） */
  sumsUrl?: string;
  /** release body 里内联的 APK SHA-256（可选，作为 sums 文件之外的第二个锚点） */
  sha256FromNotes?: string;
}

export type UpdateCheckResult = DetailedUpdateCheckResult;

// 版本比较与通道纯逻辑，单独放在纯 TS 模块里方便单测
export { isNewer, parseVersion } from './semver';
export {
  DOWNLOAD_FIRST_BYTE_TIMEOUT_MS,
  DOWNLOAD_STALL_TIMEOUT_MS,
  DownloadCancelledError,
  formatBytes,
  runMonitoredDownloadTask,
  summarizeReleaseNotes,
  UPDATE_CHANNEL_OPTIONS,
  updateChannelLabel,
  type DownloadAbortSignalLike,
  type UpdateChannelMode,
} from './update-channels';

/**
 * 手动检查更新（明确三态：available / up_to_date / error）。
 * 网络超时或限流不会误报为「已是最新版本」。
 */
export async function checkForUpdateDetailed(
  currentVersion: string,
  channel?: UpdateChannelMode,
): Promise<UpdateCheckResult> {
  if (Platform.OS !== 'android') {
    return { status: 'error', reason: '仅 Android 支持应用内检查与安装更新' };
  }
  const effectiveChannel = channel ?? (await hydrateUpdateChannel());
  const result = await checkForUpdateDetailedCore({
    owner: OWNER,
    repo: REPO,
    currentVersion,
    mode: effectiveChannel,
  });
  if (result.status === 'available') {
    setLatestRelease(result.release);
  } else if (result.status === 'up_to_date') {
    setLatestRelease(null);
  }
  return result;
}

/** 查最新 release；没有 release 或网络失败返回 null（静默检查向后兼容接口） */
export async function checkForUpdate(currentVersion: string): Promise<ReleaseInfo | null> {
  if (Platform.OS !== 'android') return null;
  try {
    const result = await checkForUpdateDetailed(currentVersion);
    if (result.status === 'available' && isNewer(result.release.version, currentVersion)) {
      return result.release;
    }
    return null;
  } catch {
    // 网络问题/限流都当作「没有更新」，不打扰用户
    return null;
  }
}

/** 兜底：在系统浏览器打开 GitHub Release 页面 */
export async function openReleasePage(): Promise<void> {
  await Linking.openURL(RELEASE_PAGE_URL);
}

/**
 * 本地缓存的文件是否完整。
 *
 * 判据：文件存在 **且** 大小等于 release 声明的 size。
 * release 没给 size 时退化成「存在即用」（无法校验，只能信任）。
 */
async function isComplete(path: string, expectedSize?: number): Promise<boolean> {
  try {
    if (!(await ReactNativeBlobUtil.fs.exists(path))) return false;
    if (!expectedSize || expectedSize <= 0) return true;
    const stat = await ReactNativeBlobUtil.fs.stat(path);
    return Number(stat.size) === Number(expectedSize);
  } catch {
    return false;
  }
}

/**
 * 从 SHA256SUMS.txt 里取出指定文件名的哈希。
 *
 * 实现在 `update-integrity.ts`（纯逻辑，可单测）；这里转出保持向后兼容。
 */
export { parseSumsFile, fileNameOfUrl as fileNameOf } from './update-integrity';

let activeVerifyChannel: UpdateChannelMode | null = null;

/**
 * 校验下载下来的 APK 与 release 声明的 SHA-256 一致。
 *
 * ## 这个校验能防什么、不能防什么（重要，别高估）
 *
 * 能防：
 *   · 传输损坏（半截文件、CDN 截断）—— 这是最常见的真实故障
 *   · 单个 APK 资产被替换（而 SHA256SUMS.txt / release body 没被一起替换）
 *   · 镜像节点返回错误页面或被篡改的安装包
 *   · 大小相同但内容不同的替换（旧实现只比 size，这种能过）
 *
 * **不能防**：
 *   · GitHub Release 整体被接管（哈希和 APK 都来自同一渠道，攻击者可以
 *     两个一起换）。要真正解决这个问题需要**签名**而不是哈希 ——
 *     即用正式发布证书签名 APK，让 Android 的签名校验成为信任锚。
 *     这正是 P1-1 的另一半（release 必须用正式 keystore，见 build.gradle
 *     与 android.yml 的硬门禁）。
 *
 * 所以本函数是「纵深的一层」，不是「唯一防线」。Android 系统对 APK 签名的
 * 强制校验才是最后一环 —— 前提是正式包用的是**非公开**的签名密钥。
 *
 * @returns 校验通过返回期望的哈希；失败抛错（调用方不得继续安装）
 */
export async function verifyApkIntegrity(
  path: string,
  release: ReleaseInfo,
  fetchImpl: typeof fetch = fetch,
): Promise<{ sha256: string; source: 'sums' | 'notes' }> {
  const apkName = fileNameOfUrl(release.apkUrl);

  // 1. 拉 SHA256SUMS.txt（独立文件，能发现「只换了 APK」）。
  //    默认走与下载一致的多通道回退；拉不到则退到 release body 哈希，两者都没有则拒绝安装。
  let sumsText: string | undefined;
  if (release.sumsUrl) {
    if (fetchImpl === fetch) {
      const channel = activeVerifyChannel ?? getUpdateChannel();
      try {
        const endpoints = buildDownloadEndpoints(release.sumsUrl, channel);
        const fetched = await runWithChannelFallback(endpoints, async (ep) => {
          const res = await fetchWithTimeout(
            ep.url,
            { headers: { Accept: 'text/plain' } },
            ep.timeoutMs,
            fetchImpl,
          );
          if (!res.ok) throw new Error(`HTTP ${res.status}`);
          return res.text();
        });
        sumsText = fetched.value;
      } catch {
        // 网络问题：下面会退到 release body 的哈希；两者都没有就拒绝安装
      }
    } else {
      try {
        const res = await fetchImpl(release.sumsUrl, { headers: { Accept: 'text/plain' } });
        if (res.ok) sumsText = await res.text();
      } catch {
        // 网络问题：下面会退到 release body 的哈希；两者都没有就拒绝安装
      }
    }
  }

  // 2. 决定期望值（纯逻辑，见 update-integrity.ts）
  const expected = resolveExpectedHash({
    sumsText,
    notesHash: release.sha256FromNotes,
    apkFileName: apkName,
  });

  if (!expected) {
    throw new Error(
      '这个版本没有提供可用的 SHA-256 校验信息，无法确认安装包完整性，已拒绝安装。\n' +
        '请稍后重试，或到 Release 页面手动下载。',
    );
  }

  // 3. 算实际哈希（blob-util 走原生实现，不把整个 APK 读进 JS 内存）
  const actual = String(await ReactNativeBlobUtil.fs.hash(path, 'sha256'));

  if (!hashMatches(actual, expected.sha256)) {
    const a = String(actual).toLowerCase();
    throw new Error(
      `安装包校验失败（哈希不匹配），已拒绝安装。\n` +
        `期望 ${expected.sha256.slice(0, 16)}…（来源：${expected.source}），` +
        `实际 ${a.slice(0, 16)}…\n` +
        '可能是下载被篡改或损坏，请重试。',
    );
  }

  return { sha256: expected.sha256, source: expected.source };
}

/** 下载进度：比例 + 已下载/总字节 + 当前命中通道与阶段 */
export interface DownloadProgress {
  ratio: number;
  received: number;
  total: number;
  via?: string;
  channelKind?: UpdateEndpointKind;
  stage?: 'downloading' | 'verifying' | 'installing';
}

export interface DownloadInstallOptions {
  signal?: DownloadAbortSignalLike;
  firstByteTimeoutMs?: number;
  stallTimeoutMs?: number;
}

/**
 * 按所选通道顺序下载 APK（支持国内加速镜像自动回退 + 首字节/停滞超时 watchdog），
 * 强制 SHA-256 校验后唤起系统安装器。
 * onProgress 会持续收到进度与当前命中通道，用于显示「正在通过国内加速通道下载 · 42%」。
 */
export async function downloadAndInstall(
  release: ReleaseInfo,
  onProgress?: (p: DownloadProgress) => void,
  channel?: UpdateChannelMode,
  options?: DownloadInstallOptions,
): Promise<void> {
  if (options?.signal?.aborted) {
    throw new DownloadCancelledError();
  }
  const effectiveChannel = channel ?? (await hydrateUpdateChannel());
  const dir = ReactNativeBlobUtil.fs.dirs.CacheDir;
  const path = `${dir}/rurea-${release.version}.apk`;

  const verifyOrCleanup = async (): Promise<void> => {
    try {
      await verifyApkIntegrity(path, release);
    } catch (e) {
      await ReactNativeBlobUtil.fs.unlink(path).catch(() => undefined);
      throw e;
    }
  };

  let verified = false;
  let activeVia = '本地缓存';
  let activeKind: UpdateEndpointKind | undefined;

  activeVerifyChannel = effectiveChannel;
  try {
    // 缓存能不能用，必须校验大小与 SHA-256。
    const usable = await isComplete(path, release.apkSize);
    if (usable) {
      onProgress?.({
        ratio: 1,
        received: release.apkSize ?? 0,
        total: release.apkSize ?? 0,
        via: '本地缓存',
        stage: 'verifying',
      });
      try {
        await verifyOrCleanup();
        verified = true;
      } catch {
        // 缓存包哈希不通过：已删除，落入多通道重新下载
        verified = false;
      }
    }

    if (!verified) {
      const endpoints = buildDownloadEndpoints(release.apkUrl, effectiveChannel);
      const failures: string[] = [];
      let lastError: unknown = null;

      for (const endpoint of endpoints) {
        if (options?.signal?.aborted) {
          throw new DownloadCancelledError();
        }
        // 先删掉残缺或上一个通道校验失败的文件，避免 blob-util 往旧文件后面追加
        await ReactNativeBlobUtil.fs.unlink(path).catch(() => undefined);

        onProgress?.({
          ratio: 0,
          received: 0,
          total: release.apkSize ?? 0,
          via: endpoint.label,
          channelKind: endpoint.kind,
          stage: 'downloading',
        });

        try {
          const task = ReactNativeBlobUtil.config({
            fileCache: true,
            path,
            timeout: endpoint.timeoutMs,
            // GitHub 的下载链接会 302 到 CDN，blob-util 默认跟随
          }).fetch('GET', endpoint.url, { Accept: 'application/octet-stream' });

          const response = await runMonitoredDownloadTask({
            task,
            firstByteTimeoutMs: options?.firstByteTimeoutMs ?? DOWNLOAD_FIRST_BYTE_TIMEOUT_MS,
            stallTimeoutMs: options?.stallTimeoutMs ?? DOWNLOAD_STALL_TIMEOUT_MS,
            signal: options?.signal,
            onProgress: (rx, totalFromHeader) => {
              // total 有时是 -1（服务器没给 Content-Length），这时用 release.apkSize 兜底
              const tt = totalFromHeader > 0 ? totalFromHeader : (release.apkSize ?? 0);
              onProgress?.({
                ratio: tt > 0 ? Math.min(1, rx / tt) : 0,
                received: rx,
                total: tt,
                via: endpoint.label,
                channelKind: endpoint.kind,
                stage: 'downloading',
              });
            },
          });

          const status = Number(response?.info?.()?.status ?? 200);
          if (status < 200 || status >= 300) {
            await ReactNativeBlobUtil.fs.unlink(path).catch(() => undefined);
            throw new Error(`HTTP ${status}`);
          }

          // 下载完再校验一次大小：网络中途断开时 blob-util 可能不抛错
          if (!(await isComplete(path, release.apkSize))) {
            await ReactNativeBlobUtil.fs.unlink(path).catch(() => undefined);
            throw new Error('安装包下载不完整');
          }

          // ── 完整性校验（大小对了不代表内容对；任何镜像都不允许绕过）──
          onProgress?.({
            ratio: 1,
            received: release.apkSize ?? 0,
            total: release.apkSize ?? 0,
            via: endpoint.label,
            channelKind: endpoint.kind,
            stage: 'verifying',
          });
          await verifyOrCleanup();

          verified = true;
          activeVia = endpoint.label;
          activeKind = endpoint.kind;
          break;
        } catch (err) {
          await ReactNativeBlobUtil.fs.unlink(path).catch(() => undefined);
          if (err instanceof DownloadCancelledError || options?.signal?.aborted) {
            throw err instanceof DownloadCancelledError ? err : new DownloadCancelledError();
          }
          lastError = err;
          failures.push(`${endpoint.label}：${formatUpdateError(err)}`);
        }
      }

      if (!verified) {
        if (endpoints.length === 1 && lastError instanceof Error) {
          throw lastError;
        }
        throw new Error(
          `所有下载通道均失败，请切换下载通道或用浏览器手动下载。\n${failures.join('\n')}`,
        );
      }
    }
  } finally {
    activeVerifyChannel = null;
  }

  onProgress?.({
    ratio: 1,
    received: release.apkSize ?? 0,
    total: release.apkSize ?? 0,
    via: activeVia,
    channelKind: activeKind,
    stage: 'installing',
  });

  // 唤起系统安装界面。
  //
  // 注意：必须传**文件系统路径**，不能带 file:// 前缀。
  // actionViewIntent 内部走 FileProvider.getUriForFile(path)，
  // 带 scheme 会拼成 "/file:/data/..."，报
  // "Failed to find configured root that contains /file:/data/..."。
  //
  // 没授权「安装未知应用」时，系统可能直接抛异常而不是弹授权页，
  // 这里转成带标记的错误，UI 好据此引导用户去设置。
  try {
    await ReactNativeBlobUtil.android.actionViewIntent(
      path,
      'application/vnd.android.package-archive',
    );
  } catch (e) {
    const msg = e instanceof Error ? e.message : String(e);
    // 签名不一致：旧版本（公开 debug 证书）升级到新版本（私有证书）时必然发生。
    // Android 只给出一个很晦涩的码（INSTALL_FAILED_UPDATE_INCOMPATIBLE /
    // "signatures do not match"），用户完全看不懂该怎么办 ——
    // 这里翻译成「必须卸载重装」，并说明会丢什么。
    if (/UPDATE_INCOMPATIBLE|signatures? do not match|签名不一致|INSTALL_FAILED_UPDATE/i.test(msg)) {
      throw new SignatureMismatchError(msg);
    }
    if (/permission|denied|install|unknown|not allowed/i.test(msg)) {
      throw new InstallPermissionError(msg);
    }
    throw e;
  }
}

/**
 * 安装包签名与已安装版本不一致 —— 必须卸载重装。
 *
 * ## 为什么会出现
 *
 * v0.16.3 及更早的正式包都用仓库里**公开的** debug.keystore 签名；
 * 现在改用私有 keystore。Android 不允许签名变化的覆盖安装，所以
 * 老用户第一次升到这个版本时会撞上 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。
 *
 * ## 用户会失去什么（必须在 UI 里说清楚）
 *
 * · 会话、任务、工作区文件 —— **不丢**（都在电脑上）
 * · 配对凭据、工作区别名、已删除会话标记、主题设置 —— **会丢**，
 *   重装后重新扫码配对即可恢复绝大部分
 *
 * 另外要提醒：旧设备在电脑上会留下一条「孤儿但受信」的记录，
 * 重装后应到「我的 → 设备管理」把它撤销。
 */
export class SignatureMismatchError extends Error {
  constructor(detail: string) {
    super(
      '这个更新包与已安装版本的签名不一致，无法直接覆盖安装。\n\n' +
        '这是因为旧版本使用了公开的调试签名，新版本改用了正式签名。\n' +
        '请卸载当前 App 后，用新下载的安装包装一次。\n\n' +
        '· 你的会话、任务、工作区文件都在电脑上，不会丢失\n' +
        '· 需要重新扫码配对（原来的配对凭据随卸载清除）\n' +
        '· 重装后建议到「我的 → 设备管理」撤销旧设备记录\n\n' +
        `（系统信息：${detail}）`,
    );
    this.name = 'SignatureMismatchError';
  }
}

/** 缺少「安装未知应用」权限。UI 捕获后引导用户去设置页开启 */
export class InstallPermissionError extends Error {
  constructor(detail: string) {
    super(`需要授权「安装未知应用」才能完成更新（${detail}）`);
    this.name = 'InstallPermissionError';
  }
}

/**
 * 打开「安装未知应用」权限设置页。
 *
 * 为什么需要这个：Android 8+ 装 APK 必须用户手动授权，
 * 而各家 ROM 把这个开关藏在不同位置（小米尤其深）。
 * manifest 里声明了 REQUEST_INSTALL_PACKAGES 之后，系统才会把本 App
 * 列进这个名单；否则用户根本找不到。
 *
 * 依次尝试：
 *   1. 直接跳本 App 的安装权限页（最理想，用户一进来就是自己）
 *   2. 普通设置页
 *   3. 应用详情页（兜底，用户自己找「安装未知应用」）
 */
export async function openInstallPermissionSettings(packageName: string): Promise<boolean> {
  const candidates = [
    // 精确跳转到本 App 的「安装未知应用」页
    `package:${packageName}`,
    // 全部应用的安装权限列表
    'package:',
    // 兜底：应用详情页
    `package:${packageName}`,
  ];

  for (const url of candidates) {
    try {
      await Linking.openURL(url);
      return true;
    } catch {
      // 这个 URL 不被支持，试下一个
    }
  }
  return false;
}

/** 清掉下载过的旧 APK（装完或用户取消后调用） */
export async function cleanupApks(): Promise<void> {
  try {
    const dir = ReactNativeBlobUtil.fs.dirs.CacheDir;
    const list = await ReactNativeBlobUtil.fs.ls(dir);
    await Promise.all(
      list
        .filter((n) => /^(?:rurea|dsh-outpost)-.*\.apk$/i.test(n))
        .map((n) => ReactNativeBlobUtil.fs.unlink(`${dir}/${n}`).catch(() => undefined)),
    );
  } catch {
    // 清理失败无所谓
  }
}
