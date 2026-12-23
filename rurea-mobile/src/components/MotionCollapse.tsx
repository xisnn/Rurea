import React from 'react';
import { StyleSheet, View } from 'react-native';
import { useReveal } from './useReveal';

/** 没有标题行的展开 / 收起。历史消息首次挂载不补动画，内容变高直接跟随。 */
export function MotionCollapse({
  open = true,
  duration,
  children,
}: {
  open?: boolean;
  duration?: number;
  children: React.ReactNode;
}) {
  const { visible, natural, View: RevealView, clipStyle, onLayout } = useReveal(open, duration);
  if (!visible) return null;
  return (
    <RevealView
      key={natural ? 'natural' : 'clipped'}
      pointerEvents={open ? 'auto' : 'none'}
      accessibilityElementsHidden={!open}
      importantForAccessibility={open ? 'auto' : 'no-hide-descendants'}
      aria-hidden={!open}
      style={[styles.clip, clipStyle]}
    >
      <View onLayout={onLayout} style={!natural && styles.content} collapsable={false}>
        {children}
      </View>
    </RevealView>
  );
}

const styles = StyleSheet.create({
  clip: { overflow: 'hidden' },
  // 内容脱离文档流量自然高度，裁剪容器变矮时不会反过来压缩文字。
  content: { position: 'absolute', top: 0, left: 0, right: 0 },
});
