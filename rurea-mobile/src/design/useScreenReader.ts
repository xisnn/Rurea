import { useEffect, useState } from 'react';
import { AccessibilityInfo } from 'react-native';

/** 读屏开着时，「长按才出现」的按钮要直接显示，否则读屏用户找不到。 */
export function useScreenReader(): boolean {
  const [enabled, setEnabled] = useState(false);
  useEffect(() => {
    let mounted = true;
    const subscription = AccessibilityInfo?.addEventListener?.('screenReaderChanged', setEnabled);
    void AccessibilityInfo?.isScreenReaderEnabled?.()
      ?.then(value => { if (mounted) setEnabled(value); })
      ?.catch(() => undefined);
    return () => { mounted = false; subscription?.remove?.(); };
  }, []);
  return enabled;
}
