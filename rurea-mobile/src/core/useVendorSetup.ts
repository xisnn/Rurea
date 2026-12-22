import { useCallback, useEffect, useState } from 'react';
import { AppState } from 'react-native';

import { agentClient, type VendorSetupOutcome, type VendorSetupState } from './agent';
import { VENDOR_SETUP_COPY, type VendorSetupCopyKey } from './vendorSetupCopy';
import { vendorSetupGuide, type GuideStep, type GuideStepId } from './vendorSetupGuide';

const without = (ids: GuideStepId[], id: GuideStepId) => ids.filter((item) => item !== id);

/** 手机设置引导的状态：真实状态来自系统，跳过 / 手动确认只留在这一次引导里。 */
export function useVendorSetup({ paired, wirelessOn, accessibilityReady }: {
  paired: boolean; wirelessOn: boolean; accessibilityReady: boolean;
}) {
  const [setup, setSetup] = useState<VendorSetupState | null>(null);
  const [skipped, setSkipped] = useState<GuideStepId[]>([]);
  const [confirmed, setConfirmed] = useState<GuideStepId[]>([]);
  const [revisited, setRevisited] = useState<GuideStepId | null>(null);
  const [missedId, setMissedId] = useState<GuideStepId | null>(null);
  const [outcome, setOutcome] = useState<VendorSetupOutcome | null>(null);

  const refresh = useCallback(async () => {
    try {
      setSetup(await agentClient.vendorSetupState());
    } catch {
      // 读不到就保持未知：手动步骤照常可用。
    }
  }, []);

  // 用户在系统设置里改完会回到前台，不需要定时轮询。
  useEffect(() => {
    void refresh();
    const sub = AppState.addEventListener('change', (value) => { if (value === 'active') void refresh(); });
    return () => sub.remove();
  }, [refresh, paired, wirelessOn]);

  const accessibility = accessibilityReady ? 'on' : setup?.accessibility ?? null;
  const wirelessDone = paired || wirelessOn;
  const model = vendorSetupGuide({
    developerOptionsPageAvailable: setup?.developerPage ?? true,
    developerOptionsEnabled: wirelessDone || setup?.developerOptions === true,
    wirelessDebuggingAvailable: setup?.wirelessSupported ?? true,
    wirelessDebuggingEnabled: wirelessDone,
    accessibility,
    assistantRunning: setup ? setup.accessibility === 'on' : null,
    pairingNeeded: !paired,
    confirmed,
    skipped,
    lastFailure: outcome === null || outcome === 'done' || outcome === 'manual' ? null : outcome,
  });

  const skip = (id: GuideStepId) => { setSkipped([...without(skipped, id), id]); setMissedId(null); };
  const confirm = (id: GuideStepId) => { setConfirmed([...without(confirmed, id), id]); setMissedId(null); };
  /** 跳过或手动确认过的步骤：点一下就重新变成当前步；真的做完的步骤只是展开再看一眼。 */
  const revisit = (id: GuideStepId) => {
    setMissedId(null);
    if (skipped.includes(id) || confirmed.includes(id)) {
      setSkipped(without(skipped, id));
      setConfirmed(without(confirmed, id));
      setRevisited(null);
    } else {
      setRevisited(revisited === id ? null : id);
    }
  };

  const body = (step: GuideStep): string => {
    if (step.id === 'accessibility' && setup?.accessibility === 'enabledNotRunning') {
      return VENDOR_SETUP_COPY['guide.accessibility.notRunning'];
    }
    if (step.id === 'developer' && setup) {
      return setup.developerPath
        ? VENDOR_SETUP_COPY['guide.developer.path'].replace('{path}', setup.developerPath)
        : VENDOR_SETUP_COPY['guide.developer.switch'];
    }
    return VENDOR_SETUP_COPY[step.bodyKey as VendorSetupCopyKey];
  };

  return {
    setup,
    model,
    body,
    expandedId: revisited ?? model.currentId,
    /** 跳过后又真的打开了，就不再算跳过。 */
    skipped: accessibility === 'on' ? [] : skipped,
    missedId,
    setMissedId,
    /** 代点失败过一次，这次引导剩下的全走手动。 */
    autoAvailable: setup?.autoAvailable === true && (outcome === null || outcome === 'done'),
    setOutcome,
    refresh,
    skip,
    confirm,
    revisit,
  };
}
