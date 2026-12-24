import React, { useEffect, useMemo, useRef, useState } from 'react';
import { Animated, AppState, Easing, Image, Platform, requireNativeComponent, StyleSheet, View, type ColorValue, type ImageSourcePropType, type ViewProps } from 'react-native';

import { MotionPressable } from './MotionPressable';
import { RUREA_AVATAR_TIMING, resolveAvatarAuraTone, type RureaAvatarMood } from '../core/rureaAvatarMotion';
import { brandArt, sketchPaperFor } from '../core/brandArt';
import { useTheme } from '../design/theme';
import { useReduceMotion } from '../design/useReduceMotion';
import { useBrandAvatar, useBrandIdentity, useDisplayName } from '../core/useBrand';
import { subscribeTouchStart } from '../core/tapPoint';
import { tr, useUiSettings } from '../i18n/native';
import { avatars, BuddyAvatar, useBuddyAvatar } from './BuddyAvatar';

interface AvatarStageProps extends ViewProps {
  /** 要画会动的简笔画时是哪一位 */
  sketch?: string;
  mood: RureaAvatarMood;
  /** 闲置一阵了：简笔画只剩眨眼，画好的头像停下 */
  resting: boolean;
  /** 页面被盖住：完全不画 */
  paused: boolean;
  animated: boolean;
  /** 点过几次；每加一次就回应一下 */
  taps: number;
  /** 圆形头像的外径（含边框） */
  disc: number;
  ringColor: ColorValue;
  accentColor: ColorValue;
  washColor: ColorValue;
  flowerColor: ColorValue;
  paperTop?: ColorValue;
  paperLow?: ColorValue;
}

/** 头像外圈的手绘动效由原生画（`RureaAvatarStageView`），动作在 `ChatAvatarMotion` 里算。 */
const NativeAvatarStage =
  Platform?.OS === 'android' && typeof requireNativeComponent === 'function'
    ? requireNativeComponent<AvatarStageProps>('RureaAvatarStage')
    : null;

/** 小花、短线和省略号画在头像两侧，超出头像自己的方框这么多。 */
const STAGE_BLEED = { x: 22, y: 2 };

/** 闲置一阵后休息：碰一下聊天页、开始任务或回到前台就重新动起来。 */
function useIdleRest(enabled: boolean, busy: boolean, resumeTick: number): boolean {
  const [resting, setResting] = useState(false);
  useEffect(() => {
    if (!enabled || busy) {
      setResting(false);
      return;
    }
    let timer: ReturnType<typeof setTimeout> | undefined;
    const wake = () => {
      clearTimeout(timer);
      setResting(false);
      timer = setTimeout(() => setResting(true), RUREA_AVATAR_TIMING.idleRestMs);
    };
    wake();
    const unsubscribe = subscribeTouchStart(wake);
    return () => {
      clearTimeout(timer);
      unsubscribe();
    };
  }, [busy, enabled, resumeTick]);
  return enabled && !busy && resting;
}

/** 静态头像垫底，动图叠在上面；休息时动图淡出后卸载，不再一帧帧解码。 */
function LiveFace({ still, live, moving, style, label }: {
  still: ImageSourcePropType;
  live: ImageSourcePropType;
  moving: boolean;
  style: { width: number; height: number; borderRadius: number };
  label?: string;
}) {
  const fade = useRef(new Animated.Value(moving ? 1 : 0)).current;
  const [mounted, setMounted] = useState(moving);
  useEffect(() => {
    if (moving) setMounted(true);
    const animation = Animated.timing(fade, {
      toValue: moving ? 1 : 0, duration: 320, useNativeDriver: true, isInteraction: false,
    });
    animation.start(({ finished }) => { if (finished && !moving) setMounted(false); });
    return () => animation.stop();
  }, [fade, moving]);
  return (
    <>
      <Image source={still} style={style} resizeMode="cover" accessibilityLabel={label} />
      {(moving || mounted) && live !== still ? (
        <Animated.View pointerEvents="none" style={[StyleSheet.absoluteFillObject, { opacity: fade }]}>
          <Image source={live} style={style} resizeMode="cover" />
        </Animated.View>
      ) : null}
    </>
  );
}

export interface RureaLiveAvatarProps {
  variant?: 'hero' | 'compact';
  size?: number;
  active?: boolean;
  /** 大头像的样子。未传时按 `active` 取「正在想」或「平时」。 */
  mood?: RureaAvatarMood;
  visible?: boolean;
  unconfigured?: boolean;
  statusDotColor?: string;
  onTap?: () => void;
  accessibilityLabel?: string;
  accessibilityHint?: string;
  imageAccessibilityLabel?: string;
  /** 当前伙伴的头像值。未传时继续使用当前品牌头像。 */
  avatarValue?: string;
  reduceMotionOverride?: boolean;
}

export function RureaLiveAvatar({
  variant = 'hero',
  size,
  active: activeProp = false,
  mood = activeProp ? 'thinking' : 'idle',
  visible = true,
  unconfigured = false,
  statusDotColor,
  onTap,
  accessibilityLabel,
  accessibilityHint,
  imageAccessibilityLabel: imageLabel,
  avatarValue,
  reduceMotionOverride,
}: RureaLiveAvatarProps) {
  const { colors: C, isDark } = useTheme();
  const { brand } = useBrandIdentity();
  const active = mood !== 'idle' && mood !== 'done';
  useUiSettings();
  const imageAccessibilityLabel = imageLabel && tr(imageLabel);
  const brandAvatar = useBrandAvatar();
  const buddyAvatar = useBuddyAvatar(avatarValue);
  const legacyBuddyAvatar = avatarValue && avatars[avatarValue] ? avatarValue : undefined;
  const avatar = buddyAvatar ?? brandAvatar;
  const sketch = legacyBuddyAvatar ? null : avatar.sketch;
  const paper = sketchPaperFor(sketch, isDark);
  const displayName = useDisplayName();
  const systemReduceMotion = useReduceMotion();
  const reduceMotion = reduceMotionOverride ?? systemReduceMotion;
  const shouldAnimate = !reduceMotion;

  const isHero = variant === 'hero';
  const stageSize = size ?? (isHero ? 96 : 22);
  const discSize = isHero ? Math.round(stageSize * 0.74) : stageSize;
  const frameSize = isHero ? discSize + 4 : discSize;

  const tone = useMemo(
    () => resolveAvatarAuraTone(active ? 'active' : unconfigured ? 'unconfigured' : 'idle'),
    [active, unconfigured],
  );
  const ringColor = C[tone.ringRole];
  const haloColor = C[tone.haloRole];
  const compactDotSize = useMemo(() => Math.max(6, Math.round(stageSize * 0.36)), [stageSize]);

  const tapBlink = useRef(new Animated.Value(0)).current;
  const [taps, setTaps] = useState(0);

  // Compact active aura driver
  const activePulse = useRef(new Animated.Value(0)).current;

  // 前后台切换恢复节拍：Android Fabric 在后台切回或页面复现后可能丢失循环驱动，强制归零重启。
  const [resumeTick, setResumeTick] = useState(0);
  const appStateRef = useRef<string>(typeof AppState?.currentState === 'string' ? AppState.currentState : 'active');
  useEffect(() => {
    if (!shouldAnimate || typeof AppState?.addEventListener !== 'function') return;
    const sub = AppState.addEventListener('change', (nextState) => {
      const wasActive = appStateRef.current === 'active';
      appStateRef.current = nextState;
      if (!wasActive && nextState === 'active') {
        setResumeTick((tick) => tick + 1);
      }
    });
    return () => sub?.remove?.();
  }, [shouldAnimate]);

  const resting = useIdleRest(isHero && shouldAnimate && visible, active, resumeTick);
  // 小头像的脉动；大头像外圈由原生画，不在这里
  useEffect(() => {
    if (isHero) return;
    if (!shouldAnimate || !visible || !active) {
      activePulse.stopAnimation?.();
      activePulse.setValue(0);
      return;
    }

    activePulse.stopAnimation?.();
    activePulse.setValue(0);
    const pulseLoop = Animated.loop(
      Animated.timing(activePulse, {
        toValue: 1,
        duration: RUREA_AVATAR_TIMING.activePulseCycleMs,
        easing: Easing.out(Easing.cubic),
        useNativeDriver: true,
        isInteraction: false,
      }),
      { resetBeforeIteration: true },
    );
    pulseLoop.start();
    return () => {
      pulseLoop.stop();
    };
  }, [active, activePulse, isHero, resumeTick, shouldAnimate, visible]);

  const handleHeroTap = () => {
    if (shouldAnimate) {
      setTaps((count) => count + 1);
      tapBlink.setValue(0);
      Animated.sequence([
        Animated.timing(tapBlink, {
          toValue: 1,
          duration: 75,
          easing: Easing.out(Easing.cubic),
          useNativeDriver: true,
        }),
        Animated.timing(tapBlink, {
          toValue: 0,
          duration: Math.max(95, RUREA_AVATAR_TIMING.tapBlinkMs - 75),
          easing: Easing.in(Easing.cubic),
          useNativeDriver: true,
        }),
      ]).start();
    }
    onTap?.();
  };

  if (!isHero) {
    const auraScale = activePulse.interpolate({ inputRange: [0, 1], outputRange: [0.95, 1.34] });
    const auraOpacity = activePulse.interpolate({ inputRange: [0, 0.2, 1], outputRange: [0.65, 0.52, 0] });
    const dotScale = activePulse.interpolate({ inputRange: [0, 0.5, 1], outputRange: [1, 1.18, 1] });
    const compactRingSize = stageSize + 6;

    return (
      <View
        style={[
          styles.compactWrap,
          { width: stageSize, height: stageSize },
        ]}
      >
        {active && shouldAnimate ? (
          <Animated.View
            pointerEvents="none"
            style={[
              styles.compactAura,
              {
                width: compactRingSize,
                height: compactRingSize,
                borderRadius: compactRingSize / 2,
                borderColor: C.gold,
                opacity: auraOpacity,
                transform: [{ scale: auraScale }],
              },
            ]}
          />
        ) : null}
        <View
          style={[
            styles.compactCircle,
            {
              width: stageSize,
              height: stageSize,
              borderRadius: stageSize / 2,
              backgroundColor: paper?.[1] ?? C.brandWash,
              borderColor: active ? C.gold : C.borderStrong,
            },
          ]}
        >
          {legacyBuddyAvatar ? (
            <BuddyAvatar value={legacyBuddyAvatar} size={stageSize} />
          ) : (
            <Image
              source={stageSize <= 34 ? avatar.small : avatar.source}
              style={{ width: stageSize, height: stageSize, borderRadius: stageSize / 2 }}
              resizeMode="cover"
              accessibilityLabel={imageAccessibilityLabel}
            />
          )}
        </View>
        {statusDotColor && (active || unconfigured) ? (
          <Animated.View
            pointerEvents="none"
            style={[
              styles.compactDot,
              {
                width: compactDotSize,
                height: compactDotSize,
                borderRadius: compactDotSize / 2,
                backgroundColor: statusDotColor,
                borderColor: C.bg,
                transform: active && shouldAnimate ? [{ scale: dotScale }] : undefined,
              },
            ]}
          />
        ) : null}
      </View>
    );
  }

  const discStyle = { width: discSize, height: discSize, borderRadius: discSize / 2 };
  const stageStyle = {
    position: 'absolute' as const,
    left: -STAGE_BLEED.x, right: -STAGE_BLEED.x, top: -STAGE_BLEED.y, bottom: -STAGE_BLEED.y,
    alignItems: 'center' as const, justifyContent: 'center' as const,
  };

  // 原生外圈让它的唯一子视图跟着歪头、轻跳，所以这一层必须是真实视图，也不能自带 transform。
  const face = (
    <View
      collapsable={false}
      style={[
        styles.heroFrame,
        {
          width: frameSize,
          height: frameSize,
          borderRadius: frameSize / 2,
          backgroundColor: isDark ? C.text : C.surfaceElevated,
        },
      ]}
    >
      <View style={[styles.heroInner, discStyle, { backgroundColor: paper?.[1] ?? C.surfaceElevated }]}>
        {legacyBuddyAvatar ? (
          <BuddyAvatar value={legacyBuddyAvatar} size={discSize} />
        ) : (
          <LiveFace
            still={avatar.source}
            live={avatar.live}
            moving={visible && shouldAnimate && !resting}
            style={discStyle}
            label={imageAccessibilityLabel}
          />
        )}
        {shouldAnimate && avatar.blink ? (
          <Animated.View
            pointerEvents="none"
            style={[StyleSheet.absoluteFillObject, { opacity: tapBlink }]}
          >
            <Image source={avatar.blink} style={discStyle} resizeMode="cover" />
          </Animated.View>
        ) : null}
      </View>
    </View>
  );

  return (
    <MotionPressable
      onPress={handleHeroTap}
      accessibilityRole="button"
      accessibilityLabel={accessibilityLabel ?? `与 ${displayName} 互动`}
      accessibilityHint={accessibilityHint ?? `轻触可让 ${displayName} 眨眼并显示问候`}
      style={{ width: stageSize, height: stageSize }}
    >
      {NativeAvatarStage ? (
        <NativeAvatarStage
          style={stageStyle}
          sketch={sketch ?? undefined}
          mood={mood}
          resting={resting}
          paused={!visible}
          animated={shouldAnimate}
          taps={taps}
          disc={frameSize}
          ringColor={ringColor}
          accentColor={C.gold}
          washColor={haloColor}
          flowerColor={brandArt[brand].flower[isDark ? 'dark' : 'light']}
          paperTop={paper?.[0]}
          paperLow={paper?.[1]}
        >
          {face}
        </NativeAvatarStage>
      ) : (
        <View style={stageStyle}>
          <View
            pointerEvents="none"
            style={[styles.plainRing, { width: frameSize + 8, height: frameSize + 8, borderRadius: (frameSize + 8) / 2, borderColor: ringColor, backgroundColor: haloColor }]}
          />
          {face}
        </View>
      )}
    </MotionPressable>
  );
}

const styles = StyleSheet.create({
  compactWrap: {
    alignItems: 'center',
    justifyContent: 'center',
    position: 'relative',
  },
  compactAura: {
    position: 'absolute',
    borderWidth: 1.5,
  },
  compactCircle: {
    overflow: 'hidden',
    borderWidth: StyleSheet.hairlineWidth,
  },
  compactDot: {
    position: 'absolute',
    right: -1,
    bottom: -1,
    borderWidth: 1.5,
  },
  plainRing: {
    position: 'absolute',
    borderWidth: 1.2,
  },
  heroFrame: {
    alignItems: 'center',
    justifyContent: 'center',
  },
  heroInner: {
    overflow: 'hidden',
    position: 'relative',
  },
});
