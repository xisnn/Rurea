import React, { useCallback, useEffect, useRef, useState } from 'react';
import { View } from 'react-native';
import { Switch, Text } from '../i18n/native';
import { AgentScreenOffNotice } from '../components/AgentScreenOffNotice';
import { AppAccessPanel } from '../components/AppAccessPanel';
import { AssistantSettings } from '../components/AssistantSettings';
import { BrandSettingsPanel } from '../components/BrandSettingsPanel';
import { MotionPressable as Pressable } from '../components/MotionPressable';
import { HandCard } from '../components/HandCard';
import { PhoneHealthChecklist } from '../components/PhoneHealthChecklist';
import { useDialog } from '../components/RureaDialog';
import {
  DangerSwitchCard,
  SettingsCard,
  SettingsGroupTitle,
  SettingsRow,
} from '../components/SettingsRows';
import { SlideSegmented } from '../components/SlideSegmented';
import { SoulPersonaEditor } from '../components/SoulPersonaEditor';
import { SectionLabel } from '../components/ui';
import { LanguageTextPanel } from '../components/LanguageTextPanel';
import { LookPanel } from '../components/LookPanel';
import { RadioGlyph } from '../components/VectorGlyphs';
import {
  PROTOCOL_LABELS,
  type AgentApprovalMode,
  type AgentProtocol,
  type PhoneCapabilities,
} from '../core/agent';
import { APPROVAL_MODE_OPTIONS, type HealthItemAction } from '../core/agentR4';
import { DANGEROUS_SWITCHES } from '../core/settingsDanger';
import { FOCUS_KEYS, type FocusKey } from '../core/settingsFocus';
import type { SettingsPageId } from '../core/settingsPages';
import { settingsText } from '../core/settingsStrings';
import {
  checkForUpdateDetailed,
  downloadAndInstall,
  DownloadCancelledError,
  formatBytes,
  InstallPermissionError,
  openInstallPermissionSettings,
  openReleasePage,
  SignatureMismatchError,
  summarizeReleaseNotes,
  UPDATE_CHANNEL_OPTIONS,
  updateChannelLabel,
  type DownloadProgress,
  type ReleaseInfo,
  type UpdateChannelMode,
  type UpdateCheckResult,
} from '../core/updater';
import { useLatestRelease, useUpdateChannel } from '../core/updateStore';
import {
  haptic,
  loadHapticIntensity,
  loadHapticPreference,
  setHapticEnabled,
  setHapticIntensity,
  type HapticIntensity,
} from '../design/haptics';
import { switchColors } from '../design/switchColors';
import { useHand } from '../design/handLook';
import { useTheme } from '../design/theme';
import type { ThemeMode } from '../design/tokens';
import {
  SettingsInsetRow,
  SettingsRowHighlight,
  type SettingsStyles,
} from './AgentSettingsStyles';

const THEME_OPTIONS: Array<{ value: ThemeMode; label: string }> = [
  { value: 'warm', label: '暖白' },
  { value: 'light', label: '纯白' },
  { value: 'dark', label: '深色' },
  { value: 'system', label: '跟随系统' },
];

const HAPTIC_INTENSITY_OPTIONS: Array<{ value: HapticIntensity; label: string }> = [
  { value: 'gentle', label: '轻柔' },
  { value: 'standard', label: '标准' },
  { value: 'crisp', label: '清晰' },
];

export function SettingsPersonaPage({
  displayName,
  styles,
  onOpenMemory,
  onOpenPeople,
}: {
  displayName: string;
  styles: SettingsStyles;
  onOpenMemory: () => void;
  onOpenPeople: () => void;
}) {
  const tv = useTheme();
  return (
    <>
      <HandCard style={[styles.groupedCard, { marginTop: tv.space.md }]}>
        <SettingsInsetRow
          icon="bookmark"
          title="记忆"
          accessibilityLabel={`打开 ${displayName} 记忆`}
          onPress={onOpenMemory}
          divider={false}
          styles={styles}
        />
        <SettingsInsetRow
          icon="people"
          title="常聊对象"
          accessibilityLabel="打开常聊对象"
          onPress={onOpenPeople}
          divider
          styles={styles}
        />
      </HandCard>
      <SoulPersonaEditor />
    </>
  );
}

export function SettingsAppearancePage({
  styles,
}: {
  styles: SettingsStyles;
}) {
  const tv = useTheme();
  const [hapticsEnabled, setHapticsEnabledState] = useState(true);
  const [hapticIntensity, setHapticIntensityState] = useState<HapticIntensity>('standard');

  useEffect(() => {
    let live = true;
    loadHapticPreference()
      .then(async (on) => {
        if (!live) return;
        setHapticsEnabledState(on);
        const intensity = await loadHapticIntensity();
        if (live) setHapticIntensityState(intensity);
      })
      .catch(() => undefined);
    return () => {
      live = false;
    };
  }, []);

  return (
    <>
      <LanguageTextPanel />
      <LookPanel />
      <BrandSettingsPanel focusKey={FOCUS_KEYS.BRAND} />

      <SectionLabel text="外观主题" />
      <HandCard style={styles.card}>
        <SettingsRowHighlight focusKey={FOCUS_KEYS.THEME} />
        <SlideSegmented<ThemeMode>
          options={THEME_OPTIONS}
          value={tv.mode}
          onChange={(next) => tv.setMode(next)}
          accessibilityLabel="选择应用外观主题"
        />
        <Text style={styles.hint}>暖白柔和护眼，深色适配暗夜阅读。</Text>
      </HandCard>

      <SectionLabel text="交互手感" />
      <HandCard style={styles.card}>
        <View style={[styles.approvalHead, styles.focusRow]}>
          <SettingsRowHighlight focusKey={FOCUS_KEYS.HAPTICS} />
          <Text style={[styles.capTitle, { flex: 1 }]}>交互触感反馈</Text>
          <Switch
            value={hapticsEnabled}
            {...switchColors(tv.colors, hapticsEnabled)}
            accessibilityLabel="交互触感反馈"
            testID="agent-haptics-enabled"
            onValueChange={(next) => {
              setHapticsEnabledState(next);
              void setHapticEnabled(next).then(() => {
                if (next) haptic('tick');
              });
            }}
          />
        </View>
        {hapticsEnabled ? (
          <View style={[styles.focusRow, { gap: tv.space.sm }]}>
            <SettingsRowHighlight focusKey={FOCUS_KEYS.HAPTIC_INTENSITY} />
            <View style={styles.approvalHead}>
              <Text style={[styles.capSub, { flex: 1 }]}>震感档位</Text>
              <Pressable
                onPress={() => haptic('confirm')}
                accessibilityRole="button"
                accessibilityLabel="试震当前触感强度"
                style={[styles.effortChip, { minHeight: 44, justifyContent: 'center' }]}
              >
                <Text style={styles.effortChipText}>试一下</Text>
              </Pressable>
            </View>
            <SlideSegmented<HapticIntensity>
              options={HAPTIC_INTENSITY_OPTIONS}
              value={hapticIntensity}
              onChange={(next) => {
                setHapticIntensityState(next);
                void setHapticIntensity(next).then(() => haptic('confirm'));
              }}
              accessibilityLabel="选择触感反馈强度"
            />
          </View>
        ) : null}
        <Text style={styles.hint}>按机型马达手感调节震动强度。</Text>
      </HandCard>
    </>
  );
}

export function SettingsSafetyPage({
  styles,
  approvalMode,
  allowWeChatFileTransfer,
  savingWeChatPermission,
  onChooseApprovalMode,
  onToggleWeChat,
  onOpenHistory,
  onOpenAccess,
}: {
  styles: SettingsStyles;
  approvalMode: AgentApprovalMode;
  allowWeChatFileTransfer: boolean;
  savingWeChatPermission: boolean;
  onChooseApprovalMode: (mode: AgentApprovalMode) => void;
  onToggleWeChat: (def: (typeof DANGEROUS_SWITCHES)[number] | undefined, allowed: boolean) => void;
  onOpenHistory: () => void;
  onOpenAccess: () => void;
}) {
  const tv = useTheme();
  const hand = useHand();
  return (
    <>
      <HandCard style={[styles.groupedCard, { marginTop: tv.space.md }]}>
        <SettingsInsetRow
          icon="key"
          title="应用访问与规则"
          accessibilityLabel="打开应用访问与规则"
          onPress={onOpenAccess}
          divider={false}
          styles={styles}
        />
        <SettingsInsetRow
          icon="clock"
          title="任务历史"
          accessibilityLabel="打开任务历史"
          onPress={onOpenHistory}
          divider
          styles={styles}
        />
      </HandCard>
      <SectionLabel text="审批策略" />
      <HandCard style={styles.card}>
        <SettingsRowHighlight focusKey={FOCUS_KEYS.APPROVAL_MODE} />
        <View style={styles.approvalList}>
          {APPROVAL_MODE_OPTIONS.map((option) => {
            const selected = approvalMode === option.value;
            return (
              <Pressable
                key={option.value}
                feedback="row"
                onPress={() => onChooseApprovalMode(option.value)}
                accessibilityRole="radio"
                accessibilityLabel={`切换审批策略为 ${option.label}`}
                accessibilityState={{ selected, checked: selected }}
                style={[styles.approvalCard, selected ? styles.approvalCardActive : null]}
              >
                <View style={styles.approvalHead}>
                  <Text style={[styles.capTitle, styles.approvalTitle, selected ? styles.presetNameActive : null]}>
                    {option.label}
                  </Text>
                  <RadioGlyph
                    selected={selected}
                    color={tv.colors.brand}
                    idleColor={tv.colors.textFaint}
                    markColor={tv.colors.onBrand}
                  />
                </View>
                <Text style={styles.capSub}>{option.summary}</Text>
              </Pressable>
            );
          })}
        </View>
        <Text style={styles.hint}>
          三档模式都永不执行真实付钱：支付/银行 App 与付款动作双层硬禁止，密码框永远禁填与脱敏，且绝不改写 Rurea 自身界面。检测到真敏感页面时，读取与页面内操作会被拒绝，可按返回键或打开其他安全应用离开。
        </Text>
        {approvalMode === 'full_access' ? (
          <Text style={[styles.hint, { color: tv.colors.danger }]}>
            完全访问已开启：外发、分享、删除等动作将不再逐次询问，填写电话、邮箱、证件号这类个人信息时仍会先问。请确认当前任务可信。如需收回，随时切回均衡或严格。
          </Text>
        ) : null}
      </HandCard>
      {/* 危险开关：各自独立成卡 + 一条脚注 */}
      <View style={hand && { marginTop: 10 }}>
        <DangerSwitchCard
          title={settingsText('danger.wechat.title')}
          footnote={settingsText('danger.wechat.footnote')}
          checked={allowWeChatFileTransfer}
          busy={savingWeChatPermission}
          focusKey={FOCUS_KEYS.WECHAT_TRANSFER}
          accessibilityLabel={settingsText('danger.wechat.title')}
          accessibilityHint={settingsText('danger.wechat.hint')}
          testID="agent-allow-wechat-file-transfer"
          onValueChange={(allowed) =>
            onToggleWeChat(
              DANGEROUS_SWITCHES.find((item) => item.id === 'wechatFileTransfer'),
              allowed,
            )
          }
        />
      </View>
    </>
  );
}

export function SettingsAccessPage({
  styles,
  onOpenQuickPass,
  onOpenPlaybooks,
}: {
  styles: SettingsStyles;
  onOpenQuickPass: () => void;
  onOpenPlaybooks: () => void;
}) {
  const tv = useTheme();
  return (
    <>
      <HandCard style={[styles.groupedCard, { marginTop: tv.space.md }]}>
        <SettingsInsetRow
          icon="check"
          title="快捷通过"
          accessibilityLabel="管理快捷通过"
          onPress={onOpenQuickPass}
          divider={false}
          styles={styles}
        />
        <SettingsInsetRow
          icon="book"
          title="应用手册"
          accessibilityLabel="打开应用手册"
          onPress={onOpenPlaybooks}
          divider
          styles={styles}
        />
      </HandCard>
      <AppAccessPanel />
    </>
  );
}

export function SettingsPhonePage({
  styles,
  defaultAssistant,
  phone,
  phoneError,
  configured,
  modelLabel,
  protocol,
  healthFocusKeys,
  onOpenAccessibility,
  onOpenBackground,
  onHealthAction,
  onRefreshPhone,
}: {
  styles: SettingsStyles;
  defaultAssistant: boolean | null;
  phone: PhoneCapabilities | null;
  phoneError: string | null;
  configured: boolean;
  modelLabel: string;
  protocol: AgentProtocol;
  healthFocusKeys: { accessibility: FocusKey; battery: FocusKey };
  onOpenAccessibility: () => void;
  onOpenBackground: () => void;
  onHealthAction: (action: HealthItemAction) => void;
  onRefreshPhone: () => void;
}) {
  const tv = useTheme();
  return (
    <>
      <SettingsGroupTitle text={settingsText('group.phoneCommon')} />
      <SettingsCard style={{ marginTop: tv.space.md }}>
        <SettingsRow
          first
          icon="accessibility"
          title={settingsText('item.accessibility')}
          trailing="arrow"
          focusKey={FOCUS_KEYS.ACCESSIBILITY}
          onPress={onOpenAccessibility}
        />
        <SettingsRow
          icon="monitor"
          title={settingsText('item.background')}
          trailing="arrow"
          onPress={onOpenBackground}
        />
        <AssistantSettings
          selected={defaultAssistant}
          focusKey={FOCUS_KEYS.ASSISTANT}
          first={false}
        />
      </SettingsCard>

      <SettingsGroupTitle text={settingsText('group.phonePreferences')} />
      <AppAccessPanel section="phone" />
      <AgentScreenOffNotice />
      {phoneError && <Text style={styles.inlineError}>{phoneError}</Text>}

      <SettingsGroupTitle text={settingsText('group.phoneDiagnostics')} />
      <PhoneHealthChecklist
        modelConfigured={configured}
        modelSummary={configured ? `${modelLabel} · ${PROTOCOL_LABELS[protocol]}` : null}
        phone={phone}
        onAction={onHealthAction}
        onRefresh={onRefreshPhone}
        focusKeys={healthFocusKeys}
      />
    </>
  );
}

export function SettingsAdvancedPage({
  styles,
  configured,
  modelName,
  appVersion,
  sandboxSummary,
  onOpenPacks,
  onOpenNodes,
  onOpenDemo,
  onOpenSandbox,
  onOpenMcpLog,
  onOpenBrowser,
  onOpenDiagnostics,
  onOpenCrashLog,
}: {
  styles: SettingsStyles;
  configured: boolean;
  modelName: string;
  appVersion: string;
  sandboxSummary: string;
  onOpenPacks: () => void;
  onOpenNodes: () => void;
  onOpenDemo: () => void;
  onOpenSandbox: () => void;
  onOpenMcpLog: () => void;
  onOpenBrowser: () => void;
  onOpenDiagnostics: () => void;
  onOpenCrashLog: () => void;
}) {
  const tv = useTheme();
  return (
    <>
      <HandCard style={[styles.groupedCard, { marginTop: tv.space.md }]}>
        <SettingsInsetRow
          icon="toolbox"
          title="工具包"
          accessibilityLabel="打开工具包"
          onPress={onOpenPacks}
          divider={false}
          styles={styles}
        />
        <SettingsInsetRow
          icon="list"
          title="MCP 调用日志"
          accessibilityLabel="打开 MCP 调用日志"
          onPress={onOpenMcpLog}
          divider
          styles={styles}
        />
      </HandCard>

      <SectionLabel text="电脑协同与沙箱" />
      <HandCard style={styles.card}>
        <View style={styles.capRow}>
          <View style={styles.capMain}>
            <Text style={styles.capTitle}>远程 MCP 服务</Text>
            <Text style={styles.capSub}>
              挂载电脑 MCP 节点，写操作仍逐次审批。
            </Text>
          </View>
          <Pressable
            onPress={onOpenNodes}
            accessibilityRole="button"
            accessibilityLabel="打开电脑节点与 MCP 管理"
            style={styles.softCardBtn}
          >
            <Text style={styles.softCardBtnText}>服务目录</Text>
          </Pressable>
        </View>
      </HandCard>

      {__DEV__ && (
        <HandCard style={[styles.card, { marginTop: tv.space.sm }]}>
          <View style={styles.capRow}>
            <View style={styles.capMain}>
              <Text style={styles.capTitle}>内核闭环与灵动岛自检</Text>
              <Text style={styles.capSub}>
                离线验证读写审批闭环与悬浮胶囊。
              </Text>
            </View>
            <Pressable
              onPress={onOpenDemo}
              accessibilityRole="button"
              accessibilityLabel="打开 Agent 内核自检"
              style={styles.softCardBtn}
            >
              <Text style={styles.softCardBtnText}>自检</Text>
            </Pressable>
          </View>
        </HandCard>
      )}

      <HandCard style={[styles.card, { marginTop: tv.space.sm }]}>
        <View style={styles.capRow}>
          <View style={styles.capMain}>
            <Text style={styles.capTitle}>Linux 沙箱 · {sandboxSummary}</Text>
            <Text style={styles.capSub}>
              内置离线 Alpine + Python 3 沙箱，开箱即用。
            </Text>
          </View>
          <Pressable
            onPress={onOpenSandbox}
            accessibilityRole="button"
            accessibilityLabel="打开本地 Linux 沙箱"
            style={styles.softCardBtn}
          >
            <Text style={styles.softCardBtnText}>打开管理页</Text>
          </Pressable>
        </View>
      </HandCard>

      <SectionLabel text="浏览器工具" />
      <HandCard style={styles.card}>
        <Text style={styles.capTitle}>内置后台浏览器</Text>
        <Text style={styles.hint}>受控浏览网页，支持登录接管与工作区联动。</Text>
        <View style={styles.refreshRow}>
          <Pressable
            onPress={onOpenBrowser}
            accessibilityRole="button"
            accessibilityLabel="打开内置后台浏览器"
            style={styles.softCardBtn}
          >
            <Text style={styles.softCardBtnText}>打开浏览器</Text>
          </Pressable>
        </View>
      </HandCard>

      <Text style={styles.footnote}>
        当前状态：{configured ? `已配置（${modelName}）` : '尚未完成模型与 Key 配置'}。
      </Text>
      <HandCard style={[styles.groupedCard, { marginTop: tv.space.md }]}>
        <View>
          <SettingsRowHighlight focusKey={FOCUS_KEYS.DIAGNOSTICS} />
          <SettingsInsetRow
            icon="monitor"
            title="副屏连接参数与诊断"
            accessibilityLabel="查看副屏连接参数与诊断"
            onPress={onOpenDiagnostics}
            divider={false}
            styles={styles}
          />
        </View>
        <SettingsInsetRow
          icon="alert"
          title={settingsText('row.crashlog')}
          accessibilityLabel="查看崩溃记录"
          onPress={onOpenCrashLog}
          divider
          styles={styles}
        />
      </HandCard>
      <Text style={styles.footnote}>界面版本 {appVersion}</Text>
    </>
  );
}

const CHANNEL_SEGMENT_OPTIONS: Array<{ value: UpdateChannelMode; label: string }> =
  UPDATE_CHANNEL_OPTIONS.map((opt) => ({ value: opt.value, label: opt.label }));

export type AboutCheckState =
  | { status: 'idle' }
  | { status: 'checking' }
  | UpdateCheckResult;

export function SettingsAboutPage({
  styles,
  appVersion,
  initialCheckState,
  onCheckUpdateOverride,
  onDownloadOverride,
  onOpenReleaseOverride,
}: {
  styles: SettingsStyles;
  appVersion: string;
  initialCheckState?: AboutCheckState;
  onCheckUpdateOverride?: (version: string, channel: UpdateChannelMode) => Promise<UpdateCheckResult>;
  onDownloadOverride?: (
    release: ReleaseInfo,
    onProgress: (p: DownloadProgress) => void,
    channel: UpdateChannelMode,
  ) => Promise<void>;
  onOpenReleaseOverride?: () => Promise<void>;
}) {
  const tv = useTheme();
  const showDialog = useDialog();
  const [channel, setChannel] = useUpdateChannel();
  const cachedLatestRelease = useLatestRelease();

  const initialAboutState: AboutCheckState = initialCheckState
    ? initialCheckState
    : cachedLatestRelease
      ? {
          status: 'available',
          release: cachedLatestRelease,
          via: updateChannelLabel(channel),
          channelKind: channel === 'direct' ? 'direct' : 'mirror',
        }
      : { status: 'idle' };
  const [checkState, setCheckState] = useState<AboutCheckState>(initialAboutState);
  const [downloading, setDownloading] = useState(false);
  const [progress, setProgress] = useState<DownloadProgress | null>(null);
  const [downloadError, setDownloadError] = useState<string | null>(null);
  const checkingRef = useRef(false);
  const downloadAbortRef = useRef<AbortController | null>(null);

  useEffect(
    () => () => {
      downloadAbortRef.current?.abort();
      downloadAbortRef.current = null;
    },
    [],
  );

  // 若后台静默检查刚刚发现了新版本，且当前页仍是初始空闲态，同步展示出来
  useEffect(() => {
    if (cachedLatestRelease && checkState.status === 'idle') {
      setCheckState({
        status: 'available',
        release: cachedLatestRelease,
        via: updateChannelLabel(channel),
        channelKind: channel === 'direct' ? 'direct' : 'mirror',
      });
    }
  }, [cachedLatestRelease, channel, checkState.status]);

  const handleCheckUpdate = useCallback(async () => {
    if (checkingRef.current || downloading) return;
    checkingRef.current = true;
    haptic('tick');
    setDownloadError(null);
    setCheckState({ status: 'checking' });
    try {
      const fn = onCheckUpdateOverride ?? checkForUpdateDetailed;
      const result = await fn(appVersion, channel);
      setCheckState(result);
      if (result.status === 'available' || result.status === 'up_to_date') {
        haptic('confirm');
      }
    } catch (err) {
      setCheckState({
        status: 'error',
        reason: err instanceof Error ? err.message : String(err),
      });
    } finally {
      checkingRef.current = false;
    }
  }, [appVersion, channel, downloading, onCheckUpdateOverride]);

  const handleChannelChange = useCallback(
    (next: UpdateChannelMode) => {
      if (next === channel) return;
      haptic('tick');
      void setChannel(next);
    },
    [channel, setChannel],
  );

  const handleOpenRelease = useCallback(() => {
    const fn = onOpenReleaseOverride ?? openReleasePage;
    void fn().catch((err) => {
      showDialog('打开失败', err instanceof Error ? err.message : String(err));
    });
  }, [onOpenReleaseOverride, showDialog]);

  const handleCancelDownload = useCallback(() => {
    haptic('tick');
    downloadAbortRef.current?.abort();
    downloadAbortRef.current = null;
  }, []);

  const handleDownloadAndInstall = useCallback(
    async (release: ReleaseInfo) => {
      if (downloading) return;
      haptic('confirm');
      const controller = typeof AbortController !== 'undefined' ? new AbortController() : null;
      downloadAbortRef.current = controller;
      setDownloading(true);
      setDownloadError(null);
      setProgress({
        ratio: 0,
        received: 0,
        total: release.apkSize ?? 0,
        via: updateChannelLabel(channel),
        stage: 'downloading',
      });
      try {
        if (onDownloadOverride) {
          await onDownloadOverride(release, (p) => setProgress(p), channel);
        } else {
          await downloadAndInstall(release, (p) => setProgress(p), channel, {
            signal: controller?.signal,
          });
        }
      } catch (err) {
        if (err instanceof DownloadCancelledError) {
          return;
        }
        const msg = err instanceof Error ? err.message : String(err);
        setDownloadError(msg);
        if (err instanceof SignatureMismatchError) {
          showDialog('需要卸载后重装', msg, [
            { text: '浏览器打开 Release', onPress: handleOpenRelease },
            { text: '知道了', style: 'cancel' },
          ]);
        } else if (err instanceof InstallPermissionError) {
          showDialog('需要安装权限', msg, [
            { text: '取消', style: 'cancel' },
            {
              text: '去开启',
              onPress: () => {
                void openInstallPermissionSettings('com.dshpocket');
              },
            },
          ]);
        }
      } finally {
        if (downloadAbortRef.current === controller) {
          downloadAbortRef.current = null;
        }
        setDownloading(false);
      }
    },
    [channel, downloading, handleOpenRelease, onDownloadOverride, showDialog],
  );

  const versionSubtitle =
    checkState.status === 'checking'
      ? '正在检查更新…'
      : checkState.status === 'up_to_date'
        ? `当前已是最新版本（v${checkState.latestVersion}）`
        : checkState.status === 'available'
          ? `发现新版本 v${checkState.release.version} · 点击重新检查`
          : checkState.status === 'error'
            ? `检查失败：${checkState.reason}（点击重试）`
            : '点击检查更新';

  const versionValue =
    checkState.status === 'checking'
      ? '检查中…'
      : checkState.status === 'available'
        ? `v${checkState.release.version}`
        : `v${appVersion}`;

  const versionTone =
    checkState.status === 'available'
      ? 'warn'
      : checkState.status === 'error'
        ? 'bad'
        : 'neutral';

  const selectedChannelOption =
    UPDATE_CHANNEL_OPTIONS.find((item) => item.value === channel) ?? UPDATE_CHANNEL_OPTIONS[0];

  const activeRelease = checkState.status === 'available' ? checkState.release : null;
  const activeVia = checkState.status === 'available' ? checkState.via : updateChannelLabel(channel);
  const progressPct = Math.round(Math.max(0, Math.min(1, progress?.ratio ?? 0)) * 100);
  const progressLine = !progress
    ? ''
    : progress.stage === 'verifying'
      ? '正在校验安装包 SHA-256 完整性…'
      : progress.stage === 'installing'
        ? '校验通过，正在唤起系统安装器…'
        : `正在通过${progress.via ?? updateChannelLabel(channel)}下载 · ${progressPct}%` +
          (progress.total > 0
            ? `（${progress.received > 0 ? formatBytes(progress.received) : '0 B'} / ${formatBytes(progress.total)}）`
            : '');

  return (
    <>
      <SettingsCard style={{ marginTop: tv.space.md }}>
        <SettingsRow
          first
          icon="info"
          title={settingsText('about.version')}
          subtitle={versionSubtitle}
          trailing="value"
          value={versionValue}
          tone={versionTone}
          focusKey={FOCUS_KEYS.VERSION}
          testID="about-version-row"
          accessibilityLabel={`版本号 v${appVersion}，${versionSubtitle}`}
          onPress={() => void handleCheckUpdate()}
        />
      </SettingsCard>

      {activeRelease ? (
        <HandCard style={[styles.card, { marginTop: tv.space.xs }]} testID="about-update-card">
          <View style={styles.approvalHead}>
            <View style={{ flex: 1, minWidth: 0 }}>
              <Text style={styles.capTitle}>发现新版本 v{activeRelease.version}</Text>
              <Text style={[styles.capSub, { marginTop: 2 }]}>
                {[
                  activeRelease.apkSize ? `安装包 ${formatBytes(activeRelease.apkSize)}` : null,
                  `检查通道：${activeVia}`,
                ]
                  .filter(Boolean)
                  .join(' · ')}
              </Text>
            </View>
            <View
              style={{
                paddingHorizontal: 9,
                paddingVertical: 4,
                borderRadius: tv.radius.sm,
                backgroundColor: tv.colors.brandWash,
              }}
            >
              <Text style={{ color: tv.colors.brand, fontSize: tv.type.micro, fontWeight: '600' }}>
                {updateChannelLabel(channel)}
              </Text>
            </View>
          </View>

          <Text style={[styles.hint, { marginTop: tv.space.sm, color: tv.colors.textSecondary }]}>
            {summarizeReleaseNotes(activeRelease.notes)}
          </Text>

          {downloading && progress ? (
            <View style={{ marginTop: tv.space.md, gap: 6 }} testID="about-download-progress">
              <View
                style={{
                  height: 6,
                  borderRadius: 3,
                  backgroundColor: tv.colors.fillControl,
                  overflow: 'hidden',
                }}
              >
                <View
                  style={{
                    height: 6,
                    borderRadius: 3,
                    backgroundColor: tv.colors.brand,
                    width: `${progressPct}%`,
                  }}
                />
              </View>
              <Text style={styles.capSub}>{progressLine}</Text>
            </View>
          ) : null}

          {downloadError ? (
            <Text style={[styles.inlineError, { marginTop: tv.space.sm }]} testID="about-download-error">
              {downloadError}
            </Text>
          ) : null}

          <View style={{ flexDirection: 'row', alignItems: 'center', gap: 10, marginTop: tv.space.md }}>
            <Pressable
              onPress={() => void handleDownloadAndInstall(activeRelease)}
              disabled={downloading}
              accessibilityRole="button"
              accessibilityLabel="下载并安装新版本"
              testID="about-download-install-btn"
              style={{
                flex: 1,
                minHeight: 44,
                borderRadius: tv.radius.md,
                backgroundColor: downloading ? tv.colors.fillControl : tv.colors.brand,
                alignItems: 'center',
                justifyContent: 'center',
                paddingHorizontal: 14,
              }}
            >
              <Text
                style={{
                  color: downloading ? tv.colors.textTertiary : tv.colors.bg,
                  fontSize: tv.type.sm,
                  fontWeight: '600',
                }}
              >
                {downloading
                  ? progress?.stage === 'verifying'
                    ? '校验完整性…'
                    : `下载中 ${progressPct}%`
                  : downloadError
                    ? '重试下载并安装'
                    : '下载并安装'}
              </Text>
            </Pressable>
            {downloading && progress?.stage === 'downloading' ? (
              <Pressable
                onPress={handleCancelDownload}
                accessibilityRole="button"
                accessibilityLabel="取消下载"
                testID="about-download-cancel-btn"
                style={{
                  minHeight: 44,
                  borderRadius: tv.radius.md,
                  backgroundColor: tv.colors.fillControl,
                  alignItems: 'center',
                  justifyContent: 'center',
                  paddingHorizontal: 14,
                }}
              >
                <Text style={{ color: tv.colors.text, fontSize: tv.type.sm, fontWeight: '600' }}>取消</Text>
              </Pressable>
            ) : null}
            <Pressable
              onPress={handleOpenRelease}
              accessibilityRole="button"
              accessibilityLabel="在浏览器中打开 Release 页面"
              testID="about-open-release-btn"
              style={{
                minHeight: 44,
                borderRadius: tv.radius.md,
                backgroundColor: tv.colors.fillControl,
                alignItems: 'center',
                justifyContent: 'center',
                paddingHorizontal: 14,
              }}
            >
              <Text style={{ color: tv.colors.textSecondary, fontSize: tv.type.sm, fontWeight: '500' }}>
                浏览器打开
              </Text>
            </Pressable>
          </View>
        </HandCard>
      ) : null}

      <SectionLabel text={settingsText('about.channel')} />
      <HandCard style={styles.card} testID="about-channel-card">
        <SlideSegmented<UpdateChannelMode>
          options={CHANNEL_SEGMENT_OPTIONS}
          value={channel}
          onChange={handleChannelChange}
          accessibilityLabel="选择更新下载通道"
        />
        <Text style={styles.hint}>{selectedChannelOption.summary}</Text>
      </HandCard>

      <Text style={styles.footnote}>
        当前版本 v{appVersion} · 安装前强制校验 SHA-256 完整性
      </Text>
    </>
  );
}
