import React, {useCallback, useEffect, useMemo, useRef, useState} from 'react';
import {Animated, Image, StyleSheet, View} from 'react-native';
import type {DayCell, DayMonth, DayOpened, DayPlace} from '../core/days';
import {continuity, useMotionPreference} from '../design/motion';
import {useTheme} from '../design/theme';
import {MotionPressable} from './MotionPressable';

const part = (value: number) => `${value * 100}%` as const;
const place = ({x, y, w, h}: DayPlace) => ({position: 'absolute', left: part(x), top: part(y), width: part(w), height: part(h)}) as const;

/**
 * 画好的一个月。点一天，圆圈留在原地，纸条从圆圈里长出来；点旁边收回去。
 * 圆圈和纸条是两张分开的图，位置由原生量好。
 */
export function MonthPicture({data, opened, busy, onCell, onTouch, onClose}: {
  data: DayMonth;
  opened: DayOpened | null;
  busy: boolean;
  onCell: (cell: DayCell) => void;
  /** 点了纸条上的哪一项；空的是整页手账 */
  onTouch: (id: string) => void;
  onClose: () => void;
}) {
  const tv = useTheme();
  const styles = useMemo(() => makeStyles(tv), [tv]);
  const reduceMotion = useMotionPreference();
  const grow = useRef(new Animated.Value(0)).current;
  // 收回去的时候还要用到刚才那一天。
  const [shown, setShown] = useState<DayOpened | null>(opened);
  const loaded = useRef(0);
  const wanted = useRef(opened);
  wanted.current = opened;

  const start = useCallback(() => {
    if (reduceMotion) return grow.setValue(1);
    Animated.spring(grow, {toValue: 1, stiffness: 260, damping: 21, mass: 0.9, useNativeDriver: true}).start();
  }, [grow, reduceMotion]);

  useEffect(() => {
    if (opened) {
      loaded.current = 0;
      grow.setValue(0);
      setShown(opened);
      return undefined;
    }
    if (reduceMotion) {
      setShown(null);
      return undefined;
    }
    const closing = Animated.timing(grow, {toValue: 0, duration: 190, easing: continuity, useNativeDriver: true});
    // 被打断也要收干净：纸条留在上面的话，整张月历都点不动。
    closing.start(() => { if (!wanted.current) setShown(null); });
    return () => closing.stop();
  }, [grow, opened, reduceMotion]);

  // 两张图都到了才开始，免得先长出一张空白的。已经在收了就不再长：长出来会把收的那一下打断。
  const ready = () => {
    loaded.current += 1;
    if (loaded.current === 2 && wanted.current) start();
  };
  const share = (range: number[], out: number[]) => grow.interpolate({inputRange: range, outputRange: out, extrapolateLeft: 'clamp', extrapolateRight: range[range.length - 1] === 1 && out[out.length - 1] === 1 ? 'extend' : 'clamp'});
  // 纸条从圆圈的中心长出来。写成数组：写成一句话的话，带小数的百分比会被读错。
  const from = (piece: DayPlace) => (shown
    ? [part((shown.ring.x + shown.ring.w / 2 - piece.x) / piece.w), part((shown.ring.y + shown.ring.h / 2 - piece.y) / piece.h), 0]
    : ['50%', '50%', 0]);

  return (
    <View style={styles.frame}>
      <Image source={{uri: data.image}} resizeMode="cover" resizeMethod="resize" fadeDuration={0} style={StyleSheet.absoluteFill} accessible={false} />
      {shown ? null : data.cells.map(cell => (
        <MotionPressable
          key={`${cell.day}-${cell.y}`}
          accessibilityRole="button"
          accessibilityLabel={cell.label}
          accessibilityState={{disabled: busy || cell.kind === 'past'}}
          disabled={busy || cell.kind === 'past'}
          feedback="none"
          onPress={() => onCell(cell)}
          style={place(cell)}
        />
      ))}
      {shown ? (
        <>
          <Animated.View style={[StyleSheet.absoluteFill, styles.veil, {opacity: share([0, 0.6], [0, 1])}]} />
          <MotionPressable accessibilityRole="button" accessibilityLabel="收起这一天" feedback="none" onPress={onClose} style={StyleSheet.absoluteFill} />
          <Animated.View
            pointerEvents="none"
            style={[place(shown.note), {opacity: share([0, 0.15], [0, 1]), transformOrigin: from(shown.note), transform: [{scale: share([0, 1], [0.22, 1])}]}]}
          >
            <Image source={{uri: shown.note.image}} fadeDuration={0} resizeMode="stretch" onLoad={ready} onError={ready} style={styles.whole}
              accessible accessibilityLabel={shown.words} accessibilityLiveRegion="polite" />
          </Animated.View>
          <Animated.View pointerEvents="none" style={[place(shown.ring), {opacity: share([0, 0.12], [0, 1]), transform: [{scale: share([0, 1], [0.86, 1])}]}]}>
            <Image source={{uri: shown.ring.image}} fadeDuration={0} resizeMode="stretch" onLoad={ready} onError={ready} style={styles.whole} accessible={false} />
          </Animated.View>
          {opened ? shown.touches.map(touch => (
            <MotionPressable key={touch.id || 'page'} accessibilityRole="button" accessibilityLabel={touch.label} disabled={busy} feedback="none"
              onPress={() => onTouch(touch.id)} style={place(touch)} />
          )) : null}
        </>
      ) : null}
    </View>
  );
}

function makeStyles(tv: ReturnType<typeof useTheme>) {
  return StyleSheet.create({
    // 画面一直是浅色的纸，盖在上面的一层也用纸色。
    frame: {width: '100%', aspectRatio: 3 / 4, borderRadius: tv.radius.md, overflow: 'hidden', backgroundColor: '#FAF7FA'},
    veil: {backgroundColor: 'rgba(251,248,250,0.78)'},
    whole: {width: '100%', height: '100%'},
  });
}
