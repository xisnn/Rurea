/** 小工具页面里反复用到的小块：卡片、能力标签、授权编辑、菜单行。 */
import React, {useCallback, useEffect, useState} from 'react';
import { Image, View, type TextStyle } from 'react-native';
import { Text } from '../i18n/native';
import {MotionPressable} from '../components/MotionPressable';
import {
  MINIAPP_AI_MODE_OPTIONS,
  buildMiniAppAiModePatch,
  buildMiniAppNetworkTogglePatch,
  formatMiniAppBadge,
  formatMiniAppCapabilityBadge,
  isMiniAppPublicNetworkEnabled,
  type MiniAppPermissionGrant,
  type MiniAppPermissionsInfo,
  type MiniAppSummary,
} from '../core/miniApps';
import {useTheme} from '../design/theme';
import {useNav} from '../nav/NavHost';
import { LineIcon } from '../components/LineIcon';
import type { LineIconName } from '../design/lineIcons';
import { styles } from './MiniAppsStyles';

export const Action = React.memo(function Action({
  label,
  onPress,
  tone = 'secondary',
}: {
  label: string;
  onPress: () => void;
  tone?: 'primary' | 'secondary' | 'danger';
}) {
  const {colors} = useTheme();
  const bg = tone === 'primary' ? colors.brand : tone === 'danger' ? colors.dangerWash : colors.fillControl;
  const ink = tone === 'primary' ? colors.onBrand : tone === 'danger' ? colors.danger : colors.text;
  return (
    <MotionPressable
      accessibilityRole="button"
      accessibilityLabel={label}
      feedback="button"
      onPress={onPress}
      style={[styles.button, {backgroundColor: bg}]}
    >
      <Text style={[styles.buttonText, {color: ink}]}>{label}</Text>
    </MotionPressable>
  );
});

export const MiniAppIconContent = React.memo(function MiniAppIconContent({app, textStyle}: {app: MiniAppSummary; textStyle: TextStyle}) {
  const {colors} = useTheme();
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    setFailed(false);
  }, [app.iconUri]);
  if (app.iconUri && !failed) {
    return (
      <Image
        source={{uri: app.iconUri}}
        style={styles.iconImage}
        resizeMode="cover"
        fadeDuration={0}
        onError={() => setFailed(true)}
      />
    );
  }
  return <Text style={[textStyle, {color: colors.text}]}>{app.icon}</Text>;
});

export function MiniAppCard({app, children}: React.PropsWithChildren<{app: MiniAppSummary}>) {
  const {colors} = useTheme();
  const nav = useNav();
  return (
    <View style={[styles.legacyCard, {backgroundColor: colors.surfaceElevated, borderColor: colors.border}]}>
      <View style={styles.cardHeader}>
        <View style={[styles.iconTile, {backgroundColor: colors.brandWash}]}>
          <MiniAppIconContent app={app} textStyle={styles.iconText} />
        </View>
        <View style={styles.cardCopy}>
          <Text raw accessibilityRole="header" style={[styles.name, {color: colors.text}]} numberOfLines={1}>
            {app.name}
          </Text>
          {app.description ? (
            <Text raw style={[styles.desc, {color: colors.textSecondary}]} numberOfLines={2}>
              {app.description}
            </Text>
          ) : null}
        </View>
      </View>
      <View style={styles.actions}>
        <Action
          label="打开小工具"
          tone="primary"
          onPress={() => nav.push('MiniAppRunner', {id: app.id, title: app.name})}
        />
        {children}
      </View>
    </View>
  );
}

export const CapabilityPill = React.memo(function CapabilityPill({app}: {app: MiniAppSummary | MiniAppPermissionsInfo}) {
  const {colors} = useTheme();
  const cap = formatMiniAppCapabilityBadge(app);
  const bg =
    cap.tone === 'paused'
      ? colors.dangerWash
      : cap.tone === 'ai'
        ? colors.brandWash
        : cap.tone === 'network'
          ? colors.bgRaised
          : colors.fillControl;
  const ink =
    cap.tone === 'paused'
      ? colors.danger
      : cap.tone === 'ai' || cap.tone === 'network'
        ? colors.brand
        : colors.textSecondary;
  const borderColor = cap.tone === 'network' ? colors.accentDim : 'transparent';
  return (
    <View style={[styles.capPill, {backgroundColor: bg, borderColor}]}>
      <Text style={[styles.capPillText, {color: ink}]} numberOfLines={1}>
        {cap.pillText}
      </Text>
    </View>
  );
});

export function MiniAppPermissionsEditor({
  info,
  busy,
  onUpdateGrant,
}: {
  info: MiniAppPermissionsInfo;
  busy: boolean;
  onUpdateGrant: (nextGrant: MiniAppPermissionGrant) => void;
}) {
  const {colors} = useTheme();
  const declared = info.declaredPermissions;
  const grant = info.permissionGrant;
  const aiDecl = declared?.ai?.enabled ? declared.ai : null;
  const domains = declared?.network?.domains ?? [];
  const networkOn = isMiniAppPublicNetworkEnabled(grant, declared);

  return (
    <View style={styles.permBody}>
      {aiDecl ? (
        <View style={styles.permSection}>
          <View style={[styles.permExplainBox, {backgroundColor: colors.brandWash, borderColor: colors.accentDim}]}>
            <View style={styles.permExplainHead}>
              <Text style={[styles.permExplainTitle, {color: colors.brand}]}>
                流云 AI 能力（联网 · 消耗模型额度）
              </Text>
              {aiDecl.vision ? (
                <View style={[styles.visionChip, {backgroundColor: colors.surfaceElevated}]}>
                  <Text style={[styles.visionChipText, {color: colors.brand}]}>含看图识别</Text>
                </View>
              ) : null}
            </View>
            <Text style={[styles.permExplainText, {color: colors.textSecondary}]}>
              将通过网络调用你当前配置的流云模型，会消耗模型额度；不会读取聊天记录或 API 密钥。
            </Text>
            {aiDecl.reason ? (
              <Text style={[styles.permReasonText, {color: colors.text}]}>声明用途：{aiDecl.reason}</Text>
            ) : null}
          </View>

          <View style={styles.permRadioList}>
            {MINIAPP_AI_MODE_OPTIONS.map(option => {
              const selected = grant?.aiMode === option.mode;
              const isPaused = option.mode === 'paused';
              const activeBorder = isPaused ? colors.danger : colors.brand;
              const activeBg = isPaused ? colors.dangerWash : colors.brandWash;
              return (
                <MotionPressable
                  key={option.mode}
                  accessibilityRole="radio"
                  accessibilityState={{selected, disabled: busy}}
                  accessibilityLabel={option.label}
                  feedback="row"
                  disabled={busy}
                  onPress={() => onUpdateGrant(buildMiniAppAiModePatch(grant, option.mode, declared))}
                  style={[
                    styles.permRadioCard,
                    {
                      backgroundColor: selected ? activeBg : colors.bgRaised,
                      borderColor: selected ? activeBorder : colors.border,
                    },
                  ]}
                >
                  <View
                    style={[
                      styles.permRadioDotOuter,
                      {borderColor: selected ? activeBorder : colors.borderStrong},
                    ]}
                  >
                    {selected ? (
                      <View style={[styles.permRadioDotInner, {backgroundColor: activeBorder}]} />
                    ) : null}
                  </View>
                  <View style={styles.permRadioCopy}>
                    <Text
                      style={[
                        styles.permRadioLabel,
                        {color: selected && isPaused ? colors.danger : colors.text},
                      ]}
                    >
                      {option.label}
                    </Text>
                    <Text style={[styles.permRadioDesc, {color: colors.textSecondary}]}>
                      {option.description}
                    </Text>
                  </View>
                </MotionPressable>
              );
            })}
          </View>
        </View>
      ) : null}

      {domains.length > 0 ? (
        <View style={styles.permSection}>
          <View style={[styles.permNetCard, {backgroundColor: colors.bgRaised, borderColor: colors.border}]}>
            <View style={styles.permNetHead}>
              <View style={styles.permNetHeadCopy}>
                <Text style={[styles.permNetTitle, {color: colors.text}]}>公开联网（不消耗模型额度）</Text>
                <Text style={[styles.permNetSub, {color: colors.textSecondary}]}>
                  仅允许以下只读公开 HTTPS 接口，可随时单独停用
                </Text>
              </View>
              <MotionPressable
                accessibilityRole="switch"
                accessibilityState={{checked: networkOn, disabled: busy}}
                accessibilityLabel={networkOn ? '关闭公开联网' : '开启公开联网'}
                feedback="button"
                disabled={busy}
                onPress={() => onUpdateGrant(buildMiniAppNetworkTogglePatch(grant, !networkOn, declared))}
                style={[
                  styles.permTogglePill,
                  {
                    backgroundColor: networkOn ? colors.brand : colors.fillControl,
                  },
                ]}
              >
                <Text style={[styles.permToggleText, {color: networkOn ? colors.onBrand : colors.textSecondary}]}>
                  {networkOn ? '已开启' : '已关闭'}
                </Text>
              </MotionPressable>
            </View>

            <View style={[styles.sheetDivider, {backgroundColor: colors.border}]} />

            <View style={styles.permDomainList}>
              {domains.map(domain => {
                const domainAllowed =
                  networkOn &&
                  (!(grant?.domainScopeRestricted || (grant?.allowedDomains?.length ?? 0) > 0) ||
                    (grant?.allowedDomains ?? []).includes(domain.host));
                const domainStatus = grant?.networkPaused
                  ? '已暂停'
                  : domainAllowed
                    ? '已允许'
                    : '待授权';
                return (
                  <View key={domain.host} style={styles.permDomainRow}>
                    <View style={styles.permDomainCopy}>
                      <Text style={[styles.permDomainHost, {color: colors.text}]} numberOfLines={1}>
                        {domain.host}
                      </Text>
                      <Text raw style={[styles.permDomainReason, {color: colors.textSecondary}]}>
                        {domain.reason}
                      </Text>
                    </View>
                    <View
                      style={[
                        styles.permDomainStatusPill,
                        {
                          backgroundColor: domainAllowed
                            ? colors.brandWash
                            : grant?.networkPaused
                              ? colors.dangerWash
                              : colors.fillControl,
                        },
                      ]}
                    >
                      <Text
                        style={[
                          styles.permDomainStatusText,
                          {
                            color: domainAllowed
                              ? colors.brand
                              : grant?.networkPaused
                                ? colors.danger
                                : colors.textSecondary,
                          },
                        ]}
                      >
                        {domainStatus}
                      </Text>
                    </View>
                  </View>
                );
              })}
            </View>
          </View>
        </View>
      ) : null}
    </View>
  );
}

export const ShelfCard = React.memo(function ShelfCard({
  app,
  onOpen,
  onMore,
}: {
  app: MiniAppSummary;
  onOpen: (target: MiniAppSummary) => void;
  onMore: (target: MiniAppSummary) => void;
}) {
  const {colors} = useTheme();
  const badge = formatMiniAppBadge(app);
  const handleOpen = useCallback(() => onOpen(app), [app, onOpen]);
  const handleMore = useCallback(() => onMore(app), [app, onMore]);
  return (
    <View style={[styles.shelfCard, {backgroundColor: colors.surfaceElevated, borderColor: colors.border}]}>
      <MotionPressable
        accessibilityRole="button"
        accessibilityLabel={`打开小工具 ${app.name}`}
        feedback="scale"
        onPress={handleOpen}
        style={styles.shelfCardTouch}
      >
        <View style={styles.shelfTopRow}>
          <View style={[styles.shelfIconTile, {backgroundColor: colors.brandWash, borderColor: colors.border}]}>
            <MiniAppIconContent app={app} textStyle={styles.shelfIconText} />
          </View>
          <View style={styles.moreSpacer} />
        </View>
        <View style={styles.shelfBody}>
          <Text raw style={[styles.shelfTitle, {color: colors.text}]} numberOfLines={1}>
            {app.name}
          </Text>
          <View style={styles.shelfCapRow}>
            <CapabilityPill app={app} />
          </View>
          <Text raw={!!app.description} style={[styles.shelfDesc, {color: colors.textSecondary}]} numberOfLines={2}>
            {app.description || '本地小工具'}
          </Text>
        </View>
        <View style={styles.shelfFoot}>
          <View style={[styles.badgePill, {backgroundColor: colors.fillControl}]}>
            <Text style={[styles.badgeText, {color: colors.textSecondary}]} numberOfLines={1}>
              {badge}
            </Text>
          </View>
          <Text style={[styles.shelfArrow, {color: colors.textTertiary}]}>›</Text>
        </View>
      </MotionPressable>
      <MotionPressable
        accessibilityRole="button"
        accessibilityLabel={`更多操作 ${app.name}`}
        feedback="icon"
        onPress={handleMore}
        hitSlop={4}
        style={styles.moreBtn}
      >
        <Text style={[styles.moreGlyph, {color: colors.textTertiary}]}>···</Text>
      </MotionPressable>
    </View>
  );
});

export function SheetRow({
  glyph,
  label,
  hint,
  tone = 'normal',
  onPress,
}: {
  glyph: LineIconName;
  label: string;
  hint?: string;
  tone?: 'primary' | 'normal' | 'danger';
  onPress: () => void;
}) {
  const {colors} = useTheme();
  const ink = tone === 'danger' ? colors.danger : tone === 'primary' ? colors.brand : colors.text;
  const chipBg = tone === 'danger' ? colors.dangerWash : tone === 'primary' ? colors.brandWash : colors.fillControl;
  return (
    <MotionPressable
      accessibilityRole="button"
      accessibilityLabel={label}
      feedback="row"
      onPress={onPress}
      style={styles.sheetRow}
    >
      <View style={[styles.sheetRowGlyphBox, {backgroundColor: chipBg}]}>
        <LineIcon name={glyph} size={19} color={ink} />
      </View>
      <View style={styles.sheetRowCopy}>
        <Text style={[styles.sheetRowLabel, {color: ink}]} numberOfLines={1}>
          {label}
        </Text>
        {hint ? (
          <Text style={[styles.sheetRowHint, {color: colors.textSecondary}]} numberOfLines={1}>
            {hint}
          </Text>
        ) : null}
      </View>
    </MotionPressable>
  );
}
