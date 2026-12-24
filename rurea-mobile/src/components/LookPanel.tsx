/**
 * 「外观」里的界面风格：默认，或手绘。两张小图就是选项本身，点哪张用哪张。
 */
import React, { useMemo, useSyncExternalStore } from 'react';
import { StyleSheet, View } from 'react-native';
import { FOCUS_KEYS } from '../core/settingsFocus';
import { getInterfaceLookSnapshot, setInterfaceLook, subscribeInterfaceLook, supportsHandLook, type InterfaceLook } from '../core/interfaceLook';
import { handLookOf, HandScope } from '../design/handLook';
import { haptic } from '../design/haptics';
import { HIG_GROUP_RADIUS, HIG_INSET_MARGIN } from '../design/higLayout';
import { useTheme } from '../design/theme';
import { handFace } from '../design/typography';
import { Text } from '../i18n/native';
import { HandCard } from './HandCard';
import { InkBox, InkIcon, InkPaper, InkRound } from './Ink';
import { LineIcon } from './LineIcon';
import { MotionPressable as Pressable } from './MotionPressable';
import { useFocusHighlight } from './SettingsRows';
import { SectionLabel } from './ui';

const LOOKS: ReadonlyArray<{ id: InterfaceLook; name: string }> = [
  { id: 'standard', name: '默认' },
  { id: 'hand', name: '手绘' },
];

export function LookPanel() {
  const tv = useTheme();
  const styles = useMemo(() => makeStyles(tv), [tv]);
  const look = useSyncExternalStore(subscribeInterfaceLook, getInterfaceLookSnapshot, getInterfaceLookSnapshot);
  const highlight = useFocusHighlight(FOCUS_KEYS.INTERFACE_LOOK);
  if (!supportsHandLook) return null;
  return (
    <>
      <SectionLabel text="界面风格" />
      <HandCard style={styles.card}>
        {highlight.overlay}
        <View style={styles.row} accessibilityRole="radiogroup">
          {LOOKS.map(({ id, name }) => {
            const chosen = look === id;
            return (
              <Pressable
                key={id}
                testID={`interface-look-${id}`}
                feedback="scale"
                haptic={false}
                accessibilityRole="radio"
                accessibilityLabel={name}
                accessibilityState={{ checked: chosen }}
                onPress={() => { if (!chosen) void setInterfaceLook(id).then(() => haptic('tick')); }}
                style={styles.option}
              >
                <View style={[styles.preview, chosen && styles.previewChosen]}>
                  <HandScope value={id === 'hand' ? handLookOf(tv) : null}><MiniChat hand={id === 'hand'} /></HandScope>
                </View>
                <View style={styles.nameRow}>
                  <Text style={[styles.name, chosen && styles.nameChosen]}>{name}</Text>
                  {chosen ? <LineIcon name="check" size={14} color={tv.colors.brand} /> : null}
                </View>
              </Pressable>
            );
          })}
        </View>
        <Text style={styles.hint}>手绘会画聊天页、欢迎页、侧边栏和设置，其他页面不变。正文、审批和付款提示不变。</Text>
      </HandCard>
    </>
  );
}

/** 一页缩小的聊天：一句话、几行回复和输入框。 */
function MiniChat({ hand }: { hand: boolean }) {
  const tv = useTheme();
  const styles = useMemo(() => makeStyles(tv), [tv]);
  const colors = useMemo(() => handLookOf(tv), [tv]);
  return (
    <View style={styles.mini} pointerEvents="none" accessible={false} importantForAccessibility="no-hide-descendants">
      {hand ? <InkPaper sheet /> : null}
      <View style={[styles.miniBubble, hand && styles.bare]}>
        {hand ? <InkBox seed={5} radius={10} stroke={1.2} over={8} slip={2} lifted={false} fill={colors.bubble} /> : null}
        <Text style={[styles.miniText, hand && { ...handFace, fontSize: 13, color: colors.ink }]}>你好呀</Text>
      </View>
      <View style={[styles.miniLine, { width: '78%' }]} />
      <View style={[styles.miniLine, { width: '56%' }]} />
      <View style={[styles.miniComposer, hand && styles.bare]}>
        {hand ? <InkBox seed={9} radius={12} stroke={1.3} over={11} slip={2.2} /> : null}
        <View style={{ flex: 1 }} />
        <View style={[styles.miniSend, hand && styles.bare]}>
          {hand ? <InkRound seed={2} stroke={1} slip={1.4} lifted={false} fill={colors.mark} /> : null}
          {hand ? <InkIcon name="wave" size={12} color={colors.ink} stroke={1.1} /> : <LineIcon name="wave" size={11} color={tv.colors.onBrand} />}
        </View>
      </View>
    </View>
  );
}

function makeStyles(tv: ReturnType<typeof useTheme>) {
  const C = tv.colors;
  return StyleSheet.create({
    card: {
      marginHorizontal: HIG_INSET_MARGIN,
      padding: tv.space.md,
      gap: tv.space.md,
      borderRadius: HIG_GROUP_RADIUS,
      backgroundColor: C.surfaceElevated,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
      overflow: 'hidden',
    },
    row: { flexDirection: 'row', gap: tv.space.md },
    option: { flex: 1, gap: tv.space.sm },
    preview: { borderRadius: tv.radius.md, borderWidth: 2, borderColor: C.border, overflow: 'hidden' },
    previewChosen: { borderColor: C.brand },
    nameRow: { flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 5, minHeight: 22 },
    name: { color: C.textSecondary, fontSize: tv.type.sm + 0.5, fontWeight: '500' },
    nameChosen: { color: C.brand, fontWeight: '600' },
    hint: { color: C.textTertiary, fontSize: tv.type.xs + 0.5, lineHeight: 18 },
    mini: { height: 132, padding: 12, gap: 8, backgroundColor: C.bg },
    miniBubble: { alignSelf: 'flex-end', paddingHorizontal: 10, paddingVertical: 4, borderRadius: 10, backgroundColor: C.bubbleUser, borderWidth: StyleSheet.hairlineWidth, borderColor: C.bubbleUserBorder },
    miniText: { color: C.text, fontSize: 11.5, lineHeight: 17 },
    miniLine: { height: 4, borderRadius: 2, backgroundColor: C.bgHover },
    miniComposer: { marginTop: 'auto', height: 34, flexDirection: 'row', alignItems: 'center', paddingHorizontal: 7, borderRadius: 12, backgroundColor: C.surfaceElevated, borderWidth: StyleSheet.hairlineWidth, borderColor: C.borderStrong },
    miniSend: { width: 20, height: 20, borderRadius: 10, alignItems: 'center', justifyContent: 'center', backgroundColor: C.brand },
    bare: { backgroundColor: 'transparent', borderWidth: 0 },
  });
}
