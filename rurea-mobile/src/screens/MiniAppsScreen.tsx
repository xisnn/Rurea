import React, {useCallback, useEffect, useMemo, useRef, useState} from 'react';
import {
  Image,
  Platform,
  Pressable,
  requireNativeComponent,
  ScrollView,
  StyleSheet,
  Text,
  View,
  type TextInput,
  type TextStyle,
  type ViewProps,
} from 'react-native';
import {useSafeAreaInsets} from 'react-native-safe-area-context';
import {Header} from '../components/Header';
import {MotionModal, SheetContentScrollView, SheetPanel, SheetScrim} from '../components/MotionModal';
import {MotionPressable} from '../components/MotionPressable';
import {useDialog} from '../components/RureaDialog';
import {ThemedTextInput} from '../components/ThemedTextInput';
import {setPendingMiniAppIntent, setPendingSkillDraft} from '../core/agentSkills';
import {
  MINIAPP_AI_MODE_OPTIONS,
  MINIAPP_INSPIRATIONS,
  buildMiniAppAiModePatch,
  buildMiniAppCreateDraft,
  buildMiniAppEditDraft,
  buildMiniAppNetworkTogglePatch,
  buildMiniAppPermissionPromptModel,
  chunkMiniAppPairs,
  classifyMiniAppPinOutcome,
  formatMiniAppBadge,
  formatMiniAppCapabilityBadge,
  formatMiniAppPermissionSummary,
  formatMiniAppVersion,
  formatMissingShortcutNotice,
  hasMiniAppPermissionsMenu,
  isMiniAppPublicNetworkEnabled,
  miniApps,
  type MiniAppData,
  type MiniAppPermissionDecision,
  type MiniAppPermissionGrant,
  type MiniAppPermissionRequestEvent,
  type MiniAppPermissionsInfo,
  type MiniAppSummary,
  type MiniAppVersion,
} from '../core/miniApps';
import {useMotionPreference} from '../design/motion';
import {useTheme} from '../design/theme';
import {typography} from '../design/typography';
import {useNav} from '../nav/NavHost';

const Runner = requireNativeComponent<
  ViewProps & {
    page: {
      id: string;
      dark: boolean;
      reduced: boolean;
      bg: string;
      surface: string;
      surface2?: string;
      text: string;
      textMuted?: string;
      accent: string;
      danger?: string;
    };
    permissionPromptEnabled?: boolean;
    onPermissionRequest?: (event: {nativeEvent: MiniAppPermissionRequestEvent}) => void;
  }
>('RureaMiniAppView');

const Action = React.memo(function Action({
  label,
  onPress,
  tone = 'secondary',
}: {
  label: string;
  onPress: () => void;
  tone?: 'primary' | 'secondary' | 'danger';
}) {
  const {colors} = useTheme();
  const bg = tone === 'primary' ? colors.brand : tone === 'danger' ? colors.dangerWash : colors.fillControl;
  const ink = tone === 'primary' ? colors.onBrand : tone === 'danger' ? colors.danger : colors.text;
  return (
    <MotionPressable
      accessibilityRole="button"
      accessibilityLabel={label}
      feedback="button"
      onPress={onPress}
      style={[styles.button, {backgroundColor: bg}]}
    >
      <Text style={[styles.buttonText, {color: ink}]}>{label}</Text>
    </MotionPressable>
  );
});

const MiniAppIconContent = React.memo(function MiniAppIconContent({app, textStyle}: {app: MiniAppSummary; textStyle: TextStyle}) {
  const {colors} = useTheme();
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    setFailed(false);
  }, [app.iconUri]);
  if (app.iconUri && !failed) {
    return (
      <Image
        source={{uri: app.iconUri}}
        style={styles.iconImage}
        resizeMode="cover"
        fadeDuration={0}
        onError={() => setFailed(true)}
      />
    );
  }
  return <Text style={[textStyle, {color: colors.text}]}>{app.icon}</Text>;
});

export function MiniAppCard({app, children}: React.PropsWithChildren<{app: MiniAppSummary}>) {
  const {colors} = useTheme();
  const nav = useNav();
  return (
    <View style={[styles.legacyCard, {backgroundColor: colors.surfaceElevated, borderColor: colors.border}]}>
      <View style={styles.cardHeader}>
        <View style={[styles.iconTile, {backgroundColor: colors.brandWash}]}>
          <MiniAppIconContent app={app} textStyle={styles.iconText} />
        </View>
        <View style={styles.cardCopy}>
          <Text accessibilityRole="header" style={[styles.name, {color: colors.text}]} numberOfLines={1}>
            {app.name}
          </Text>
          {app.description ? (
            <Text style={[styles.desc, {color: colors.textSecondary}]} numberOfLines={2}>
              {app.description}
            </Text>
          ) : null}
        </View>
      </View>
      <View style={styles.actions}>
        <Action
          label="打开小工具"
          tone="primary"
          onPress={() => nav.push('MiniAppRunner', {id: app.id, title: app.name})}
        />
        {children}
      </View>
    </View>
  );
}

const CapabilityPill = React.memo(function CapabilityPill({app}: {app: MiniAppSummary | MiniAppPermissionsInfo}) {
  const {colors} = useTheme();
  const cap = formatMiniAppCapabilityBadge(app);
  const bg =
    cap.tone === 'paused'
      ? colors.dangerWash
      : cap.tone === 'ai'
        ? colors.brandWash
        : cap.tone === 'network'
          ? colors.bgRaised
          : colors.fillControl;
  const ink =
    cap.tone === 'paused'
      ? colors.danger
      : cap.tone === 'ai' || cap.tone === 'network'
        ? colors.brand
        : colors.textSecondary;
  const borderColor = cap.tone === 'network' ? colors.accentDim : 'transparent';
  return (
    <View style={[styles.capPill, {backgroundColor: bg, borderColor}]}>
      <Text style={[styles.capPillText, {color: ink}]} numberOfLines={1}>
        {cap.pillText}
      </Text>
    </View>
  );
});

function MiniAppPermissionsEditor({
  info,
  busy,
  onUpdateGrant,
}: {
  info: MiniAppPermissionsInfo;
  busy: boolean;
  onUpdateGrant: (nextGrant: MiniAppPermissionGrant) => void;
}) {
  const {colors} = useTheme();
  const declared = info.declaredPermissions;
  const grant = info.permissionGrant;
  const aiDecl = declared?.ai?.enabled ? declared.ai : null;
  const domains = declared?.network?.domains ?? [];
  const networkOn = isMiniAppPublicNetworkEnabled(grant, declared);

  return (
    <View style={styles.permBody}>
      {aiDecl ? (
        <View style={styles.permSection}>
          <View style={[styles.permExplainBox, {backgroundColor: colors.brandWash, borderColor: colors.accentDim}]}>
            <View style={styles.permExplainHead}>
              <Text style={[styles.permExplainTitle, {color: colors.brand}]}>
                流云 AI 能力（联网 · 消耗模型额度）
              </Text>
              {aiDecl.vision ? (
                <View style={[styles.visionChip, {backgroundColor: colors.surfaceElevated}]}>
                  <Text style={[styles.visionChipText, {color: colors.brand}]}>含看图识别</Text>
                </View>
              ) : null}
            </View>
            <Text style={[styles.permExplainText, {color: colors.textSecondary}]}>
              将通过网络调用你当前配置的流云模型，会消耗模型额度；不会读取聊天记录或 API 密钥。
            </Text>
            {aiDecl.reason ? (
              <Text style={[styles.permReasonText, {color: colors.text}]}>声明用途：{aiDecl.reason}</Text>
            ) : null}
          </View>

          <View style={styles.permRadioList}>
            {MINIAPP_AI_MODE_OPTIONS.map(option => {
              const selected = grant?.aiMode === option.mode;
              const isPaused = option.mode === 'paused';
              const activeBorder = isPaused ? colors.danger : colors.brand;
              const activeBg = isPaused ? colors.dangerWash : colors.brandWash;
              return (
                <MotionPressable
                  key={option.mode}
                  accessibilityRole="radio"
                  accessibilityState={{selected, disabled: busy}}
                  accessibilityLabel={option.label}
                  feedback="row"
                  disabled={busy}
                  onPress={() => onUpdateGrant(buildMiniAppAiModePatch(grant, option.mode, declared))}
                  style={[
                    styles.permRadioCard,
                    {
                      backgroundColor: selected ? activeBg : colors.bgRaised,
                      borderColor: selected ? activeBorder : colors.border,
                    },
                  ]}
                >
                  <View
                    style={[
                      styles.permRadioDotOuter,
                      {borderColor: selected ? activeBorder : colors.borderStrong},
                    ]}
                  >
                    {selected ? (
                      <View style={[styles.permRadioDotInner, {backgroundColor: activeBorder}]} />
                    ) : null}
                  </View>
                  <View style={styles.permRadioCopy}>
                    <Text
                      style={[
                        styles.permRadioLabel,
                        {color: selected && isPaused ? colors.danger : colors.text},
                      ]}
                    >
                      {option.label}
                    </Text>
                    <Text style={[styles.permRadioDesc, {color: colors.textSecondary}]}>
                      {option.description}
                    </Text>
                  </View>
                </MotionPressable>
              );
            })}
          </View>
        </View>
      ) : null}

      {domains.length > 0 ? (
        <View style={styles.permSection}>
          <View style={[styles.permNetCard, {backgroundColor: colors.bgRaised, borderColor: colors.border}]}>
            <View style={styles.permNetHead}>
              <View style={styles.permNetHeadCopy}>
                <Text style={[styles.permNetTitle, {color: colors.text}]}>公开联网（不消耗模型额度）</Text>
                <Text style={[styles.permNetSub, {color: colors.textSecondary}]}>
                  仅允许以下只读公开 HTTPS 接口，可随时单独停用
                </Text>
              </View>
              <MotionPressable
                accessibilityRole="switch"
                accessibilityState={{checked: networkOn, disabled: busy}}
                accessibilityLabel={networkOn ? '关闭公开联网' : '开启公开联网'}
                feedback="button"
                disabled={busy}
                onPress={() => onUpdateGrant(buildMiniAppNetworkTogglePatch(grant, !networkOn, declared))}
                style={[
                  styles.permTogglePill,
                  {
                    backgroundColor: networkOn ? colors.brand : colors.fillControl,
                  },
                ]}
              >
                <Text style={[styles.permToggleText, {color: networkOn ? colors.onBrand : colors.textSecondary}]}>
                  {networkOn ? '已开启' : '已关闭'}
                </Text>
              </MotionPressable>
            </View>

            <View style={[styles.sheetDivider, {backgroundColor: colors.border}]} />

            <View style={styles.permDomainList}>
              {domains.map(domain => {
                const domainAllowed =
                  networkOn &&
                  (!(grant?.domainScopeRestricted || (grant?.allowedDomains?.length ?? 0) > 0) ||
                    (grant?.allowedDomains ?? []).includes(domain.host));
                const domainStatus = grant?.networkPaused
                  ? '已暂停'
                  : domainAllowed
                    ? '已允许'
                    : '待授权';
                return (
                  <View key={domain.host} style={styles.permDomainRow}>
                    <View style={styles.permDomainCopy}>
                      <Text style={[styles.permDomainHost, {color: colors.text}]} numberOfLines={1}>
                        {domain.host}
                      </Text>
                      <Text style={[styles.permDomainReason, {color: colors.textSecondary}]}>
                        {domain.reason}
                      </Text>
                    </View>
                    <View
                      style={[
                        styles.permDomainStatusPill,
                        {
                          backgroundColor: domainAllowed
                            ? colors.brandWash
                            : grant?.networkPaused
                              ? colors.dangerWash
                              : colors.fillControl,
                        },
                      ]}
                    >
                      <Text
                        style={[
                          styles.permDomainStatusText,
                          {
                            color: domainAllowed
                              ? colors.brand
                              : grant?.networkPaused
                                ? colors.danger
                                : colors.textSecondary,
                          },
                        ]}
                      >
                        {domainStatus}
                      </Text>
                    </View>
                  </View>
                );
              })}
            </View>
          </View>
        </View>
      ) : null}
    </View>
  );
}

const ShelfCard = React.memo(function ShelfCard({
  app,
  onOpen,
  onMore,
}: {
  app: MiniAppSummary;
  onOpen: (target: MiniAppSummary) => void;
  onMore: (target: MiniAppSummary) => void;
}) {
  const {colors} = useTheme();
  const badge = formatMiniAppBadge(app);
  const handleOpen = useCallback(() => onOpen(app), [app, onOpen]);
  const handleMore = useCallback(() => onMore(app), [app, onMore]);
  return (
    <View style={[styles.shelfCard, {backgroundColor: colors.surfaceElevated, borderColor: colors.border}]}>
      <MotionPressable
        accessibilityRole="button"
        accessibilityLabel={`打开小工具 ${app.name}`}
        feedback="scale"
        onPress={handleOpen}
        style={styles.shelfCardTouch}
      >
        <View style={styles.shelfTopRow}>
          <View style={[styles.shelfIconTile, {backgroundColor: colors.brandWash, borderColor: colors.border}]}>
            <MiniAppIconContent app={app} textStyle={styles.shelfIconText} />
          </View>
          <View style={styles.moreSpacer} />
        </View>
        <View style={styles.shelfBody}>
          <Text style={[styles.shelfTitle, {color: colors.text}]} numberOfLines={1}>
            {app.name}
          </Text>
          <View style={styles.shelfCapRow}>
            <CapabilityPill app={app} />
          </View>
          <Text style={[styles.shelfDesc, {color: colors.textSecondary}]} numberOfLines={2}>
            {app.description || '本地小工具'}
          </Text>
        </View>
        <View style={styles.shelfFoot}>
          <View style={[styles.badgePill, {backgroundColor: colors.fillControl}]}>
            <Text style={[styles.badgeText, {color: colors.textSecondary}]} numberOfLines={1}>
              {badge}
            </Text>
          </View>
          <Text style={[styles.shelfArrow, {color: colors.textTertiary}]}>›</Text>
        </View>
      </MotionPressable>
      <MotionPressable
        accessibilityRole="button"
        accessibilityLabel={`更多操作 ${app.name}`}
        feedback="icon"
        onPress={handleMore}
        hitSlop={4}
        style={styles.moreBtn}
      >
        <Text style={[styles.moreGlyph, {color: colors.textTertiary}]}>···</Text>
      </MotionPressable>
    </View>
  );
});

function SheetRow({
  glyph,
  label,
  hint,
  tone = 'normal',
  onPress,
}: {
  glyph: string;
  label: string;
  hint?: string;
  tone?: 'primary' | 'normal' | 'danger';
  onPress: () => void;
}) {
  const {colors} = useTheme();
  const ink = tone === 'danger' ? colors.danger : tone === 'primary' ? colors.brand : colors.text;
  const chipBg = tone === 'danger' ? colors.dangerWash : tone === 'primary' ? colors.brandWash : colors.fillControl;
  return (
    <MotionPressable
      accessibilityRole="button"
      accessibilityLabel={label}
      feedback="row"
      onPress={onPress}
      style={styles.sheetRow}
    >
      <View style={[styles.sheetRowGlyphBox, {backgroundColor: chipBg}]}>
        <Text style={[styles.sheetRowGlyph, {color: ink}]}>{glyph}</Text>
      </View>
      <View style={styles.sheetRowCopy}>
        <Text style={[styles.sheetRowLabel, {color: ink}]} numberOfLines={1}>
          {label}
        </Text>
        {hint ? (
          <Text style={[styles.sheetRowHint, {color: colors.textSecondary}]} numberOfLines={1}>
            {hint}
          </Text>
        ) : null}
      </View>
    </MotionPressable>
  );
}

export function MiniAppRunner({
  id,
  title,
  sourceSessionId,
  sourceBuddyId,
}: {
  id: string;
  title: string;
  sourceSessionId?: string;
  sourceBuddyId?: string;
}) {
  const {colors, isDark} = useTheme();
  const reduced = useMotionPreference();
  const {bottom} = useSafeAreaInsets();
  const nav = useNav();
  const dialog = useDialog();
  const [banner, setBanner] = useState<{text: string; showShortcutAction: boolean} | null>(null);
  const bannerTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const [permsInfo, setPermsInfo] = useState<MiniAppPermissionsInfo | null>(null);
  const [permSheetOpen, setPermSheetOpen] = useState(false);
  const [permBusy, setPermBusy] = useState(false);
  const [activeRequest, setActiveRequest] = useState<MiniAppPermissionRequestEvent | null>(null);
  const activeRequestRef = useRef<MiniAppPermissionRequestEvent | null>(null);
  const pendingRequestsRef = useRef<MiniAppPermissionRequestEvent[]>([]);
  const settledIdsRef = useRef<Set<string>>(new Set());

  const refreshPerms = useCallback(async () => {
    try {
      setPermsInfo(await miniApps.getPermissions(id));
    } catch {
      // Ignore transient read errors while runner opens.
    }
  }, [id]);

  useEffect(() => {
    void refreshPerms();
  }, [refreshPerms]);

  useEffect(
    () => () => {
      if (bannerTimer.current) clearTimeout(bannerTimer.current);
      const leftover: MiniAppPermissionRequestEvent[] = [];
      if (activeRequestRef.current) leftover.push(activeRequestRef.current);
      if (pendingRequestsRef.current.length) leftover.push(...pendingRequestsRef.current);
      activeRequestRef.current = null;
      pendingRequestsRef.current = [];
      for (const req of leftover) {
        if (!settledIdsRef.current.has(req.requestId)) {
          settledIdsRef.current.add(req.requestId);
          void miniApps.resolvePermissionRequest(req.requestId, {approved: false}).catch(() => {});
        }
      }
    },
    [],
  );

  const settlePermissionRequest = useCallback(
    (requestId: string, decision: MiniAppPermissionDecision) => {
      if (settledIdsRef.current.has(requestId)) return;
      settledIdsRef.current.add(requestId);
      const next = pendingRequestsRef.current.shift() ?? null;
      activeRequestRef.current = next;
      setActiveRequest(next);
      void miniApps
        .resolvePermissionRequest(requestId, decision)
        .then(res => {
          if (res.permissions) {
            setPermsInfo(res.permissions);
          } else {
            void refreshPerms();
          }
        })
        .catch(() => {
          void refreshPerms();
        });
    },
    [refreshPerms],
  );

  const handlePermissionRequest = useCallback(
    (event: {nativeEvent: MiniAppPermissionRequestEvent}) => {
      const req = event.nativeEvent;
      if (!req?.requestId || settledIdsRef.current.has(req.requestId)) return;
      if (
        activeRequestRef.current?.requestId === req.requestId ||
        pendingRequestsRef.current.some(item => item.requestId === req.requestId)
      ) {
        return;
      }
      if (!activeRequestRef.current) {
        activeRequestRef.current = req;
        setActiveRequest(req);
      } else {
        pendingRequestsRef.current.push(req);
      }
    },
    [],
  );

  const handleUpdateRunnerGrant = useCallback(
    (nextGrant: MiniAppPermissionGrant) => {
      setPermBusy(true);
      void miniApps
        .setPermissions(id, nextGrant)
        .then(updated => setPermsInfo(updated))
        .catch(e => dialog('权限管理', String(e)))
        .finally(() => setPermBusy(false));
    },
    [id, dialog],
  );

  const activePromptModel = useMemo(
    () =>
      activeRequest
        ? buildMiniAppPermissionPromptModel(
            activeRequest,
            title,
            permsInfo?.permissionGrant,
            permsInfo?.declaredPermissions,
          )
        : null,
    [activeRequest, title, permsInfo],
  );

  const flashBanner = useCallback((text: string, showShortcutAction = false) => {
    setBanner({text, showShortcutAction});
    if (bannerTimer.current) clearTimeout(bannerTimer.current);
    bannerTimer.current = setTimeout(() => setBanner(null), showShortcutAction ? 6500 : 3200);
  }, []);

  const openShortcutSettings = useCallback(() => {
    void miniApps.openShortcutSettings().catch(e => dialog('开启权限', String(e)));
  }, [dialog]);

  const handleEdit = useCallback(() => {
    void (async () => {
      let resolvedSessionId = sourceSessionId ?? null;
      let resolvedBuddyId = sourceBuddyId ?? null;
      if (!resolvedSessionId) {
        try {
          const matched = (await miniApps.list()).find(item => item.id === id);
          if (matched) {
            resolvedSessionId = matched.sourceSessionId ?? null;
            resolvedBuddyId = matched.sourceBuddyId ?? resolvedBuddyId;
          }
        } catch {
          // Best-effort lookup; falls back to creating a dedicated edit session.
        }
      }
      setPendingMiniAppIntent({
        draft: buildMiniAppEditDraft({id, name: title}),
        mode: 'edit',
        miniAppId: id,
        miniAppName: title,
        sourceSessionId: resolvedSessionId,
        sourceBuddyId: resolvedBuddyId,
      });
      nav.popToRoot();
    })();
  }, [id, title, sourceSessionId, sourceBuddyId, nav]);

  const handlePin = useCallback(() => {
    void miniApps
      .pin(id)
      .then(res => {
        const outcome = classifyMiniAppPinOutcome(res);
        if (outcome.kind === 'permission_denied' || outcome.kind === 'rejected') {
          dialog(outcome.title, outcome.message, [
            {text: '取消', style: 'cancel'},
            {text: '去开启权限', onPress: openShortcutSettings},
          ]);
        } else if (outcome.kind === 'unsupported') {
          dialog(outcome.title, outcome.message);
        } else {
          flashBanner(outcome.message, outcome.showSettingsAction);
        }
      })
      .catch(e => dialog('放到桌面', String(e)));
  }, [id, dialog, flashBanner, openShortcutSettings]);

  const page = useMemo(
    () => ({
      id,
      dark: isDark,
      reduced,
      bg: colors.bg,
      surface: colors.surfaceElevated,
      surface2: colors.bgCard,
      text: colors.text,
      textMuted: colors.textSecondary,
      accent: colors.brand,
      danger: colors.danger,
    }),
    [id, isDark, reduced, colors],
  );

  return (
    <View style={{flex: 1, backgroundColor: colors.bg, paddingBottom: bottom}}>
      <Header
        title={title}
        right={
          <View style={styles.runnerRight}>
            {permsInfo && permsInfo.capabilityTier !== 'offline' ? (
              <MotionPressable
                accessibilityRole="button"
                accessibilityLabel="权限管理"
                feedback="button"
                onPress={() => {
                  void refreshPerms();
                  setPermSheetOpen(true);
                }}
                style={[
                  styles.runnerPill,
                  {
                    backgroundColor:
                      formatMiniAppCapabilityBadge(permsInfo).tone === 'paused'
                        ? colors.dangerWash
                        : colors.fillControl,
                  },
                ]}
              >
                <Text
                  style={[
                    styles.runnerPillText,
                    {
                      color:
                        formatMiniAppCapabilityBadge(permsInfo).tone === 'paused'
                          ? colors.danger
                          : colors.text,
                    },
                  ]}
                  numberOfLines={1}
                >
                  权限
                </Text>
              </MotionPressable>
            ) : null}
            <MotionPressable
              accessibilityRole="button"
              accessibilityLabel="继续改"
              feedback="button"
              onPress={handleEdit}
              style={[styles.runnerPill, {backgroundColor: colors.brandWash}]}
            >
              <Text style={[styles.runnerPillText, {color: colors.brand}]} numberOfLines={1}>
                继续改
              </Text>
            </MotionPressable>
            <MotionPressable
              accessibilityRole="button"
              accessibilityLabel="放到桌面"
              feedback="button"
              onPress={handlePin}
              style={[styles.runnerPill, {backgroundColor: colors.fillControl}]}
            >
              <Text style={[styles.runnerPillText, {color: colors.text}]} numberOfLines={1}>
                放桌面
              </Text>
            </MotionPressable>
          </View>
        }
      />
      {banner ? (
        <View style={[styles.runnerBanner, {backgroundColor: colors.brandWash, borderColor: colors.border}]}>
          <Text accessibilityLiveRegion="polite" style={[styles.runnerBannerText, {color: colors.brand}]}>
            {banner.text}
          </Text>
          {banner.showShortcutAction ? (
            <MotionPressable
              accessibilityRole="button"
              accessibilityLabel="没看到弹窗？去开权限"
              feedback="button"
              onPress={openShortcutSettings}
              style={[styles.shortcutPermPill, {backgroundColor: colors.surfaceElevated, borderColor: colors.accentDim}]}
            >
              <Text style={[styles.shortcutPermText, {color: colors.brand}]}>没看到弹窗？去开权限</Text>
            </MotionPressable>
          ) : null}
        </View>
      ) : null}
      <Runner
        page={page}
        permissionPromptEnabled
        onPermissionRequest={handlePermissionRequest}
        style={{flex: 1}}
      />

      {/* 运行页顶栏权限设置抽屉（仅非纯离线小工具） */}
      <MotionModal
        visible={permSheetOpen && permsInfo !== null && permsInfo.capabilityTier !== 'offline'}
        transparent
        sheet
        statusBarTranslucent
        onRequestClose={() => setPermSheetOpen(false)}
      >
        <View style={styles.sheetRoot}>
          <SheetScrim color={colors.scrim} />
          <Pressable
            accessibilityRole="button"
            accessibilityLabel="关闭权限设置"
            onPress={() => setPermSheetOpen(false)}
            style={StyleSheet.absoluteFill}
          />
          {permsInfo ? (
            <SheetPanel
              style={[
                styles.sheetPanel,
                {
                  backgroundColor: colors.surfaceElevated,
                  borderColor: colors.border,
                  paddingBottom: bottom + 18,
                },
              ]}
            >
              <View style={styles.sheetHandleWrap}>
                <View style={[styles.sheetHandle, {backgroundColor: colors.borderStrong}]} />
              </View>
              <View style={styles.sheetHeader}>
                <View style={styles.sheetHeaderCopy}>
                  <Text style={[styles.sheetTitle, {color: colors.text}]} numberOfLines={1}>
                    {title} · 权限管理
                  </Text>
                  <View style={styles.runnerPermHeaderRow}>
                    <CapabilityPill app={permsInfo} />
                  </View>
                </View>
                <MotionPressable
                  accessibilityRole="button"
                  accessibilityLabel="关闭"
                  feedback="icon"
                  onPress={() => setPermSheetOpen(false)}
                  style={[styles.sheetCloseBtn, {backgroundColor: colors.fillControl}]}
                >
                  <Text style={[styles.sheetCloseGlyph, {color: colors.textSecondary}]}>✕</Text>
                </MotionPressable>
              </View>
              <SheetContentScrollView style={styles.permScroll} contentContainerStyle={styles.permScrollContent}>
                <MiniAppPermissionsEditor
                  info={permsInfo}
                  busy={permBusy}
                  onUpdateGrant={handleUpdateRunnerGrant}
                />
              </SheetContentScrollView>
            </SheetPanel>
          ) : null}
        </View>
      </MotionModal>

      {/* 运行页实时人话授权弹窗 */}
      <MotionModal
        visible={activeRequest !== null && activePromptModel !== null}
        transparent
        sheet
        statusBarTranslucent
        onRequestClose={() => {
          if (activeRequest) {
            settlePermissionRequest(activeRequest.requestId, {approved: false});
          }
        }}
      >
        <View style={styles.sheetRoot}>
          <SheetScrim color={colors.scrim} />
          <Pressable
            accessibilityRole="button"
            accessibilityLabel="拒绝并关闭授权弹窗"
            onPress={() => {
              if (activeRequest) {
                settlePermissionRequest(activeRequest.requestId, {approved: false});
              }
            }}
            style={StyleSheet.absoluteFill}
          />
          {activeRequest && activePromptModel ? (
            <SheetPanel
              style={[
                styles.sheetPanel,
                {
                  backgroundColor: colors.surfaceElevated,
                  borderColor: colors.border,
                  paddingBottom: bottom + 20,
                },
              ]}
            >
              <View style={styles.sheetHandleWrap}>
                <View style={[styles.sheetHandle, {backgroundColor: colors.borderStrong}]} />
              </View>
              <View style={styles.promptBody}>
                <View style={styles.promptBadgeRow}>
                  <View style={[styles.capPill, {backgroundColor: colors.brandWash}]}>
                    <Text style={[styles.capPillText, {color: colors.brand}]}>
                      {activePromptModel.badgeLabel}
                    </Text>
                  </View>
                  {activePromptModel.visionNotice ? (
                    <View style={[styles.visionChip, {backgroundColor: colors.fillControl}]}>
                      <Text style={[styles.visionChipText, {color: colors.text}]}>含照片识图</Text>
                    </View>
                  ) : null}
                </View>

                <Text style={[styles.promptTitle, {color: colors.text}]}>{activePromptModel.title}</Text>

                <View style={[styles.promptInfoCard, {backgroundColor: colors.bgRaised, borderColor: colors.border}]}>
                  <Text style={[styles.promptInfoLabel, {color: colors.textSecondary}]}>使用目的</Text>
                  <Text style={[styles.promptInfoValue, {color: colors.text}]}>{activePromptModel.purpose}</Text>
                  {activePromptModel.host ? (
                    <Text style={[styles.promptHostText, {color: colors.brand}]}>
                      只读公开域名：{activePromptModel.host}
                    </Text>
                  ) : null}
                  {activePromptModel.visionNotice ? (
                    <Text style={[styles.promptVisionText, {color: colors.brand}]}>
                      {activePromptModel.visionNotice}
                    </Text>
                  ) : null}
                </View>

                <Text style={[styles.promptTransparency, {color: colors.textSecondary}]}>
                  {activePromptModel.transparencyNotice}
                </Text>

                <View style={styles.promptActions}>
                  {activePromptModel.actions.map(act => {
                    const bg =
                      act.tone === 'primary'
                        ? colors.brand
                        : act.tone === 'danger'
                          ? colors.dangerWash
                          : colors.fillControl;
                    const ink =
                      act.tone === 'primary'
                        ? colors.onBrand
                        : act.tone === 'danger'
                          ? colors.danger
                          : colors.text;
                    return (
                      <MotionPressable
                        key={act.id}
                        accessibilityRole="button"
                        accessibilityLabel={act.label}
                        feedback="button"
                        onPress={() => settlePermissionRequest(activeRequest.requestId, act.decision)}
                        style={[styles.promptActionBtn, {backgroundColor: bg}]}
                      >
                        <Text style={[styles.promptActionText, {color: ink}]}>{act.label}</Text>
                      </MotionPressable>
                    );
                  })}
                </View>
              </View>
            </SheetPanel>
          ) : null}
        </View>
      </MotionModal>
    </View>
  );
}

export function MiniAppsScreen({
  active,
  missingShortcutId,
}: {
  active: boolean;
  missingShortcutId?: string;
}) {
  const {colors} = useTheme();
  const {bottom} = useSafeAreaInsets();
  const nav = useNav();
  const dialog = useDialog();
  const inputRef = useRef<TextInput | null>(null);
  const [apps, setApps] = useState<MiniAppSummary[]>([]);
  const [idea, setIdea] = useState('');
  const [notice, setNotice] = useState(() => formatMissingShortcutNotice(missingShortcutId));
  const [noticeShortcutAction, setNoticeShortcutAction] = useState(false);
  const [menuApp, setMenuApp] = useState<MiniAppSummary | null>(null);
  const [sheetMode, setSheetMode] = useState<'actions' | 'data' | 'permissions' | 'versions'>('actions');
  const [versions, setVersions] = useState<MiniAppVersion[]>([]);
  const [currentData, setCurrentData] = useState<MiniAppData | null>(null);
  const [currentPerms, setCurrentPerms] = useState<MiniAppPermissionsInfo | null>(null);
  const [permBusy, setPermBusy] = useState(false);

  const refresh = useCallback(async () => {
    setApps(await miniApps.list());
  }, []);

  useEffect(() => {
    if (missingShortcutId) {
      setNotice(formatMissingShortcutNotice(missingShortcutId));
    }
  }, [missingShortcutId]);

  useEffect(() => {
    if (active) {
      void refresh().catch(e => setNotice(String(e)));
    }
  }, [active, refresh]);

  const run = useCallback(
    (task: () => Promise<void>) => {
      setNotice('');
      setNoticeShortcutAction(false);
      void task().catch(e => dialog('小工具', String(e)));
    },
    [dialog],
  );

  const closeSheet = useCallback(() => {
    setMenuApp(null);
    setSheetMode('actions');
    setCurrentData(null);
    setCurrentPerms(null);
  }, []);

  const openMenu = useCallback((app: MiniAppSummary) => {
    setMenuApp(app);
    setSheetMode('actions');
    setCurrentData(null);
    setCurrentPerms(null);
  }, []);

  const openRunner = useCallback(
    (app: MiniAppSummary) => {
      closeSheet();
      nav.push('MiniAppRunner', {
        id: app.id,
        title: app.name,
        ...(app.sourceSessionId ? {sourceSessionId: app.sourceSessionId} : {}),
        ...(app.sourceBuddyId ? {sourceBuddyId: app.sourceBuddyId} : {}),
      });
    },
    [closeSheet, nav],
  );

  const sendCreatePrompt = useCallback(
    (promptIdea: string) => {
      const draft = buildMiniAppCreateDraft(promptIdea);
      if (!draft) {
        inputRef.current?.focus();
        setNoticeShortcutAction(false);
        setNotice('先输入一句想法，或点下方灵感胶囊');
        return;
      }
      setIdea('');
      setPendingSkillDraft(draft);
      nav.popToRoot();
    },
    [nav],
  );

  const editApp = useCallback(
    (app: MiniAppSummary) => {
      closeSheet();
      setPendingMiniAppIntent({
        draft: buildMiniAppEditDraft(app),
        mode: 'edit',
        miniAppId: app.id,
        miniAppName: app.name,
        sourceSessionId: app.sourceSessionId ?? null,
        sourceBuddyId: app.sourceBuddyId ?? null,
      });
      nav.popToRoot();
    },
    [closeSheet, nav],
  );

  const openShortcutSettings = useCallback(() => {
    void miniApps.openShortcutSettings().catch(e => dialog('开启权限', String(e)));
  }, [dialog]);

  const pinApp = useCallback(
    (app: MiniAppSummary) => {
      closeSheet();
      run(async () => {
        const res = await miniApps.pin(app.id);
        const outcome = classifyMiniAppPinOutcome(res);
        if (outcome.kind === 'permission_denied' || outcome.kind === 'rejected') {
          dialog(outcome.title, outcome.message, [
            {text: '取消', style: 'cancel'},
            {text: '去开启权限', onPress: openShortcutSettings},
          ]);
        } else if (outcome.kind === 'unsupported') {
          dialog(outcome.title, outcome.message);
        } else {
          setNotice(outcome.message);
          setNoticeShortcutAction(outcome.showSettingsAction);
        }
      });
    },
    [closeSheet, dialog, openShortcutSettings, run],
  );

  const openDataView = useCallback(
    (app: MiniAppSummary) => {
      run(async () => {
        const data = await miniApps.data(app.id);
        setCurrentData(data);
        setSheetMode('data');
      });
    },
    [run],
  );

  const openVersionsView = useCallback(
    (app: MiniAppSummary) => {
      run(async () => {
        setVersions(await miniApps.versions(app.id));
        setSheetMode('versions');
      });
    },
    [run],
  );

  const restoreVersion = useCallback(
    (app: MiniAppSummary, item: MiniAppVersion) => {
      closeSheet();
      dialog(
        `恢复到第 ${item.version} 版？`,
        `「${app.name}」的界面和功能会换回这一版，已有数据不变。现在这一版也会留在历史版本里。`,
        [
          {text: '取消', style: 'cancel'},
          {
            text: '恢复',
            onPress: () =>
              run(async () => {
                await miniApps.restoreVersion(app.id, item.version);
                await refresh();
                setNotice(`已恢复到第 ${item.version} 版`);
              }),
          },
        ],
      );
    },
    [closeSheet, dialog, refresh, run],
  );

  const openPermissionsView = useCallback(
    (app: MiniAppSummary) => {
      run(async () => {
        const info = await miniApps.getPermissions(app.id);
        setCurrentPerms(info);
        setSheetMode('permissions');
      });
    },
    [run],
  );

  const updateMenuAppGrant = useCallback(
    (app: MiniAppSummary, nextGrant: MiniAppPermissionGrant) => {
      setPermBusy(true);
      void miniApps
        .setPermissions(app.id, nextGrant)
        .then(async updated => {
          setCurrentPerms(updated);
          setMenuApp(prev =>
            prev && prev.id === app.id
              ? {
                  ...prev,
                  capabilityTier: updated.capabilityTier,
                  declaredPermissions: updated.declaredPermissions,
                  permissionGrant: updated.permissionGrant,
                }
              : prev,
          );
          await refresh();
        })
        .catch(e => dialog('权限管理', String(e)))
        .finally(() => setPermBusy(false));
    },
    [dialog, refresh],
  );

  const exportApp = useCallback(
    (app: MiniAppSummary) => {
      closeSheet();
      run(async () => {
        if (await miniApps.transfer(app.id)) setNotice('已导出定义包');
      });
    },
    [closeSheet, run],
  );

  const change = useCallback(
    (app: MiniAppSummary, op: 'clear' | 'delete') => {
      const clear = op === 'clear';
      closeSheet();
      dialog(
        clear ? '清空本地数据？' : '删除小工具？',
        clear ? `将清空「${app.name}」的键值与全部记录。` : `将删除「${app.name}」和它的全部记录。`,
        [
          {text: '取消', style: 'cancel'},
          {
            text: clear ? '清空' : '删除',
            style: 'destructive',
            onPress: () =>
              run(async () => {
                await miniApps.change(op, app.id);
                await refresh();
                setNotice(clear ? '已清空数据' : '已删除小工具');
              }),
          },
        ],
      );
    },
    [closeSheet, dialog, refresh, run],
  );

  const importPack = useCallback(
    () =>
      run(async () => {
        if (await miniApps.transfer(null)) {
          await refresh();
          setNotice('已导入小工具');
        }
      }),
    [refresh, run],
  );

  const appRows = useMemo(() => chunkMiniAppPairs(apps), [apps]);
  const inspirationRows = useMemo(() => chunkMiniAppPairs(MINIAPP_INSPIRATIONS), []);

  return (
    <View style={{flex: 1, backgroundColor: colors.bg}}>
      <Header
        title="小工具"
        right={
          <MotionPressable
            accessibilityRole="button"
            accessibilityLabel="导入定义包"
            feedback="button"
            onPress={importPack}
            style={[styles.headerPill, {backgroundColor: colors.brandWash}]}
          >
            <Text style={[styles.headerPillText, {color: colors.brand}]}>＋ 导入</Text>
          </MotionPressable>
        }
      />

      <ScrollView
        keyboardShouldPersistTaps="handled"
        removeClippedSubviews={Platform.OS === 'android'}
        contentContainerStyle={[styles.list, {paddingBottom: bottom + 28}]}
      >
        {notice ? (
          <View style={[styles.noticePill, {backgroundColor: colors.brandWash, borderColor: colors.accentDim}]}>
            <Text accessibilityLiveRegion="polite" style={[styles.noticeText, {color: colors.brand}]}>
              {notice}
            </Text>
            {noticeShortcutAction ? (
              <MotionPressable
                accessibilityRole="button"
                accessibilityLabel="没看到弹窗？去开权限"
                feedback="button"
                onPress={openShortcutSettings}
                style={[styles.shortcutPermPill, {backgroundColor: colors.surfaceElevated, borderColor: colors.accentDim}]}
              >
                <Text style={[styles.shortcutPermText, {color: colors.brand}]}>没看到弹窗？去开权限</Text>
              </MotionPressable>
            ) : null}
          </View>
        ) : null}

        {/* 顶部一句话快捷创作台 + 4 个高频灵感胶囊 */}
        <View style={[styles.studioCard, {backgroundColor: colors.surfaceElevated, borderColor: colors.border}]}>
          <View style={styles.studioHead}>
            <Text style={[styles.studioTitle, {color: colors.text}]}>一句话造个小工具</Text>
            <View style={[styles.studioTag, {backgroundColor: colors.brandWash}]}>
              <Text style={[styles.studioTagText, {color: colors.brand}]}>本地优先 · 权限可控</Text>
            </View>
          </View>

          <View style={styles.studioInputRow}>
            <ThemedTextInput
              ref={inputRef}
              value={idea}
              onChangeText={setIdea}
              placeholder="比如：每日喝水打卡、极简记账…"
              placeholderTextColor={colors.textTertiary}
              returnKeyType="go"
              onSubmitEditing={() => sendCreatePrompt(idea)}
              accessibilityLabel="输入想做的小工具想法"
              style={[
                styles.studioInput,
                {
                  backgroundColor: colors.bgRaised,
                  borderColor: colors.border,
                  color: colors.text,
                },
              ]}
            />
            <MotionPressable
              accessibilityRole="button"
              accessibilityLabel="去生成小工具"
              feedback="button"
              onPress={() => sendCreatePrompt(idea)}
              style={[styles.studioGoBtn, {backgroundColor: colors.brand}]}
            >
              <Text style={[styles.studioGoText, {color: colors.onBrand}]}>去生成</Text>
            </MotionPressable>
          </View>

          <View style={styles.inspirationGrid}>
            {inspirationRows.map(([left, right]) => (
              <View key={left.id} style={styles.inspirationRow}>
                {[left, right].map((item, idx) =>
                  item ? (
                    <MotionPressable
                      key={item.id}
                      accessibilityRole="button"
                      accessibilityLabel={`灵感：${item.label}`}
                      feedback="button"
                      onPress={() => sendCreatePrompt(item.idea)}
                      style={[
                        styles.inspirationChip,
                        {backgroundColor: colors.bgRaised, borderColor: colors.border},
                      ]}
                    >
                      <Text style={styles.inspirationIcon}>{item.icon}</Text>
                      <Text style={[styles.inspirationLabel, {color: colors.text}]} numberOfLines={1}>
                        {item.label}
                      </Text>
                    </MotionPressable>
                  ) : (
                    <View key={`spacer-${idx}`} style={{flex: 1}} />
                  ),
                )}
              </View>
            ))}
          </View>
        </View>

        {/* 温暖克制的空态 or 2 列私人 App 货架 */}
        {!apps.length ? (
          <View style={[styles.emptyCard, {backgroundColor: colors.surfaceElevated, borderColor: colors.border}]}>
            <View style={[styles.emptyIcon, {backgroundColor: colors.brandWash}]}>
              <Text style={[styles.emptyGlyph, {color: colors.brand}]}>✦</Text>
            </View>
            <Text style={[styles.emptyTitle, {color: colors.text}]}>还没有我的小工具</Text>
            <Text style={[styles.emptyBody, {color: colors.textSecondary}]}>
              点上方灵感胶囊或输入一句话，流云即刻为你打造专属小应用；也可导入已有定义包。
            </Text>
            <View style={{alignSelf: 'center'}}>
              <Action label="导入定义包" tone="secondary" onPress={importPack} />
            </View>
          </View>
        ) : (
          <View style={styles.shelfSection}>
            <View style={styles.shelfSectionHead}>
              <Text style={[styles.shelfSectionTitle, {color: colors.textSecondary}]}>我的私人 App</Text>
              <Text style={[styles.shelfSectionCount, {color: colors.textTertiary}]}>
                {apps.length} 个本地应用
              </Text>
            </View>
            <View style={styles.shelfGrid}>
              {appRows.map(([left, right]) => (
                <View key={left.id} style={styles.shelfRow}>
                  <ShelfCard
                    app={left}
                    onOpen={openRunner}
                    onMore={openMenu}
                  />
                  {right ? (
                    <ShelfCard
                      app={right}
                      onOpen={openRunner}
                      onMore={openMenu}
                    />
                  ) : (
                    <View style={{flex: 1}} />
                  )}
                </View>
              ))}
            </View>
          </View>
        )}
      </ScrollView>

      {/* ··· 操作菜单与本地数据查看抽屉 */}
      <MotionModal
        visible={menuApp !== null}
        transparent
        sheet
        statusBarTranslucent
        onRequestClose={closeSheet}
      >
        <View style={styles.sheetRoot}>
          <SheetScrim color={colors.scrim} />
          <Pressable
            accessibilityRole="button"
            accessibilityLabel="关闭面板"
            onPress={closeSheet}
            style={StyleSheet.absoluteFill}
          />
          {menuApp ? (
            <SheetPanel
              style={[
                styles.sheetPanel,
                {
                  backgroundColor: colors.surfaceElevated,
                  borderColor: colors.border,
                  paddingBottom: bottom + 18,
                },
              ]}
            >
              <View style={styles.sheetHandleWrap}>
                <View style={[styles.sheetHandle, {backgroundColor: colors.borderStrong}]} />
              </View>

              <View style={styles.sheetHeader}>
                <View style={[styles.sheetIconTile, {backgroundColor: colors.brandWash}]}>
                  <MiniAppIconContent app={menuApp} textStyle={styles.iconText} />
                </View>
                <View style={styles.sheetHeaderCopy}>
                  <Text style={[styles.sheetTitle, {color: colors.text}]} numberOfLines={1}>
                    {menuApp.name}
                  </Text>
                  <Text style={[styles.sheetSub, {color: colors.textSecondary}]} numberOfLines={1}>
                    {menuApp.description || `v${menuApp.version} · 纯离线小工具`}
                  </Text>
                </View>
                <MotionPressable
                  accessibilityRole="button"
                  accessibilityLabel="关闭"
                  feedback="icon"
                  onPress={closeSheet}
                  style={[styles.sheetCloseBtn, {backgroundColor: colors.fillControl}]}
                >
                  <Text style={[styles.sheetCloseGlyph, {color: colors.textSecondary}]}>✕</Text>
                </MotionPressable>
              </View>

              {sheetMode === 'actions' ? (
                <View style={styles.sheetList}>
                  <SheetRow
                    glyph="▶"
                    label="打开小工具"
                    hint={hasMiniAppPermissionsMenu(menuApp) ? '全屏打开小工具' : '全屏离线运行'}
                    tone="primary"
                    onPress={() => openRunner(menuApp)}
                  />
                  <SheetRow
                    glyph="⊞"
                    label="放到桌面"
                    hint="添加快捷方式到手机主屏"
                    onPress={() => pinApp(menuApp)}
                  />
                  <SheetRow
                    glyph="✎"
                    label="继续改"
                    hint="回对话说要改哪里，其余和数据不变"
                    onPress={() => editApp(menuApp)}
                  />
                  {menuApp.olderVersions ? (
                    <SheetRow
                      glyph="↺"
                      label="历史版本"
                      hint={`改坏了可以恢复，共 ${menuApp.olderVersions} 个旧版本`}
                      onPress={() => openVersionsView(menuApp)}
                    />
                  ) : null}
                  {hasMiniAppPermissionsMenu(menuApp) ? (
                    <SheetRow
                      glyph="⚙"
                      label="权限管理"
                      hint={formatMiniAppPermissionSummary(menuApp)}
                      onPress={() => openPermissionsView(menuApp)}
                    />
                  ) : null}
                  <SheetRow
                    glyph="▤"
                    label="查看数据"
                    hint={formatMiniAppBadge(menuApp)}
                    onPress={() => openDataView(menuApp)}
                  />
                  <SheetRow
                    glyph="↗"
                    label="导出定义包"
                    hint="导出 .rurea-mini.json（不含隐私数据与本机授权）"
                    onPress={() => exportApp(menuApp)}
                  />
                  <View style={[styles.sheetDivider, {backgroundColor: colors.border}]} />
                  <SheetRow
                    glyph="⌫"
                    label="清空数据"
                    hint="仅清空键值与记录，保留小工具"
                    tone="danger"
                    onPress={() => change(menuApp, 'clear')}
                  />
                  <SheetRow
                    glyph="✕"
                    label="删除小工具"
                    hint="删除小工具与它的全部本地记录"
                    tone="danger"
                    onPress={() => change(menuApp, 'delete')}
                  />
                </View>
              ) : sheetMode === 'versions' ? (
                <View style={styles.dataSheetBody}>
                  <View style={styles.dataSheetBar}>
                    <MotionPressable
                      accessibilityRole="button"
                      accessibilityLabel="返回操作菜单"
                      feedback="button"
                      onPress={() => setSheetMode('actions')}
                      style={[styles.dataBackBtn, {backgroundColor: colors.fillControl}]}
                    >
                      <Text style={[styles.dataBackText, {color: colors.text}]}>‹ 返回</Text>
                    </MotionPressable>
                    <View style={[styles.dataCountPill, {backgroundColor: colors.brandWash}]}>
                      <Text style={[styles.dataCountText, {color: colors.brand}]}>现在是第 {menuApp.version} 版</Text>
                    </View>
                  </View>
                  <SheetContentScrollView style={styles.dataScroll} contentContainerStyle={styles.dataScrollContent}>
                    {versions.map(item => {
                      const row = formatMiniAppVersion(item);
                      return (
                        <View
                          key={item.version}
                          style={[
                            styles.dataItem,
                            styles.versionItem,
                            {backgroundColor: colors.bgRaised, borderColor: colors.border},
                          ]}
                        >
                          <View style={styles.sheetRowCopy}>
                            <Text style={[styles.versionTitle, {color: colors.text}]}>{row.title}</Text>
                            <Text style={[styles.sheetRowHint, {color: colors.textSecondary}]} numberOfLines={2}>
                              {row.detail}
                            </Text>
                          </View>
                          <MotionPressable
                            accessibilityRole="button"
                            accessibilityLabel={`恢复到第 ${item.version} 版`}
                            feedback="button"
                            onPress={() => restoreVersion(menuApp, item)}
                            style={[styles.dataBackBtn, {backgroundColor: colors.brandWash}]}
                          >
                            <Text style={[styles.dataBackText, {color: colors.brand}]}>恢复</Text>
                          </MotionPressable>
                        </View>
                      );
                    })}
                    {versions.length === 0 ? (
                      <Text style={[styles.dataEmpty, {color: colors.textTertiary}]}>没有可以恢复的旧版本</Text>
                    ) : null}
                  </SheetContentScrollView>
                </View>
              ) : sheetMode === 'permissions' ? (
                <View style={styles.dataSheetBody}>
                  <View style={styles.dataSheetBar}>
                    <MotionPressable
                      accessibilityRole="button"
                      accessibilityLabel="返回操作菜单"
                      feedback="button"
                      onPress={() => setSheetMode('actions')}
                      style={[styles.dataBackBtn, {backgroundColor: colors.fillControl}]}
                    >
                      <Text style={[styles.dataBackText, {color: colors.text}]}>‹ 返回</Text>
                    </MotionPressable>
                    {currentPerms ? <CapabilityPill app={currentPerms} /> : null}
                  </View>
                  <SheetContentScrollView style={styles.permScroll} contentContainerStyle={styles.permScrollContent}>
                    {currentPerms ? (
                      <MiniAppPermissionsEditor
                        info={currentPerms}
                        busy={permBusy}
                        onUpdateGrant={nextGrant => updateMenuAppGrant(menuApp, nextGrant)}
                      />
                    ) : null}
                  </SheetContentScrollView>
                </View>
              ) : (
                <View style={styles.dataSheetBody}>
                  <View style={styles.dataSheetBar}>
                    <MotionPressable
                      accessibilityRole="button"
                      accessibilityLabel="返回操作菜单"
                      feedback="button"
                      onPress={() => setSheetMode('actions')}
                      style={[styles.dataBackBtn, {backgroundColor: colors.fillControl}]}
                    >
                      <Text style={[styles.dataBackText, {color: colors.text}]}>‹ 返回</Text>
                    </MotionPressable>
                    {currentData ? (
                      <View style={[styles.dataCountPill, {backgroundColor: colors.brandWash}]}>
                        <Text style={[styles.dataCountText, {color: colors.brand}]}>
                          键值 {Object.keys(currentData.kv).length} · 记录 {currentData.records.length}
                        </Text>
                      </View>
                    ) : null}
                  </View>

                  <SheetContentScrollView style={styles.dataScroll} contentContainerStyle={styles.dataScrollContent}>
                    {currentData ? (
                      <>
                        {Object.entries(currentData.kv).map(([k, v]) => (
                          <View
                            key={k}
                            style={[styles.dataItem, {backgroundColor: colors.bgRaised, borderColor: colors.border}]}
                          >
                            <Text style={[styles.dataKey, {color: colors.brand}]}>{k}</Text>
                            <Text selectable style={[styles.dataRow, {color: colors.textSecondary}]}>
                              {JSON.stringify(v)}
                            </Text>
                          </View>
                        ))}
                        {currentData.records
                          .slice()
                          .reverse()
                          .map(r => (
                            <View
                              key={r.id}
                              style={[styles.dataItem, {backgroundColor: colors.bgRaised, borderColor: colors.border}]}
                            >
                              <Text style={[styles.dataTime, {color: colors.textTertiary}]}>
                                {new Date(r.at).toLocaleString()}
                              </Text>
                              <Text selectable style={[styles.dataRow, {color: colors.text}]}>
                                {JSON.stringify(r.value)}
                              </Text>
                            </View>
                          ))}
                        {!Object.keys(currentData.kv).length && !currentData.records.length ? (
                          <Text style={[styles.dataEmpty, {color: colors.textTertiary}]}>
                            尚无已保存键值或记录
                          </Text>
                        ) : null}
                      </>
                    ) : null}
                  </SheetContentScrollView>
                </View>
              )}
            </SheetPanel>
          ) : null}
        </View>
      </MotionModal>
    </View>
  );
}

const styles = StyleSheet.create({
  list: {padding: 18, gap: 16},
  headerPill: {
    minHeight: 44,
    minWidth: 44,
    paddingHorizontal: 14,
    borderRadius: 999,
    alignItems: 'center',
    justifyContent: 'center',
  },
  headerPillText: {fontSize: 13, fontWeight: '600'},
  noticePill: {
    paddingHorizontal: 14,
    paddingVertical: 10,
    borderRadius: 14,
    borderWidth: StyleSheet.hairlineWidth,
  },
  noticeText: {fontSize: 13, fontWeight: '600', lineHeight: 19},

  // Top quick creator studio
  studioCard: {
    borderRadius: 22,
    borderWidth: StyleSheet.hairlineWidth,
    padding: 16,
    gap: 12,
  },
  studioHead: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 8,
  },
  studioTitle: {fontSize: 16, fontWeight: '700'},
  studioTag: {paddingHorizontal: 9, paddingVertical: 4, borderRadius: 999},
  studioTagText: {fontSize: 11, fontWeight: '600'},
  studioInputRow: {flexDirection: 'row', alignItems: 'center', gap: 8},
  studioInput: {
    flex: 1,
    minHeight: 44,
    paddingHorizontal: 13,
    paddingVertical: 10,
    borderRadius: 14,
    borderWidth: StyleSheet.hairlineWidth,
    fontSize: 14,
  },
  studioGoBtn: {
    minHeight: 44,
    minWidth: 68,
    paddingHorizontal: 14,
    borderRadius: 14,
    alignItems: 'center',
    justifyContent: 'center',
  },
  studioGoText: {fontSize: 14, fontWeight: '600'},
  inspirationGrid: {gap: 8},
  inspirationRow: {flexDirection: 'row', gap: 8},
  inspirationChip: {
    flex: 1,
    minHeight: 44,
    borderRadius: 14,
    borderWidth: StyleSheet.hairlineWidth,
    paddingHorizontal: 12,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 7,
  },
  inspirationIcon: {fontSize: 16},
  inspirationLabel: {flex: 1, fontSize: 13, fontWeight: '600'},

  // Empty state
  emptyCard: {
    alignItems: 'center',
    paddingHorizontal: 22,
    paddingVertical: 26,
    borderRadius: 20,
    borderWidth: StyleSheet.hairlineWidth,
    gap: 10,
  },
  emptyIcon: {
    width: 52,
    height: 52,
    borderRadius: 16,
    alignItems: 'center',
    justifyContent: 'center',
    marginBottom: 2,
  },
  emptyGlyph: {fontSize: 22},
  emptyTitle: typography.heading,
  emptyBody: {fontSize: 14, lineHeight: 21, textAlign: 'center', marginBottom: 4},

  // 2-column private app shelf
  shelfSection: {gap: 10},
  shelfSectionHead: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: 2,
  },
  shelfSectionTitle: {fontSize: 13, fontWeight: '700', letterSpacing: 0.2},
  shelfSectionCount: {fontSize: 12, fontWeight: '600', fontVariant: ['tabular-nums']},
  shelfGrid: {gap: 12},
  shelfRow: {flexDirection: 'row', gap: 12},
  shelfCard: {
    flex: 1,
    borderRadius: 20,
    borderWidth: StyleSheet.hairlineWidth,
    position: 'relative',
    overflow: 'hidden',
  },
  shelfCardTouch: {
    flex: 1,
    padding: 14,
    minHeight: 156,
    justifyContent: 'space-between',
  },
  shelfTopRow: {
    flexDirection: 'row',
    alignItems: 'flex-start',
    justifyContent: 'space-between',
  },
  shelfIconTile: {
    width: 46,
    height: 46,
    borderRadius: 14,
    borderWidth: StyleSheet.hairlineWidth,
    alignItems: 'center',
    justifyContent: 'center',
    overflow: 'hidden',
  },
  iconImage: {width: '100%', height: '100%'},
  shelfIconText: {fontSize: 23},
  moreSpacer: {width: 36, height: 36},
  moreBtn: {
    position: 'absolute',
    top: 4,
    right: 4,
    minWidth: 44,
    minHeight: 44,
    borderRadius: 999,
    alignItems: 'center',
    justifyContent: 'center',
  },
  moreGlyph: {fontSize: 17, fontWeight: '700', letterSpacing: 1},
  shelfBody: {marginTop: 10, gap: 4},
  shelfCapRow: {flexDirection: 'row', alignItems: 'center', marginTop: 1, marginBottom: 1},
  capPill: {
    alignSelf: 'flex-start',
    paddingHorizontal: 8,
    paddingVertical: 3,
    borderRadius: 999,
    borderWidth: StyleSheet.hairlineWidth,
  },
  capPillText: {fontSize: 10, fontWeight: '700', letterSpacing: 0.1},
  shelfTitle: {fontSize: 15, fontWeight: '700'},
  shelfDesc: {fontSize: 12, lineHeight: 17},
  shelfFoot: {
    marginTop: 12,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 6,
  },
  badgePill: {paddingHorizontal: 8, paddingVertical: 4, borderRadius: 999, maxWidth: '84%'},
  badgeText: {fontSize: 11, fontWeight: '600', fontVariant: ['tabular-nums']},
  shelfArrow: {fontSize: 17, fontWeight: '600'},

  // Runner header actions
  runnerRight: {flexDirection: 'row', alignItems: 'center', gap: 6},
  runnerPill: {
    minHeight: 44,
    minWidth: 44,
    paddingHorizontal: 11,
    borderRadius: 999,
    alignItems: 'center',
    justifyContent: 'center',
  },
  runnerPillText: {fontSize: 12, fontWeight: '600'},
  runnerBanner: {
    marginHorizontal: 16,
    marginTop: 8,
    marginBottom: 4,
    paddingHorizontal: 12,
    paddingVertical: 8,
    borderRadius: 12,
    borderWidth: StyleSheet.hairlineWidth,
    gap: 8,
  },
  runnerBannerText: {fontSize: 12, fontWeight: '600', lineHeight: 18},
  shortcutPermPill: {
    alignSelf: 'flex-start',
    marginTop: 4,
    minHeight: 36,
    paddingHorizontal: 12,
    paddingVertical: 6,
    borderRadius: 999,
    borderWidth: StyleSheet.hairlineWidth,
    alignItems: 'center',
    justifyContent: 'center',
  },
  shortcutPermText: {fontSize: 12, fontWeight: '600'},

  // Action & Data Sheet
  sheetRoot: {flex: 1, justifyContent: 'flex-end'},
  sheetPanel: {
    borderTopLeftRadius: 24,
    borderTopRightRadius: 24,
    borderTopWidth: StyleSheet.hairlineWidth,
    paddingHorizontal: 18,
    paddingTop: 8,
  },
  sheetHandleWrap: {alignItems: 'center', paddingVertical: 6},
  sheetHandle: {width: 36, height: 4, borderRadius: 99},
  sheetHeader: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 12,
    paddingVertical: 10,
  },
  sheetIconTile: {
    width: 44,
    height: 44,
    borderRadius: 13,
    alignItems: 'center',
    justifyContent: 'center',
    overflow: 'hidden',
  },
  sheetHeaderCopy: {flex: 1, minWidth: 0, gap: 2},
  sheetTitle: {fontSize: 16, fontWeight: '700'},
  sheetSub: {fontSize: 12, lineHeight: 17},
  sheetCloseBtn: {
    minWidth: 44,
    minHeight: 44,
    borderRadius: 999,
    alignItems: 'center',
    justifyContent: 'center',
  },
  sheetCloseGlyph: {fontSize: 14, fontWeight: '700'},
  sheetList: {paddingTop: 4, gap: 2},
  sheetRow: {
    minHeight: 50,
    borderRadius: 14,
    paddingHorizontal: 8,
    paddingVertical: 7,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 12,
  },
  sheetRowGlyphBox: {
    width: 34,
    height: 34,
    borderRadius: 10,
    alignItems: 'center',
    justifyContent: 'center',
  },
  sheetRowGlyph: {fontSize: 15, fontWeight: '700'},
  sheetRowCopy: {flex: 1, minWidth: 0, gap: 2},
  sheetRowLabel: {fontSize: 15, fontWeight: '600'},
  sheetRowHint: {fontSize: 12},
  sheetDivider: {height: StyleSheet.hairlineWidth, marginVertical: 6},

  // Data viewer inside sheet
  dataSheetBody: {gap: 10, paddingTop: 4},
  dataSheetBar: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 8,
  },
  dataBackBtn: {
    minHeight: 44,
    minWidth: 64,
    paddingHorizontal: 12,
    borderRadius: 999,
    alignItems: 'center',
    justifyContent: 'center',
  },
  dataBackText: {fontSize: 13, fontWeight: '600'},
  dataCountPill: {paddingHorizontal: 10, paddingVertical: 5, borderRadius: 999},
  dataCountText: {fontSize: 12, fontWeight: '600', fontVariant: ['tabular-nums']},
  dataScroll: {maxHeight: 340},
  dataScrollContent: {gap: 8, paddingBottom: 8},
  dataItem: {
    borderRadius: 14,
    borderWidth: StyleSheet.hairlineWidth,
    padding: 12,
    gap: 4,
  },
  versionItem: {flexDirection: 'row', alignItems: 'center', gap: 10},
  versionTitle: {fontSize: 14, fontWeight: '600', fontVariant: ['tabular-nums']},
  dataKey: {fontSize: 12, fontWeight: '700'},
  dataTime: {fontSize: 11, fontVariant: ['tabular-nums']},
  dataRow: {fontSize: 12, lineHeight: 18, fontFamily: 'monospace'},
  dataEmpty: {fontSize: 13, textAlign: 'center', paddingVertical: 28},

  // Permission editor & runtime consent modal
  runnerPermHeaderRow: {flexDirection: 'row', alignItems: 'center', marginTop: 4},
  permScroll: {maxHeight: 420},
  permScrollContent: {paddingBottom: 10},
  permBody: {gap: 14},
  permSection: {gap: 10},
  permExplainBox: {
    borderRadius: 16,
    borderWidth: StyleSheet.hairlineWidth,
    padding: 13,
    gap: 6,
  },
  permExplainHead: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    flexWrap: 'wrap',
    gap: 6,
  },
  permExplainTitle: {fontSize: 13, fontWeight: '700'},
  permExplainText: {fontSize: 12, lineHeight: 18},
  permReasonText: {fontSize: 12, fontWeight: '600', lineHeight: 18},
  visionChip: {paddingHorizontal: 8, paddingVertical: 3, borderRadius: 999},
  visionChipText: {fontSize: 11, fontWeight: '600'},
  permRadioList: {gap: 8},
  permRadioCard: {
    minHeight: 54,
    borderRadius: 14,
    borderWidth: 1,
    paddingHorizontal: 12,
    paddingVertical: 10,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 10,
  },
  permRadioDotOuter: {
    width: 18,
    height: 18,
    borderRadius: 999,
    borderWidth: 1.5,
    alignItems: 'center',
    justifyContent: 'center',
  },
  permRadioDotInner: {width: 9, height: 9, borderRadius: 999},
  permRadioCopy: {flex: 1, minWidth: 0, gap: 2},
  permRadioLabel: {fontSize: 14, fontWeight: '600'},
  permRadioDesc: {fontSize: 12, lineHeight: 17},
  permNetCard: {
    borderRadius: 16,
    borderWidth: StyleSheet.hairlineWidth,
    padding: 13,
    gap: 8,
  },
  permNetHead: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 10,
  },
  permNetHeadCopy: {flex: 1, minWidth: 0, gap: 2},
  permNetTitle: {fontSize: 14, fontWeight: '700'},
  permNetSub: {fontSize: 12, lineHeight: 17},
  permTogglePill: {
    minHeight: 40,
    minWidth: 68,
    paddingHorizontal: 14,
    borderRadius: 999,
    alignItems: 'center',
    justifyContent: 'center',
  },
  permToggleText: {fontSize: 12, fontWeight: '700'},
  permDomainList: {gap: 10},
  permDomainRow: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 10,
  },
  permDomainCopy: {flex: 1, minWidth: 0, gap: 2},
  permDomainHost: {fontSize: 12, fontWeight: '600', fontFamily: 'monospace'},
  permDomainReason: {fontSize: 12, lineHeight: 17},
  permDomainStatusPill: {paddingHorizontal: 8, paddingVertical: 4, borderRadius: 999},
  permDomainStatusText: {fontSize: 11, fontWeight: '600'},

  promptBody: {gap: 12, paddingTop: 4},
  promptBadgeRow: {flexDirection: 'row', alignItems: 'center', gap: 8},
  promptTitle: {fontSize: 18, fontWeight: '700', lineHeight: 24},
  promptInfoCard: {
    borderRadius: 16,
    borderWidth: StyleSheet.hairlineWidth,
    padding: 13,
    gap: 5,
  },
  promptInfoLabel: {fontSize: 11, fontWeight: '600'},
  promptInfoValue: {fontSize: 14, fontWeight: '600', lineHeight: 20},
  promptHostText: {fontSize: 12, fontWeight: '600', fontFamily: 'monospace', marginTop: 2},
  promptVisionText: {fontSize: 12, fontWeight: '600', marginTop: 2},
  promptTransparency: {fontSize: 12, lineHeight: 18},
  promptActions: {gap: 8, marginTop: 4},
  promptActionBtn: {
    minHeight: 46,
    borderRadius: 14,
    paddingHorizontal: 16,
    alignItems: 'center',
    justifyContent: 'center',
  },
  promptActionText: {fontSize: 14, fontWeight: '600'},

  // Backward-compatible MiniAppCard styles
  legacyCard: {borderWidth: StyleSheet.hairlineWidth, borderRadius: 18, padding: 16, gap: 12},
  cardHeader: {flexDirection: 'row', alignItems: 'center', gap: 12},
  iconTile: {width: 44, height: 44, borderRadius: 12, alignItems: 'center', justifyContent: 'center', overflow: 'hidden'},
  iconText: {fontSize: 21},
  cardCopy: {flex: 1, minWidth: 0, gap: 3},
  name: {fontSize: 16, fontWeight: '700'},
  desc: {fontSize: 13, lineHeight: 19},
  actions: {flexDirection: 'row', flexWrap: 'wrap', gap: 8},
  button: {
    minWidth: 44,
    minHeight: 44,
    paddingHorizontal: 16,
    borderRadius: 13,
    alignItems: 'center',
    justifyContent: 'center',
    alignSelf: 'flex-start',
  },
  buttonText: {fontSize: 13, fontWeight: '600'},
});
