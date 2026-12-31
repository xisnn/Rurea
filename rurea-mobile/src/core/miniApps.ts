import {getOutpostAgentNative} from './outpostBridge';
export {
  MINIAPP_AI_MODE_OPTIONS,
  MINIAPP_INSPIRATIONS,
  buildMiniAppAiModePatch,
  buildMiniAppCreateDraft,
  buildMiniAppEditDraft,
  buildMiniAppFixDraft,
  buildMiniAppNetworkTogglePatch,
  buildMiniAppPermissionPromptModel,
  chunkMiniAppPairs,
  classifyMiniAppPinOutcome,
  formatMiniAppBadge,
  formatMiniAppCapabilityBadge,
  formatMiniAppPermissionSummary,
  formatMiniAppVersion,
  formatMissingShortcutNotice,
  getMiniAppCapabilityTier,
  hasMiniAppPermissionsMenu,
  isMiniAppPublicNetworkEnabled,
  resolveMiniAppEditSessionRoute,
  type MiniAppAiModeOption,
  type MiniAppCapabilityBadge,
  type MiniAppEditSessionPlan,
  type MiniAppInspiration,
  type MiniAppPermissionPromptAction,
  type MiniAppPermissionPromptModel,
  type MiniAppPinOutcome,
} from './miniAppWorkbench';

export type MiniAppCapabilityTier = 'offline' | 'network' | 'ai_network';
export type MiniAppAiMode = 'unset' | 'ask' | 'manual' | 'full' | 'paused';

export interface MiniAppAiDeclaration {
  enabled: boolean;
  vision?: boolean;
  reason?: string;
}

export interface MiniAppDomainDeclaration {
  host: string;
  reason: string;
}

export interface MiniAppDeclaredPermissions {
  ai?: MiniAppAiDeclaration;
  network?: {
    domains: MiniAppDomainDeclaration[];
  };
}

export interface MiniAppPermissionGrant {
  aiMode: MiniAppAiMode;
  networkAllowed: boolean;
  allowedDomains: string[];
  networkPaused?: boolean;
  domainScopeRestricted?: boolean;
}

export interface MiniAppPermissionsInfo {
  id: string;
  capabilityTier: MiniAppCapabilityTier;
  declaredPermissions?: MiniAppDeclaredPermissions;
  permissionGrant?: MiniAppPermissionGrant;
}

export interface MiniAppPermissionRequestEvent {
  requestId: string;
  appId: string;
  kind: 'ai' | 'network' | 'audio';
  host?: string;
  reason?: string;
  vision: boolean;
  askEveryTime: boolean;
}

export interface MiniAppPermissionDecision {
  approved: boolean;
  allowOnce?: boolean;
  grant?: Partial<MiniAppPermissionGrant>;
}

export interface MiniAppPermissionResolveResult {
  resolved: boolean;
  appId?: string;
  permissions?: MiniAppPermissionsInfo;
}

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
  /** How many older versions can be brought back; absent when there are none. */
  olderVersions?: number;
  /** Only on the card in the chat: how many errors opening it once after this change had shown. */
  checkProblems?: number;
  capabilityTier?: MiniAppCapabilityTier;
  declaredPermissions?: MiniAppDeclaredPermissions;
  permissionGrant?: MiniAppPermissionGrant;
}
/** An older version that can be brought back. `note` says what the change after it did. */
export interface MiniAppVersion {
  version: number;
  name: string;
  updatedAt: number;
  chars: number;
  note?: string;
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
  restoreMiniAppVersion(id: string, version: number): Promise<string>;
  transferMiniApp(id: string | null): Promise<string | null>;
  openShortcutPermissionSettings?: () => Promise<boolean>;
  setMiniAppPermissions?: (id: string, grantJson: string) => Promise<string>;
  resolveMiniAppPermissionRequest?: (requestId: string, decisionJson: string) => Promise<string>;
}

const native = (): MiniAppNative => getOutpostAgentNative<MiniAppNative>()!;

export const miniApps = {
  list: async (): Promise<MiniAppSummary[]> => JSON.parse(await native().manageMiniApp('list', '')),
  data: async (id: string): Promise<MiniAppData> => JSON.parse(await native().manageMiniApp('data', id)),
  versions: async (id: string): Promise<MiniAppVersion[]> => JSON.parse(await native().manageMiniApp('versions', id)),
  restoreVersion: async (id: string, version: number): Promise<MiniAppSummary> =>
    JSON.parse(await native().restoreMiniAppVersion(id, version)),
  getPermissions: async (id: string): Promise<MiniAppPermissionsInfo> =>
    JSON.parse(await native().manageMiniApp('getPermissions', id)),
  setPermissions: async (
    id: string,
    grant: Partial<MiniAppPermissionGrant>,
  ): Promise<MiniAppPermissionsInfo> => {
    const bridge = native();
    if (typeof bridge.setMiniAppPermissions !== 'function') {
      throw new Error('当前客户端不支持更新小工具权限');
    }
    return JSON.parse(await bridge.setMiniAppPermissions(id, JSON.stringify(grant)));
  },
  resolvePermissionRequest: async (
    requestId: string,
    decision: MiniAppPermissionDecision,
  ): Promise<MiniAppPermissionResolveResult> => {
    const bridge = getOutpostAgentNative<MiniAppNative>();
    if (!bridge || typeof bridge.resolveMiniAppPermissionRequest !== 'function') {
      return {resolved: false};
    }
    return JSON.parse(await bridge.resolveMiniAppPermissionRequest(requestId, JSON.stringify(decision)));
  },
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
