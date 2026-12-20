/**
 * 应用更新偏好与已发现新版本状态的共享存储。
 *
 * - `updateChannelAtom`：持久化用户选择的下载通道（`auto` / `mirror` / `direct`）
 * - `latestRelease`：内存态共享最新发现的版本，使「设置首页 → 关于 Rurea」与「关于 Rurea 子页」实时同步
 */
import { useEffect, useSyncExternalStore } from 'react';
import { createSingleKeyAtom } from './persistedAtom';
import {
  normalizeUpdateChannel,
  UPDATE_CHANNEL_STORAGE_KEY,
  type UpdateChannelMode,
} from './update-channels';
import type { ReleaseInfo } from './updater';

export const updateChannelAtom = createSingleKeyAtom<UpdateChannelMode>({
  key: UPDATE_CHANNEL_STORAGE_KEY,
  initial: 'auto',
  parse: normalizeUpdateChannel,
  serialize: (value) => value,
});

export function getUpdateChannel(): UpdateChannelMode {
  return updateChannelAtom.getSnapshot();
}

export function hydrateUpdateChannel(): Promise<UpdateChannelMode> {
  return updateChannelAtom.hydrate();
}

export function setUpdateChannel(mode: UpdateChannelMode): Promise<UpdateChannelMode> {
  return updateChannelAtom.set(normalizeUpdateChannel(mode));
}

export function useUpdateChannel(): [UpdateChannelMode, (next: UpdateChannelMode) => Promise<UpdateChannelMode>] {
  const channel = useSyncExternalStore(
    updateChannelAtom.subscribe,
    updateChannelAtom.getSnapshot,
    updateChannelAtom.getSnapshot,
  );
  useEffect(() => {
    void updateChannelAtom.hydrate();
  }, []);
  return [channel, setUpdateChannel];
}

let cachedLatestRelease: ReleaseInfo | null = null;
const releaseListeners = new Set<() => void>();

export function getLatestRelease(): ReleaseInfo | null {
  return cachedLatestRelease;
}

export function setLatestRelease(release: ReleaseInfo | null): void {
  const same =
    cachedLatestRelease === release ||
    (cachedLatestRelease !== null &&
      release !== null &&
      cachedLatestRelease.version === release.version &&
      cachedLatestRelease.apkUrl === release.apkUrl);
  if (same) return;
  cachedLatestRelease = release;
  releaseListeners.forEach((listener) => listener());
}

export function subscribeLatestRelease(listener: () => void): () => void {
  releaseListeners.add(listener);
  return () => {
    releaseListeners.delete(listener);
  };
}

export function useLatestRelease(): ReleaseInfo | null {
  return useSyncExternalStore(
    subscribeLatestRelease,
    getLatestRelease,
    getLatestRelease,
  );
}

export function __resetUpdateStoreForTests(): void {
  updateChannelAtom.reset('auto');
  cachedLatestRelease = null;
  releaseListeners.forEach((listener) => listener());
}
