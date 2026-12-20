import React, { useMemo } from 'react';
import {
  Image,
  Platform,
  requireNativeComponent,
  StyleSheet,
  Switch,
  Text,
  View,
} from 'react-native';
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

function StyleThumbnail({
  styleId,
  sizeId,
  selected,
}: {
  styleId: CapsuleStyleId;
  sizeId: CapsuleSizeId;
  selected: boolean;
}) {
  const tv = useTheme();
  const { colors: C, isDark } = tv;
  const identity = useBrandIdentity();
  const avatar = useBrandAvatar();
  const hairline = StyleSheet.hairlineWidth || 1;
  // Subtle contrasting backdrop stage so moon-white origami & luminous crystal read with crisp depth
  const stageBg = isDark ? '#181523' : '#EFEBE7';
  const idleRing = isDark ? '#8A819E' : '#C7BEB5';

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
      {/* Subtle decorative lines suggesting an underlying app page */}
      <View style={styles.stageMockLines}>
        <View style={[styles.stageLineShort, { backgroundColor: C.borderStrong }]} />
        <View style={[styles.stageLineLong, { backgroundColor: C.border }]} />
      </View>

      {NativeCapsulePreview ? (
        <NativeCapsulePreview
          capsuleStyle={styleId}
          capsuleSize={sizeId}
          dark={Boolean(isDark)}
          brand={identity.brand}
          edge="right"
          style={styleId === 'liquid_drop' ? styles.nativeLiquidPreview : styles.nativeSculpturePreview}
        />
      ) : (
        /* Graceful fallback for non-Android environments and JS unit test harnesses */
        <>
          {styleId === 'star_core' ? (
            <View style={[styles.fallbackDiamond, { backgroundColor: C.brand, borderColor: C.surfaceElevated }]} />
          ) : null}
          {styleId === 'liquid_drop' ? (
            <View
              style={[
                styles.fallbackLiquid,
                { backgroundColor: C.brandWash, borderColor: C.brand },
              ]}
            />
          ) : null}
          {styleId === 'origami_feather' ? (
            <View
              style={[
                styles.fallbackFeather,
                { backgroundColor: C.surfaceElevated, borderColor: '#D4A84E' },
              ]}
            />
          ) : null}
          {styleId === 'avatar' ? (
            <View
              style={[
                styles.fallbackAvatarHalo,
                {
                  backgroundColor: C.surfaceElevated,
                  borderColor: selected ? C.brand : idleRing,
                },
              ]}
            >
              <Image source={avatar.source} resizeMode="cover" style={styles.fallbackAvatarImg} />
            </View>
          ) : null}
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
                <StyleThumbnail
                  styleId={option.id}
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
    width: 28,
    height: 3.5,
    borderRadius: 2,
  },
  stageLineLong: {
    width: 44,
    height: 3.5,
    borderRadius: 2,
  },
  nativeSculpturePreview: {
    width: 56,
    height: 56,
  },
  nativeLiquidPreview: {
    position: 'absolute',
    right: 0,
    top: 0,
    bottom: 0,
    width: 44,
  },
  fallbackDiamond: {
    width: 26,
    height: 26,
    borderRadius: 6,
    borderWidth: 1.2,
    transform: [{ rotate: '45deg' }],
  },
  fallbackLiquid: {
    position: 'absolute',
    right: 0,
    top: 7,
    width: 18,
    height: 46,
    borderTopLeftRadius: 14,
    borderBottomLeftRadius: 14,
    borderLeftWidth: 1.2,
    borderTopWidth: 1.2,
    borderBottomWidth: 1.2,
  },
  fallbackFeather: {
    width: 34,
    height: 18,
    borderTopLeftRadius: 14,
    borderBottomRightRadius: 14,
    borderWidth: 1.2,
    transform: [{ rotate: '-32deg' }],
  },
  fallbackAvatarHalo: {
    width: 36,
    height: 36,
    borderRadius: 18,
    borderWidth: 2,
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
