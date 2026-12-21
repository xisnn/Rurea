/**
 * 应用内更新的多源通道与自动回退纯逻辑（零 React Native / IO 依赖，可直接单测）。
 *
 * 支持三种通道偏好：
 *   - `auto`（默认）：优先 GitHub 直连（短超时），失败自动依次回退国内加速镜像；
 *   - `mirror`：优先国内加速镜像依次尝试，全失败后回退 GitHub 直连；
 *   - `direct`：仅走 GitHub 官方直连。
 *
 * 安全红线：
 *   - 只允许 HTTPS 源；
 *   - 镜像只负责加速传输，最终 APK 必须通过 `update-integrity.ts` 的 SHA-256 校验。
 */
import { isNewer } from './semver';
import {
  fileNameOfUrl,
  hashMatches,
  resolveExpectedHash,
} from './update-integrity';

export type UpdateChannelMode = 'auto' | 'mirror' | 'direct';
export type UpdateEndpointKind = 'direct' | 'mirror';

export const UPDATE_CHANNEL_STORAGE_KEY = 'rurea_update_channel_v1';

export interface UpdateChannelOption {
  value: UpdateChannelMode;
  label: string;
  summary: string;
}

export const UPDATE_CHANNEL_OPTIONS: readonly UpdateChannelOption[] = [
  {
    value: 'auto',
    label: '自动',
    summary: '优先 GitHub 直连，超时或不可达时自动回退国内加速镜像。',
  },
  {
    value: 'mirror',
    label: '国内加速',
    summary: '优先使用国内 GitHub 加速镜像检查与下载，失败时自动回退直连。',
  },
  {
    value: 'direct',
    label: 'GitHub 直连',
    summary: '仅使用 GitHub 官方接口与下载链路，不经过第三方加速节点。',
  },
];

export interface UpdateMirrorSpec {
  id: string;
  label: string;
  prefix: string;
}

/** 预设国内 GitHub 加速镜像（规范 HTTPS 前缀拼接，按顺序尝试）。 */
export const DEFAULT_CHINA_MIRRORS: readonly UpdateMirrorSpec[] = [
  { id: 'gh-proxy', label: '国内加速（gh-proxy）', prefix: 'https://gh-proxy.com/' },
  { id: 'ghfast', label: '国内加速（ghfast）', prefix: 'https://ghfast.top/' },
  { id: 'mirror-ghproxy', label: '国内加速（ghproxy）', prefix: 'https://mirror.ghproxy.com/' },
];

export interface UpdateSourceEndpoint {
  id: string;
  kind: UpdateEndpointKind;
  label: string;
  url: string;
  timeoutMs: number;
  /** 检查更新接口的响应形态提示 */
  format?: 'api' | 'web';
}

export interface ParsedReleasePayload {
  tag: string;
  version: string;
  notes: string;
  apkUrl: string;
  apkSize?: number;
  publishedAt: string;
  sumsUrl?: string;
  sha256FromNotes?: string;
}

export const DIRECT_CHECK_TIMEOUT_MS = 7_000;
export const MIRROR_CHECK_TIMEOUT_MS = 9_000;
export const DIRECT_DOWNLOAD_TIMEOUT_MS = 8_000;
export const MIRROR_DOWNLOAD_TIMEOUT_MS = 15_000;
/** 落盘下载首字节 watchdog：避免 OkHttp readTimeout=0 时建连后一直卡 0% 不回退镜像。 */
export const DOWNLOAD_FIRST_BYTE_TIMEOUT_MS = 12_000;
/** 落盘下载停滞 watchdog：连续无字节增长超过该时长则取消并切换下一通道。 */
export const DOWNLOAD_STALL_TIMEOUT_MS = 15_000;

export class DownloadCancelledError extends Error {
  constructor(message = '已取消下载') {
    super(message);
    this.name = 'DownloadCancelledError';
  }
}

export interface MonitoredDownloadTaskLike<T> extends PromiseLike<T> {
  cancel?: () => unknown;
  progress?: (
    config: { interval: number },
    callback: (received: number | string, total: number | string) => void,
  ) => unknown;
}

export interface DownloadAbortSignalLike {
  readonly aborted: boolean;
  addEventListener?: (type: 'abort', listener: () => void) => void;
  removeEventListener?: (type: 'abort', listener: () => void) => void;
}

/**
 * 监控落盘下载任务：提供首字节超时、传输停滞 watchdog 与外部手动取消能力。
 * 一旦建连后长时间无首字节或中途停滞无进展，主动 `task.cancel()` 并抛超时错，
 * 让多通道循环在十几秒内自动切换至国内加速镜像，而不是永远卡在 0%。
 */
export function runMonitoredDownloadTask<T>(params: {
  task: MonitoredDownloadTaskLike<T>;
  firstByteTimeoutMs?: number;
  stallTimeoutMs?: number;
  signal?: DownloadAbortSignalLike;
  onProgress?: (received: number, total: number) => void;
}): Promise<T> {
  const {
    task,
    firstByteTimeoutMs = DOWNLOAD_FIRST_BYTE_TIMEOUT_MS,
    stallTimeoutMs = DOWNLOAD_STALL_TIMEOUT_MS,
    signal,
    onProgress,
  } = params;

  const cancelTaskSafe = () => {
    try {
      const maybe = task.cancel?.();
      if (maybe && typeof (maybe as PromiseLike<unknown>).then === 'function') {
        void (maybe as PromiseLike<unknown>).then(undefined, () => undefined);
      }
    } catch {
      // 忽略底层取消时的竞态异常
    }
  };

  if (signal?.aborted) {
    cancelTaskSafe();
    return Promise.reject(new DownloadCancelledError());
  }

  return new Promise<T>((resolve, reject) => {
    let settled = false;
    let timer: ReturnType<typeof setTimeout> | null = null;
    let lastReceived = 0;
    let gotFirstByte = false;

    const clearWatchdog = () => {
      if (timer !== null) {
        clearTimeout(timer);
        timer = null;
      }
    };

    const cleanup = () => {
      clearWatchdog();
      if (signal?.removeEventListener) {
        try {
          signal.removeEventListener('abort', handleAbort);
        } catch {
          // ignore
        }
      }
    };

    const finishReject = (err: unknown) => {
      if (settled) return;
      settled = true;
      cleanup();
      reject(err);
    };

    const finishResolve = (value: T) => {
      if (settled) return;
      settled = true;
      cleanup();
      resolve(value);
    };

    const armWatchdog = (ms: number, reason: string) => {
      clearWatchdog();
      if (!ms || ms <= 0) return;
      timer = setTimeout(() => {
        if (settled) return;
        cancelTaskSafe();
        finishReject(new Error(reason));
      }, ms);
    };

    const handleAbort = () => {
      if (settled) return;
      cancelTaskSafe();
      finishReject(new DownloadCancelledError());
    };

    if (signal?.addEventListener) {
      signal.addEventListener('abort', handleAbort);
    }

    armWatchdog(firstByteTimeoutMs, '连接响应超时（未收到安装包数据）');

    if (typeof task.progress === 'function') {
      try {
        task.progress({ interval: 200 }, (receivedRaw, totalRaw) => {
          if (settled) return;
          const rx = Number(receivedRaw);
          const tt = Number(totalRaw);
          const safeRx = Number.isFinite(rx) && rx > 0 ? rx : 0;
          const safeTt = Number.isFinite(tt) && tt > 0 ? tt : 0;
          onProgress?.(safeRx, safeTt);
          if (safeRx > lastReceived) {
            lastReceived = safeRx;
            gotFirstByte = true;
            armWatchdog(stallTimeoutMs, '下载停滞超时');
          } else if (gotFirstByte && safeRx === lastReceived) {
            // 无新增字节，不续期停滞计时器
          }
        });
      } catch {
        // 某些 mock task 可能无 progress 实现，仍保留首字节 watchdog
      }
    }

    Promise.resolve(task).then(finishResolve, finishReject);
  });
}

export function normalizeUpdateChannel(raw: string | null | undefined): UpdateChannelMode {
  if (raw === 'mirror' || raw === 'direct' || raw === 'auto') return raw;
  return 'auto';
}

export function updateChannelLabel(mode: UpdateChannelMode): string {
  return UPDATE_CHANNEL_OPTIONS.find((o) => o.value === mode)?.label ?? '自动';
}

/** 将目标 HTTPS URL 规范拼接到加速镜像前缀后；拒绝非 HTTPS 地址。 */
export function buildMirrorUrl(prefix: string, targetUrl: string): string {
  const cleanPrefix = String(prefix ?? '').trim();
  const cleanTarget = String(targetUrl ?? '').trim();
  if (!/^https:\/\//i.test(cleanPrefix)) {
    throw new Error(`镜像前缀必须使用 HTTPS：${cleanPrefix}`);
  }
  if (!/^https:\/\//i.test(cleanTarget)) {
    throw new Error(`更新地址必须使用 HTTPS：${cleanTarget}`);
  }
  const normalizedPrefix = cleanPrefix.endsWith('/') ? cleanPrefix : `${cleanPrefix}/`;
  return `${normalizedPrefix}${cleanTarget}`;
}

/**
 * 构造检查最新版本的候选通道顺序。
 *
 * - 直连：GitHub Releases REST API（完整 JSON 元数据）
 * - 镜像：代理 `https://github.com/{owner}/{repo}/releases/latest`（返回 JSON / 跳转 HTML）
 *   及 `releases.atom`（避免部分镜像拒绝代理 `api.github.com`）
 */
export function buildCheckEndpoints(
  owner: string,
  repo: string,
  mode: UpdateChannelMode,
  mirrors: readonly UpdateMirrorSpec[] = DEFAULT_CHINA_MIRRORS,
): UpdateSourceEndpoint[] {
  const directApiUrl = `https://api.github.com/repos/${owner}/${repo}/releases/latest`;
  const latestWebUrl = `https://github.com/${owner}/${repo}/releases/latest`;
  const direct: UpdateSourceEndpoint = {
    id: 'github-direct',
    kind: 'direct',
    label: 'GitHub 直连',
    url: directApiUrl,
    timeoutMs: DIRECT_CHECK_TIMEOUT_MS,
    format: 'api',
  };
  const mirrorList: UpdateSourceEndpoint[] = mirrors.map((m) => ({
    id: m.id,
    kind: 'mirror',
    label: m.label,
    url: buildMirrorUrl(m.prefix, latestWebUrl),
    timeoutMs: MIRROR_CHECK_TIMEOUT_MS,
    format: 'web',
  }));

  if (mode === 'direct') return [direct];
  if (mode === 'mirror') return [...mirrorList, direct];
  return [direct, ...mirrorList];
}

/** 构造下载文件（APK / SHA256SUMS.txt）的候选通道顺序。 */
export function buildDownloadEndpoints(
  rawUrl: string,
  mode: UpdateChannelMode,
  mirrors: readonly UpdateMirrorSpec[] = DEFAULT_CHINA_MIRRORS,
): UpdateSourceEndpoint[] {
  const clean = String(rawUrl ?? '').trim();
  if (!/^https:\/\//i.test(clean)) {
    throw new Error(`更新文件地址必须使用 HTTPS：${clean}`);
  }
  const direct: UpdateSourceEndpoint = {
    id: 'github-direct',
    kind: 'direct',
    label: 'GitHub 直连',
    url: clean,
    timeoutMs: DIRECT_DOWNLOAD_TIMEOUT_MS,
  };
  const mirrorList: UpdateSourceEndpoint[] = mirrors.map((m) => ({
    id: m.id,
    kind: 'mirror',
    label: m.label,
    url: buildMirrorUrl(m.prefix, clean),
    timeoutMs: MIRROR_DOWNLOAD_TIMEOUT_MS,
  }));

  if (mode === 'direct') return [direct];
  if (mode === 'mirror') return [...mirrorList, direct];
  return [direct, ...mirrorList];
}

function extractNoteHash(text: string): string | undefined {
  return /SHA-?256[:\s]+([a-f0-9]{64})/i.exec(text)?.[1]?.toLowerCase();
}

function canonicalAssetUrl(owner: string, repo: string, tag: string, fileName: string): string {
  return `https://github.com/${owner}/${repo}/releases/download/${encodeURIComponent(tag)}/${encodeURIComponent(fileName)}`;
}

function normalizeTagFromText(rawTag: string): { tag: string; version: string } | null {
  const cleaned = rawTag.trim().replace(/^\/+|\/+$/g, '');
  const version = cleaned.replace(/^v/i, '');
  if (!version || !/^\d+\.\d+\.\d+(?:[-+._a-zA-Z0-9]*)?$/.test(version)) return null;
  const tag = cleaned.startsWith('v') || cleaned.startsWith('V') ? cleaned : `v${version}`;
  return { tag, version };
}

/**
 * 解析检查更新返回体，兼容三种来源：
 *   1. GitHub Releases REST API JSON（`tag_name` + `assets`）
 *   2. GitHub `/releases/latest` JSON（`Accept: application/json` 返回的 `{ tag_name }`）
 *   3. GitHub `/releases/latest` HTML / Atom XML（提取 `/releases/tag/vX.Y.Z`、APK 与 `SHA256SUMS.txt`）
 */
export function parseReleasePayload(
  rawText: string,
  owner: string,
  repo: string,
  finalUrl?: string,
): ParsedReleasePayload | null {
  const text = String(rawText ?? '').trim();
  if (!text && !finalUrl) return null;

  // 1. 尝试 JSON 解析（REST API 或 /releases/latest JSON）
  if (text.startsWith('{')) {
    try {
      const json = JSON.parse(text) as {
        tag_name?: string;
        body?: string;
        published_at?: string;
        assets?: Array<{ name?: string; browser_download_url?: string; size?: number }>;
      };
      const normalized = typeof json.tag_name === 'string' ? normalizeTagFromText(json.tag_name) : null;
      if (!normalized) return null;
      const body = typeof json.body === 'string' ? json.body : '';
      const assets = Array.isArray(json.assets) ? json.assets : [];
      const apkAsset = assets.find((a) => (a.name ?? '').toLowerCase().endsWith('.apk'));
      const sumsAsset = assets.find((a) => (a.name ?? '').toLowerCase() === 'sha256sums.txt');
      // REST API 有 assets 但没 APK 说明该 release 未附带安装包，直接忽略
      if (Array.isArray(json.assets) && json.assets.length > 0 && !apkAsset?.browser_download_url) {
        return null;
      }
      const apkUrl =
        apkAsset?.browser_download_url ??
        canonicalAssetUrl(owner, repo, normalized.tag, `rurea-${normalized.tag}.apk`);
      const sumsUrl =
        sumsAsset?.browser_download_url ??
        canonicalAssetUrl(owner, repo, normalized.tag, 'SHA256SUMS.txt');
      return {
        tag: normalized.tag,
        version: normalized.version,
        notes: body,
        apkUrl,
        apkSize: typeof apkAsset?.size === 'number' && apkAsset.size > 0 ? apkAsset.size : undefined,
        publishedAt: typeof json.published_at === 'string' ? json.published_at : '',
        sumsUrl,
        sha256FromNotes: extractNoteHash(body),
      };
    } catch {
      // 不是合法 JSON，落入下方 HTML/URL 解析
    }
  }

  // 2. HTML / Atom / 重定向 URL 解析
  const escapedOwner = owner.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const escapedRepo = repo.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const tagPattern = new RegExp(
    `/${escapedOwner}/${escapedRepo}/releases/tag/([vV]?\\d+\\.\\d+\\.\\d+(?:[-+._a-zA-Z0-9]*)?)`,
    'i',
  );
  const tagMatch =
    (finalUrl ? tagPattern.exec(finalUrl) : null) ??
    tagPattern.exec(text) ??
    /<title[^>]*>[^<]*\b(v?\d+\.\d+\.\d+(?:[-+._a-zA-Z0-9]*)?)\b/i.exec(text);
  const normalized = tagMatch?.[1] ? normalizeTagFromText(tagMatch[1]) : null;
  if (!normalized) return null;

  const apkPattern = new RegExp(
    `/${escapedOwner}/${escapedRepo}/releases/download/([^"'\\s<>]+?\\.apk)`,
    'i',
  );
  const apkMatch = apkPattern.exec(text);
  const apkUrl = apkMatch?.[1]
    ? `https://github.com/${owner}/${repo}/releases/download/${apkMatch[1]}`
    : canonicalAssetUrl(owner, repo, normalized.tag, `rurea-${normalized.tag}.apk`);

  const sumsPattern = new RegExp(
    `/${escapedOwner}/${escapedRepo}/releases/download/([^"'\\s<>]+?/SHA256SUMS\\.txt)`,
    'i',
  );
  const sumsMatch = sumsPattern.exec(text);
  const sumsUrl = sumsMatch?.[1]
    ? `https://github.com/${owner}/${repo}/releases/download/${sumsMatch[1]}`
    : canonicalAssetUrl(owner, repo, normalized.tag, 'SHA256SUMS.txt');

  return {
    tag: normalized.tag,
    version: normalized.version,
    notes: '',
    apkUrl,
    publishedAt: '',
    sumsUrl,
    sha256FromNotes: extractNoteHash(text),
  };
}

export interface ChannelAttemptError {
  endpoint: UpdateSourceEndpoint;
  error: string;
}

export interface FallbackResult<T> {
  value: T;
  endpoint: UpdateSourceEndpoint;
  failedAttempts: ChannelAttemptError[];
}

export class UpdateChannelsExhaustedError extends Error {
  readonly attempts: ChannelAttemptError[];

  constructor(attempts: ChannelAttemptError[]) {
    const summary = attempts
      .map((a) => `${a.endpoint.label}：${a.error}`)
      .join('；');
    super(summary || '所有更新通道均不可用');
    this.name = 'UpdateChannelsExhaustedError';
    this.attempts = attempts;
  }
}

/** 依次尝试候选通道，首个成功即返回，全部失败抛出带各通道诊断的汇总错误。 */
export async function runWithChannelFallback<T>(
  endpoints: readonly UpdateSourceEndpoint[],
  attempt: (endpoint: UpdateSourceEndpoint, index: number) => Promise<T>,
): Promise<FallbackResult<T>> {
  const failedAttempts: ChannelAttemptError[] = [];
  for (let i = 0; i < endpoints.length; i += 1) {
    const endpoint = endpoints[i];
    try {
      const value = await attempt(endpoint, i);
      return { value, endpoint, failedAttempts };
    } catch (err) {
      failedAttempts.push({
        endpoint,
        error: formatUpdateError(err),
      });
    }
  }
  throw new UpdateChannelsExhaustedError(failedAttempts);
}

export interface DownloadVerifyDeps {
  apkUrl: string;
  sumsUrl?: string;
  sha256FromNotes?: string;
  mode: UpdateChannelMode;
  mirrors?: readonly UpdateMirrorSpec[];
  downloadToFile: (endpoint: UpdateSourceEndpoint) => Promise<string>;
  fetchSumsText: (endpoint: UpdateSourceEndpoint) => Promise<string>;
  hashFileSha256: (filePath: string) => Promise<string>;
  unlinkFile: (filePath: string) => Promise<void>;
}

/**
 * 纯编排：按通道顺序下载 APK、拉取 SHA256SUMS.txt 并强制校验 SHA-256。
 *
 * 安全红线：
 *   - 任何通道下载到的包，一旦 SHA-256 缺失或不匹配，立即删除该临时文件并拒绝安装；
 *   - 若后续还有备用通道，继续尝试下一个通道；所有通道失败则抛错。
 */
export async function downloadAndVerifyAcrossChannels(
  deps: DownloadVerifyDeps,
): Promise<{ filePath: string; sha256: string; source: 'sums' | 'notes'; endpoint: UpdateSourceEndpoint }> {
  const apkName = fileNameOfUrl(deps.apkUrl);
  const apkEndpoints = buildDownloadEndpoints(deps.apkUrl, deps.mode, deps.mirrors);
  const sumsEndpoints = deps.sumsUrl
    ? buildDownloadEndpoints(deps.sumsUrl, deps.mode, deps.mirrors)
    : [];

  let cachedSumsText: string | undefined;
  let sumsFetched = false;
  const loadSumsText = async (): Promise<string | undefined> => {
    if (sumsFetched) return cachedSumsText;
    sumsFetched = true;
    if (sumsEndpoints.length === 0) return undefined;
    try {
      const res = await runWithChannelFallback(sumsEndpoints, (ep) => deps.fetchSumsText(ep));
      cachedSumsText = res.value;
    } catch {
      cachedSumsText = undefined;
    }
    return cachedSumsText;
  };

  const out = await runWithChannelFallback(apkEndpoints, async (endpoint) => {
    const filePath = await deps.downloadToFile(endpoint);
    try {
      const sumsText = await loadSumsText();
      const expected = resolveExpectedHash({
        sumsText,
        notesHash: deps.sha256FromNotes,
        apkFileName: apkName,
      });
      if (!expected) {
        throw new Error('缺少可用的 SHA-256 校验信息，已拒绝安装');
      }
      const actual = await deps.hashFileSha256(filePath);
      if (!hashMatches(actual, expected.sha256)) {
        throw new Error(
          `安装包 SHA-256 校验失败（期望 ${expected.sha256.slice(0, 12)}…，实际 ${String(actual).slice(0, 12)}…）`,
        );
      }
      return { filePath, sha256: expected.sha256, source: expected.source };
    } catch (err) {
      await deps.unlinkFile(filePath).catch(() => undefined);
      throw err;
    }
  });

  return {
    filePath: out.value.filePath,
    sha256: out.value.sha256,
    source: out.value.source,
    endpoint: out.endpoint,
  };
}

export function formatBytes(bytes?: number): string {
  if (!bytes || !Number.isFinite(bytes) || bytes <= 0) return '';
  if (bytes < 1024) return `${bytes} B`;
  const kb = bytes / 1024;
  if (kb < 1024) return `${kb.toFixed(1)} KB`;
  const mb = kb / 1024;
  return `${mb.toFixed(1)} MB`;
}

/** 提炼面向用户的发布说明摘要（剥离冗长 SHA-256 校验行与 Markdown 标题符号）。 */
export function summarizeReleaseNotes(notes: string, maxLines = 5): string {
  const lines = String(notes ?? '')
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter((line) => {
      if (!line) return false;
      if (/^#+\s*Rurea\b/i.test(line)) return false;
      if (/SHA-?256|SHA256SUMS|apksigner|签名指纹/i.test(line)) return false;
      return true;
    })
    .map((line) => line.replace(/^#+\s*/, '').replace(/^[-*]\s+/, '· ').replace(/`/g, ''));
  if (lines.length === 0) return '包含稳定性优化与最新功能更新。';
  return lines.slice(0, maxLines).join('\n');
}

export function formatUpdateError(err: unknown): string {
  if (err instanceof DownloadCancelledError) {
    return '已取消下载';
  }
  const raw = err instanceof Error ? err.message : String(err ?? '');
  const lower = raw.toLowerCase();
  if (raw.includes('下载停滞超时')) {
    return '下载停滞超时';
  }
  if (raw.includes('连接响应超时')) {
    return '连接响应超时';
  }
  if (lower.includes('abort') || lower.includes('timeout') || lower.includes('timed out')) {
    return '连接超时';
  }
  if (lower.includes('rate limit') || /\b403\b/.test(lower) || /\b429\b/.test(lower)) {
    return '请求受限（接口限流）';
  }
  if (/\b404\b/.test(lower)) {
    return '暂未找到发布版本';
  }
  if (lower.includes('network request failed') || lower.includes('enotfound') || lower.includes('econn')) {
    return '网络连接不可达';
  }
  return raw.trim() || '网络请求失败';
}

export type DetailedUpdateCheckResult =
  | {
      status: 'available';
      release: ParsedReleasePayload;
      via: string;
      channelKind: UpdateEndpointKind;
    }
  | {
      status: 'up_to_date';
      latestVersion: string;
      via: string;
      channelKind: UpdateEndpointKind;
    }
  | {
      status: 'error';
      reason: string;
    };

export async function fetchWithTimeout(
  url: string,
  init: RequestInit,
  timeoutMs: number,
  fetchImpl: typeof fetch = fetch,
): Promise<Response> {
  if (typeof AbortController === 'undefined' || !timeoutMs || timeoutMs <= 0) {
    return fetchImpl(url, init);
  }
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    return await fetchImpl(url, { ...init, signal: controller.signal });
  } finally {
    clearTimeout(timer);
  }
}

/**
 * 带多通道自动回退的更新检查纯逻辑：返回明确三态（available / up_to_date / error），
 * 不会把网络超时或限流误报为「已是最新版本」。
 */
export async function checkForUpdateDetailedCore(params: {
  owner: string;
  repo: string;
  currentVersion: string;
  mode: UpdateChannelMode;
  mirrors?: readonly UpdateMirrorSpec[];
  fetchImpl?: typeof fetch;
}): Promise<DetailedUpdateCheckResult> {
  const fetchImpl = params.fetchImpl ?? fetch;
  const endpoints = buildCheckEndpoints(params.owner, params.repo, params.mode, params.mirrors);
  try {
    const { value, endpoint } = await runWithChannelFallback(endpoints, async (ep) => {
      const headers: Record<string, string> =
        ep.format === 'api'
          ? { Accept: 'application/vnd.github+json' }
          : { Accept: 'application/json, text/html;q=0.9' };
      const res = await fetchWithTimeout(ep.url, { headers }, ep.timeoutMs, fetchImpl);
      if (!res.ok) {
        throw new Error(`HTTP ${res.status}`);
      }
      const text = await res.text();
      const parsed = parseReleasePayload(text, params.owner, params.repo, res.url || undefined);
      if (!parsed) {
        throw new Error('未能解析版本发布信息');
      }
      return parsed;
    });

    if (isNewer(value.version, params.currentVersion)) {
      return {
        status: 'available',
        release: value,
        via: endpoint.label,
        channelKind: endpoint.kind,
      };
    }
    return {
      status: 'up_to_date',
      latestVersion: value.version,
      via: endpoint.label,
      channelKind: endpoint.kind,
    };
  } catch (err) {
    return {
      status: 'error',
      reason: formatUpdateError(err),
    };
  }
}

