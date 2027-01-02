import React, {useMemo, useState} from 'react';
import {StyleSheet, View} from 'react-native';
import {Switch, Text} from '../i18n/native';
import {describeDate} from '../core/dateTimeFields';
import {aheadChoices, DAY_REPEATS, settleForm, toldTooLate, type DayForm, type DayTeller} from '../core/days';
import {HIG_ACTION_ROW} from '../design/higLayout';
import {switchColors} from '../design/switchColors';
import {useTheme} from '../design/theme';
import {DateTimeFields} from './DateTimeFields';
import {MotionModal, SheetContentScrollView, SheetPanel, SheetScrim} from './MotionModal';
import {MotionPressable} from './MotionPressable';
import {ThemedTextInput} from './ThemedTextInput';

/** 改一个日子。日期和金额由原生再核对一遍，看不懂的会直接说出来。 */
export function DayEditor({form: first, tellers, onSave, onRemove, onClose}: {
  form: DayForm;
  tellers: DayTeller[];
  onSave: (form: DayForm) => Promise<void>;
  onRemove?: () => Promise<void>;
  onClose: () => void;
}) {
  const tv = useTheme();
  const c = tv.colors;
  const styles = useMemo(() => makeStyles(tv), [tv]);
  const [form, setForm] = useState(first);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState('');
  const set = (change: Partial<DayForm>) => setForm(now => settleForm({...now, ...change}));

  const work = async (run: () => Promise<void>) => {
    if (busy) return;
    setBusy(true);
    setNotice('');
    try {
      await run();
    } catch (e) {
      setNotice(String((e as Error).message));
      setBusy(false);
    }
  };

  const chip = (label: string, chosen: boolean, choose: () => void, raw = false) => (
    <MotionPressable
      key={label}
      accessibilityRole="radio"
      accessibilityLabel={label}
      accessibilityState={{checked: chosen, disabled: busy}}
      disabled={busy}
      onPress={choose}
      style={[styles.chip, chosen ? styles.chipOn : null]}
    >
      <Text raw={raw} style={[styles.chipText, chosen ? styles.chipTextOn : null]}>{label}</Text>
    </MotionPressable>
  );

  const field = (label: string, value: string, placeholder: string, maxLength: number, change: (text: string) => void) => (
    <View style={styles.block}>
      <Text style={styles.label}>{label}</Text>
      <ThemedTextInput accessibilityLabel={label} value={value} placeholder={placeholder} placeholderTextColor={c.textFaint} maxLength={maxLength}
        editable={!busy} onChangeText={change} style={styles.input} />
    </View>
  );

  const toggle = (label: string, hint: string, on: boolean, change: (on: boolean) => void, disabled = false) => (
    <View style={styles.switchRow}>
      <View style={styles.switchBody}>
        <Text style={styles.title}>{label}</Text>
        {hint ? <Text style={styles.hint}>{hint}</Text> : null}
      </View>
      <Switch value={on} disabled={busy || disabled} {...switchColors(c, on)} accessibilityLabel={label + (on ? ' · 开' : ' · 关')} onValueChange={change} />
    </View>
  );

  const teller = tellers.find(item => item.id === form.teller) ?? tellers[0];
  const empty = !form.name.trim();
  const skipped = form.skip.filter(day => day !== first.first);

  return (
    <MotionModal visible transparent sheet statusBarTranslucent onRequestClose={onClose}>
      <View style={styles.backdrop} accessibilityViewIsModal onAccessibilityEscape={onClose}>
        <SheetScrim color={c.scrim} />
        <MotionPressable feedback="none" style={StyleSheet.absoluteFill} onPress={onClose} accessible={false} />
        <SheetPanel style={styles.sheet}>
          <View style={styles.handle} />
          <View style={styles.header}>
            <Text accessibilityRole="header" style={styles.heading}>{first.id ? '改一改' : '记个日子'}</Text>
            <MotionPressable accessibilityRole="button" accessibilityLabel="关闭" onPress={onClose} style={styles.close}>
              <Text style={styles.closeText}>✕</Text>
            </MotionPressable>
          </View>
          <SheetContentScrollView keyboardShouldPersistTaps="handled" contentContainerStyle={styles.body}>
            {field('名字', form.name, '妈妈生日、视频会员…', 20, name => set({name}))}
            <View style={styles.block}>
              <Text style={styles.label}>多久一次</Text>
              <View style={styles.chips} accessibilityRole="radiogroup">
                {DAY_REPEATS.map(item => chip(item.label, form.repeat === item.value, () => set({repeat: item.value})))}
              </View>
            </View>
            <DateTimeFields disabled={busy} fields={[
              {key: 'first', kind: 'date', label: '下一次', value: form.first, onChange: date => set({first: date})},
              ...(form.at ? [{key: 'at', kind: 'time' as const, label: '几点', value: form.at, onChange: (at: string) => set({at})}] : []),
            ]} />
            {toggle('写上几点', '', Boolean(form.at), on => set({at: on ? '09:00' : ''}))}
            {first.id && form.repeat !== 'ONCE' && form.repeat === first.repeat && form.first === first.first ? toggle('跳过这一次', `${describeDate(first.first, new Date())}不算，以后照常`, form.skip.includes(first.first),
              on => set({skip: on ? [...form.skip, first.first] : form.skip.filter(day => day !== first.first)})) : null}
            {skipped.length ? (
              <View style={styles.block}>
                <Text style={styles.label}>已经跳过的，点一下恢复</Text>
                <View style={styles.chips}>{skipped.map(day => chip(describeDate(day, new Date()), true, () => set({skip: form.skip.filter(other => other !== day)})))}</View>
              </View>
            ) : null}
            {form.repeat === 'YEAR' ? toggle('按农历算', '每年按农历的同一天，日期由程序算', form.lunar, lunar => set({lunar})) : null}
            {field('多少钱（选填）', form.amount, '比如 25 元', 24, amount => set({amount}))}
            <View style={styles.block}>
              <Text style={styles.label}>提前几天说</Text>
              <View style={styles.chips} accessibilityRole="radiogroup">
                {aheadChoices(form.repeat, form.ahead).map(days => chip(days ? `${days} 天` : '不提前', form.ahead === days, () => set({ahead: days})))}
              </View>
            </View>
            {toggle('当天说一次', toldTooLate(form) ? `${form.tell} 才说，那时这件事已经开始了。可以提前说` : form.ahead ? '' : '不提前说，就在当天说', form.onTheDay, onTheDay => set({onTheDay}), form.ahead === 0)}
            {tellers.length > 1 ? (
              <>
                <View style={styles.block}>
                  <Text style={styles.label}>谁来说</Text>
                  <View style={styles.chips} accessibilityRole="radiogroup">
                    {tellers.map(item => <React.Fragment key={item.id}>{chip(item.name, teller?.id === item.id, () => set({teller: item.id}), true)}</React.Fragment>)}
                  </View>
                </View>
                {toggle(`只告诉 ${teller?.name ?? ''}`, '开着时，别的伙伴看不到', form.only, only => set({only}))}
              </>
            ) : null}
          </SheetContentScrollView>
          {notice ? <Text style={styles.notice} accessibilityLiveRegion="polite">{notice}</Text> : null}
          <View style={styles.actions}>
            {onRemove ? (
              <MotionPressable accessibilityRole="button" accessibilityLabel="删掉这个日子" accessibilityState={{disabled: busy}} disabled={busy}
                onPress={() => void work(onRemove)} style={[styles.btn, styles.btnDanger, busy ? styles.dim : null]}>
                <Text style={[styles.btnText, {color: c.danger}]}>删掉</Text>
              </MotionPressable>
            ) : null}
            <MotionPressable accessibilityRole="button" accessibilityLabel="记下" accessibilityState={{disabled: busy || empty}} disabled={busy || empty}
              onPress={() => void work(() => onSave({...form, name: form.name.trim(), teller: teller?.id ?? ''}))}
              style={[styles.btn, styles.btnPrimary, busy || empty ? styles.dim : null]}>
              <Text style={[styles.btnText, {color: c.onBrand}]}>记下</Text>
            </MotionPressable>
          </View>
        </SheetPanel>
      </View>
    </MotionModal>
  );
}

function makeStyles(tv: ReturnType<typeof useTheme>) {
  const c = tv.colors;
  return StyleSheet.create({
    backdrop: {flex: 1, justifyContent: 'flex-end'},
    sheet: {
      maxHeight: '88%', backgroundColor: c.surfaceElevated, paddingHorizontal: tv.space.lg, paddingTop: tv.space.sm + 2, paddingBottom: tv.space.xl,
      borderTopLeftRadius: tv.radius.xl + 4, borderTopRightRadius: tv.radius.xl + 4, borderTopWidth: StyleSheet.hairlineWidth, borderColor: c.border, gap: tv.space.md,
    },
    handle: {alignSelf: 'center', width: 36, height: 4, borderRadius: 2, backgroundColor: c.borderStrong},
    header: {flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between'},
    heading: {color: c.text, fontSize: tv.type.lg, fontWeight: '700'},
    close: {width: 44, height: 44, alignItems: 'center', justifyContent: 'center'},
    closeText: {color: c.textSecondary, fontSize: 15, fontWeight: '700'},
    body: {gap: tv.space.md, paddingBottom: tv.space.sm},
    block: {gap: 6},
    label: {color: c.textSecondary, fontSize: tv.type.xs, fontWeight: '600'},
    input: {
      minHeight: 44, color: c.text, backgroundColor: c.bg, borderColor: c.borderStrong, borderWidth: StyleSheet.hairlineWidth, borderRadius: tv.radius.md,
      paddingHorizontal: 12, paddingVertical: 9, fontSize: tv.type.sm,
    },
    chips: {flexDirection: 'row', flexWrap: 'wrap', gap: 8},
    chip: {
      minHeight: 44, justifyContent: 'center', paddingHorizontal: 14, borderRadius: tv.radius.md, borderWidth: StyleSheet.hairlineWidth,
      borderColor: c.border, backgroundColor: c.fillControl,
    },
    chipOn: {borderColor: c.brand, backgroundColor: c.brandWash},
    chipText: {color: c.text, fontSize: tv.type.sm},
    chipTextOn: {color: c.brand, fontWeight: '600'},
    switchRow: {flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 12, minHeight: 44},
    switchBody: {flex: 1, gap: 2},
    title: {color: c.text, fontSize: tv.type.sm, fontWeight: '600'},
    hint: {color: c.textSecondary, fontSize: tv.type.xs, lineHeight: 18},
    notice: {color: c.danger, fontSize: tv.type.xs + 0.5, fontWeight: '600', lineHeight: 19},
    actions: {...HIG_ACTION_ROW},
    btn: {
      minHeight: 44, justifyContent: 'center', alignItems: 'center', borderRadius: tv.radius.md, borderWidth: StyleSheet.hairlineWidth,
      borderColor: c.border, backgroundColor: c.fillControl, paddingHorizontal: 18,
    },
    btnPrimary: {backgroundColor: c.brand, borderColor: c.brand, flexGrow: 1},
    btnDanger: {backgroundColor: c.dangerWash},
    btnText: {fontSize: tv.type.sm, fontWeight: '600'},
    dim: {opacity: 0.5},
  });
}
