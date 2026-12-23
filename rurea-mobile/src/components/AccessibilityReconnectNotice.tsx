import React, { useEffect, useState } from 'react';
import AsyncStorage from '@react-native-async-storage/async-storage';
import { View } from 'react-native';
import { Text } from '../i18n/native';

import { agentClient, type PhoneCapabilities } from '../core/agent';
import { refreshPhoneCapabilities } from '../core/agentStore';
import { askTcpKeepaliveConsent } from '../core/tcpKeepaliveConsent';
import { type AgentButlerStyles } from './AgentButlerStyles';
import { MotionPressable as Pressable } from './MotionPressable';
import { useDialog } from './RureaDialog';

const HIDDEN_KEY = 'rurea.accessibilityReconnectNotice.hidden';

/** 自动重连无障碍因为「离开 Wi-Fi 后继续使用」没打开而失败时，直接说明并给出开启按钮。 */
export function AccessibilityReconnectNotice({ block, styles }: {
  block: PhoneCapabilities['accessibilityReconnectBlock'];
  styles: AgentButlerStyles;
}) {
  const showDialog = useDialog();
  // 读到用户的选择之前先不显示，避免闪一下又消失。
  const [hidden, setHidden] = useState(true);
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    let live = true;
    AsyncStorage.getItem(HIDDEN_KEY)
      .catch(() => null)
      .then((value) => { if (live) setHidden(value === '1'); });
    return () => { live = false; };
  }, []);
  if (!block || hidden) return null;

  const needsWifi = block === 'switch_off_needs_wifi';
  const enable = async () => {
    setBusy(true);
    try {
      await agentClient.setBackgroundTcpKeepalive(true);
      await refreshPhoneCapabilities();
    } catch (failure) {
      showDialog('没能开启', String((failure as Error)?.message ?? failure));
    } finally {
      setBusy(false);
    }
  };
  const dismiss = () => {
    setHidden(true);
    void AsyncStorage.setItem(HIDDEN_KEY, '1').catch(() => undefined);
  };
  return (
    <View style={styles.bgRecovery} accessibilityLiveRegion="polite">
      <View style={styles.bgRecoveryText}>
        <Text style={styles.bgRecoveryTitle}>无障碍没能自动重连</Text>
        <Text style={styles.bgRecoveryHint} numberOfLines={3}>
          {needsWifi
            ? '要打开「离开 Wi-Fi 后继续使用」，再连一次 Wi-Fi'
            : '打开「离开 Wi-Fi 后继续使用」就能自动重连'}
        </Text>
      </View>
      <Pressable
        onPress={() => askTcpKeepaliveConsent(showDialog, () => void enable(), needsWifi
          ? '端口现在是关闭的。开启后，请连一次 Wi-Fi、打开无线调试并启动副屏。这一次请先手动打开无障碍。'
          : undefined)}
        disabled={busy}
        accessibilityRole="button"
        accessibilityLabel="开启离开 Wi-Fi 后继续使用"
        style={[styles.bgRecoveryAction, busy ? styles.muted : null]}
      >
        <Text style={styles.bgRecoveryActionText}>{busy ? '…' : '开启'}</Text>
      </Pressable>
      <Pressable
        onPress={dismiss}
        accessibilityRole="button"
        accessibilityLabel="不再提示无障碍自动重连"
        style={styles.bgRecoveryAction}
      >
        <Text style={styles.bgRecoveryActionText}>不再提示</Text>
      </Pressable>
    </View>
  );
}
