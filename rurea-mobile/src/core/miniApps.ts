import {getOutpostAgentNative} from './outpostBridge';
export {
  MINIAPP_INSPIRATIONS,
  buildMiniAppCreateDraft,
  buildMiniAppEditDraft,
  chunkMiniAppPairs,
  classifyMiniAppPinOutcome,
  formatMiniAppBadge,
  formatMissingShortcutNotice,
  resolveMiniAppEditSessionRoute,
  type MiniAppEditSessionPlan,
  type MiniAppInspiration,
  type MiniAppPinOutcome,
} from './miniAppWorkbench';

export interface MiniAppSummary {
  id: string;
  name: string;
  icon: string;
  iconMediaId?: string;
  iconUri?: string;
  sourceSessionId?: string;
  sourceBuddyId?: string;
  description: string;
  version: number;
  kvCount?: number;
  recordCount?: number;
}
export interface MiniAppData {
  kv: Record<string, unknown>;
  records: Array<{id: string; at: number; value: unknown}>;
}
export interface MiniAppPinResult {
  supported: boolean;
  requested: boolean;
  permissionDenied?: boolean;
  permissionState?: 'allowed' | 'ask' | 'denied' | 'unknown';
  message: string;
}
export interface MiniAppLaunchTarget {
  id: string;
  exists: boolean;
  name: string;
  sourceSessionId?: string | null;
  sourceBuddyId?: string | null;
}

interface MiniAppNative {
  manageMiniApp(op: string, id: string): Promise<string>;
  transferMiniApp(id: string | null): Promise<string | null>;
  openShortcutPermissionSettings?: () => Promise<boolean>;
}

const native = (): MiniAppNative => getOutpostAgentNative<MiniAppNative>()!;

export const miniApps = {
  list: async (): Promise<MiniAppSummary[]> => JSON.parse(await native().manageMiniApp('list', '')),
  data: async (id: string): Promise<MiniAppData> => JSON.parse(await native().manageMiniApp('data', id)),
  change: (op: 'clear' | 'delete', id: string): Promise<string> => native().manageMiniApp(op, id),
  transfer: (id: string | null): Promise<string | null> => native().transferMiniApp(id),
  pin: async (id: string): Promise<MiniAppPinResult> => JSON.parse(await native().manageMiniApp('pin', id)),
  openShortcutSettings: async (): Promise<boolean> => {
    const bridge = getOutpostAgentNative<MiniAppNative>();
    if (!bridge) return false;
    if (typeof bridge.openShortcutPermissionSettings === 'function') {
      return Boolean(await bridge.openShortcutPermissionSettings());
    }
    if (typeof bridge.manageMiniApp === 'function') {
      return (await bridge.manageMiniApp('openShortcutSettings', '')) === 'true';
    }
    return false;
  },
  takeLaunch: async (): Promise<MiniAppLaunchTarget | null> => {
    const bridge = getOutpostAgentNative<MiniAppNative>();
    if (!bridge?.manageMiniApp) return null;
    const raw = await bridge.manageMiniApp('takeLaunch', '');
    return raw ? (JSON.parse(raw) as MiniAppLaunchTarget) : null;
  },
};
