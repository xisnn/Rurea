import React, { forwardRef, useEffect, useMemo, useRef, useState } from 'react';
import { Animated, Pressable, StyleSheet, type GestureResponderEvent, type PressableProps, type View, type ViewStyle } from 'react-native';
import { useMotionPreference } from '../design/motion';
import { haptic, type HapticKind } from '../design/haptics';
import { useThemeOptional } from '../design/theme';
import { brandAlphaColor } from '../core/gesturePhysics';
import { useNavigationInput } from '../nav/NavigationPane';
import { useUiLabels } from '../i18n/native';

const AnimatedPressable: typeof Animated.View | any = Animated?.createAnimatedComponent
  ? Animated.createAnimatedComponent(Pressable)
  : Pressable;
export type MotionPressableProps = PressableProps & {
  feedback?: 'scale' | 'button' | 'icon' | 'row' | 'opacity' | 'none';
  haptic?: HapticKind | false;
};

const wrapRef: typeof forwardRef = typeof forwardRef === 'function'
  ? forwardRef
  : (((render: unknown) => render) as unknown as typeof forwardRef);

const wrapMemo = <T,>(component: T): T =>
  typeof React.memo === 'function' ? (React.memo(component as never) as unknown as T) : component;

/** Animate the original touch target, preserving flex, hitSlop and responder behavior. */
const MotionPressableInner = wrapRef<View, MotionPressableProps>(function MotionPressable({
  feedback, haptic: hapticKind, style, children, onPressIn, onPressOut, onPress, onLongPress, ...props
}, ref) {
  const ownsInput = useNavigationInput();
  const labelled = useUiLabels(props);
  const reduced = useMotionPreference();
  const tv = useThemeOptional();
  const brandColor = tv?.colors?.brand;
  const styleIsFn = typeof style === 'function';
  const [pressed, setPressed] = useState(false);
  const resolved = styleIsFn ? style({ pressed }) : style;

  // 仅在需要探测 position/borderRadius/opacity/transform 时才展平样式；
  // 显式 feedback="none" 或减弱动画下非 row 目标完全跳过 StyleSheet.flatten。
  const needsFlattenForMode = feedback === undefined && props.accessible !== false && !onLongPress && Boolean(onPress);
  const prelimMode = feedback ?? (props.accessible === false || onLongPress || !onPress ? 'none' : undefined);
  const prelimHasVisualWork = prelimMode === 'row' || (!reduced && prelimMode !== 'none');
  const base: ViewStyle = (needsFlattenForMode || prelimHasVisualWork) && resolved
    ? ((StyleSheet.flatten(resolved) as ViewStyle | undefined) || {})
    : {};

  // Full-screen dismiss layers and text-selection surfaces must remain stationary.
  const mode = prelimMode ?? (base.position === 'absolute' ? 'none' : 'scale');
  // 结构化动效节点仅随 reduced/mode 决定，不随 props.disabled 反复拆装；
  // 防止全站按钮在 busy 切换 disabled={true/false} 时触发原生 AnimatedProps 卸载重建与子组件重挂载闪屏。
  const hasMotion = !reduced && mode !== 'none';
  const needsProgress = hasMotion || mode === 'row';
  const canAnimate = hasMotion && !props.disabled;

  // 惰性分配 Animated.Value：mode === 'none' 或减弱动画普通按钮不创建任何原生 Animated 节点。
  const progressRef = useRef<Animated.Value | null>(null);
  if (needsProgress && progressRef.current === null) {
    progressRef.current = new Animated.Value(0);
  }
  const progress = progressRef.current;
  const running = useRef<Animated.CompositeAnimation | null>(null);

  useEffect(() => {
    if (!canAnimate) {
      running.current?.stop();
      progress?.setValue(0);
      if (props.disabled && styleIsFn) setPressed(false);
    }
    return () => { running.current?.stop(); };
  }, [canAnimate, progress, props.disabled, styleIsFn]);

  const animate = (next: boolean) => {
    if (styleIsFn) setPressed(next);
    running.current?.stop();
    if (!progress) return;
    if (!canAnimate) {
      progress.setValue(mode === 'row' && next && !props.disabled ? 1 : 0);
      return;
    }
    running.current = next ? Animated.timing(progress, {
      toValue: 1, duration: 65, useNativeDriver: true,
    }) : Animated.spring(progress, {
      toValue: 0, stiffness: 540, damping: 30, mass: 0.6, useNativeDriver: true,
    });
    running.current.start();
  };

  // 按需创建当前 mode 真正用到的插值节点（row / none 零插值、零 multiply）。
  const baseOpacity = typeof base.opacity === 'number' ? base.opacity : 1;
  const modeAnim = useMemo(() => {
    if (!hasMotion || !progress || mode === 'row') return null;
    if (mode === 'opacity') {
      const op = progress.interpolate({ inputRange: [0, 1], outputRange: [1, 0.82] });
      const opacityNode = baseOpacity === 1 ? op : Animated.multiply(baseOpacity, op);
      return { opacityNode, scaleNode: null as Animated.AnimatedInterpolation<number> | null };
    }
    const scaleNode = progress.interpolate({
      inputRange: [0, 1],
      outputRange: [1, mode === 'icon' ? 0.92 : mode === 'button' ? 0.965 : 0.985],
    });
    if (mode === 'button') {
      const br = progress.interpolate({ inputRange: [0, 1], outputRange: [1, 0.9] });
      const opacityNode = baseOpacity === 1 ? br : Animated.multiply(baseOpacity, br);
      return { opacityNode, scaleNode };
    }
    return { opacityNode: null, scaleNode };
  }, [baseOpacity, hasMotion, mode, progress]);

  const hasCustomTransform = Array.isArray(base.transform) && base.transform.length > 0;
  const baseTransform = Array.isArray(base.transform) ? base.transform : undefined;
  const baseTransformIsString = typeof base.transform === 'string';

  // 无外部 transform 时完全复用缓存对象，杜绝 Fabric 每次重渲染重建 Animated 节点导致点击闪烁。
  const staticMotionStyle = useMemo<Animated.WithAnimatedObject<ViewStyle> | undefined>(() => {
    if (!modeAnim) return undefined;
    if (mode === 'opacity') {
      return { opacity: modeAnim.opacityNode! };
    }
    if (mode === 'button') {
      return {
        opacity: modeAnim.opacityNode!,
        transform: [{ scale: modeAnim.scaleNode! }],
      };
    }
    return { transform: [{ scale: modeAnim.scaleNode! }] };
  }, [mode, modeAnim]);

  const motionStyle: Animated.WithAnimatedObject<ViewStyle> | undefined = !modeAnim
    ? undefined
    : !hasCustomTransform && !baseTransformIsString
      ? staticMotionStyle
      : mode === 'opacity'
        ? { opacity: modeAnim.opacityNode! }
        : mode === 'button'
          ? {
              opacity: modeAnim.opacityNode!,
              ...(baseTransformIsString ? {} : { transform: [...(baseTransform ?? []), { scale: modeAnim.scaleNode! }] }),
            }
          : baseTransformIsString
            ? undefined
            : { transform: [...(baseTransform ?? []), { scale: modeAnim.scaleNode! }] };

  const showNativeOverlay = (mode === 'row' || (hasMotion && mode === 'icon')) && progress !== null;
  const overlayColor = useMemo(
    () => (showNativeOverlay ? brandAlphaColor(brandColor, mode === 'icon' ? 0.14 : 0.08) : ''),
    [brandColor, mode, showNativeOverlay],
  );

  const content = showNativeOverlay && typeof children !== 'function'
    ? (
      <>
        <Animated.View
          pointerEvents="none"
          accessible={false}
          style={[
            StyleSheet.absoluteFillObject,
            {
              backgroundColor: overlayColor,
              borderRadius: typeof base.borderRadius === 'number' ? base.borderRadius : 0,
              opacity: progress,
            },
          ]}
        />
        {children}
      </>
    )
    : children;

  // 轻量直通路径：none、减弱动画与列表行（row）直接使用原生 Pressable，省去外层 AnimatedProps 包装。
  const Target: any = motionStyle ? AnimatedPressable : Pressable;

  return (
    <Target
      {...labelled}
      ref={ref}
      children={content}
      style={motionStyle ? [resolved, motionStyle] : resolved}
      onPressIn={(event: GestureResponderEvent) => {
        if (!ownsInput()) return;
        animate(true);
        onPressIn?.(event);
      }}
      onPressOut={(event: GestureResponderEvent) => { animate(false); onPressOut?.(event); }}
      onPress={(event: GestureResponderEvent) => {
        if (!ownsInput()) return;
        haptic(hapticKind ?? (mode === 'button' || mode === 'icon' ? 'tap' : false));
        onPress?.(event);
      }}
      onLongPress={onLongPress && ((event: GestureResponderEvent) => { if (ownsInput()) onLongPress(event); })}
    />
  );
});

export const MotionPressable = wrapMemo(MotionPressableInner);
