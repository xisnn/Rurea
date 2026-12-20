import React, { useMemo } from 'react';
import { Image, StyleSheet, Switch, Text, View } from 'react-native';
import { MotionPressable as Pressable } from './MotionPressable';
import {
  CAPSULE_SIZE_OPTIONS,
  CAPSULE_STYLE_OPTIONS,
  capsuleSizeMeta,
  capsuleStyleMeta,
  type CapsuleSizeId,
  type CapsuleStyleId,
  type FloatingCapsuleAppearance,
} from '../core/floatingCapsuleAppearance';
import { useBrandAvatar } from '../core/useBrand';
import { switchColors } from '../design/switchColors';
import { useTheme } from '../design/theme';
import { SETTINGS_DIVIDER_INSET_PLAIN, SETTINGS_ROW_PADDING_H } from '../core/settingsLayout';

interface FloatingCapsuleAppearanceSectionProps {
  appearance: FloatingCapsuleAppearance;
  busy?: boolean;
  onChange: (next: FloatingCapsuleAppearance) => void;
}

function StyleThumbnail({
  styleId,
  selected,
}: {
  styleId: CapsuleStyleId;
  selected: boolean;
}) {
  const tv = useTheme();
  const { colors: C, isDark } = tv;
  const avatar = useBrandAvatar();
  const hairline = StyleSheet.hairlineWidth || 1;
  const stageBg = isDark ? '#171520' : '#F4F0EC';
  const idleRing = isDark ? '#777086' : '#C7BFB5';

  return (
    <View
      accessible={false}
      importantForAccessibility="no-hide-descendants"
      style={[
        styles.stage,
        {
          backgroundColor: stageBg,
          borderColor: selected ? C.brand : C.border,
          borderWidth: hairline,
        },
      ]}
    >
      {/* Subtle decorative content lines mimicking an underlying app page */}
      <View style={styles.stageMockLines}>
        <View style={[styles.stageLineShort, { backgroundColor: C.borderStrong }]} />
        <View style={[styles.stageLineLong, { backgroundColor: C.border }]} />
      </View>

      {styleId === 'orb' ? (
        <View
          style={[
            styles.orbOuter,
            {
              backgroundColor: C.surfaceElevated,
              borderColor: selected ? C.brand : C.borderStrong,
            },
          ]}
        >
          <View
            style={[
              styles.orbRing,
              {
                borderColor: C.brand,
                backgroundColor: C.brandWash,
              },
            ]}
          >
            <View style={[styles.orbCore, { backgroundColor: C.brand }]} />
          </View>
        </View>
      ) : null}

      {styleId === 'edge_tab' ? (
        <View
          style={[
            styles.edgeTabHandle,
            {
              backgroundColor: isDark ? 'rgba(35,31,48,0.92)' : 'rgba(252,249,248,0.92)',
              borderColor: selected ? C.brand : C.borderStrong,
            },
          ]}
        >
          <View style={[styles.edgeTabGrip, { backgroundColor: C.brand }]} />
        </View>
      ) : null}

      {styleId === 'avatar' ? (
        <View
          style={[
            styles.avatarHalo,
            {
              backgroundColor: C.surfaceElevated,
              borderColor: selected ? C.brand : idleRing,
            },
          ]}
        >
          <Image source={avatar.source} resizeMode="cover" style={styles.avatarImage} />
        </View>
      ) : null}

      {styleId === 'glass_cloud' ? (
        <View
          style={[
            styles.glassBead,
            {
              backgroundColor: isDark ? 'rgba(42,37,58,0.82)' : 'rgba(255,253,252,0.86)',
              borderColor: selected ? C.brand : C.borderStrong,
            },
          ]}
        >
          <View
            style={[
              styles.glassSheen,
              { backgroundColor: isDark ? 'rgba(255,255,255,0.12)' : 'rgba(255,255,255,0.72)' },
            ]}
          />
          <View style={styles.cloudMark}>
            <View style={[styles.cloudSparkle, { backgroundColor: C.brand }]} />
            <View style={styles.cloudBodyRow}>
              <View style={[styles.cloudPuffLeft, { borderColor: C.brand }]} />
              <View style={[styles.cloudPuffRight, { borderColor: C.brand }]} />
            </View>
            <View style={[styles.cloudBase, { backgroundColor: C.brand }]} />
          </View>
        </View>
      ) : null}
    </View>
  );
}

export function FloatingCapsuleAppearanceSection({
  appearance,
  busy = false,
  onChange,
}: FloatingCapsuleAppearanceSectionProps) {
  const tv = useTheme();
  const { colors: C } = tv;
  const hairline = StyleSheet.hairlineWidth || 1;
  const activeStyle = useMemo(() => capsuleStyleMeta(appearance.style), [appearance.style]);
  const activeSize = useMemo(() => capsuleSizeMeta(appearance.size), [appearance.size]);

  const selectStyle = (style: CapsuleStyleId) => {
    if (busy || style === appearance.style) return;
    onChange({ ...appearance, style });
  };

  const selectSize = (size: CapsuleSizeId) => {
    if (busy || size === appearance.size) return;
    onChange({ ...appearance, size });
  };

  const toggleAutoFade = (autoFade: boolean) => {
    if (busy || autoFade === appearance.autoFade) return;
    onChange({ ...appearance, autoFade });
  };

  return (
    <View testID="floating-capsule-appearance">
      <View
        style={{
          height: hairline,
          marginLeft: SETTINGS_DIVIDER_INSET_PLAIN,
          backgroundColor: C.border,
        }}
      />
      <View style={styles.container}>
        <View style={styles.sectionHeader}>
          <Text style={[styles.sectionTitle, { color: C.text }]}>悬浮球样式</Text>
          <Text style={[styles.sectionSummary, { color: C.textTertiary }]}>
            {activeStyle.title} · {activeSize.dp}dp
          </Text>
        </View>

        <View style={styles.grid}>
          {CAPSULE_STYLE_OPTIONS.map((option) => {
            const selected = appearance.style === option.id;
            return (
              <Pressable
                key={option.id}
                feedback="row"
                disabled={busy}
                accessibilityRole="button"
                accessibilityLabel={`悬浮球样式 ${option.title}`}
                accessibilityState={{ selected, disabled: busy }}
                testID={`capsule-style-${option.id}`}
                onPress={() => selectStyle(option.id)}
                style={[
                  styles.styleTile,
                  {
                    backgroundColor: selected ? C.brandWash : C.bgRaised,
                    borderColor: selected ? C.brand : C.border,
                    borderWidth: selected ? 1.4 : hairline,
                  },
                ]}
              >
                <StyleThumbnail styleId={option.id} selected={selected} />
                <View style={styles.tileText}>
                  <Text
                    numberOfLines={1}
                    style={[
                      styles.tileTitle,
                      { color: selected ? C.brand : C.text },
                    ]}
                  >
                    {option.title}
                  </Text>
                  <Text
                    numberOfLines={1}
                    style={[styles.tileSub, { color: C.textTertiary }]}
                  >
                    {option.subtitle}
                  </Text>
                </View>
              </Pressable>
            );
          })}
        </View>

        <View style={styles.sizeBlock}>
          <View style={styles.sectionHeader}>
            <Text style={[styles.subLabel, { color: C.textSecondary }]}>尺寸</Text>
            <Text style={[styles.sectionSummary, { color: C.textTertiary }]}>
              {activeSize.label}（{activeSize.dp}dp）
            </Text>
          </View>
          <View
            style={[
              styles.segmentTrack,
              {
                backgroundColor: C.fillControl,
                borderColor: C.border,
                borderWidth: hairline,
              },
            ]}
          >
            {CAPSULE_SIZE_OPTIONS.map((opt) => {
              const selected = appearance.size === opt.id;
              return (
                <Pressable
                  key={opt.id}
                  feedback="row"
                  disabled={busy}
                  accessibilityRole="button"
                  accessibilityLabel={`悬浮球尺寸 ${opt.label} ${opt.dp}dp`}
                  accessibilityState={{ selected, disabled: busy }}
                  testID={`capsule-size-${opt.id}`}
                  onPress={() => selectSize(opt.id)}
                  style={[
                    styles.segmentItem,
                    selected
                      ? {
                          backgroundColor: C.surfaceElevated,
                          borderColor: C.border,
                          borderWidth: hairline,
                        }
                      : null,
                  ]}
                >
                  <Text
                    numberOfLines={1}
                    style={[
                      styles.segmentLabel,
                      {
                        color: selected ? C.text : C.textSecondary,
                        fontWeight: selected ? '600' : '500',
                      },
                    ]}
                  >
                    {opt.label}
                  </Text>
                </Pressable>
              );
            })}
          </View>
        </View>

        <View
          style={[
            styles.fadeRow,
            { borderTopColor: C.border, borderTopWidth: hairline },
          ]}
        >
          <View style={styles.fadeTextCol}>
            <Text style={[styles.fadeTitle, { color: C.text }]}>闲置自动半透明</Text>
            <Text style={[styles.fadeSub, { color: C.textSecondary }]}>
              约 4 秒无操作淡至 40%，触摸或待处理时立即恢复
            </Text>
          </View>
          <Switch
            value={appearance.autoFade}
            disabled={busy}
            accessibilityLabel="闲置自动半透明"
            testID="capsule-auto-fade"
            onValueChange={toggleAutoFade}
            {...switchColors(C, appearance.autoFade)}
          />
        </View>
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  container: {
    paddingHorizontal: SETTINGS_ROW_PADDING_H,
    paddingTop: 12,
    paddingBottom: 12,
    gap: 12,
  },
  sectionHeader: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 8,
  },
  sectionTitle: {
    fontSize: 13.5,
    fontWeight: '600',
  },
  subLabel: {
    fontSize: 13,
    fontWeight: '500',
  },
  sectionSummary: {
    fontSize: 12,
  },
  grid: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: 8,
  },
  styleTile: {
    width: '48.4%',
    flexGrow: 1,
    borderRadius: 12,
    padding: 8,
    gap: 7,
  },
  stage: {
    height: 54,
    borderRadius: 9,
    overflow: 'hidden',
    alignItems: 'center',
    justifyContent: 'center',
    position: 'relative',
  },
  stageMockLines: {
    position: 'absolute',
    left: 10,
    top: 12,
    gap: 5,
    opacity: 0.42,
  },
  stageLineShort: {
    width: 28,
    height: 3.5,
    borderRadius: 2,
  },
  stageLineLong: {
    width: 44,
    height: 3.5,
    borderRadius: 2,
  },
  orbOuter: {
    width: 34,
    height: 34,
    borderRadius: 17,
    borderWidth: 1,
    alignItems: 'center',
    justifyContent: 'center',
  },
  orbRing: {
    width: 20,
    height: 20,
    borderRadius: 10,
    borderWidth: 2,
    alignItems: 'center',
    justifyContent: 'center',
  },
  orbCore: {
    width: 7,
    height: 7,
    borderRadius: 3.5,
  },
  edgeTabHandle: {
    position: 'absolute',
    right: 0,
    top: 8,
    width: 13,
    height: 38,
    borderTopLeftRadius: 8,
    borderBottomLeftRadius: 8,
    borderLeftWidth: 1,
    borderTopWidth: 1,
    borderBottomWidth: 1,
    alignItems: 'center',
    justifyContent: 'center',
  },
  edgeTabGrip: {
    width: 3,
    height: 17,
    borderRadius: 1.5,
    opacity: 0.85,
  },
  avatarHalo: {
    width: 34,
    height: 34,
    borderRadius: 17,
    borderWidth: 2,
    padding: 1.5,
    alignItems: 'center',
    justifyContent: 'center',
  },
  avatarImage: {
    width: 27,
    height: 27,
    borderRadius: 13.5,
  },
  glassBead: {
    width: 34,
    height: 34,
    borderRadius: 17,
    borderWidth: 1.1,
    alignItems: 'center',
    justifyContent: 'center',
    overflow: 'hidden',
  },
  glassSheen: {
    position: 'absolute',
    top: -4,
    left: -4,
    width: 22,
    height: 18,
    borderRadius: 11,
  },
  cloudMark: {
    width: 20,
    height: 16,
    alignItems: 'center',
    justifyContent: 'flex-end',
  },
  cloudSparkle: {
    position: 'absolute',
    top: 0,
    right: 1,
    width: 4.5,
    height: 4.5,
    borderRadius: 1,
    transform: [{ rotate: '45deg' }],
  },
  cloudBodyRow: {
    flexDirection: 'row',
    alignItems: 'flex-end',
    marginBottom: -2,
  },
  cloudPuffLeft: {
    width: 10,
    height: 9,
    borderRadius: 5,
    borderWidth: 1.7,
    borderBottomWidth: 0,
  },
  cloudPuffRight: {
    width: 8,
    height: 7,
    borderRadius: 4,
    borderWidth: 1.7,
    borderBottomWidth: 0,
    marginLeft: -3,
  },
  cloudBase: {
    width: 15,
    height: 1.8,
    borderRadius: 1,
  },
  tileText: {
    gap: 1,
    paddingHorizontal: 2,
  },
  tileTitle: {
    fontSize: 13,
    fontWeight: '600',
  },
  tileSub: {
    fontSize: 11,
  },
  sizeBlock: {
    gap: 7,
  },
  segmentTrack: {
    flexDirection: 'row',
    borderRadius: 999,
    padding: 3,
    gap: 3,
  },
  segmentItem: {
    flex: 1,
    minHeight: 36,
    borderRadius: 999,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: 8,
  },
  segmentLabel: {
    fontSize: 13,
  },
  fadeRow: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingTop: 11,
    gap: 12,
  },
  fadeTextCol: {
    flex: 1,
    gap: 2,
  },
  fadeTitle: {
    fontSize: 14,
    fontWeight: '500',
  },
  fadeSub: {
    fontSize: 12,
    lineHeight: 17,
  },
});
