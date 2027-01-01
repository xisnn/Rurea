import React, {useCallback, useEffect, useMemo, useState} from 'react';
import {StyleSheet, View} from 'react-native';
import {Switch, Text} from '../i18n/native';
import {agentClient} from '../core/agent';
import {pad2} from '../core/dateTimeFields';
import {blankForm, shiftMonth, type DayCell, type DayForm, type DayMonth, type DayOpened} from '../core/days';
import {saveImageToGallery} from '../core/fileSave';
import {HIG_ACTION_ROW} from '../design/higLayout';
import {switchColors} from '../design/switchColors';
import {useTheme} from '../design/theme';
import {BuddyJournal} from './BuddyJournal';
import {DateTimeFields} from './DateTimeFields';
import {DayEditor} from './DayEditor';
import {LineIcon} from './LineIcon';
import {MonthPicture} from './MonthPicture';
import {MotionPressable} from './MotionPressable';

/** 伙伴页的「日子」：今天以前是手账，今天以后是要记住的日子。普通对话没有手账，只有日子。 */
export function BuddyDays({id, journal, page: firstPage = false}: {id: string | null; journal: boolean; page?: boolean}) {
  const tv = useTheme();
  const c = tv.colors;
  const styles = useMemo(() => makeStyles(tv), [tv]);
  const [data, setData] = useState<DayMonth>();
  const [opened, setOpened] = useState<DayOpened | null>(null);
  const [form, setForm] = useState<DayForm | null>(null);
  // 看哪一天的整页手账；空字符串是最近的一页。
  const [page, setPage] = useState<string | null>(firstPage && journal ? '' : null);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState('');

  const work = useCallback(async (run: () => Promise<void>) => {
    setBusy(true);
    setNotice('');
    try {
      await run();
    } catch (e) {
      setNotice(String((e as Error).message));
    } finally {
      setBusy(false);
    }
  }, []);

  const load = useCallback(async (month?: string) => {
    const next = await agentClient.buddy<DayMonth>(id, 'dayMonth', month ? {month} : {});
    setOpened(null);
    setData(next);
  }, [id]);

  useEffect(() => { void work(() => load()); }, [load, work]);

  const settings = (next: Partial<Pick<DayMonth, 'on' | 'minutes'>>) => data && void work(async () => {
    setData(await agentClient.buddy<DayMonth>(id, 'daySettings', {on: data.on, minutes: data.minutes, ...next, month: data.month}));
  });

  const add = (day?: string) => data && setForm(blankForm(day ?? data.today, id && data.tellers.some(item => item.id === id) ? id : data.tellers[0]?.id ?? '', `${pad2(Math.floor(data.minutes / 60))}:${pad2(data.minutes % 60)}`));

  const tap = (cell: DayCell) => {
    if (cell.kind === 'nothing') return add(cell.day);
    void work(async () => {
      // 「接下来」里的那一天可能在后面的月份。
      if (data && cell.day.slice(0, 7) !== data.month) await load(cell.day.slice(0, 7));
      setOpened(await agentClient.buddy<DayOpened>(id, 'dayOpen', {day: cell.day}));
    });
  };

  const touch = (item: string) => {
    if (!item) return setPage(opened!.day);
    void work(async () => setForm(await agentClient.buddy<DayForm>(id, 'dayForm', {id: item})));
  };

  const save = () => data && void work(async () => {
    const {image} = await agentClient.buddy<{image: string}>(id, 'dayPicture', {month: data.month});
    const outcome = await saveImageToGallery(decodeURIComponent(image.replace(/^file:\/\//, '')), `手账-${data.month}.jpg`);
    setNotice(outcome.ok ? (outcome.where === '相册' ? '已存到相册' : outcome.where) : outcome.reason);
  });

  const button = (label: string, onPress: () => void, primary = false, disabled = false) => (
    <MotionPressable accessibilityRole="button" accessibilityLabel={label} accessibilityState={{disabled: busy || disabled}} disabled={busy || disabled}
      onPress={onPress} style={[styles.btn, primary ? styles.btnPrimary : null, busy || disabled ? styles.dim : null]}>
      <Text style={[styles.btnText, primary ? styles.btnTextPrimary : null]}>{label}</Text>
    </MotionPressable>
  );

  const turn = (label: string, icon: 'back' | 'forward', by: number, can?: boolean) => (
    <MotionPressable accessibilityRole="button" accessibilityLabel={label} accessibilityState={{disabled: !can || busy}} disabled={!can || busy} feedback="icon"
      onPress={() => data && void work(() => load(shiftMonth(data.month, by)))} style={[styles.turn, can ? null : styles.dim]}>
      <LineIcon name={icon} size={18} color={c.text} />
    </MotionPressable>
  );

  if (page !== null && id) {
    return <BuddyJournal id={id} view="page" day={page || undefined} onBack={() => { setPage(null); setOpened(null); void work(() => load(data?.month)); }} />;
  }

  return (
    <>
      <View style={styles.card}>
        <View style={styles.head}>
          {turn('上个月', 'back', -1, data?.earlier)}
          <Text raw style={styles.month} accessibilityLiveRegion="polite">{data?.month.replace('-', '.') ?? ''}</Text>
          {turn('下个月', 'forward', 1, data?.later)}
        </View>
        {data ? <MonthPicture data={data} opened={opened} busy={busy} onCell={tap} onTouch={touch} onClose={() => setOpened(null)} /> : <Text style={styles.empty}>{notice || '正在打开…'}</Text>}
        {data ? (
          <View style={styles.actions}>
            {button('记个日子', () => add(), true)}
            {data.pages ? button('存成图片', save) : null}
          </View>
        ) : null}
        {data?.pages ? <Text style={styles.hint}>存成图片只画到今天，要记住的日子不会带上</Text> : null}
        {data && notice ? <Text style={styles.notice} accessibilityLiveRegion="polite">{notice}</Text> : null}
      </View>

      {data ? (
        <View style={styles.card}>
          <View style={styles.switchRow}>
            <View style={styles.switchBody}>
              <Text style={styles.title}>日子快到时提醒</Text>
              <Text style={styles.hint}>订阅提前说一次，生日提前说一次、当天再说一次。挨着的几天合在一起说，一天最多一次</Text>
            </View>
            <Switch value={data.on} disabled={busy} {...switchColors(c, data.on)} accessibilityLabel={'日子快到时提醒' + (data.on ? ' · 开' : ' · 关')} onValueChange={on => settings({on})} />
          </View>
          {data.on ? (
            <DateTimeFields disabled={busy} fields={[{key: 'days', kind: 'time', label: '几点说', value: `${pad2(Math.floor(data.minutes / 60))}:${pad2(data.minutes % 60)}`, onChange: value => {
              const [hour, minute] = value.split(':').map(Number);
              settings({minutes: hour * 60 + minute});
            }}]} />
          ) : null}
          {data.on && data.quiet ? <Text style={styles.hint}>这个时间在安静时段里，会等安静时段过了再说</Text> : null}
          {data.on && !data.notified ? <Text style={styles.hint}>系统没有允许 Rurea 发通知，到时候只能在聊天里看到</Text> : null}
          <Text style={styles.hint}>只提醒，不替你付款，也不替你取消</Text>
        </View>
      ) : null}

      {journal && id ? <BuddyJournal id={id} view="settings" onWritten={day => setPage(day)} /> : null}

      {form && data ? (
        <DayEditor
          form={form}
          tellers={data.tellers}
          onClose={() => setForm(null)}
          onSave={async next => {
            await agentClient.buddy(id, 'dayKeep', next);
            setForm(null);
            void work(() => load(next.first.slice(0, 7) > data.month ? next.first.slice(0, 7) : data.month));
          }}
          onRemove={form.id ? async () => {
            await agentClient.buddy(id, 'dayRemove', {id: form.id});
            setForm(null);
            void work(() => load(data.month));
          } : undefined}
        />
      ) : null}
    </>
  );
}

function makeStyles(tv: ReturnType<typeof useTheme>) {
  const c = tv.colors;
  return StyleSheet.create({
    card: {
      padding: tv.space.md, borderRadius: tv.radius.lg, backgroundColor: c.bgRaised,
      borderWidth: StyleSheet.hairlineWidth, borderColor: c.border, gap: 10,
    },
    head: {flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between'},
    month: {color: c.text, fontSize: tv.type.sm + 1, fontWeight: '600', fontVariant: ['tabular-nums']},
    turn: {width: 44, height: 44, alignItems: 'center', justifyContent: 'center'},
    actions: {...HIG_ACTION_ROW},
    switchRow: {flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 12},
    switchBody: {flex: 1, gap: 2},
    title: {color: c.text, fontSize: tv.type.sm, fontWeight: '600'},
    hint: {color: c.textSecondary, fontSize: tv.type.xs, lineHeight: 18},
    empty: {color: c.textSecondary, fontSize: tv.type.sm, lineHeight: 21, textAlign: 'center', paddingVertical: 12},
    btn: {
      minHeight: 44, justifyContent: 'center', alignItems: 'center', borderRadius: tv.radius.md,
      borderWidth: StyleSheet.hairlineWidth, borderColor: c.border, backgroundColor: c.fillControl, paddingHorizontal: 14,
    },
    btnPrimary: {backgroundColor: c.brand, borderColor: c.brand},
    btnText: {color: c.text, fontSize: tv.type.sm, fontWeight: '600'},
    btnTextPrimary: {color: c.onBrand},
    dim: {opacity: 0.5},
    notice: {color: c.brand, fontSize: tv.type.xs + 0.5, fontWeight: '600', lineHeight: 19, textAlign: 'center'},
  });
}
