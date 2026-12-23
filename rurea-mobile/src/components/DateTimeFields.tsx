import React, { useMemo, useRef, useState } from 'react';
import { StyleSheet, View, type ScrollView } from 'react-native';
import { Text } from '../i18n/native';

import {
  describeDate, monthCells, nudgeMinute, pad2, parseDateText, parseTimeText, toDateText,
} from '../core/dateTimeFields';
import { useTheme } from '../design/theme';
import { LineIcon } from './LineIcon';
import { MotionCollapse } from './MotionCollapse';
import { MotionPressable as Pressable } from './MotionPressable';

export interface DateTimeFieldDef {
  key: string;
  kind: 'date' | 'time';
  /** 字段名，也是读屏标签 */
  label: string;
  value: string;
  onChange: (value: string) => void;
}

const WEEK_HEAD = ['一', '二', '三', '四', '五', '六', '日'];
const HOURS = Array.from({ length: 24 }, (_, hour) => pad2(hour));
const MINUTES = Array.from({ length: 12 }, (_, step) => pad2(step * 5));

/** 一排日期 / 时刻按钮，点开在下方就地选，不用手打；同一时间只展开一个。 */
export function DateTimeFields({ fields, disabled = false, scrollRef }: {
  fields: readonly DateTimeFieldDef[];
  disabled?: boolean;
  /** 所在的滚动区（本组件在末尾时才传）：面板展开时跟着滚到底，不用再手动往下找。 */
  scrollRef?: React.RefObject<ScrollView | null>;
}) {
  const tv = useTheme();
  const styles = useMemo(() => makeStyles(tv), [tv]);
  const [openKey, setOpenKey] = useState<string | null>(null);
  // 收起动画期间仍显示刚才那一个面板。
  const lastKey = useRef<string | null>(null);
  if (openKey) lastKey.current = openKey;
  const shown = fields.find(field => field.key === (openKey ?? lastKey.current));
  const open = !disabled && fields.some(field => field.key === openKey);

  // 滚动指令会赶在新内容上屏之前执行，立刻滚只能滚到旧的底部，所以晚两帧。
  const followPanel = () => {
    if (open) requestAnimationFrame(() => requestAnimationFrame(() => scrollRef?.current?.scrollToEnd({ animated: false })));
  };

  return (
    <View onLayout={scrollRef && followPanel}>
      <View style={styles.fieldRow}>
        {fields.map(field => {
          const active = open && field.key === openKey;
          const text = field.kind === 'date' ? describeDate(field.value, new Date()) : field.value;
          return (
            <View key={field.key} style={field.kind === 'date' ? styles.dateField : styles.timeField}>
              <Text style={styles.label}>{field.label}</Text>
              <Pressable
                accessibilityRole="button"
                accessibilityLabel={`${field.label} ${text}`}
                accessibilityState={{ expanded: active, disabled }}
                disabled={disabled}
                onPress={() => setOpenKey(active ? null : field.key)}
                style={[styles.field, active && styles.fieldActive, disabled && styles.disabled]}
              >
                <LineIcon
                  name={field.kind === 'date' ? 'calendar' : 'clock'}
                  size={17}
                  color={active ? tv.colors.brand : tv.colors.textSecondary}
                />
                <Text style={[styles.fieldText, active && styles.fieldTextActive]} numberOfLines={1}>{text}</Text>
              </Pressable>
            </View>
          );
        })}
      </View>
      <MotionCollapse open={open}>
        <View style={styles.panel}>
          {shown?.kind === 'date' ? (
            <MonthPanel
              key={shown.key}
              value={shown.value}
              styles={styles}
              onPick={value => { shown.onChange(value); setOpenKey(null); }}
            />
          ) : shown ? (
            <TimePanel key={shown.key} value={shown.value} styles={styles} onPick={shown.onChange} />
          ) : null}
        </View>
      </MotionCollapse>
    </View>
  );
}

type Styles = ReturnType<typeof makeStyles>;

function MonthPanel({ value, styles, onPick }: { value: string; styles: Styles; onPick: (value: string) => void }) {
  const tv = useTheme();
  const today = new Date();
  const todayText = toDateText(today);
  const start = parseDateText(value) ?? today;
  const [month, setMonth] = useState({ year: start.getFullYear(), index: start.getMonth() });
  const turn = (by: number) => {
    const next = new Date(month.year, month.index + by, 1);
    setMonth({ year: next.getFullYear(), index: next.getMonth() });
  };
  const atFirstMonth = month.year === today.getFullYear() && month.index === today.getMonth();
  const cells = monthCells(month.year, month.index);
  const weeks = Array.from({ length: cells.length / 7 }, (_, week) => cells.slice(week * 7, week * 7 + 7));
  return (
    <>
      <View style={styles.monthHead}>
        <Pressable accessibilityRole="button" accessibilityLabel="上个月" disabled={atFirstMonth}
          accessibilityState={{ disabled: atFirstMonth }} feedback="icon" onPress={() => turn(-1)}
          style={[styles.monthTurn, atFirstMonth && styles.disabled]}>
          <LineIcon name="back" size={18} color={tv.colors.text} />
        </Pressable>
        <Text style={styles.monthTitle} accessibilityLiveRegion="polite">{month.year}年{month.index + 1}月</Text>
        <Pressable accessibilityRole="button" accessibilityLabel="下个月" feedback="icon" onPress={() => turn(1)} style={styles.monthTurn}>
          <LineIcon name="forward" size={18} color={tv.colors.text} />
        </Pressable>
      </View>
      <View style={styles.week}>
        {WEEK_HEAD.map(day => <Text key={day} style={styles.weekHead}>{day}</Text>)}
      </View>
      {weeks.map((week, row) => (
        <View key={row} style={styles.week}>
          {week.map((day, col) => {
            if (!day) return <View key={col} style={styles.dayCell} />;
            const past = day < todayText;
            const selected = day === value;
            return (
              <Pressable key={col} accessibilityRole="button" accessibilityLabel={describeDate(day, today)}
                accessibilityState={{ selected, disabled: past }} disabled={past} feedback="none"
                onPress={() => onPick(day)} style={styles.dayCell}>
                <View style={[styles.dayDisc, day === todayText && styles.dayToday, selected && styles.daySelected]}>
                  <Text style={[styles.dayText, past && styles.dayPast, selected && styles.dayTextSelected]}>
                    {Number(day.slice(8))}
                  </Text>
                </View>
              </Pressable>
            );
          })}
        </View>
      ))}
    </>
  );
}

function TimePanel({ value, styles, onPick }: { value: string; styles: Styles; onPick: (value: string) => void }) {
  const [hour, minute] = parseTimeText(value) ? value.split(':') : ['09', '00'];
  const grid = (items: string[], current: string, unit: string, pick: (item: string) => void) => (
    <View style={styles.timeGrid}>
      {items.map(item => {
        const selected = item === current;
        return (
          <View key={item} style={styles.timeCell}>
            <Pressable accessibilityRole="button" accessibilityLabel={`${Number(item)} ${unit}`}
              accessibilityState={{ selected }} feedback="none" onPress={() => pick(item)}
              style={[styles.timeChip, selected && styles.daySelected]}>
              <Text style={[styles.timeText, selected && styles.dayTextSelected]}>{item}</Text>
            </Pressable>
          </View>
        );
      })}
    </View>
  );
  return (
    <>
      <Text style={styles.label}>小时</Text>
      {grid(HOURS, hour, '点', next => onPick(`${next}:${minute}`))}
      <View style={styles.minuteHead}>
        <Text style={[styles.label, styles.minuteLabel]}>分钟</Text>
        <Pressable accessibilityRole="button" accessibilityLabel="早 1 分钟" feedback="button"
          onPress={() => onPick(nudgeMinute(value, -1))} hitSlop={6} style={styles.nudge}>
          <Text style={styles.nudgeText}>−1</Text>
        </Pressable>
        <Text style={styles.minuteValue} accessibilityLiveRegion="polite">{hour}:{minute}</Text>
        <Pressable accessibilityRole="button" accessibilityLabel="晚 1 分钟" feedback="button"
          onPress={() => onPick(nudgeMinute(value, 1))} hitSlop={6} style={styles.nudge}>
          <Text style={styles.nudgeText}>+1</Text>
        </Pressable>
      </View>
      {grid(MINUTES, minute, '分', next => onPick(`${hour}:${next}`))}
    </>
  );
}

function makeStyles(tv: ReturnType<typeof useTheme>) {
  const C = tv.colors;
  return StyleSheet.create({
    fieldRow: { flexDirection: 'row', gap: 8 },
    dateField: { flex: 1.5 },
    timeField: { flex: 1 },
    label: { color: C.textTertiary, fontSize: tv.type.sm, marginBottom: 6 },
    field: {
      minHeight: 44, flexDirection: 'row', alignItems: 'center', gap: 8, paddingHorizontal: 12, borderRadius: 12,
      borderWidth: 1, borderColor: C.border, backgroundColor: C.bgRaised,
    },
    fieldActive: { borderColor: C.brand, backgroundColor: C.brandWash },
    fieldText: { flexShrink: 1, color: C.text, fontSize: tv.type.sm + 1, fontVariant: ['tabular-nums'] },
    fieldTextActive: { color: C.brand },
    disabled: { opacity: 0.4 },
    panel: { marginTop: 8, padding: 12, borderRadius: 16, backgroundColor: C.bgRaised, borderWidth: StyleSheet.hairlineWidth, borderColor: C.border },
    monthHead: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', marginBottom: 4 },
    monthTurn: { width: 40, height: 40, alignItems: 'center', justifyContent: 'center' },
    monthTitle: { color: C.text, fontSize: tv.type.base, fontWeight: '600' },
    week: { flexDirection: 'row' },
    weekHead: { flex: 1, textAlign: 'center', color: C.textTertiary, fontSize: tv.type.xs, paddingVertical: 4 },
    dayCell: { flex: 1, height: 42, alignItems: 'center', justifyContent: 'center' },
    dayDisc: { width: 36, height: 36, borderRadius: 18, alignItems: 'center', justifyContent: 'center', borderWidth: 1, borderColor: 'transparent' },
    dayToday: { borderColor: C.borderStrong },
    daySelected: { backgroundColor: C.brand, borderColor: C.brand },
    dayText: { color: C.text, fontSize: tv.type.sm + 1, fontVariant: ['tabular-nums'] },
    dayPast: { color: C.textFaint },
    dayTextSelected: { color: C.onBrand, fontWeight: '600' },
    timeGrid: { flexDirection: 'row', flexWrap: 'wrap', marginHorizontal: -3 },
    timeCell: { width: `${100 / 6}%`, padding: 3 },
    timeChip: { height: 38, borderRadius: 10, alignItems: 'center', justifyContent: 'center', backgroundColor: C.fillControl },
    timeText: { color: C.text, fontSize: tv.type.sm + 1, fontVariant: ['tabular-nums'] },
    minuteHead: { flexDirection: 'row', alignItems: 'center', gap: 8, marginTop: 10, marginBottom: 6 },
    minuteLabel: { flex: 1, marginBottom: 0 },
    minuteValue: { minWidth: 48, textAlign: 'center', color: C.text, fontSize: tv.type.base, fontWeight: '600', fontVariant: ['tabular-nums'] },
    nudge: { minWidth: 44, height: 32, borderRadius: 16, alignItems: 'center', justifyContent: 'center', backgroundColor: C.fillControl },
    nudgeText: { color: C.brand, fontSize: tv.type.sm, fontWeight: '600' },
  });
}
