import React, { useMemo } from 'react';
import { Image, Platform, requireNativeComponent, StyleSheet, View } from 'react-native';
import { Switch, Text } from '../i18n/native';
import { MotionPressable as Pressable } from './MotionPressable';
import {
  CAPSULE_SIZE_OPTIONS,
  CAPSULE_STYLE_OPTIONS,
  capsuleSizeMeta,
  capsuleStyleMeta,
  type CapsuleSizeId,
  type CapsuleStyleId,
  type CapsuleStyleOption,
  type FloatingCapsuleAppearance,
} from '../core/floatingCapsuleAppearance';
import { useBrandAvatar, useBrandIdentity } from '../core/useBrand';
import { switchColors } from '../design/switchColors';
import { useTheme } from '../design/theme';
import { SETTINGS_DIVIDER_INSET_PLAIN, SETTINGS_ROW_PADDING_H } from '../core/settingsLayout';

interface NativeCapsulePreviewProps {
  capsuleStyle: CapsuleStyleId;
  capsuleSize: CapsuleSizeId;
  dark: boolean;
  brand: string;
  edge: 'left' | 'right';
  morphMode?: 'dormant' | 'running' | 'tray' | 'voice';
  peekPose?: 'idle' | 'active' | 'alert' | 'drag';
  trayCount?: number;
  style?: object;
}

const NativeCapsulePreview =
  Platform?.OS === 'android' && typeof requireNativeComponent === 'function'
    ? requireNativeComponent<NativeCapsulePreviewProps>('RureaCapsulePreview')
    : null;

interface FloatingCapsuleAppearanceSectionProps {
  appearance: FloatingCapsuleAppearance;
  busy?: boolean;
  onChange: (next: FloatingCapsuleAppearance) => void;
}

function StylePreviewStage({
  option,
  sizeId,
  selected,
  wide = false,
}: {
  option: CapsuleStyleOption;
  sizeId: CapsuleSizeId;
  selected: boolean;
  wide?: boolean;
}) {
  const tv = useTheme();
  const { colors: C, isDark } = tv;
  const identity = useBrandIdentity();
  const avatar = useBrandAvatar();
  const hairline = StyleSheet.hairlineWidth || 1;
  // High-key calm backdrop so warm jade porcelain, cream spirit cat, and airy glass avatar all read cleanly
  const stageBg = isDark ? '#1E202B' : '#EEEAE4';
  const edgeDocked = Boolean(option.edgeDocked);

  return (
    <View
      accessible={false}
      importantForAccessibility="no-hide-descendants"
      style={[
        wide ? styles.featuredStage : styles.stage,
        {
          backgroundColor: stageBg,
          borderColor: selected ? C.brand : C.border,
          borderWidth: hairline,
        },
      ]}
    >
      {/* Subtle decorative lines evoking an underlying app screen */}
      <View style={styles.stageMockLines}>
        <View style={[styles.stageLineShort, { backgroundColor: C.borderStrong }]} />
        <View style={[styles.stageLineLong, { backgroundColor: C.border }]} />
      </View>

      {NativeCapsulePreview ? (
        <NativeCapsulePreview
          capsuleStyle={option.id}
          capsuleSize={sizeId}
          dark={Boolean(isDark)}
          brand={identity.brand}
          edge="right"
          morphMode={option.id === 'dot_matrix' ? 'running' : 'dormant'}
          peekPose="active"
          style={
            option.id === 'dot_matrix'
              ? styles.nativeDotMatrixPreview
              : edgeDocked
                ? styles.nativePeekPreview
                : styles.nativeAvatarPreview
          }
        />
      ) : (
        /* Graceful fallback for non-Android environments and JS unit test harnesses */
        <>
          {option.id === 'dot_matrix' ? (
            <View
              style={[
                styles.fallbackPorcelainPill,
                { backgroundColor: '#FAF8F4', borderColor: '#DDD7CE' },
              ]}
            >
              <View style={[styles.fallbackDot, { backgroundColor: '#7B7773' }]} />
              <View style={[styles.fallbackDot, { backgroundColor: '#E6A647' }]} />
            </View>
          ) : edgeDocked ? (
            <View
              style={[
                styles.fallbackPeekTab,
                { backgroundColor: '#FAF8F4', borderColor: C.borderStrong },
              ]}
            />
          ) : (
            <View
              style={[
                styles.fallbackAvatarHalo,
                {
                  backgroundColor: '#FAF8F4',
                  borderColor: selected ? C.brand : '#D6D0C7',
                },
              ]}
            >
              <Image source={avatar.source} resizeMode="cover" style={styles.fallbackAvatarImg} />
            </View>
          )}
        </>
      )}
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
  const featuredOption = CAPSULE_STYLE_OPTIONS[0];
  const gridOptions = CAPSULE_STYLE_OPTIONS.slice(1);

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

  const featuredSelected = appearance.style === featuredOption.id;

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
            {activeStyle.title} · {activeSize.label}
          </Text>
        </View>

        {/* Featured full-width card for default tactile dot-matrix morphing style */}
        <Pressable
          feedback="row"
          disabled={busy}
          accessibilityRole="button"
          accessibilityLabel={`悬浮球样式 ${featuredOption.title}`}
          accessibilityState={{ selected: featuredSelected, disabled: busy }}
          testID={`capsule-style-${featuredOption.id}`}
          onPress={() => selectStyle(featuredOption.id)}
          style={[
            styles.featuredTile,
            {
              backgroundColor: featuredSelected ? C.brandWash : C.bgRaised,
              borderColor: featuredSelected ? C.brand : C.border,
              borderWidth: featuredSelected ? 1.4 : hairline,
            },
          ]}
        >
          <View style={styles.featuredTextCol}>
            <View style={styles.featuredTitleRow}>
              <Text
                numberOfLines={1}
                style={[
                  styles.tileTitle,
                  { color: featuredSelected ? C.brand : C.text },
                ]}
              >
                {featuredOption.title}
              </Text>
              <View
                style={[
                  styles.defaultBadge,
                  {
                    backgroundColor: featuredSelected ? C.brand : C.fillControl,
                  },
                ]}
              >
                <Text
                  style={[
                    styles.defaultBadgeText,
                    { color: featuredSelected ? '#FFFFFF' : C.textSecondary },
                  ]}
                >
                  默认
                </Text>
              </View>
            </View>
            <Text
              numberOfLines={2}
              style={[styles.featuredSub, { color: C.textTertiary }]}
            >
              {featuredOption.subtitle}
            </Text>
          </View>
          <StylePreviewStage
            option={featuredOption}
            sizeId={appearance.size}
            selected={featuredSelected}
            wide
          />
        </Pressable>

        {/* 2×2 companion & avatar style grid */}
        <View style={styles.grid}>
          {gridOptions.map((option) => {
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
                <StylePreviewStage
                  option={option}
                  sizeId={appearance.size}
                  selected={selected}
                />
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
              {activeSize.label} · {activeSize.hint}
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
                  accessibilityLabel={`悬浮球尺寸 ${opt.label}`}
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
              {appearance.style.startsWith('peek_')
                ? '约 12 秒没人理会睡着变淡，触摸或待处理时立即醒来'
                : '约 3.8 秒无操作淡出缩边，触摸或待处理时立即恢复'}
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
    gap: 10,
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
  featuredTile: {
    flexDirection: 'row',
    alignItems: 'center',
    borderRadius: 12,
    padding: 9,
    gap: 10,
  },
  featuredTextCol: {
    flex: 1,
    gap: 4,
    paddingLeft: 2,
  },
  featuredTitleRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 6,
  },
  defaultBadge: {
    borderRadius: 999,
    paddingHorizontal: 6,
    paddingVertical: 1.5,
  },
  defaultBadgeText: {
    fontSize: 10,
    fontWeight: '600',
  },
  featuredSub: {
    fontSize: 11.5,
    lineHeight: 16,
  },
  featuredStage: {
    width: 112,
    height: 54,
    borderRadius: 9,
    overflow: 'hidden',
    alignItems: 'flex-end',
    justifyContent: 'center',
    position: 'relative',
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
    gap: 6,
  },
  stage: {
    height: 60,
    borderRadius: 9,
    overflow: 'hidden',
    alignItems: 'center',
    justifyContent: 'center',
    position: 'relative',
  },
  stageMockLines: {
    position: 'absolute',
    left: 10,
    top: 13,
    gap: 5,
    opacity: 0.42,
  },
  stageLineShort: {
    width: 24,
    height: 3.5,
    borderRadius: 2,
  },
  stageLineLong: {
    width: 40,
    height: 3.5,
    borderRadius: 2,
  },
  nativeDotMatrixPreview: {
    position: 'absolute',
    right: 0,
    top: 0,
    bottom: 0,
    width: 96,
  },
  nativePeekPreview: {
    position: 'absolute',
    right: 0,
    top: 2,
    bottom: 2,
    width: 52,
  },
  nativeAvatarPreview: {
    width: 52,
    height: 52,
  },
  fallbackPorcelainPill: {
    position: 'absolute',
    right: 0,
    width: 56,
    height: 24,
    borderTopLeftRadius: 12,
    borderBottomLeftRadius: 12,
    borderWidth: 1,
    borderRightWidth: 0,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    gap: 6,
  },
  fallbackDot: {
    width: 5,
    height: 5,
    borderRadius: 2.5,
  },
  fallbackPeekTab: {
    position: 'absolute',
    right: 0,
    width: 26,
    height: 44,
    borderTopLeftRadius: 16,
    borderBottomLeftRadius: 16,
    borderWidth: 1,
    borderRightWidth: 0,
  },
  fallbackAvatarHalo: {
    width: 36,
    height: 36,
    borderRadius: 18,
    borderWidth: 1.6,
    padding: 1.5,
    alignItems: 'center',
    justifyContent: 'center',
  },
  fallbackAvatarImg: {
    width: 29,
    height: 29,
    borderRadius: 14.5,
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
    paddingTop: 10,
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
