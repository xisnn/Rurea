import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  buildCheckEndpoints,
  buildDownloadEndpoints,
  buildMirrorUrl,
  checkForUpdateDetailedCore,
  DEFAULT_CHINA_MIRRORS,
  downloadAndVerifyAcrossChannels,
  formatBytes,
  normalizeUpdateChannel,
  parseReleasePayload,
  summarizeReleaseNotes,
} from '../src/core/update-channels.ts';
import { componentHarness, loadSource } from './support/component-harness.mjs';
import { kotlinClass } from './support/kotlin-class.mjs';

const testsDir = path.dirname(fileURLToPath(import.meta.url));
const mobileDir = path.resolve(testsDir, '..');
const readMobile = (rel) => fs.readFileSync(path.join(mobileDir, rel), 'utf8');

const VALID_SHA = 'a'.repeat(64);
const WRONG_SHA = 'b'.repeat(64);

test('buildMirrorUrl and endpoint ordering honor auto / mirror / direct and reject non-HTTPS', () => {
  assert.equal(
    buildMirrorUrl('https://gh-proxy.com', 'https://github.com/xisnn/Rurea/releases/download/v0.19.0/rurea-v0.19.0.apk'),
    'https://gh-proxy.com/https://github.com/xisnn/Rurea/releases/download/v0.19.0/rurea-v0.19.0.apk',
  );
  assert.throws(() => buildMirrorUrl('http://insecure.mirror/', 'https://github.com/a/b'));
  assert.throws(() => buildMirrorUrl('https://gh-proxy.com/', 'http://github.com/a/b'));

  assert.equal(normalizeUpdateChannel('auto'), 'auto');
  assert.equal(normalizeUpdateChannel('mirror'), 'mirror');
  assert.equal(normalizeUpdateChannel('direct'), 'direct');
  assert.equal(normalizeUpdateChannel('bogus'), 'auto');
  assert.equal(normalizeUpdateChannel(null), 'auto');

  const apk = 'https://github.com/xisnn/Rurea/releases/download/v0.19.0/rurea-v0.19.0.apk';
  const autoEps = buildDownloadEndpoints(apk, 'auto');
  assert.equal(autoEps.length, 1 + DEFAULT_CHINA_MIRRORS.length);
  assert.equal(autoEps[0].kind, 'direct');
  assert.equal(autoEps[1].kind, 'mirror');
  assert.equal(autoEps[1].url, `${DEFAULT_CHINA_MIRRORS[0].prefix}${apk}`);

  const mirrorEps = buildDownloadEndpoints(apk, 'mirror');
  assert.equal(mirrorEps.length, 1 + DEFAULT_CHINA_MIRRORS.length);
  assert.equal(mirrorEps[0].kind, 'mirror');
  assert.equal(mirrorEps[mirrorEps.length - 1].kind, 'direct');

  const directEps = buildDownloadEndpoints(apk, 'direct');
  assert.equal(directEps.length, 1);
  assert.equal(directEps[0].kind, 'direct');
  assert.equal(directEps[0].url, apk);

  const checkAuto = buildCheckEndpoints('xisnn', 'Rurea', 'auto');
  assert.equal(checkAuto[0].url, 'https://api.github.com/repos/xisnn/Rurea/releases/latest');
  assert.equal(checkAuto[1].url, `${DEFAULT_CHINA_MIRRORS[0].prefix}https://github.com/xisnn/Rurea/releases/latest`);
});

test('checkForUpdateDetailedCore distinguishes available, up_to_date, and network error with mirror auto-fallback', async () => {
  const apiJson = JSON.stringify({
    tag_name: 'v0.19.0',
    body: `## Rurea v0.19.0\n- 小工具支持放桌面与离线选图\nSHA-256: ${VALID_SHA}`,
    published_at: '2026-12-20T08:00:00Z',
    assets: [
      {
        name: 'rurea-v0.19.0.apk',
        browser_download_url: 'https://github.com/xisnn/Rurea/releases/download/v0.19.0/rurea-v0.19.0.apk',
        size: 68_157_440,
      },
      {
        name: 'SHA256SUMS.txt',
        browser_download_url: 'https://github.com/xisnn/Rurea/releases/download/v0.19.0/SHA256SUMS.txt',
        size: 120,
      },
    ],
  });

  // 1. Direct fails with timeout -> auto falls back to mirror HTML/JSON and discovers update
  const triedUrls = [];
  const resFallback = await checkForUpdateDetailedCore({
    owner: 'xisnn',
    repo: 'Rurea',
    currentVersion: '0.18.3',
    mode: 'auto',
    fetchImpl: async (url) => {
      triedUrls.push(String(url));
      if (String(url).startsWith('https://api.github.com/')) {
        throw new Error('The operation was aborted due to timeout');
      }
      return {
        ok: true,
        status: 200,
        url: String(url),
        text: async () =>
          `<html><a href="/xisnn/Rurea/releases/tag/v0.19.0">v0.19.0</a>` +
          `<a href="/xisnn/Rurea/releases/download/v0.19.0/rurea-v0.19.0.apk">apk</a>` +
          `<a href="/xisnn/Rurea/releases/download/v0.19.0/SHA256SUMS.txt">sums</a></html>`,
      };
    },
  });
  assert.equal(resFallback.status, 'available');
  assert.equal(resFallback.release.version, '0.19.0');
  assert.equal(resFallback.channelKind, 'mirror');
  assert.equal(triedUrls.length, 2);
  assert.ok(triedUrls[0].startsWith('https://api.github.com/'));
  assert.ok(triedUrls[1].startsWith(DEFAULT_CHINA_MIRRORS[0].prefix));

  // 2. Same or newer currentVersion -> up_to_date
  const resUpToDate = await checkForUpdateDetailedCore({
    owner: 'xisnn',
    repo: 'Rurea',
    currentVersion: '0.19.0',
    mode: 'direct',
    fetchImpl: async () => ({ ok: true, status: 200, url: '', text: async () => apiJson }),
  });
  assert.equal(resUpToDate.status, 'up_to_date');
  assert.equal(resUpToDate.latestVersion, '0.19.0');
  assert.equal(resUpToDate.channelKind, 'direct');

  // 3. All channels fail (e.g. 403 rate limit / offline) -> explicit error (never false up_to_date)
  const resErr = await checkForUpdateDetailedCore({
    owner: 'xisnn',
    repo: 'Rurea',
    currentVersion: '0.18.3',
    mode: 'direct',
    fetchImpl: async () => ({ ok: false, status: 403, url: '', text: async () => 'API rate limit exceeded' }),
  });
  assert.equal(resErr.status, 'error');
  assert.match(resErr.reason, /限流|403/);
});

test('downloadAndVerifyAcrossChannels falls back on direct failure and rejects/deletes tampered mirror APK', async () => {
  const apkUrl = 'https://github.com/xisnn/Rurea/releases/download/v0.19.0/rurea-v0.19.0.apk';
  const sumsUrl = 'https://github.com/xisnn/Rurea/releases/download/v0.19.0/SHA256SUMS.txt';
  const sumsText = `${VALID_SHA}  rurea-v0.19.0.apk\n`;

  // Case A: direct fails, mirror #1 serves tampered APK (wrong SHA-256 -> deleted!), mirror #2 serves valid APK -> succeeds
  const unlinked = [];
  const attempts = [];
  const okRes = await downloadAndVerifyAcrossChannels({
    apkUrl,
    sumsUrl,
    mode: 'auto',
    downloadToFile: async (ep) => {
      attempts.push(ep.id);
      if (ep.kind === 'direct') throw new Error('network timeout');
      return `/cache/${ep.id}.apk`;
    },
    fetchSumsText: async (ep) => {
      if (ep.kind === 'direct') throw new Error('network timeout');
      return sumsText;
    },
    hashFileSha256: async (filePath) => (filePath.includes('gh-proxy') ? WRONG_SHA : VALID_SHA),
    unlinkFile: async (filePath) => {
      unlinked.push(filePath);
    },
  });
  assert.equal(okRes.endpoint.id, 'ghfast');
  assert.equal(okRes.sha256, VALID_SHA);
  assert.deepEqual(attempts, ['github-direct', 'gh-proxy', 'ghfast']);
  assert.deepEqual(unlinked, ['/cache/gh-proxy.apk']);

  // Case B: ALL mirrors return wrong SHA-256 -> every file deleted and error thrown (never installs tampered package)
  const deletedAll = [];
  await assert.rejects(
    () =>
      downloadAndVerifyAcrossChannels({
        apkUrl,
        sumsUrl,
        mode: 'mirror',
        downloadToFile: async (ep) => `/cache/bad-${ep.id}.apk`,
        fetchSumsText: async () => sumsText,
        hashFileSha256: async () => WRONG_SHA,
        unlinkFile: async (filePath) => {
          deletedAll.push(filePath);
        },
      }),
    /SHA-256 校验失败/,
  );
  assert.equal(deletedAll.length, 1 + DEFAULT_CHINA_MIRRORS.length);
});

test('parseReleasePayload, formatBytes, and summarizeReleaseNotes handle real release formats cleanly', () => {
  const parsed = parseReleasePayload(
    `{"tag_name":"v0.20.1","body":"## Rurea v0.20.1\\n- 特性 A\\nSHA-256: ${VALID_SHA}"}`,
    'xisnn',
    'Rurea',
  );
  assert.ok(parsed);
  assert.equal(parsed.version, '0.20.1');
  assert.equal(parsed.apkUrl, 'https://github.com/xisnn/Rurea/releases/download/v0.20.1/rurea-v0.20.1.apk');
  assert.equal(parsed.sumsUrl, 'https://github.com/xisnn/Rurea/releases/download/v0.20.1/SHA256SUMS.txt');
  assert.equal(parsed.sha256FromNotes, VALID_SHA);
  assert.equal(formatBytes(68_157_440), '65.0 MB');
  assert.equal(summarizeReleaseNotes(parsed.notes), '· 特性 A');
});

test('SettingsAboutPage handles version tap check (up_to_date / available / error) and channel switching with persistence', async () => {
  globalThis.__dshTestAsyncStorage__ = new Map();
  const savedStorage = globalThis.__dshTestAsyncStorage__;
  const calls = [];
  let nextResult = { status: 'up_to_date', latestVersion: '0.18.3', via: 'GitHub 直连', channelKind: 'direct' };

  const fakeRelease = {
    tag: 'v0.19.0',
    version: '0.19.0',
    notes: '## Rurea v0.19.0\n- 小工具升级\n- 关于页一键检查更新',
    apkUrl: 'https://github.com/xisnn/Rurea/releases/download/v0.19.0/rurea-v0.19.0.apk',
    apkSize: 70_254_592,
    publishedAt: '2026-12-20T00:00:00Z',
    sumsUrl: 'https://github.com/xisnn/Rurea/releases/download/v0.19.0/SHA256SUMS.txt',
  };

  const styles = {
    card: {},
    approvalHead: {},
    capTitle: {},
    capSub: {},
    hint: {},
    inlineError: {},
    footnote: {},
  };

  const stubs = {
    '../components/AgentScreenOffNotice': { AgentScreenOffNotice: 'AgentScreenOffNotice' },
    '../components/AppAccessPanel': { AppAccessPanel: 'AppAccessPanel' },
    '../components/AssistantSettings': { AssistantSettings: 'AssistantSettings' },
    '../components/BrandSettingsPanel': { BrandSettingsPanel: 'BrandSettingsPanel' },
    '../components/PhoneHealthChecklist': { PhoneHealthChecklist: 'PhoneHealthChecklist' },
    '../components/SoulPersonaEditor': { SoulPersonaEditor: 'SoulPersonaEditor' },
    '../components/MotionPressable': { MotionPressable: 'Pressable' },
    '../components/SlideSegmented': { SlideSegmented: 'SlideSegmented' },
    '../components/ui': { SectionLabel: 'SectionLabel' },
    '../components/SettingsRows': {
      DangerSwitchCard: 'DangerSwitchCard',
      SettingsCard: 'SettingsCard',
      SettingsGroupTitle: 'SettingsGroupTitle',
      SettingsRow: 'SettingsRow',
    },
    './AgentSettingsStyles': {
      SettingsInsetRow: 'SettingsInsetRow',
      SettingsRowHighlight: 'SettingsRowHighlight',
    },
    '../design/haptics': {
      haptic: () => {},
      loadHapticIntensity: async () => 'standard',
      loadHapticPreference: async () => true,
      setHapticEnabled: async () => {},
      setHapticIntensity: async () => {},
    },
    '../design/switchColors': { switchColors: () => ({}) },
    'react-native-blob-util': {
      default: {
        fs: { dirs: { CacheDir: '/cache' }, exists: async () => false, unlink: async () => {}, hash: async () => VALID_SHA },
        android: { actionViewIntent: async () => {} },
      },
    },
  };

  const harness = componentHarness(
    'screens/AgentSettingsSubpages.tsx',
    'SettingsAboutPage',
    {
      styles,
      appVersion: '0.18.3',
      onCheckUpdateOverride: async (version, channel) => {
        calls.push({ version, channel });
        return nextResult;
      },
      onDownloadOverride: async (_release, onProgress, channel) => {
        onProgress({ ratio: 0.42, received: 29_500_000, total: 70_254_592, via: `通道:${channel}`, stage: 'downloading' });
      },
      onOpenReleaseOverride: async () => {},
    },
    stubs,
  );

  // Initial state: clickable version row with "点击检查更新" + default "auto" channel
  let versionRow = harness.find((n) => n.props?.testID === 'about-version-row');
  assert.ok(versionRow);
  assert.equal(versionRow.props.subtitle, '点击检查更新');
  assert.equal(versionRow.props.value, 'v0.18.3');

  let segmented = harness.find((n) => n.type === 'SlideSegmented');
  assert.ok(segmented);
  assert.equal(segmented.props.value, 'auto');

  // Switch channel to "mirror" -> persists to AsyncStorage
  segmented.props.onChange('mirror');
  await new Promise((r) => setTimeout(r, 10));
  harness.render();
  assert.equal(savedStorage.get('rurea_update_channel_v1'), 'mirror');
  segmented = harness.find((n) => n.type === 'SlideSegmented');
  assert.equal(segmented.props.value, 'mirror');

  // Tap version row -> up_to_date using "mirror" channel
  versionRow = harness.find((n) => n.props?.testID === 'about-version-row');
  versionRow.props.onPress();
  await new Promise((r) => setTimeout(r, 10));
  harness.render();
  assert.deepEqual(calls[0], { version: '0.18.3', channel: 'mirror' });
  versionRow = harness.find((n) => n.props?.testID === 'about-version-row');
  assert.match(versionRow.props.subtitle, /当前已是最新版本（v0\.18\.3）/);

  // Tap again when error occurs -> shows explicit error and retry prompt
  nextResult = { status: 'error', reason: '连接超时' };
  versionRow.props.onPress();
  await new Promise((r) => setTimeout(r, 10));
  harness.render();
  versionRow = harness.find((n) => n.props?.testID === 'about-version-row');
  assert.match(versionRow.props.subtitle, /检查失败：连接超时/);

  // Tap again when new release is available -> shows update card with download + browser fallback buttons
  nextResult = { status: 'available', release: fakeRelease, via: '国内加速（gh-proxy）', channelKind: 'mirror' };
  versionRow.props.onPress();
  await new Promise((r) => setTimeout(r, 10));
  harness.render();
  const updateCard = harness.find((n) => n.props?.testID === 'about-update-card');
  assert.ok(updateCard, 'available release must render update card');
  assert.ok(harness.find((n) => n.props?.testID === 'about-download-install-btn'));
  assert.ok(harness.find((n) => n.props?.testID === 'about-open-release-btn'));
  assert.match(harness.text(), /发现新版本 v0\.19\.0/);
  assert.match(harness.text(), /国内加速（gh-proxy）/);

  // Verify settings home screen wires useLatestRelease into HOME_ABOUT_ROW trailing value
  const settingsSrc = readMobile('src/screens/AgentSettingsScreen.tsx');
  assert.match(settingsSrc, /useLatestRelease\(\)/);
  assert.match(settingsSrc, /about\.updateAvailable/);
});

test('version.ts prefers native Android appVersionName over package.json and eliminates self-update loop', async () => {
  const { normalizeAppVersion, resolveAppVersion } = await import('../src/core/version.ts');
  const { isNewer } = await import('../src/core/semver.ts');

  assert.equal(normalizeAppVersion('v0.19.4'), '0.19.4');
  assert.equal(normalizeAppVersion(' 0.19.4 '), '0.19.4');
  assert.equal(normalizeAppVersion('1.0-r27.29-miniapp'), '1.0-r27.29-miniapp');
  assert.equal(normalizeAppVersion(''), null);
  assert.equal(normalizeAppVersion('not-a-version'), null);

  // Native versionName always wins over stale package.json version
  const resolved = resolveAppVersion({ nativeVersion: '0.19.4', packageVersion: '0.18.3' });
  assert.equal(resolved, '0.19.4');
  assert.equal(isNewer('0.19.4', resolved), false);
  assert.equal(isNewer('0.19.5', resolved), true);

  // Graceful fallback to package.json when native constant is missing (e.g. Node unit tests)
  assert.equal(resolveAppVersion({ nativeVersion: undefined, packageVersion: '0.19.4' }), '0.19.4');
  assert.equal(resolveAppVersion({ nativeVersion: '', packageVersion: 'v0.19.4' }), '0.19.4');
  assert.equal(resolveAppVersion({ nativeVersion: null, packageVersion: null }), '0.0.0');

  // Native module wiring check
  const agentModuleKt = kotlinClass('AgentModule');
  assert.match(agentModuleKt, /"appVersionName"\s+to\s+resolveAppVersionName\(\)/);
  assert.match(agentModuleKt, /BuildConfig\.VERSION_NAME/);
  assert.match(agentModuleKt, /getPackageInfo/);
});

test('download watchdog cancels stalled 0% or mid-stream tasks so auto channel falls back to China mirror, and supports manual cancel', async () => {
  const {
    DownloadCancelledError,
    buildDownloadEndpoints,
    formatUpdateError,
    runMonitoredDownloadTask,
  } = await import('../src/core/update-channels.ts');

  function makeControllableTask() {
    let resolveFn;
    let rejectFn;
    let progressCb = null;
    let cancelled = false;
    const promise = new Promise((resolve, reject) => {
      resolveFn = resolve;
      rejectFn = reject;
    });
    const task = {
      then: promise.then.bind(promise),
      progress(_cfg, cb) {
        progressCb = cb;
        return task;
      },
      cancel() {
        cancelled = true;
      },
      emitProgress(rx, total) {
        progressCb?.(rx, total);
      },
      complete(val) {
        resolveFn(val);
      },
      fail(err) {
        rejectFn(err);
      },
      isCancelled: () => cancelled,
    };
    return task;
  }

  // 1. First-byte timeout cancels a 0%-stalled direct download (even if progress(0) fires)
  const stalledAtZero = makeControllableTask();
  setTimeout(() => stalledAtZero.emitProgress(0, 100_000_000), 10);
  await assert.rejects(
    runMonitoredDownloadTask({
      task: stalledAtZero,
      firstByteTimeoutMs: 45,
      stallTimeoutMs: 80,
    }),
    (err) => formatUpdateError(err) === '连接响应超时',
  );
  assert.equal(stalledAtZero.isCancelled(), true);

  // 2. Mid-stream stall timeout cancels when bytes stop growing
  const stalledMid = makeControllableTask();
  setTimeout(() => stalledMid.emitProgress(500_000, 100_000_000), 10);
  setTimeout(() => stalledMid.emitProgress(500_000, 100_000_000), 30); // no byte increase
  await assert.rejects(
    runMonitoredDownloadTask({
      task: stalledMid,
      firstByteTimeoutMs: 60,
      stallTimeoutMs: 55,
    }),
    (err) => formatUpdateError(err) === '下载停滞超时',
  );
  assert.equal(stalledMid.isCancelled(), true);

  // 3. Healthy streaming download that keeps advancing bytes past timeout windows resolves without false abort
  const healthy = makeControllableTask();
  const seen = [];
  const ticks = [
    [25, 1_000_000],
    [55, 2_000_000],
    [85, 3_000_000],
    [115, 4_000_000],
  ];
  for (const [delay, bytes] of ticks) {
    setTimeout(() => healthy.emitProgress(bytes, 4_000_000), delay);
  }
  setTimeout(() => healthy.complete({ ok: true }), 130);
  const okRes = await runMonitoredDownloadTask({
    task: healthy,
    firstByteTimeoutMs: 50,
    stallTimeoutMs: 50,
    onProgress: (rx) => seen.push(rx),
  });
  assert.deepEqual(okRes, { ok: true });
  assert.equal(healthy.isCancelled(), false);
  assert.deepEqual(seen, [1_000_000, 2_000_000, 3_000_000, 4_000_000]);

  // 4. Manual cancel via AbortController rejects with DownloadCancelledError and cancels underlying task
  const cancellable = makeControllableTask();
  const controller = new AbortController();
  setTimeout(() => controller.abort(), 15);
  await assert.rejects(
    runMonitoredDownloadTask({
      task: cancellable,
      firstByteTimeoutMs: 500,
      stallTimeoutMs: 500,
      signal: controller.signal,
    }),
    (err) => err instanceof DownloadCancelledError && formatUpdateError(err) === '已取消下载',
  );
  assert.equal(cancellable.isCancelled(), true);

  // 5. Auto-channel fallback chain: direct stalls at 0% -> watchdog triggers -> seamlessly switches to gh-proxy mirror
  const endpoints = buildDownloadEndpoints('https://github.com/xisnn/Rurea/releases/download/v0.19.4/rurea-v0.19.4.apk', 'auto');
  assert.equal(endpoints[0].kind, 'direct');
  assert.equal(endpoints[1].kind, 'mirror');
  const attempts = [];
  let winner = null;
  for (const ep of endpoints) {
    attempts.push(ep.id);
    const task = makeControllableTask();
    if (ep.kind === 'direct') {
      // Stalls forever at 0%
    } else {
      setTimeout(() => task.emitProgress(1_048_576, 1_048_576), 10);
      setTimeout(() => task.complete({ endpoint: ep.id }), 20);
    }
    try {
      winner = await runMonitoredDownloadTask({
        task,
        firstByteTimeoutMs: 40,
        stallTimeoutMs: 60,
      });
      break;
    } catch {
      // fallback to next endpoint
    }
  }
  assert.deepEqual(attempts, ['github-direct', 'gh-proxy']);
  assert.deepEqual(winner, { endpoint: 'gh-proxy' });

  // 6. Verify updater.ts & AgentSettingsSubpages.tsx wire watchdog and cancel button
  const updaterSrc = readMobile('src/core/updater.ts');
  assert.match(updaterSrc, /runMonitoredDownloadTask/);
  assert.match(updaterSrc, /DownloadCancelledError/);
  const subpagesSrc = readMobile('src/screens/AgentSettingsSubpages.tsx');
  assert.match(subpagesSrc, /about-download-cancel-btn/);
  assert.match(subpagesSrc, /DownloadCancelledError/);
});
