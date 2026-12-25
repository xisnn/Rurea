import React, {useCallback, useEffect, useMemo, useRef, useState} from 'react';
import { Platform, ScrollView, StyleSheet, View } from 'react-native';
import { Pressable, Text, type TextInput, tr } from '../i18n/native';
import {useSafeAreaInsets} from 'react-native-safe-area-context';
import {Header} from '../components/Header';
import {MotionModal, SheetContentScrollView, SheetPanel, SheetScrim} from '../components/MotionModal';
import {MotionPressable} from '../components/MotionPressable';
import {RemovableCells} from '../components/RemovableRows';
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
  formatMiniAppPermissionSummary,
  formatMiniAppVersion,
  formatMissingShortcutNotice,
  hasMiniAppPermissionsMenu,
  miniApps,
  type MiniAppData,
  type MiniAppPermissionGrant,
  type MiniAppPermissionsInfo,
  type MiniAppSummary,
  type MiniAppVersion,
} from '../core/miniApps';
import {useTheme} from '../design/theme';
import {useNav} from '../nav/NavHost';
import { LineIcon } from '../components/LineIcon';
import { Action, MiniAppIconContent, CapabilityPill, ShelfCard, MiniAppPermissionsEditor, SheetRow } from './MiniAppsParts';
import { styles } from './MiniAppsStyles';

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
      const draft = tr(buildMiniAppCreateDraft(tr(promptIdea)));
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
        draft: tr(buildMiniAppEditDraft(app)),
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
                if (!clear) setApps(current => current.filter(item => item.id !== app.id));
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
                      <Text style={[styles.inspirationLabel, {color: colors.text}]} numberOfLines={2}>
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
              <LineIcon name="wand" size={26} color={colors.brand} />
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
              {/* 每个小工具一格、按 id 作 key：删掉一个，后面的卡片能滑过来补位。 */}
              <RemovableCells style={styles.shelfCell}>
                {apps.map(app => <ShelfCard key={app.id} app={app} onOpen={openRunner} onMore={openMenu} />)}
              </RemovableCells>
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
                  <Text raw style={[styles.sheetTitle, {color: colors.text}]} numberOfLines={1}>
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
                    glyph="play"
                    label="打开小工具"
                    hint={hasMiniAppPermissionsMenu(menuApp) ? '全屏打开小工具' : '全屏离线运行'}
                    tone="primary"
                    onPress={() => openRunner(menuApp)}
                  />
                  <SheetRow
                    glyph="apps"
                    label="放到桌面"
                    hint="添加快捷方式到手机主屏"
                    onPress={() => pinApp(menuApp)}
                  />
                  <SheetRow
                    glyph="pen"
                    label="继续改"
                    hint="回对话说要改哪里，其余和数据不变"
                    onPress={() => editApp(menuApp)}
                  />
                  {menuApp.olderVersions ? (
                    <SheetRow
                      glyph="restore"
                      label="历史版本"
                      hint={`改坏了可以恢复，共 ${menuApp.olderVersions} 个旧版本`}
                      onPress={() => openVersionsView(menuApp)}
                    />
                  ) : null}
                  {hasMiniAppPermissionsMenu(menuApp) ? (
                    <SheetRow
                      glyph="shield"
                      label="权限管理"
                      hint={formatMiniAppPermissionSummary(menuApp)}
                      onPress={() => openPermissionsView(menuApp)}
                    />
                  ) : null}
                  <SheetRow
                    glyph="archive"
                    label="查看数据"
                    hint={formatMiniAppBadge(menuApp)}
                    onPress={() => openDataView(menuApp)}
                  />
                  <SheetRow
                    glyph="share"
                    label="导出定义包"
                    hint="导出 .rurea-mini.json（不含隐私数据与本机授权）"
                    onPress={() => exportApp(menuApp)}
                  />
                  <View style={[styles.sheetDivider, {backgroundColor: colors.border}]} />
                  <SheetRow
                    glyph="clear"
                    label="清空数据"
                    hint="仅清空键值与记录，保留小工具"
                    tone="danger"
                    onPress={() => change(menuApp, 'clear')}
                  />
                  <SheetRow
                    glyph="trash"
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
                            <Text raw style={[styles.dataKey, {color: colors.brand}]}>{k}</Text>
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
                              <Text raw selectable style={[styles.dataRow, {color: colors.text}]}>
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
