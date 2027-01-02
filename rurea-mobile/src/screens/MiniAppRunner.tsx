/** 小工具运行页：原生网页容器、权限询问和运行时的提示。 */
import React, {useCallback, useEffect, useMemo, useRef, useState} from 'react';
import { requireNativeComponent, StyleSheet, View, type ViewProps } from 'react-native';
import { Pressable, Text, tr } from '../i18n/native';
import {useSafeAreaInsets} from 'react-native-safe-area-context';
import {Header} from '../components/Header';
import {MotionModal, SheetContentScrollView, SheetPanel, SheetScrim} from '../components/MotionModal';
import {MotionPressable} from '../components/MotionPressable';
import {useDialog} from '../components/RureaDialog';
import {setPendingMiniAppIntent} from '../core/agentSkills';
import {
  buildMiniAppEditDraft,
  buildMiniAppFixDraft,
  buildMiniAppPermissionPromptModel,
  classifyMiniAppPinOutcome,
  formatMiniAppCapabilityBadge,
  miniApps,
  type MiniAppPermissionDecision,
  type MiniAppPermissionGrant,
  type MiniAppPermissionRequestEvent,
  type MiniAppPermissionsInfo,
} from '../core/miniApps';
import {useMotionPreference} from '../design/motion';
import {useTheme} from '../design/theme';
import {useNav} from '../nav/NavHost';
import { CapabilityPill, MiniAppPermissionsEditor } from './MiniAppsParts';
import { styles } from './MiniAppsStyles';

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
    onProblem?: () => void;
  }
>('RureaMiniAppView');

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
  // Told once per opening: a page can fail many times in a second.
  const [problem, setProblem] = useState<'none' | 'shown' | 'dismissed'>('none');
  const handleProblem = useCallback(() => setProblem(now => (now === 'none' ? 'shown' : now)), []);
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

  const openInChat = useCallback((draft: string) => {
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
        draft: tr(draft),
        mode: 'edit',
        miniAppId: id,
        miniAppName: title,
        sourceSessionId: resolvedSessionId,
        sourceBuddyId: resolvedBuddyId,
      });
      nav.popToRoot();
    })();
  }, [id, title, sourceSessionId, sourceBuddyId, nav]);
  const handleEdit = useCallback(() => openInChat(buildMiniAppEditDraft({id, name: title})), [openInChat, id, title]);
  const handleFix = useCallback(() => openInChat(buildMiniAppFixDraft({id, name: title})), [openInChat, id, title]);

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
      <View style={{flex: 1}}>
      <Runner
        page={page}
        onProblem={handleProblem}
        permissionPromptEnabled
        onPermissionRequest={handlePermissionRequest}
        style={{flex: 1}}
      />
      {/* 盖在页面顶上，不占位置：挤在上面或下面，页面里的按钮都会在手指底下挪开。 */}
      {problem === 'shown' ? (
        <View style={[styles.runnerBanner, styles.runnerProblem, {backgroundColor: colors.surfaceElevated, borderColor: colors.danger}]}>
          <Text accessibilityLiveRegion="polite" style={[styles.runnerBannerText, {color: colors.text}]}>
            小工具出了点错，有的地方可能没反应
          </Text>
          <View style={styles.runnerProblemRow}>
            <MotionPressable
              accessibilityRole="button"
              accessibilityLabel="去聊天里修"
              feedback="button"
              onPress={handleFix}
              style={[styles.shortcutPermPill, {backgroundColor: colors.surfaceElevated, borderColor: colors.accentDim}]}
            >
              <Text style={[styles.shortcutPermText, {color: colors.brand}]}>去聊天里修</Text>
            </MotionPressable>
            <MotionPressable
              accessibilityRole="button"
              accessibilityLabel="先不管"
              feedback="button"
              onPress={() => setProblem('dismissed')}
              style={[styles.shortcutPermPill, {borderColor: 'transparent'}]}
            >
              <Text style={[styles.shortcutPermText, {color: colors.textSecondary}]}>先不管</Text>
            </MotionPressable>
          </View>
        </View>
      ) : null}
      </View>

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
