import React, {useMemo, useState} from 'react';
import {Image, StyleSheet, View} from 'react-native';
import {Text} from '../i18n/native';
import {agentClient} from '../core/agent';
import type {DayCardData, DayForm, DayOfferItem} from '../core/days';
import {useTheme} from '../design/theme';
import {DayEditor} from './DayEditor';
import {HandCard} from './HandCard';
import {MotionPressable} from './MotionPressable';

/** 聊天里的日子卡片：伙伴想记下的，点了「记下」才算数；或者快到了，提一句。 */
export const DayCard = React.memo(function DayCard({session, card, onCalendar, onAsk}: {
  session: string;
  card: DayCardData;
  onCalendar?: () => void;
  onAsk?: (text: string) => void;
}) {
  const tv = useTheme();
  const styles = useMemo(() => makeStyles(tv), [tv]);
  const [busy, setBusy] = useState('');
  const [notice, setNotice] = useState('');
  const [editing, setEditing] = useState<DayOfferItem | null>(null);

  const answer = async (id: string, input: {answer: 'yes' | 'no' | 'seen'; form?: DayForm}) => {
    await agentClient.buddy(session, 'dayCard', {run: card.run, id, ...input});
  };
  const tap = async (id: string, input: {answer: 'yes' | 'no' | 'seen'}) => {
    if (busy) return;
    setBusy(id || 'card');
    setNotice('');
    try {
      await answer(id, input);
    } catch (e) {
      setNotice(String((e as Error).message));
    } finally {
      setBusy('');
    }
  };

  const button = (label: string, onPress: () => void, primary = false) => (
    <MotionPressable key={label} accessibilityRole="button" accessibilityLabel={label} accessibilityState={{disabled: Boolean(busy)}} disabled={Boolean(busy)} feedback="button"
      onPress={onPress} style={[styles.btn, primary ? styles.btnPrimary : null, busy ? styles.dim : null]}>
      <Text style={[styles.btnText, primary ? styles.btnTextPrimary : null]}>{label}</Text>
    </MotionPressable>
  );
  const icon = (uri: string, size: number) => <Image source={{uri}} style={{width: size, height: size}} fadeDuration={0} accessible={false} />;
  const row = (label: string, value: string) => (
    <View key={label} style={styles.row}>
      <Text style={styles.rowLabel}>{label}</Text>
      <Text raw style={styles.rowValue}>{value}</Text>
    </View>
  );

  if (card.kind === 'told') {
    return (
      <HandCard style={styles.card}>
        {card.groups.map(group => (
          <View key={group.date} style={styles.group}>
            <View style={styles.groupHead}>
              <Text raw style={styles.date}>{group.date}</Text>
              <Text raw style={styles.left}>{group.left}</Text>
            </View>
            {group.rows.map(item => (
              <View key={item.name} style={styles.item}>
                {icon(item.icon, 26)}
                <View style={styles.itemBody}>
                  <Text raw style={styles.itemName}>{item.name}</Text>
                  {item.more ? <Text raw style={styles.hint}>{item.more}</Text> : null}
                </View>
                {item.money ? <Text raw style={styles.money}>{item.money}</Text> : null}
              </View>
            ))}
          </View>
        ))}
        {card.total ? (
          <View style={[styles.groupHead, styles.total]}>
            <Text style={styles.date}>一共</Text>
            <Text raw style={styles.left}>{card.total}</Text>
          </View>
        ) : null}
        <View style={styles.actions}>
          {card.seen ? null : button('知道了', () => void tap('', {answer: 'seen'}), true)}
          {card.gift && onAsk ? button('帮我想想礼物', () => onAsk(card.gift)) : null}
          {onCalendar ? button('看日历', onCalendar) : null}
        </View>
        {card.seen ? <Text raw style={styles.hint}>{card.after}</Text> : null}
        {notice ? <Text style={styles.notice} accessibilityLiveRegion="polite">{notice}</Text> : null}
      </HandCard>
    );
  }

  return (
    <>
      {card.offers.map(item => (
        <HandCard key={item.id} style={[styles.card, item.state === 'declined' || item.state === 'moved' ? styles.declined : null]}>
          <View style={styles.head}>
            <View style={styles.tag}>{icon(item.icon, 34)}</View>
            <View style={styles.itemBody}>
              <Text raw style={styles.name}>{item.name}</Text>
              <Text raw style={styles.line}>{item.line}</Text>
              {item.before ? <Text style={styles.hint}>{`原来是 ${item.before}`}</Text> : null}
            </View>
          </View>
          {item.state === 'open' && !item.remove ? (
            <View>
              {row('下一次', item.next)}
              {item.skipped ? row('跳过', item.skipped) : null}
              {row('什么时候说', item.telling)}
              {row('谁来说', item.teller)}
              {item.only ? row('只告诉', item.teller) : null}
            </View>
          ) : null}
          {item.unheard ? <Text raw style={styles.warn}>{item.unheard}</Text> : null}
          {item.state === 'open' ? (
            <View style={styles.actions}>
              {button(item.remove ? '删掉' : '记下', () => void tap(item.id, {answer: 'yes'}), true)}
              {item.remove ? null : button('改一改', () => setEditing(item))}
              {button(item.remove ? '留着' : '不用了', () => void tap(item.id, {answer: 'no'}))}
            </View>
          ) : item.state === 'kept' && !item.remove && onCalendar ? <View style={styles.actions}>{button('看日历', onCalendar)}</View> : null}
          <Text raw style={styles.hint} accessibilityLiveRegion="polite">{item.after}</Text>
          {notice ? <Text style={styles.notice} accessibilityLiveRegion="polite">{notice}</Text> : null}
        </HandCard>
      ))}
      {editing ? (
        <DayEditor
          form={editing.form}
          tellers={card.tellers}
          onClose={() => setEditing(null)}
          onSave={async form => {
            await answer(editing.id, {answer: 'yes', form});
            setEditing(null);
          }}
        />
      ) : null}
    </>
  );
});

function makeStyles(tv: ReturnType<typeof useTheme>) {
  const c = tv.colors;
  return StyleSheet.create({
    card: {
      marginTop: tv.space.sm, padding: tv.space.md + 2, borderRadius: tv.radius.lg, backgroundColor: c.surfaceElevated,
      borderWidth: StyleSheet.hairlineWidth, borderColor: c.border, gap: 10,
    },
    declined: {opacity: 0.6},
    head: {flexDirection: 'row', alignItems: 'center', gap: 12},
    tag: {width: 48, height: 48, borderRadius: tv.radius.md, backgroundColor: c.brandWash, alignItems: 'center', justifyContent: 'center'},
    name: {color: c.text, fontSize: tv.type.base + 1, fontWeight: '700'},
    line: {color: c.textSecondary, fontSize: tv.type.sm, lineHeight: 20},
    row: {
      minHeight: 40, flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', gap: 16, paddingVertical: 8,
      borderBottomWidth: StyleSheet.hairlineWidth, borderColor: c.border,
    },
    rowLabel: {color: c.textSecondary, fontSize: tv.type.sm},
    rowValue: {flexShrink: 1, color: c.text, fontSize: tv.type.sm, fontWeight: '600', textAlign: 'right'},
    group: {gap: 8},
    groupHead: {flexDirection: 'row', alignItems: 'baseline', justifyContent: 'space-between', gap: 12},
    date: {color: c.textSecondary, fontSize: tv.type.sm},
    left: {color: c.brand, fontSize: tv.type.base + 1, fontWeight: '700'},
    item: {minHeight: 30, flexDirection: 'row', alignItems: 'center', gap: 10},
    itemBody: {flex: 1, minWidth: 0},
    itemName: {color: c.text, fontSize: tv.type.sm + 1, fontWeight: '600'},
    money: {color: c.text, fontSize: tv.type.sm + 1, fontVariant: ['tabular-nums']},
    total: {paddingTop: 10, borderTopWidth: StyleSheet.hairlineWidth, borderColor: c.border},
    actions: {flexDirection: 'row', flexWrap: 'wrap', gap: 8},
    btn: {
      minHeight: 44, justifyContent: 'center', alignItems: 'center', borderRadius: tv.radius.md, borderWidth: StyleSheet.hairlineWidth,
      borderColor: c.border, backgroundColor: c.fillControl, paddingHorizontal: 16,
    },
    btnPrimary: {backgroundColor: c.brand, borderColor: c.brand, paddingHorizontal: 26},
    btnText: {color: c.text, fontSize: tv.type.sm, fontWeight: '600'},
    btnTextPrimary: {color: c.onBrand},
    dim: {opacity: 0.5},
    hint: {color: c.textSecondary, fontSize: tv.type.xs, lineHeight: 18},
    warn: {color: c.warning ?? c.brand, fontSize: tv.type.xs + 0.5, fontWeight: '600', lineHeight: 19},
    notice: {color: c.danger, fontSize: tv.type.xs + 0.5, fontWeight: '600', lineHeight: 19},
  });
}
