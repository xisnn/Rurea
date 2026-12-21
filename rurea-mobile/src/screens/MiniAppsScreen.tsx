import React, {useCallback, useEffect, useMemo, useRef, useState} from 'react';
import {
  Image,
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
  MINIAPP_INSPIRATIONS,
  buildMiniAppCreateDraft,
  buildMiniAppEditDraft,
  chunkMiniAppPairs,
  classifyMiniAppPinOutcome,
  formatMiniAppBadge,
  formatMissingShortcutNotice,
  miniApps,
  type MiniAppData,
  type MiniAppPermissionRequestEvent,
  type MiniAppSummary,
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

function Action({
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
}

function MiniAppIconContent({app, textStyle}: {app: MiniAppSummary; textStyle: TextStyle}) {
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
        onError={() => setFailed(true)}
      />
    );
  }
  return <Text style={textStyle}>{app.icon}</Text>;
}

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

function ShelfCard({
  app,
  onOpen,
  onMore,
}: {
  app: MiniAppSummary;
  onOpen: () => void;
  onMore: () => void;
}) {
  const {colors} = useTheme();
  const badge = formatMiniAppBadge(app);
  return (
    <View style={[styles.shelfCard, {backgroundColor: colors.surfaceElevated, borderColor: colors.border}]}>
      <MotionPressable
        accessibilityRole="button"
        accessibilityLabel={`打开小工具 ${app.name}`}
        feedback="scale"
        onPress={onOpen}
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
          <Text style={[styles.shelfDesc, {color: colors.textSecondary}]} numberOfLines={2}>
            {app.description || '纯离线本地小工具'}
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
        onPress={onMore}
        hitSlop={4}
        style={styles.moreBtn}
      >
        <Text style={[styles.moreGlyph, {color: colors.textTertiary}]}>···</Text>
      </MotionPressable>
    </View>
  );
}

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

  useEffect(
    () => () => {
      if (bannerTimer.current) clearTimeout(bannerTimer.current);
    },
    [],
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
      <Runner page={page} style={{flex: 1}} />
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
  const [sheetMode, setSheetMode] = useState<'actions' | 'data'>('actions');
  const [currentData, setCurrentData] = useState<MiniAppData | null>(null);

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
  }, []);

  const openMenu = useCallback((app: MiniAppSummary) => {
    setMenuApp(app);
    setSheetMode('actions');
    setCurrentData(null);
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
              <Text style={[styles.studioTagText, {color: colors.brand}]}>纯离线 · 本地存储</Text>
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
            <Text style={[styles.emptyTitle, {color: colors.text}]}>还没有离线小工具</Text>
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
                {apps.length} 个离线应用
              </Text>
            </View>
            <View style={styles.shelfGrid}>
              {appRows.map(([left, right]) => (
                <View key={left.id} style={styles.shelfRow}>
                  <ShelfCard
                    app={left}
                    onOpen={() => openRunner(left)}
                    onMore={() => openMenu(left)}
                  />
                  {right ? (
                    <ShelfCard
                      app={right}
                      onOpen={() => openRunner(right)}
                      onMore={() => openMenu(right)}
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
                    hint="全屏离线运行"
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
                    hint="回对话原地更新，完整保留本地数据"
                    onPress={() => editApp(menuApp)}
                  />
                  <SheetRow
                    glyph="▤"
                    label="查看数据"
                    hint={formatMiniAppBadge(menuApp)}
                    onPress={() => openDataView(menuApp)}
                  />
                  <SheetRow
                    glyph="↗"
                    label="导出定义包"
                    hint="导出 .rurea-mini.json（不含隐私数据）"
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
  dataKey: {fontSize: 12, fontWeight: '700'},
  dataTime: {fontSize: 11, fontVariant: ['tabular-nums']},
  dataRow: {fontSize: 12, lineHeight: 18, fontFamily: 'monospace'},
  dataEmpty: {fontSize: 13, textAlign: 'center', paddingVertical: 28},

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
