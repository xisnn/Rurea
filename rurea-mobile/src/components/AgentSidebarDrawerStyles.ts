/** 侧边栏的样式：标准风格和手绘风格。 */
import { StyleSheet } from 'react-native';
import { capsuleTextStyle, computeGlyphOpticalOffset } from '../rurea/capsuleOptics';
import { HAND_CLEAR, type HandLook } from '../design/handLook';
import { useTheme } from '../design/theme';
import { handFace, typography } from '../design/typography';

export const SESSION_GAP = 6;

type DrawerStyles = ReturnType<typeof makeDrawerStyles>;

/** 手绘风格：底色和边框清空（由 Ink 画），名字和小标题换成手写字；行与行之间改用细线分开。 */
export function handDrawerStyles(base: DrawerStyles, hand: HandLook): DrawerStyles {
  const bare = { backgroundColor: HAND_CLEAR, borderWidth: 0 } as const;
  const drawn = {
    panel: { ...base.panel, ...bare, borderRightWidth: 0, overflow: 'visible' },
    drawerBrandCol: { ...base.drawerBrandCol, flex: 0, flexShrink: 1, marginRight: 'auto' },
    drawerBrandName: { ...base.drawerBrandName, ...handFace, color: hand.ink, fontSize: 21, paddingRight: 10 },
    newChatCircle: { ...base.newChatCircle, ...bare },
    shortcutCard: { ...base.shortcutCard, ...bare, paddingHorizontal: 6 },
    quickInboxWrap: { ...base.quickInboxWrap, paddingBottom: 10 },
    quickInboxRow: { ...base.quickInboxRow, ...bare, overflow: 'visible' },
    quickInboxRowActive: {},
    quickInboxIcon: { ...base.quickInboxIcon, ...bare },
    sectionTitle: { ...base.sectionTitle, ...handFace, color: hand.soft, fontSize: 15.5 },
    sectionActionPill: bare,
    screensLinkBtn: bare,
    statusPill: bare,
    liveScreenBanner: { ...base.liveScreenBanner, ...bare, overflow: 'visible' },
    sessionListContent: { ...base.sessionListContent, flexGrow: 1 },
    sessionRow: { ...base.sessionRow, ...bare, overflow: 'visible' },
    sessionRowActive: {},
    // 行自己不再裁切，按下时的底色由这里收圆角。
    sessionItemMain: { ...base.sessionItemMain, borderRadius: 14 },
    footerWrap: { ...base.footerWrap, ...bare, borderTopWidth: 0 },
    settingsCircle: { ...base.settingsCircle, ...bare },
    settingsLabel: { ...base.settingsLabel, ...handFace, color: hand.ink, fontSize: 17 },
  };
  return { ...base, ...(drawn as unknown as Partial<DrawerStyles>) };
}

export function makeDrawerStyles(tv: ReturnType<typeof useTheme>) {
  const C = tv.colors;
  const shadowColor = tv.isDark ? '#09070E' : '#2E243B';
  return StyleSheet.create({
    overlay: {
      ...StyleSheet.absoluteFillObject,
      zIndex: 40,
      flexDirection: 'row',
    },
    overlayIdle: {
      opacity: 0,
    },
    panel: {
      height: '100%',
      backgroundColor: C.bg,
      borderTopRightRadius: tv.radius.sheet,
      borderBottomRightRadius: tv.radius.sheet,
      borderRightWidth: StyleSheet.hairlineWidth,
      borderRightColor: C.border,
      shadowColor,
      shadowOpacity: tv.isDark ? 0.45 : 0.16,
      shadowRadius: 22,
      shadowOffset: { width: 4, height: 0 },
      overflow: 'hidden',
    },
    drawerHeader: {
      flexDirection: 'row',
      alignItems: 'center',
      paddingLeft: 18,
      paddingRight: 10,
      paddingTop: 6,
      paddingBottom: 10,
      gap: 11,
    },
    drawerBrandCol: {
      flex: 1,
      minWidth: 0,
      justifyContent: 'center',
    },
    drawerBrandName: {
      color: C.text,
      ...typography.heading,
      textAlignVertical: 'center',
    },
    newChatHit: {
      width: 44,
      height: 44,
      borderRadius: 22,
      alignItems: 'center',
      justifyContent: 'center',
    },
    newChatCircle: {
      width: 38,
      height: 38,
      borderRadius: 19,
      backgroundColor: C.fillControl,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
      alignItems: 'center',
      justifyContent: 'center',
    },
    newChatPlus: {
      color: C.text,
      fontSize: 18,
      fontWeight: '500',
      includeFontPadding: false,
      textAlignVertical: 'center',
      transform: [{ translateY: computeGlyphOpticalOffset('＋').translateY }],
    },
    shortcutsRow: {
      flexDirection: 'row',
      paddingHorizontal: 12,
      paddingTop: 4,
      paddingBottom: 8,
      gap: 8,
    },
    shortcutCard: {
      flex: 1,
      height: 70,
      borderRadius: 14,
      backgroundColor: C.fillControl,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
      paddingHorizontal: 3,
      paddingVertical: 10,
      justifyContent: 'center',
      gap: 7,
      alignItems: 'center',
    },
    shortcutIcon: {
      color: C.text,
      fontSize: 19,
      fontWeight: '500',
      includeFontPadding: false,
    },
    shortcutLabel: {
      color: C.text,
      fontSize: tv.type.micro + 1,
      fontWeight: '600',
    },
    quickInboxWrap: {
      paddingHorizontal: 12,
      paddingBottom: 6,
    },
    quickInboxRow: {
      overflow: 'hidden',
      minHeight: 52,
      flexDirection: 'row',
      alignItems: 'center',
      gap: 10,
      paddingHorizontal: 12,
      paddingVertical: 7,
      borderRadius: tv.radius.md,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
      backgroundColor: C.bgRaised,
    },
    quickInboxRowActive: {
      backgroundColor: C.brandWash,
    },
    quickInboxIcon: {
      width: 28,
      height: 28,
      borderRadius: 9,
      backgroundColor: C.fillControl,
      alignItems: 'center',
      justifyContent: 'center',
    },
    quickInboxText: {
      flex: 1,
      minWidth: 0,
    },
    quickInboxTitle: {
      color: C.text,
      fontSize: tv.type.sm,
      fontWeight: '600',
    },
    quickInboxMeta: {
      color: C.textTertiary,
      fontSize: tv.type.micro,
      marginTop: 1,
    },
    quickInboxChevron: {
      color: C.textTertiary,
      fontSize: 18,
    },
    buddySection: {
      marginTop: 6,
      marginBottom: 6,
    },
    buddySectionEmpty: {
      marginBottom: 2,
    },
    sessionSection: {
      marginTop: 4,
    },
    sectionHead: {
      flexDirection: 'row',
      alignItems: 'center',
      justifyContent: 'space-between',
      paddingHorizontal: 8,
      paddingBottom: 5,
      minHeight: 32,
    },
    sectionHeadLeft: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: 6,
    },
    sectionTitle: {
      color: C.textTertiary,
      fontSize: tv.type.xs,
      fontWeight: '600',
      letterSpacing: 0.4,
    },
    sectionCount: {
      color: C.textTertiary,
      fontSize: tv.type.micro,
      fontVariant: ['tabular-nums'],
    },
    screensLinkBtn: {
      backgroundColor: C.brandWash,
    },
    screensLinkDot: {
      width: 6,
      height: 6,
      borderRadius: 3,
    },
    screensLinkText: {
      color: C.brand,
      fontWeight: '600',
    },
    liveScreenBanner: {
      overflow: 'hidden',
      flexDirection: 'row',
      alignItems: 'center',
      gap: 9,
      minHeight: 48,
      borderRadius: tv.radius.md,
      backgroundColor: C.bgRaised,
      paddingHorizontal: 12,
      paddingVertical: 8,
    },
    liveScreenBannerText: {
      flex: 1,
      minWidth: 0,
      justifyContent: 'center',
    },
    liveScreenChevron: {
      color: C.textTertiary,
      fontSize: 16,
      fontWeight: '500',
    },
    sessionList: {
      flex: 1,
    },
    sessionListContent: {
      paddingHorizontal: 12,
      paddingBottom: 14,
    },
    sessionGroup: {
      gap: SESSION_GAP,
    },
    sessionRow: {
      overflow: 'hidden',
      borderRadius: tv.radius.md,
      backgroundColor: C.bgRaised,
      paddingHorizontal: 10,
      paddingVertical: 5,
    },
    sessionRowActive: {
      backgroundColor: C.brandWash,
    },
    sessionItemRow: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: 2,
    },
    sessionItemMain: {
      flex: 1,
      minHeight: 54,
      justifyContent: 'center',
      marginLeft: -10,
      paddingLeft: 10,
      marginVertical: -5,
      paddingVertical: 5,
      paddingRight: 4,
    },
    sessionTitleRow: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: 7,
    },
    sessionDot: {
      width: 7,
      height: 7,
      borderRadius: 3.5,
      flexShrink: 0,
    },
    sessionTitle: {
      flex: 1,
      color: C.text,
      fontSize: tv.type.sm,
      fontWeight: '600',
    },
    sessionTitleActive: {
      color: C.brand,
    },
    sessionMeta: {
      color: C.textTertiary,
      fontSize: tv.type.micro,
      marginTop: 2,
      marginLeft: 14,
    },
    stackedRowTitle: {
      color: C.text,
      fontSize: tv.type.sm,
      fontWeight: '600',
    },
    stackedRowMeta: {
      color: C.textTertiary,
      fontSize: tv.type.micro,
      marginTop: 2,
    },
    sectionActionPill: {
      backgroundColor: C.fillControl,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
    },
    buddyRowMain: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: 10,
    },
    buddyRowText: {
      flex: 1,
      minWidth: 0,
      justifyContent: 'center',
    },
    moreActionBtn: {
      minHeight: 44,
      minWidth: 44,
      borderRadius: tv.radius.sm,
      alignItems: 'center',
      justifyContent: 'center',
      flexShrink: 0,
    },
    moreActionGlyph: {
      color: C.textTertiary,
      fontSize: 18,
      fontWeight: '700',
      includeFontPadding: false,
      textAlignVertical: 'center',
    },
    renameSavePill: {
      backgroundColor: C.brandWash,
    },
    renameSaveText: {
      color: C.brand,
      fontWeight: '600',
    },
    renameCancelPill: {
      backgroundColor: C.fillControl,
    },
    inlineActionPrimary: {
      color: C.brand,
      fontWeight: '600',
    },
    inlineActionMuted: {
      color: C.textTertiary,
      fontWeight: '500',
    },
    menuBackdrop: {
      flex: 1,
      justifyContent: 'flex-end',
    },
    menuSheet: {
      backgroundColor: C.surfaceElevated,
      borderTopLeftRadius: tv.radius.xl + 4,
      borderTopRightRadius: tv.radius.xl + 4,
      borderTopWidth: StyleSheet.hairlineWidth,
      borderColor: C.borderStrong,
      paddingHorizontal: tv.space.lg,
      paddingTop: tv.space.sm + 2,
      gap: 6,
      shadowColor,
      shadowOpacity: tv.isDark ? 0.4 : 0.16,
      shadowRadius: 18,
      shadowOffset: { width: 0, height: -4 },
    },
    menuHandle: {
      alignSelf: 'center',
      width: 36,
      height: 4,
      borderRadius: 2,
      backgroundColor: C.borderStrong,
      marginBottom: 6,
    },
    menuTitle: {
      color: C.text,
      fontSize: tv.type.base,
      fontWeight: '700',
    },
    menuMeta: {
      color: C.textTertiary,
      fontSize: tv.type.xs,
      marginBottom: 6,
    },
    menuActionList: {
      gap: 8,
    },
    menuActionRow: {
      overflow: 'hidden',
      minHeight: 48,
      borderRadius: tv.radius.md,
      backgroundColor: C.bgRaised,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
      paddingHorizontal: 16,
      justifyContent: 'center',
      alignItems: 'center',
    },
    menuActionPrimary: {
      ...capsuleTextStyle(tv.type.sm + 0.5),
      color: C.brand,
      fontWeight: '600',
    },
    menuActionDanger: {
      ...capsuleTextStyle(tv.type.sm + 0.5),
      color: C.danger,
      fontWeight: '600',
    },
    menuCancelRow: {
      minHeight: 46,
      borderRadius: tv.radius.md,
      backgroundColor: C.fillControl,
      paddingHorizontal: 16,
      justifyContent: 'center',
      alignItems: 'center',
      marginTop: 2,
    },
    menuCancelText: {
      ...capsuleTextStyle(tv.type.sm),
      color: C.textSecondary,
      fontWeight: '600',
    },
    renameRow: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: 4,
      paddingVertical: 2,
    },
    renameInput: {
      flex: 1,
      minHeight: 38,
      backgroundColor: C.surfaceElevated,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.borderStrong,
      borderRadius: tv.radius.xs,
      color: C.text,
      fontSize: tv.type.xs,
      paddingHorizontal: 8,
      paddingVertical: 6,
    },
    footerWrap: {
      borderTopWidth: StyleSheet.hairlineWidth,
      borderTopColor: C.border,
      backgroundColor: C.bg,
      flexDirection: 'row',
      alignItems: 'center',
      justifyContent: 'space-between',
      paddingHorizontal: 12,
      paddingTop: 8,
      gap: 8,
    },
    settingsEntry: {
      overflow: 'hidden',
      minHeight: 46,
      borderRadius: 14,
      flexDirection: 'row',
      alignItems: 'center',
      gap: 10,
      paddingHorizontal: 6,
      paddingRight: 12,
    },
    settingsCircle: {
      width: 32,
      height: 32,
      borderRadius: 16,
      backgroundColor: C.fillControl,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
      alignItems: 'center',
      justifyContent: 'center',
    },
    settingsLabel: {
      color: C.text,
      fontSize: tv.type.sm + 0.5,
      fontWeight: '600',
    },
    statusPill: {
      backgroundColor: C.fillControl,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
    },
    statusDot: {
      width: 6,
      height: 6,
      borderRadius: 3,
    },
    statusText: {
      fontWeight: '500',
    },
    muted: {
      opacity: 0.48,
    },
    // 只在手绘风格里用到的位置
    brandMark: { left: -4, right: 0, top: '50%', height: 13, marginTop: 2 },
    chosenEdge: { position: 'absolute', left: -3, top: 9, bottom: 9, width: 5, height: undefined },
    rowRule: { position: 'absolute', left: 6, right: 6, top: -SESSION_GAP / 2 - 2 },
    sectionRule: { marginHorizontal: 2, marginBottom: 6 },
    footerRule: { position: 'absolute', left: 8, right: 8, top: -2 },
  });
}
