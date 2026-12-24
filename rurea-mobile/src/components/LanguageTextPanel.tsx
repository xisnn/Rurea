/**
 * 「外观与品牌」页最上面的一张卡：看着预览调字号、换语言。
 * 换语言分两步：预览里的字先散开，等它们看不见了再真正切换全 App，
 * 整页重画的那一下就藏在中间，不会卡住动画。
 */
import React, { useEffect, useMemo, useRef, useState } from 'react';
import { AccessibilityInfo, Animated, BackHandler, Easing, StyleSheet, View } from 'react-native';
import { FOCUS_KEYS } from '../core/settingsFocus';
import { subscribeSettingsTouch } from '../core/tapPoint';
import { useDisplayName } from '../core/useBrand';
import { HIG_GROUP_RADIUS, HIG_INSET_MARGIN, HIG_ROW_PADDING_H } from '../design/higLayout';
import { haptic } from '../design/haptics';
import { MOTION, useMotionPreference } from '../design/motion';
import { useTheme } from '../design/theme';
import { typography } from '../design/typography';
import { Text, tr, useUiSettings } from '../i18n/native';
import { setTextSize, setUiLanguage, UI_LANGUAGES, type TextSize, type UiLanguage } from '../i18n/uiSettings';
import { Landscape, landscapeHeight } from './Landscape';
import { LETTERS_OUT_MS, LetterBlurWarmUp, LetterSwap } from './LetterSwap';
import { LineIcon } from './LineIcon';
import { HandCard } from './HandCard';
import { MotionPressable as Pressable } from './MotionPressable';
import { useFocusHighlight } from './SettingsRows';
import { SlideSegmented } from './SlideSegmented';

const TEXT_SIZE_OPTIONS: Array<{ value: TextSize; label: string; glyph: { text: string; size: number } }> = [
  { value: 'standard', label: '标准', glyph: { text: 'A', size: 14 } },
  { value: 'large', label: '大', glyph: { text: 'A', size: 17 } },
  { value: 'extra', label: '特大', glyph: { text: 'A', size: 20 } },
];

export function LanguageTextPanel() {
  const tv = useTheme();
  const styles = useMemo(() => makeStyles(tv), [tv]);
  const reduced = useMotionPreference();
  const { language, textSize } = useUiSettings();
  const displayName = useDisplayName();
  const [width, setWidth] = useState(0);
  const [menuOpen, setMenuOpen] = useState(false);
  const [leaving, setLeaving] = useState(false);
  const [run, setRun] = useState(0);
  const [warm, setWarm] = useState(false);
  const sizeHighlight = useFocusHighlight(FOCUS_KEYS.TEXT_SIZE);
  const languageHighlight = useFocusHighlight(FOCUS_KEYS.LANGUAGE);
  const switching = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  useEffect(() => () => clearTimeout(switching.current), []);
  useEffect(() => {
    if (!menuOpen || warm || reduced) return;
    const timer = setTimeout(() => setWarm(true), MOTION.enter + 40);
    return () => clearTimeout(timer);
  }, [menuOpen, reduced, warm]);

  const choose = (next: UiLanguage) => {
    setMenuOpen(false);
    haptic('tick');
    clearTimeout(switching.current);
    const swap = () => {
      void setUiLanguage(next).catch(() => undefined);
      setLeaving(false);
      setRun(count => count + 1);
      AccessibilityInfo.announceForAccessibility?.(UI_LANGUAGES.find(item => item.id === next)!.name);
    };
    if (next === language) setRun(count => count + 1);
    else if (reduced) swap();
    else {
      setLeaving(true);
      switching.current = setTimeout(swap, LETTERS_OUT_MS);
    }
  };

  const current = UI_LANGUAGES.find(item => item.id === language)!;
  return (
    <HandCard over style={styles.card} onLayout={({ nativeEvent }) => setWidth(nativeEvent.layout.width)}>
      <View style={[styles.preview, { paddingBottom: landscapeHeight(width || 340) + tv.space.md }]}>
        <View style={styles.bubble}>
          <LetterSwap text={tr('明天要带伞吗？')} leaving={leaving} style={styles.ask} />
        </View>
        <Text raw style={styles.name}>{displayName}</Text>
        <LetterSwap text={tr('要带。明天下午两点起有小雨，傍晚就停。')} leaving={leaving} style={styles.answer} />
        {warm ? <LetterBlurWarmUp /> : null}
        <Landscape language={language} run={run} width={width} dark={tv.isDark} />
      </View>
      <View style={styles.row}>
        {sizeHighlight.overlay}
        <LetterSwap text={tr('字号')} leaving={leaving} style={styles.label} containerStyle={styles.labelBox} />
        <SlideSegmented<TextSize>
          options={TEXT_SIZE_OPTIONS}
          value={textSize}
          itemWidth={48}
          onChange={next => { void setTextSize(next).catch(() => undefined); }}
          accessibilityLabel="字号"
        />
      </View>
      <View style={styles.row}>
        {languageHighlight.overlay}
        <LetterSwap text={tr('语言')} leaving={leaving} style={styles.label} containerStyle={styles.labelBox} />
        <Pressable
          feedback="button"
          accessibilityRole="button"
          accessibilityLabel={`${tr('语言')} ${current.name}`}
          accessibilityState={{ expanded: menuOpen }}
          onPress={() => { haptic('tick'); setMenuOpen(true); }}
          style={styles.pill}
        >
          <LetterSwap text={current.name} leaving={leaving} style={styles.pillText} />
          <LineIcon name="globe" size={17} color={tv.colors.brand} />
        </Pressable>
      </View>
      <LanguageMenu open={menuOpen} language={language} onChoose={choose} onClose={() => setMenuOpen(false)} />
    </HandCard>
  );
}

/** 从语言按钮的位置弹出；碰别处或按返回键就收起。 */
function LanguageMenu({ open, language, onChoose, onClose }: {
  open: boolean; language: UiLanguage; onChoose: (next: UiLanguage) => void; onClose: () => void;
}) {
  const tv = useTheme();
  const styles = useMemo(() => makeStyles(tv), [tv]);
  const reduced = useMotionPreference();
  const progress = useRef(new Animated.Value(0)).current;
  const [mounted, setMounted] = useState(false);
  const inside = useRef(false);
  const close = useRef(onClose);
  close.current = onClose;
  if (open && !mounted) setMounted(true);

  useEffect(() => {
    if (!mounted) return;
    if (reduced) {
      progress.setValue(open ? 1 : 0);
      if (!open) setMounted(false);
      return;
    }
    const animation = Animated.timing(progress, {
      toValue: open ? 1 : 0, duration: open ? MOTION.enter : MOTION.exit, easing: Easing.out(Easing.cubic), useNativeDriver: true,
    });
    animation.start(({ finished }) => { if (finished && !open) setMounted(false); });
    return () => animation.stop();
  }, [mounted, open, progress, reduced]);

  useEffect(() => {
    if (!open) return;
    const stopListening = subscribeSettingsTouch(() => {
      // 按下先到菜单自己，再到页面；落在菜单里的这一下不算「别处」。
      if (inside.current) inside.current = false;
      else close.current();
    });
    const back = BackHandler.addEventListener('hardwareBackPress', () => { close.current(); return true; });
    return () => { stopListening(); back.remove(); };
  }, [open]);

  if (!mounted) return null;
  return (
    <Animated.View
      accessibilityRole="menu"
      accessibilityViewIsModal
      pointerEvents={open ? 'auto' : 'none'}
      onTouchStart={() => { inside.current = true; }}
      style={[styles.menu, {
        opacity: progress,
        transform: [
          { translateY: progress.interpolate({ inputRange: [0, 1], outputRange: [10, 0] }) },
          { scale: progress.interpolate({ inputRange: [0, 1], outputRange: [0.92, 1] }) },
        ],
      }]}
    >
      {UI_LANGUAGES.map(({ id, name }) => (
        <Pressable
          key={id}
          feedback="row"
          accessibilityRole="menuitem"
          accessibilityLabel={name}
          accessibilityState={{ selected: id === language }}
          onPress={() => onChoose(id)}
          style={styles.menuItem}
        >
          <Text raw style={styles.menuText}>{name}</Text>
          {id === language ? <LineIcon name="check" size={17} color={tv.colors.brand} /> : null}
        </Pressable>
      ))}
    </Animated.View>
  );
}

function makeStyles(tv: ReturnType<typeof useTheme>) {
  const C = tv.colors;
  return StyleSheet.create({
    card: {
      marginTop: tv.space.md,
      marginHorizontal: HIG_INSET_MARGIN,
      borderRadius: HIG_GROUP_RADIUS,
      backgroundColor: C.surfaceElevated,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
      // 菜单可以高过这张卡，也要盖住下面的内容。
      zIndex: 1,
    },
    preview: {
      padding: HIG_ROW_PADDING_H, borderTopLeftRadius: HIG_GROUP_RADIUS, borderTopRightRadius: HIG_GROUP_RADIUS, overflow: 'hidden',
    },
    bubble: {
      alignSelf: 'flex-end', maxWidth: '88%', paddingHorizontal: tv.space.lg, paddingVertical: tv.space.sm + 2,
      borderRadius: tv.radius.bubble, backgroundColor: C.bubbleUser, borderWidth: StyleSheet.hairlineWidth, borderColor: C.bubbleUserBorder,
    },
    ask: { ...typography.body, color: C.text },
    name: { ...typography.meta, color: C.textSecondary, fontWeight: '500', marginTop: tv.space.md, marginBottom: tv.space.xs },
    answer: { ...typography.reply, color: C.text },
    row: {
      minHeight: 60, flexDirection: 'row', alignItems: 'center', gap: tv.space.md,
      paddingHorizontal: HIG_ROW_PADDING_H, paddingVertical: tv.space.sm, borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: C.border,
    },
    labelBox: { flex: 1 },
    label: { color: C.text, fontSize: tv.type.base, lineHeight: tv.type.base * 1.4 },
    pill: {
      minHeight: 44, flexDirection: 'row', alignItems: 'center', gap: tv.space.sm, paddingHorizontal: tv.space.lg,
      borderRadius: 22, backgroundColor: C.fillControl,
    },
    pillText: { color: C.text, fontSize: tv.type.sm, lineHeight: tv.type.sm * 1.4, fontWeight: '500' },
    menu: {
      position: 'absolute', right: HIG_ROW_PADDING_H - 4, bottom: tv.space.sm, minWidth: 176, padding: 6, borderRadius: 18,
      backgroundColor: C.surfaceElevated, borderWidth: StyleSheet.hairlineWidth, borderColor: C.borderStrong,
      shadowColor: '#1E172B', shadowOpacity: 0.16, shadowRadius: 14, shadowOffset: { width: 0, height: 5 }, elevation: 6,
      transformOrigin: 'right bottom',
    },
    menuItem: { minHeight: 46, flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: tv.space.md, paddingHorizontal: 12, borderRadius: 12 },
    menuText: { color: C.text, fontSize: tv.type.base },
  });
}
