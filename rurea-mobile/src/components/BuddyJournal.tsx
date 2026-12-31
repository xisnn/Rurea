import React, {useCallback, useEffect, useMemo, useState} from 'react';
import {Image, StyleSheet, View} from 'react-native';
import {Switch, Text} from '../i18n/native';
import {agentClient} from '../core/agent';
import {pad2} from '../core/dateTimeFields';
import {saveImageToGallery} from '../core/fileSave';
import {HIG_ACTION_ROW} from '../design/higLayout';
import {switchColors} from '../design/switchColors';
import {useTheme} from '../design/theme';
import {CollapsibleDrawer} from './CollapsibleDrawer';
import {DateTimeFields} from './DateTimeFields';
import {ImageViewer} from './ImageViewer';
import {LineIcon} from './LineIcon';
import {MotionPressable} from './MotionPressable';
import {useDialog} from './RureaDialog';

interface Line {
  /** `title`、`end`，或第几件事 */
  key: string;
  text: string;
  hidden: boolean;
}
interface Journal {
  on: boolean;
  /** 每天几点写：零点起的分钟数 */
  minutes: number;
  /** 上次没写成的原因 */
  note: string;
  today: string;
  /** 有手账的日子，新的在前 */
  days: string[];
  page?: {day: string; image: string; lines: Line[]};
  notice?: string;
}

/** 伙伴页的「手账」：开关、翻看、划掉不想留的话、存成图片。画面由原生画好，屏幕上看到的就是存下来的那一张。 */
export function BuddyJournal({id}: {id: string}) {
  const tv = useTheme();
  const c = tv.colors;
  const styles = useMemo(() => makeStyles(tv), [tv]);
  const showDialog = useDialog();
  const [data, setData] = useState<Journal>();
  const [busy, setBusy] = useState<'' | 'write' | 'other'>('');
  const [notice, setNotice] = useState('');
  const [editing, setEditing] = useState(false);
  const [viewing, setViewing] = useState(false);

  const run = useCallback(async (action: string, input: object = {}, kind: 'write' | 'other' = 'other') => {
    setBusy(kind);
    setNotice('');
    try {
      const next = await agentClient.buddy<Journal>(id, action, input);
      setData(next);
      setNotice(next.notice ?? '');
    } catch (e) {
      setNotice(String((e as Error).message));
    } finally {
      setBusy('');
    }
  }, [id]);

  useEffect(() => { void run('journal'); }, [run]);

  const page = data?.page;
  const at = page ? data.days.indexOf(page.day) : -1;
  const time = data ? `${pad2(Math.floor(data.minutes / 60))}:${pad2(data.minutes % 60)}` : '';
  const settings = (next: Partial<Pick<Journal, 'on' | 'minutes'>>) =>
    data && void run('journalSettings', {on: data.on, minutes: data.minutes, ...next});

  const write = () => {
    const start = () => void run('journalWrite', {}, 'write');
    if (!data?.days.includes(data.today)) return start();
    showDialog('重写今天这一页？', '现在这一页会被新的替换，划掉过的话也会回来。', [
      {text: '取消', style: 'cancel'},
      {text: '重写', onPress: start},
    ]);
  };

  const remove = () =>
    page && showDialog('删除这一页？', '这一天的手账会删掉，不能恢复。', [
      {text: '取消', style: 'cancel'},
      {text: '删除', style: 'destructive', onPress: () => void run('journalDelete', {day: page.day})},
    ]);

  const save = async () => {
    if (!page) return;
    setBusy('other');
    const outcome = await saveImageToGallery(decodeURIComponent(page.image.replace(/^file:\/\//, '')), `手账-${page.day}.jpg`);
    setBusy('');
    setNotice(outcome.ok ? (outcome.where === '相册' ? '已存到相册' : outcome.where) : outcome.reason);
  };

  const button = (label: string, onPress: () => void, primary = false, disabled = false) => (
    <MotionPressable
      key={label}
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{disabled: Boolean(busy) || disabled}}
      disabled={Boolean(busy) || disabled}
      onPress={onPress}
      style={[styles.btn, primary ? styles.btnPrimary : null, busy || disabled ? styles.dim : null]}
    >
      <Text style={[styles.btnText, primary ? styles.btnTextPrimary : null]}>{label}</Text>
    </MotionPressable>
  );

  const turn = (label: string, icon: 'back' | 'forward', day?: string) => (
    <MotionPressable
      accessibilityRole="button"
      accessibilityLabel={label}
      accessibilityState={{disabled: !day || Boolean(busy)}}
      disabled={!day || Boolean(busy)}
      feedback="icon"
      onPress={() => day && void run('journal', {day})}
      style={[styles.turn, day ? null : styles.dim]}
    >
      <LineIcon name={icon} size={18} color={c.text} />
    </MotionPressable>
  );

  return (
    <>
      <View style={styles.card}>
        <View style={styles.switchRow}>
          <View style={styles.switchBody}>
            <Text style={styles.title}>每日手账</Text>
            <Text style={styles.hint}>每天写一页，记下和你聊的、帮你做的事。只看和这位伙伴的对话，私密的不看</Text>
          </View>
          <Switch
            value={Boolean(data?.on)}
            disabled={!data || Boolean(busy)}
            {...switchColors(c, Boolean(data?.on))}
            accessibilityLabel={'每日手账' + (data?.on ? ' · 开' : ' · 关')}
            onValueChange={on => settings({on})}
          />
        </View>
        {data?.on ? (
          <DateTimeFields
            disabled={Boolean(busy)}
            fields={[{key: 'journal', kind: 'time', label: '每天几点写', value: time, onChange: value => {
              const [hour, minute] = value.split(':').map(Number);
              settings({minutes: hour * 60 + minute});
            }}]}
          />
        ) : null}
        <Text style={styles.hint}>写一页会用你设置的模型一次，当天的对话会发给它。没聊天的日子不写，也不用模型</Text>
        {data?.on && data.note ? <Text style={styles.hint}>上次没写成 · {data.note}</Text> : null}
      </View>

      <View style={styles.card}>
        {page ? (
          <>
            <View style={styles.pageHead}>
              {turn('前一页', 'back', data.days[at + 1])}
              <Text raw style={styles.pageDay} accessibilityLiveRegion="polite">{page.day.replace(/-/g, '.')}</Text>
              {turn('后一页', 'forward', at > 0 ? data.days[at - 1] : undefined)}
            </View>
            <MotionPressable accessibilityRole="imagebutton" accessibilityLabel="放大这一页" feedback="none" onPress={() => setViewing(true)}>
              <Image
                source={{uri: page.image}}
                resizeMode="cover"
                resizeMethod="resize"
                accessibilityLabel={page.lines.filter(line => !line.hidden).map(line => line.text).join('，')}
                style={styles.picture}
              />
            </MotionPressable>
            <View style={styles.actions}>
              {button('存成图片', () => void save(), true)}
              {button('删除这一页', remove)}
            </View>
            <CollapsibleDrawer title="划掉几句" open={editing} disabled={Boolean(busy)} onToggle={() => setEditing(!editing)}
              accessibilityLabel={editing ? '收起' : '选择要划掉的话'} style={styles.drawer}>
              <View style={styles.lines}>
                <Text style={styles.hint}>发给别人之前，点一下不想留的那句。再点一下就回来</Text>
                {page.lines.map(line => (
                  <MotionPressable
                    key={line.key}
                    accessibilityRole="checkbox"
                    accessibilityLabel={line.text}
                    accessibilityState={{checked: line.hidden, disabled: Boolean(busy)}}
                    disabled={Boolean(busy)}
                    onPress={() => void run('journalHide', {day: page.day, key: line.key, hidden: !line.hidden})}
                    style={styles.line}
                  >
                    <Text raw style={[styles.lineText, line.hidden ? styles.crossed : null]}>{line.text}</Text>
                  </MotionPressable>
                ))}
              </View>
            </CollapsibleDrawer>
          </>
        ) : (
          <Text style={styles.empty}>{data ? '还没有手账。打开开关，今晚就有第一页' : '正在打开…'}</Text>
        )}
        {busy === 'write' ? <Text style={styles.empty} accessibilityLiveRegion="polite">正在写…</Text>
          : button(data?.days.includes(data.today) ? '重写今天这一页' : '现在就写今天这一页', write, false, !data)}
        {notice ? <Text style={styles.notice} accessibilityLiveRegion="polite">{notice}</Text> : null}
      </View>

      <ImageViewer visible={viewing && Boolean(page)} images={page ? [{id: page.image, uri: page.image}] : []} onClose={() => setViewing(false)} />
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
    switchRow: {flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 12},
    switchBody: {flex: 1, gap: 2},
    title: {color: c.text, fontSize: tv.type.sm, fontWeight: '600'},
    hint: {color: c.textSecondary, fontSize: tv.type.xs, lineHeight: 18},
    pageHead: {flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between'},
    pageDay: {color: c.text, fontSize: tv.type.sm + 1, fontWeight: '600', fontVariant: ['tabular-nums']},
    turn: {width: 44, height: 44, alignItems: 'center', justifyContent: 'center'},
    picture: {width: '100%', aspectRatio: 3 / 4, borderRadius: tv.radius.md, backgroundColor: c.fillControl},
    actions: {...HIG_ACTION_ROW},
    drawer: {borderRadius: tv.radius.md, borderWidth: StyleSheet.hairlineWidth, borderColor: c.border, padding: 0, gap: 0},
    lines: {padding: tv.space.md, gap: 6},
    line: {minHeight: 44, justifyContent: 'center', paddingVertical: 6},
    lineText: {color: c.text, fontSize: tv.type.sm, lineHeight: 21},
    crossed: {color: c.textFaint, textDecorationLine: 'line-through'},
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
