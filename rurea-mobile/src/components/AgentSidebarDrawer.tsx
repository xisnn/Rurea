/**
 * Rurea 1:1 物理跟手左侧边二级抽屉（R27.8.1 极简瘦身重构）：
 * - 抽屉顶栏：左侧品牌头像 + 品牌/自定义名，右侧唯一圆形「新建对话」按钮；
 * - 高频常用功能区：等宽圆角浅底小卡（图标在上、文字在下），直达内置浏览器 / 小工具 / 产出文件库 / 定时任务；
 * - 「伙伴」区：极轻「+ 新建」光学胶囊，无伙伴时紧凑收口不留多余空白；
 * - 单区「对话」列表：合并进行中与最近聊天，释放整行标题宽度，长按或轻点右侧「⋯」呼出主题化操作菜单（重命名 / 删除）；
 * - 抽屉底栏：左侧圆底齿轮「设置」入口，右侧光学状态胶囊。
 */
import { isDefaultTitle } from '../core/agentPersistence';
import {ChatSearch} from './ChatSearch';
import {BuddyAvatar} from './BuddyAvatar';
import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Animated, Platform, ScrollView, StyleSheet, View } from 'react-native';
import { Text } from '../i18n/native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { MotionModal, SheetPanel, SheetScrim } from './MotionModal';
import { MotionPressable as Pressable } from './MotionPressable';
import { RemovableRows } from './RemovableRows';
import { OpticalCapsule } from './OpticalCapsule';
import { RureaLiveAvatar } from './RureaLiveAvatar';
import { ShortcutGlyph } from './VectorGlyphs';
import { ThemedTextInput as TextInput } from './ThemedTextInput';
import { type AgentSessionSummary } from '../core/agent';
import { formatShortTime } from '../core/agentPersistence';
import { useDisplayName } from '../core/useBrand';
import { haptic } from '../design/haptics';
import { HandScope, useHandLook } from '../design/handLook';
import { useMotionPreference } from '../design/motion';
import { useTheme } from '../design/theme';
import { HandPetals } from './HandDecor';
import { HandRing, InkBox, InkLine, InkMark, InkPanel, InkRound, inkSeed } from './Ink';
import { LineIcon } from './LineIcon';
import { handDrawerStyles, makeDrawerStyles, SESSION_GAP } from './AgentSidebarDrawerStyles';
import { GestureDetectorComp, REANIMATED, ReanimatedView, UI_THREAD_SIDEBAR, type SidebarGestureController, type UiScalar } from './useSidebarGesture';

export const QUICK_INBOX_SESSION_ID = 'system-quick-inbox';
export interface AgentSidebarDrawerProps {
  open: boolean;
  controller: SidebarGestureController;
  sessions: AgentSessionSummary[];
  activeSessionId: string;
  sessionControlsLocked: boolean;
  sessionBusy: boolean;
  downgradeBlocked: boolean;
  renamingSessionId: string | null;
  renameTitle: string;
  running: boolean;
  configured: boolean;
  backgroundConnected?: boolean;
  onClose: () => void;
  onBuddy: (session?: AgentSessionSummary) => void;
  onChatHit: (hit: import('../core/agent').ChatHit) => void;
  onCreate: () => void;
  onSelect: (sessionId: string) => void;
  onBeginRename: (session: AgentSessionSummary) => void;
  onRenameTitleChange: (title: string) => void;
  onCommitRename: () => void;
  onCancelRename: () => void;
  onDelete: (session: AgentSessionSummary) => void;
  onOpenMiniApps: () => void;
  onOpenBrowser: () => void;
  onOpenFiles: () => void;
  onOpenReminders: () => void;
  onOpenBackgroundScreens?: () => void;
  onOpenSettings: () => void;
}

function UiThreadSidebarSurface({
  uiProgress,
  drawerWidth,
  reduceMotion,
  scrimColor,
  closeGesture,
  overlayStyle,
  panelBaseStyle,
  open,
  onClose,
  children,
}: {
  uiProgress: UiScalar;
  drawerWidth: number;
  reduceMotion: boolean;
  scrimColor: string;
  closeGesture?: unknown;
  overlayStyle: unknown;
  panelBaseStyle: unknown;
  open: boolean;
  onClose: () => void;
  children: React.ReactNode;
}) {
  const scrimStyle = REANIMATED!.useAnimatedStyle(() => {
    'worklet';
    return { opacity: uiProgress.value };
  }, [uiProgress]);
  const panelStyle = REANIMATED!.useAnimatedStyle(() => {
    'worklet';
    if (reduceMotion) return { opacity: uiProgress.value };
    return { transform: [{ translateX: (uiProgress.value - 1) * drawerWidth }] };
  }, [drawerWidth, reduceMotion, uiProgress]);

  const inner = (
    <View style={overlayStyle as never} pointerEvents="auto" importantForAccessibility="auto" accessibilityElementsHidden={false}>
      <ReanimatedView
        pointerEvents="none"
        accessible={false}
        style={[StyleSheet.absoluteFillObject, { backgroundColor: scrimColor }, scrimStyle]}
      />
      <Pressable
        feedback="none"
        style={StyleSheet.absoluteFill}
        onPress={onClose}
        accessibilityRole="button"
        accessibilityLabel="关闭侧边栏"
        accessible={open}
      />
      <ReanimatedView style={[panelBaseStyle as never, panelStyle]} accessibilityViewIsModal={open}>
        {children}
      </ReanimatedView>
    </View>
  );

  if (closeGesture && GestureDetectorComp) {
    return <GestureDetectorComp gesture={closeGesture}>{inner}</GestureDetectorComp>;
  }
  return inner;
}

const AgentSidebarDrawerInner = function AgentSidebarDrawer({
  onChatHit, onBuddy,
  open,
  controller,
  sessions,
  activeSessionId,
  sessionControlsLocked,
  sessionBusy,
  downgradeBlocked,
  renamingSessionId,
  renameTitle,
  running,
  configured,
  backgroundConnected = false,
  onClose,
  onCreate,
  onSelect,
  onBeginRename,
  onRenameTitleChange,
  onCommitRename,
  onCancelRename,
  onDelete,
  onOpenMiniApps,
  onOpenBrowser,
  onOpenFiles,
  onOpenReminders,
  onOpenBackgroundScreens,
  onOpenSettings,
}: AgentSidebarDrawerProps) {
  const tv = useTheme();
  const insets = useSafeAreaInsets();
  const reduceMotion = useMotionPreference();
  const displayName = useDisplayName();
  const hand = useHandLook();
  const styles = useMemo(() => {
    const base = makeDrawerStyles(tv);
    return hand ? handDrawerStyles(base, hand) : base;
  }, [hand, tv]);
  const [menuSession, setMenuSession] = useState<AgentSessionSummary | null>(null);

  useEffect(() => {
    if (!open) setMenuSession(null);
  }, [open]);

  const { progress, uiProgress, drawerWidth, interactive, closePanHandlers, closeGesture } = controller;

  const sessionScroll = useRef<ScrollView>(null);
  const lastScroll = useRef({session: activeSessionId, y: 0});
  const restoreScroll = useRef(true);
  if (!interactive) restoreScroll.current = true;

  const translateX = useMemo(
    () =>
      progress.interpolate({
        inputRange: [0, 1],
        outputRange: [-drawerWidth, 0],
      }),
    [drawerWidth, progress],
  );

  const closeAnd = (action: () => void) => {
    onClose();
    action();
  };

  const quickTools = [
    { key: 'browser', drawn: 'browser', title: '浏览器', label: '打开内置浏览器', run: onOpenBrowser },
    { key: 'miniApps', drawn: 'miniapp', title: '小工具', label: '打开小工具', run: onOpenMiniApps },
    { key: 'files', drawn: 'folder', title: '文件库', label: '打开产出文件库', run: onOpenFiles },
    { key: 'reminders', drawn: 'alarm', title: '定时任务', label: '打开定时任务', run: onOpenReminders },
  ] as const;

  const isActiveRunPhase = (phase?: AgentSessionSummary['runPhase']) =>
    phase === 'running' ||
    phase === 'stopping' ||
    phase === 'waiting_user' ||
    phase === 'waiting_phone_seat';

  const buddySessions = useMemo(
    () => sessions.filter((item) => item.buddyId === item.id && !item.systemInbox),
    [sessions],
  );
  const quickInbox = useMemo(
    () => sessions.find(
      (item) => item.id === QUICK_INBOX_SESSION_ID && item.systemInbox === true && item.messageCount > 0,
    ),
    [sessions],
  );
  const runningSessions = useMemo(
    () => sessions.filter((item) => !item.buddyId && !item.systemInbox && isActiveRunPhase(item.runPhase)),
    [sessions],
  );
  const recentSessions = useMemo(
    () => sessions.filter((item) => !item.buddyId && !item.systemInbox && !isActiveRunPhase(item.runPhase)),
    [sessions],
  );
  const dialogueSessions = useMemo(
    () => [...runningSessions, ...recentSessions],
    [runningSessions, recentSessions],
  );
  const buddyActiveJobsMap = useMemo(() => {
    const map = new Map<string, { count: number; waitingUser: boolean }>();
    for (const child of sessions) {
      if (!child.parentId || !isActiveRunPhase(child.runPhase)) continue;
      const existing = map.get(child.parentId);
      const waiting = child.runPhase === 'waiting_user';
      if (existing) {
        existing.count += 1;
        if (waiting) existing.waitingUser = true;
      } else {
        map.set(child.parentId, { count: 1, waitingUser: waiting });
      }
    }
    return map;
  }, [sessions]);

  const openSessionMenu = useCallback((session: AgentSessionSummary) => {
    haptic('tick');
    setMenuSession(session);
  }, []);

  const footerStatus = running
    ? { label: '运行中', color: tv.colors.gold, textColor: tv.colors.textSecondary }
    : configured
      ? { label: '已就绪', color: tv.colors.success, textColor: tv.colors.textTertiary }
      : { label: '待配置', color: tv.colors.warning, textColor: tv.colors.warning };

  const isSessionDeleteLocked = (session: AgentSessionSummary) => {
    const phase = session.runPhase;
    const active = phase === 'running' || phase === 'stopping' || phase === 'waiting_user' || phase === 'waiting_phone_seat';
    return sessionControlsLocked || active;
  };

  const more = hand ? <LineIcon name="more" size={20} color={hand.soft} /> : <Text style={styles.moreActionGlyph}>⋯</Text>;
  const next = hand ? <LineIcon name="forward" size={15} color={hand.soft} /> : null;
  /** 选中的一行：一片淡彩，左边一笔品牌色。 */
  const chosenRow = hand ? (
    <>
      <InkBox seed={41} radius={14} stroke={0} slip={0} lifted={false} fill={hand.wash} />
      <InkLine seed={42} stroke={2.6} color={hand.brand} style={styles.chosenEdge} />
    </>
  ) : null;

  const renderSessionRow = (session: AgentSessionSummary, index: number) => {
    const isActive = session.id === activeSessionId;
    const phase = session.runPhase;
    const status =
      phase === 'waiting_user'
        ? '等待确认'
        : phase === 'waiting_phone_seat'
          ? '等待手机空闲'
          : phase === 'running' || phase === 'stopping'
            ? '进行中'
            : phase === 'completed'
              ? '已完成'
              : '';
    const statusColor =
      phase === 'waiting_user' || phase === 'waiting_phone_seat'
        ? tv.colors.warning
        : phase === 'running' || phase === 'stopping'
          ? tv.colors.gold
          : phase === 'completed'
            ? tv.colors.success
            : isActive
              ? tv.colors.brand
              : tv.colors.borderStrong;
    const isRenaming = renamingSessionId === session.id;

    return (
      <View
        key={session.id}
        style={[styles.sessionRow, isActive ? styles.sessionRowActive : null]}
      >
        {hand && isActive ? chosenRow : null}
        {hand && !isActive && index > 0 && dialogueSessions[index - 1]?.id !== activeSessionId
          ? <InkLine seed={inkSeed(session.id)} color={hand.rule} style={styles.rowRule} /> : null}
        {isRenaming ? (
          <View style={styles.renameRow}>
            <TextInput
              style={styles.renameInput}
              value={renameTitle}
              onChangeText={onRenameTitleChange}
              placeholder="输入会话名称"
              placeholderTextColor={tv.colors.textFaint}
              maxLength={40}
              accessibilityLabel="会话新名称"
            />
            <OpticalCapsule
              height={32}
              kind="text-only"
              label="保存"
              fontSize={tv.type.xs}
              onPress={onCommitRename}
              feedback="button"
              style={styles.renameSavePill}
              textStyle={styles.renameSaveText}
            />
            <OpticalCapsule
              height={32}
              kind="text-only"
              label="取消"
              fontSize={tv.type.xs}
              onPress={onCancelRename}
              feedback="button"
              style={styles.renameCancelPill}
              textStyle={styles.inlineActionMuted}
            />
          </View>
        ) : (
          <View style={styles.sessionItemRow}>
            <Pressable
              onPress={() => {
                if (isActive) {
                  onClose();
                } else if (!sessionControlsLocked) {
                  onSelect(session.id);
                }
              }}
              onLongPress={() => openSessionMenu(session)}
              disabled={sessionControlsLocked}
              feedback="row"
              accessibilityRole="button"
              accessibilityLabel={`切换到会话 ${session.title}`}
              accessibilityHint="长按打开重命名与删除菜单"
              style={styles.sessionItemMain}
            >
              <View style={styles.sessionTitleRow}>
                <View style={[styles.sessionDot, { backgroundColor: statusColor }]} />
                <Text raw={!isDefaultTitle(session.title)}
                  style={[
                    styles.sessionTitle,
                    isActive ? styles.sessionTitleActive : null,
                  ]}
                  numberOfLines={1}
                >
                  {session.title}
                </Text>
              </View>
              <Text style={styles.sessionMeta} numberOfLines={1}>
                {status ? `${status} · ` : ''}
                {session.messageCount} 条 · {formatShortTime(session.updatedAt) || '新建'}
                {session.compactedCount ? ` · 已压缩 ${session.compactedCount} 条` : ''}
              </Text>
            </Pressable>
            <Pressable
              onPress={() => openSessionMenu(session)}
              disabled={sessionBusy && sessionControlsLocked}
              feedback="icon"
              hitSlop={4}
              accessibilityRole="button"
              accessibilityLabel={`会话操作 ${session.title}`}
              style={styles.moreActionBtn}
            >
              {more}
            </Pressable>
          </View>
        )}
      </View>
    );
  };

  const panelAnimatedStyle = reduceMotion
    ? { opacity: progress }
    : { transform: [{ translateX }] };

  const drawerInnerContent = (
    <>
        {hand ? <InkPanel radius={tv.radius.sheet} stroke={1.6} /> : null}
        {/* 1. 抽屉顶栏：左侧品牌头像 + 名称，右侧中性柔底圆形新建对话按钮 */}
        <View style={styles.drawerHeader}>
          <HandRing>
            <RureaLiveAvatar
              variant="compact"
              size={32}
              active={running}
              unconfigured={!configured}
              statusDotColor={footerStatus.color}
            />
          </HandRing>
          <View style={styles.drawerBrandCol}>
            {hand ? <InkMark seed={12} style={styles.brandMark} /> : null}
            <Text raw style={styles.drawerBrandName} numberOfLines={1}>
              {displayName}
            </Text>
          </View>
          <Pressable
            onPress={onCreate}
            disabled={sessionControlsLocked}
            feedback="icon"
            accessibilityRole="button"
            accessibilityLabel="新建对话"
            style={[styles.newChatHit, sessionControlsLocked ? styles.muted : null]}
          >
            <View style={styles.newChatCircle}>
              {hand ? <InkRound seed={13} stroke={1.3} slip={2.2} /> : null}
              {hand ? <LineIcon name="plus" size={18} color={hand.ink} /> : <Text style={styles.newChatPlus}>＋</Text>}
            </View>
          </Pressable>
        </View>

        <ChatSearch onHit={onChatHit} />
        {/* 2. 高频常用功能等宽圆角小卡区（图标在上、文字在下） */}
        <View style={styles.shortcutsRow}>
          {quickTools.map((tool, index) => (
            <Pressable
              key={tool.key}
              onPress={() => closeAnd(tool.run)}
              feedback="button"
              accessibilityRole="button"
              accessibilityLabel={tool.label}
              style={styles.shortcutCard}
            >
              {hand ? <InkBox seed={14 + index} radius={14} stroke={1.25} over={11} slip={2} /> : null}
              {hand ? <LineIcon name={tool.drawn} size={22} color={hand.ink} /> : <ShortcutGlyph kind={tool.key} size={22} color={tv.colors.text} />}
              <Text fit style={styles.shortcutLabel} numberOfLines={1}>
                {tool.title}
              </Text>
            </Pressable>
          ))}
        </View>

        {quickInbox ? (
          <View style={styles.quickInboxWrap}>
            <Pressable
              onPress={() => {
                if (quickInbox.id === activeSessionId) onClose();
                else if (!sessionControlsLocked) onSelect(quickInbox.id);
              }}
              disabled={sessionControlsLocked}
              feedback="row"
              accessibilityRole="button"
              accessibilityLabel="打开随手收集箱"
              accessibilityHint="查看已收集的要点与待办，可继续发消息"
              style={[
                styles.quickInboxRow,
                quickInbox.id === activeSessionId ? styles.quickInboxRowActive : null,
              ]}
            >
              {hand ? <InkBox seed={19} radius={14} stroke={1.25} slip={2} fill={quickInbox.id === activeSessionId ? hand.wash : hand.card} /> : null}
              <View style={styles.quickInboxIcon}>
                {hand ? <InkRound seed={20} stroke={0} slip={0} lifted={false} fill={hand.wash} /> : null}
                <LineIcon name="inbox" size={18} color={hand?.ink ?? tv.colors.textSecondary} />
              </View>
              <View style={styles.quickInboxText}>
                <Text
                  style={[
                    styles.quickInboxTitle,
                    quickInbox.id === activeSessionId ? styles.sessionTitleActive : null,
                  ]}
                >
                  随手收集箱
                </Text>
                <Text style={styles.quickInboxMeta} numberOfLines={1}>
                  {quickInbox.messageCount} 条收集 · 点开继续聊
                </Text>
              </View>
              {next ?? <Text style={styles.quickInboxChevron}>›</Text>}
            </Pressable>
          </View>
        ) : null}

        {/* 3. 中间主体：紧凑「伙伴」区 + 清爽单区「对话」列表 */}
        <ScrollView
            ref={sessionScroll}
            removeClippedSubviews={Platform.OS === 'android'}
            onContentSizeChange={() => {
              if (!restoreScroll.current) return;
              restoreScroll.current = false;
              if (lastScroll.current.session === activeSessionId && lastScroll.current.y > 0) {
                sessionScroll.current?.scrollTo({y: lastScroll.current.y, animated: false});
              }
            }}
            onScroll={event => { lastScroll.current = {session: activeSessionId, y: event.nativeEvent.contentOffset.y}; }}
            scrollEventThrottle={64}
          style={styles.sessionList}
          contentContainerStyle={styles.sessionListContent}
          keyboardShouldPersistTaps="handled"
          showsVerticalScrollIndicator={false}
        >
          <View style={[styles.buddySection, buddySessions.length === 0 ? styles.buddySectionEmpty : null]}>
            <View style={styles.sectionHead}>
              <Text style={styles.sectionTitle}>伙伴</Text>
              <OpticalCapsule
                height={30}
                kind="leading-icon"
                leadingGlyph="＋"
                leading={hand ? <LineIcon name="plus" size={13} color={hand.brand} /> : undefined}
                backdrop={hand ? <InkBox seed={22} radius={15} stroke={1.15} over={8} slip={0} lifted={false} fill={hand.wash} /> : undefined}
                label="新建"
                fontSize={tv.type.xs}
                accessibilityRole="button"
                accessibilityLabel="新建伙伴"
                disabled={sessionControlsLocked}
                onPress={() => closeAnd(() => onBuddy())}
                hitSlop={6}
                style={[styles.sectionActionPill, sessionControlsLocked ? styles.muted : null]}
                textStyle={styles.inlineActionPrimary}
                glyphStyle={styles.inlineActionPrimary}
              />
            </View>
            {buddySessions.length > 0 ? (
              <View style={styles.sessionGroup}>
                {buddySessions.map(item => {
                  const jobInfo = buddyActiveJobsMap.get(item.id);
                  const isBuddyActive = item.id === activeSessionId;
                  return (
                    <View key={item.id} style={[styles.sessionRow, isBuddyActive ? styles.sessionRowActive : null]}>
                      {hand && isBuddyActive ? chosenRow : null}
                      <View style={styles.sessionItemRow}>
                        <Pressable
                          accessibilityRole="button"
                          accessibilityLabel={'进入伙伴 ' + item.title}
                          onPress={() => onSelect(item.id)}
                          feedback="row"
                          style={[styles.sessionItemMain, styles.buddyRowMain]}
                        >
                          <HandRing><BuddyAvatar value={item.avatar} size={34} /></HandRing>
                          <View style={styles.buddyRowText}>
                            <Text raw
                              style={[styles.stackedRowTitle, isBuddyActive ? styles.sessionTitleActive : null]}
                              numberOfLines={1}
                            >
                              {item.title}
                            </Text>
                            <Text style={styles.stackedRowMeta} numberOfLines={1}>
                              {jobInfo?.waitingUser
                                ? '等待你确认'
                                : jobInfo?.count
                                  ? jobInfo.count + ' 项后台任务'
                                  : item.lastBeat
                                    ? '最近有搭话'
                                    : '长期对话'}
                            </Text>
                          </View>
                        </Pressable>
                        <Pressable
                          accessibilityRole="button"
                          accessibilityLabel={'编辑伙伴 ' + item.title}
                          onPress={() => closeAnd(() => onBuddy(item))}
                          style={styles.moreActionBtn}
                        >
                          {more}
                        </Pressable>
                      </View>
                    </View>
                  );
                })}
              </View>
            ) : null}
          </View>

          <View style={styles.sessionSection}>
            {hand && buddySessions.length > 0 ? <InkLine seed={23} color={hand.rule} style={styles.sectionRule} /> : null}
            <View style={styles.sectionHead}>
              <View style={styles.sectionHeadLeft}>
                <Text style={styles.sectionTitle}>对话</Text>
                {dialogueSessions.length > 0 ? (
                  <Text style={styles.sectionCount}>{dialogueSessions.length}</Text>
                ) : null}
              </View>
              {backgroundConnected && onOpenBackgroundScreens ? (
                <OpticalCapsule
                  height={30}
                  kind="both"
                  leadingSlot="dot"
                  leadingSize={6}
                  leading={<View style={[styles.screensLinkDot, { backgroundColor: tv.colors.success }]} />}
                  trailingGlyph="›"
                  trailing={hand ? <LineIcon name="forward" size={12} color={hand.brand} /> : undefined}
                  backdrop={hand ? <InkBox seed={24} radius={15} stroke={1.15} over={8} slip={0} lifted={false} fill={hand.wash} /> : undefined}
                  label="后台屏"
                  fontSize={tv.type.xs}
                  onPress={() => closeAnd(onOpenBackgroundScreens)}
                  feedback="button"
                  hitSlop={6}
                  accessibilityRole="button"
                  accessibilityLabel="打开后台屏"
                  style={styles.screensLinkBtn}
                  textStyle={styles.screensLinkText}
                  glyphStyle={styles.screensLinkText}
                />
              ) : null}
            </View>
            <View style={styles.sessionGroup}>
              <RemovableRows gap={SESSION_GAP}>{dialogueSessions.map(renderSessionRow)}</RemovableRows>
              {runningSessions.length === 0 && backgroundConnected && onOpenBackgroundScreens ? (
                <Pressable
                  onPress={() => closeAnd(onOpenBackgroundScreens)}
                  feedback="row"
                  accessibilityRole="button"
                  accessibilityLabel="查看已连接的后台屏"
                  style={styles.liveScreenBanner}
                >
                  {hand ? <InkBox seed={25} radius={14} stroke={1.15} slip={0} lifted={false} fill={hand.wash} /> : null}
                  <View style={[styles.sessionDot, { backgroundColor: tv.colors.success }]} />
                  <View style={styles.liveScreenBannerText}>
                    <Text style={styles.stackedRowTitle} numberOfLines={1}>
                      后台副屏运行中
                    </Text>
                    <Text style={styles.stackedRowMeta} numberOfLines={1}>
                      点击查看实时画面与全屏缩放
                    </Text>
                  </View>
                  {next ?? <Text style={styles.liveScreenChevron}>›</Text>}
                </Pressable>
              ) : null}
            </View>
          </View>
          {hand ? <HandPetals /> : null}
        </ScrollView>

        {/* 4. 抽屉底栏：左侧圆底齿轮「设置」入口，右侧光学状态胶囊 */}
        <View style={[styles.footerWrap, { paddingBottom: Math.max(insets.bottom, 10) }]}>
          {hand ? <InkLine seed={26} stroke={1.1} color={hand.edge} style={styles.footerRule} /> : null}
          <Pressable
            onPress={() => closeAnd(onOpenSettings)}
            feedback="row"
            accessibilityRole="button"
            accessibilityLabel="打开设置"
            style={styles.settingsEntry}
          >
            <View style={styles.settingsCircle}>
              {hand ? <InkRound seed={27} stroke={1.15} slip={1.4} lifted={false} fill={hand.wash} /> : null}
              <LineIcon name="sliders" size={18} color={hand?.ink ?? tv.colors.text} />
            </View>
            <Text style={styles.settingsLabel}>设置</Text>
          </Pressable>

          <OpticalCapsule
            height={32}
            kind="leading-icon"
            leadingSlot="dot"
            leadingSize={6}
            leading={<View style={[styles.statusDot, { backgroundColor: footerStatus.color }]} />}
            backdrop={hand ? <InkBox seed={28} radius={16} stroke={1.15} over={8} slip={0} lifted={false} fill={hand.wash} /> : undefined}
            label={footerStatus.label}
            fontSize={tv.type.xs}
            accessibilityLabel={`当前状态 ${footerStatus.label}`}
            style={styles.statusPill}
            textStyle={[styles.statusText, { color: footerStatus.textColor }]}
          />
        </View>
    </>
  );

  // 从侧边栏弹出来的菜单保持原样。
  const sessionMenuModal = (
      <HandScope value={null}>
      <MotionModal
        visible={Boolean(menuSession)}
        sheet
        transparent
        animationType="fade"
        statusBarTranslucent
        onRequestClose={() => setMenuSession(null)}
      >
        <View style={styles.menuBackdrop}>
          <SheetScrim color={tv.colors.scrim} />
          <Pressable
            feedback="none"
            accessible={false}
            style={StyleSheet.absoluteFill}
            onPress={() => setMenuSession(null)}
          />
          {menuSession ? (
            <SheetPanel style={[styles.menuSheet, { paddingBottom: Math.max(insets.bottom, 16) + 8 }]}>
              <View style={styles.menuHandle} />
              <Text raw={!isDefaultTitle(menuSession.title)} style={styles.menuTitle} numberOfLines={1}>
                {menuSession.title}
              </Text>
              <Text style={styles.menuMeta} numberOfLines={1}>
                {menuSession.messageCount} 条消息 · {formatShortTime(menuSession.updatedAt) || '新建'}
              </Text>
              <View style={styles.menuActionList}>
                <Pressable
                  onPress={() => {
                    const target = menuSession;
                    setMenuSession(null);
                    onBeginRename(target);
                  }}
                  disabled={sessionBusy || downgradeBlocked}
                  feedback="row"
                  accessibilityRole="button"
                  accessibilityLabel={`重命名会话 ${menuSession.title}`}
                  style={[styles.menuActionRow, sessionBusy || downgradeBlocked ? styles.muted : null]}
                >
                  <Text style={styles.menuActionPrimary}>重命名</Text>
                </Pressable>
                <Pressable
                  onPress={() => {
                    const target = menuSession;
                    setMenuSession(null);
                    onDelete(target);
                  }}
                  disabled={isSessionDeleteLocked(menuSession)}
                  feedback="row"
                  accessibilityRole="button"
                  accessibilityLabel={`删除会话 ${menuSession.title}`}
                  style={[styles.menuActionRow, isSessionDeleteLocked(menuSession) ? styles.muted : null]}
                >
                  <Text style={styles.menuActionDanger}>删除会话</Text>
                </Pressable>
                <Pressable
                  onPress={() => setMenuSession(null)}
                  feedback="row"
                  accessibilityRole="button"
                  accessibilityLabel="取消操作"
                  style={styles.menuCancelRow}
                >
                  <Text style={styles.menuCancelText}>取消</Text>
                </Pressable>
              </View>
            </SheetPanel>
          ) : null}
        </View>
      </MotionModal>
      </HandScope>
  );

  if (!interactive) {
    return (
      <View
        style={[styles.overlay, styles.overlayIdle]}
        pointerEvents="none"
        importantForAccessibility="no-hide-descendants"
        accessibilityElementsHidden
      />
    );
  }

  if (UI_THREAD_SIDEBAR && uiProgress) {
    return (
      <HandScope value={hand}>
        <UiThreadSidebarSurface
          uiProgress={uiProgress}
          drawerWidth={drawerWidth}
          reduceMotion={reduceMotion}
          scrimColor={tv.colors.scrim}
          closeGesture={closeGesture}
          overlayStyle={styles.overlay}
          panelBaseStyle={[styles.panel, { width: drawerWidth, paddingTop: insets.top + 10 }]}
          open={open}
          onClose={onClose}
        >
          {drawerInnerContent}
        </UiThreadSidebarSurface>
        {sessionMenuModal}
      </HandScope>
    );
  }

  return (
    <HandScope value={hand}>
    <View
      style={styles.overlay}
      pointerEvents="auto"
      importantForAccessibility="auto"
      accessibilityElementsHidden={false}
      {...closePanHandlers}
    >
      {/* 右侧半透明遮罩：透明度 1:1 联动抽屉位移 */}
      <Animated.View
        pointerEvents="none"
        accessible={false}
        style={[
          StyleSheet.absoluteFillObject,
          { backgroundColor: tv.colors.scrim, opacity: progress },
        ]}
      />
      <Pressable
        feedback="none"
        style={StyleSheet.absoluteFill}
        onPress={onClose}
        accessibilityRole="button"
        accessibilityLabel="关闭侧边栏"
        accessible={open}
      />

      {/* 左侧边二级抽屉主体 */}
      <Animated.View
        style={[
          styles.panel,
          { width: drawerWidth, paddingTop: insets.top + 10 },
          panelAnimatedStyle,
        ]}
        accessibilityViewIsModal={open}
      >
        {drawerInnerContent}
      </Animated.View>

      {/* 会话行主题化操作菜单（宣纸 / 暗夜双品牌一致，遵守 Reduce Motion） */}
      {sessionMenuModal}
    </View>
    </HandScope>
  );
};

export const AgentSidebarDrawer =
  typeof React.memo === 'function' ? React.memo(AgentSidebarDrawerInner) : AgentSidebarDrawerInner;
