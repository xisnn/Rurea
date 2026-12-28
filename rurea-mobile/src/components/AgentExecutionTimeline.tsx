/**
 * Rurea × CDS 可折叠执行过程时间线（升级为 CDS v5 TurnStatus + row 原语，B2）：
 * - 将同一工具调用的 started/finished 自动合并为单条 TurnStatus.Step；
 * - 每一步支持独立点击展开查看完整输入参数、结构化输出、执行耗时与一键复制；
 * - 运行中显示陶土色安静脉冲与实时工具动作。始终默认收成一行：出错由标题和圆点颜色说明，不自动展开顶走正文。
 */
import React, { useMemo, useState } from 'react';
import { Linking, StyleSheet, View } from 'react-native';
import { Text } from '../i18n/native';

import { MotionPressable as Pressable } from './MotionPressable';
import { useDialog } from './RureaDialog';
import { CollapsibleDrawer } from './CollapsibleDrawer';
import { LineIcon } from './LineIcon';
import { WaveDots } from './WaveDots';
import { copyTextToClipboard } from './clipboard';
import { useTheme } from '../design/theme';
import { useMotionPreference } from '../design/motion';
import type { AgentRunEvent } from '../core/agent';
import { hasAccessibilityToolError } from '../core/agentRecovery';
import { formatStepDuration } from '../core/agentSkills';
import {
  describeAgentTool,
  pairTimelineSteps,
  summarizeTimelineSteps,
} from '../core/agentUi';

const STEP_INSET = 8;
const STEP_ICON = 15;
const STEP_ICON_GAP = 5;
// 圆点对着标题那一行的中间：没有说明文字时标题在 36 高的行里居中，有说明文字时标题靠上。
const DOT_TOP = 12;
const DOT_TOP_WITH_DETAIL = 7;

export function AgentExecutionTimeline({
  events,
  running,
  onOpenAccessibility,
}: {
  events: readonly AgentRunEvent[];
  running: boolean;
  onOpenAccessibility?: () => void;
}) {
  const tv = useTheme();
  const reduced = useMotionPreference();
  const dialog = useDialog();
  const styles = useMemo(() => makeStyles(tv), [tv]);
  const summary = useMemo(() => summarizeTimelineSteps(events, running), [events, running]);
  const steps = useMemo(() => pairTimelineSteps(events), [events]);
  const [expanded, setExpanded] = useState(false);
  const [openStepIds, setOpenStepIds] = useState<Record<string, boolean>>({});
  const [copiedStepId, setCopiedStepId] = useState<string | null>(null);

  if (events.length === 0) return null;

  const showA11yShortcut = !running && hasAccessibilityToolError(events) && Boolean(onOpenAccessibility);
  const permissionEvent = events.slice().reverse().find(event => event.type === 'tool_finished' && event.status === 'DENIED' && event.fullDetail?.includes('SYSTEM_PERMISSION_REQUIRED'));
  const permissionAction = permissionEvent?.toolName ? ({phone_usage_stats: 'android.settings.USAGE_ACCESS_SETTINGS',
    phone_brightness_set: 'android.settings.action.MANAGE_WRITE_SETTINGS', phone_dnd_set: 'android.settings.NOTIFICATION_POLICY_ACCESS_SETTINGS'} as Record<string, string>)[permissionEvent.toolName] : null;
  const visibleSteps = steps.slice(-10);

  const toneDotColor =
    summary.statusTone === 'success'
      ? tv.colors.success
      : summary.statusTone === 'warning'
        ? tv.colors.warning
        : summary.statusTone === 'danger'
          ? tv.colors.danger
          : tv.colors.brand;

  const toggleStep = (stepId: string) => {
    setOpenStepIds((prev) => ({ ...prev, [stepId]: !prev[stepId] }));
  };

  const handleCopyOutput = (stepId: string, text: string) => {
    copyTextToClipboard(text);
    setCopiedStepId(stepId);
    setTimeout(() => {
      setCopiedStepId((current) => (current === stepId ? null : current));
    }, 1500);
  };

  return (
    <View style={styles.wrap}>
      <View style={styles.card}>
        <CollapsibleDrawer plain open={expanded} onToggle={() => setExpanded(!expanded)}
          accessibilityLabel={expanded ? '收起执行步骤' : '展开执行步骤'}
          headerStyle={styles.head}
          header={<>
            {running ? (
              <WaveDots still={reduced} />
            ) : (
              <View style={[styles.statusDot, { backgroundColor: toneDotColor }]} />
            )}

            <Text style={styles.title} numberOfLines={1}>
              {summary.title}
            </Text>

            {running ? (
              <View style={styles.countPill}>
                <Text style={styles.countText}>{summary.stepCount} 步</Text>
              </View>
            ) : null}
          </>}>
          <View style={styles.body}>
            {visibleSteps.map((step, idx) => {
              const meta = describeAgentTool(step.toolName);
              const rowColor =
                step.status === 'ok'
                  ? tv.colors.success
                  : step.status === 'warning'
                    ? tv.colors.warning
                    : step.status === 'error'
                      ? tv.colors.danger
                      : tv.colors.brand;
              const isLast = idx === visibleSteps.length - 1;
              const detail = step.label === '完成' ? null : step.label;
              const hasDetail = Boolean(step.argsPreview || step.fullOutput);
              const stepOpen = Boolean(openStepIds[step.id]);
              const durationText = formatStepDuration(step.durationMs);
              const stepHeader = (
                <View style={{ flexGrow: 1, flexShrink: 1 }}>
                  <View style={styles.stepTitleLine}>
                    <LineIcon name={meta.icon} size={STEP_ICON} color={tv.colors.textTertiary} />
                    <Text style={styles.stepTool} numberOfLines={1}>
                      {meta.title}
                    </Text>
                    {durationText ? (
                      <Text style={styles.stepDuration}>{durationText}</Text>
                    ) : null}
                  </View>
                  {detail ? (
                    <Text style={styles.stepDetail} numberOfLines={stepOpen ? undefined : 2}>
                      {detail}
                    </Text>
                  ) : null}
                </View>
              );

              return (
                <View key={step.id} style={styles.stepRow}>
                  <View style={styles.railCol}>
                    <View style={[styles.railLead, { height: detail ? DOT_TOP_WITH_DETAIL : DOT_TOP },
                      idx === 0 && { backgroundColor: 'transparent' }]} />
                    <View style={[styles.stepDot, { backgroundColor: rowColor }]} />
                    {!isLast ? <View style={styles.railLine} /> : null}
                  </View>
                  <View style={styles.stepMain}>
                    {!hasDetail ? stepHeader : (
                      <CollapsibleDrawer plain style={styles.step} open={stepOpen} onToggle={() => toggleStep(step.id)}
                        accessibilityLabel={(stepOpen ? '收起步骤详情 ' : '展开步骤详情 ') + meta.title}
                        headerStyle={styles.stepRowTrigger} header={stepHeader}>
                        <View style={styles.disclosureBox}>
                          {step.argsPreview ? (
                            <View style={styles.disclosureSection}>
                              <Text style={styles.disclosureLabel}>入参</Text>
                              <Text raw style={styles.disclosureCode} selectable>
                                {step.argsPreview}
                              </Text>
                            </View>
                          ) : null}
                          {step.fullOutput ? (
                            <View style={styles.disclosureSection}>
                              <View style={styles.disclosureHeader}>
                                <Text style={styles.disclosureLabel}>输出</Text>
                                <Pressable
                                  onPress={() => handleCopyOutput(step.id, step.fullOutput ?? '')}
                                  accessibilityRole="button"
                                  accessibilityLabel={`复制步骤输出 ${meta.title}`}
                                  hitSlop={8}
                                  feedback="button"
                                  style={styles.copyStepBtn}
                                >
                                  <Text style={styles.copyStepText}>
                                    {copiedStepId === step.id ? '✓ 已复制' : '复制输出'}
                                  </Text>
                                </Pressable>
                              </View>
                              <Text raw style={styles.disclosureCode} selectable>
                                {step.fullOutput}
                              </Text>
                            </View>
                          ) : null}
                        </View>
                      </CollapsibleDrawer>
                    )}
                  </View>
                </View>
              );
            })}
          </View>
        </CollapsibleDrawer>

        {permissionAction ? (
          <View style={styles.footerBar}>
            <Pressable
              accessibilityRole="button"
              accessibilityLabel="打开系统授权页"
              feedback="button"
              style={[styles.shortcutBtn, styles.shortcutBtnBrand]}
              onPress={() => void Linking.sendIntent(permissionAction).catch(error => dialog('系统权限设置', String(error)))}
            >
              <Text style={styles.shortcutBrandText}>打开系统授权页</Text>
            </Pressable>
          </View>
        ) : null}
        {showA11yShortcut ? (
          <View style={styles.footerBar}>
            <Pressable
              onPress={onOpenAccessibility}
              accessibilityRole="button"
              accessibilityLabel="打开无障碍设置"
              feedback="button"
              style={styles.shortcutBtn}
            >
              <Text style={styles.shortcutText}>打开无障碍设置</Text>
            </Pressable>
          </View>
        ) : null}
      </View>
    </View>
  );
}

function makeStyles(tv: ReturnType<typeof useTheme>) {
  const C = tv.colors;
  return StyleSheet.create({
    wrap: { paddingHorizontal: tv.layout.screenPadding, marginTop: tv.space.md },
    card: {
      borderRadius: tv.radius.lg,
      backgroundColor: C.surfaceElevated,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
      overflow: 'hidden',
    },
    head: {
      minHeight: 44,
      flexDirection: 'row',
      alignItems: 'center',
      paddingHorizontal: tv.space.md + 2,
      paddingVertical: 10,
      gap: 8,
    },
    statusDot: { width: 7, height: 7, borderRadius: 3.5 },
    title: { flex: 1, color: C.text, fontSize: tv.type.xs + 0.5, fontWeight: '600' },
    countPill: {
      paddingHorizontal: 8,
      paddingVertical: 3,
      borderRadius: tv.radius.pill,
      backgroundColor: C.fillControl,
    },
    countText: {
      color: C.textSecondary,
      fontSize: tv.type.micro,
      fontWeight: '600',
      fontVariant: ['tabular-nums'],
    },
    body: {
      borderTopWidth: StyleSheet.hairlineWidth,
      borderTopColor: C.border,
      paddingHorizontal: tv.space.md + 2,
      paddingTop: tv.space.sm + 2,
      paddingBottom: tv.space.xs,
    },
    stepRow: { flexDirection: 'row', alignItems: 'stretch', minHeight: 38 },
    railCol: { width: 14, alignItems: 'center' },
    railLead: { width: StyleSheet.hairlineWidth, backgroundColor: C.borderStrong, marginBottom: 3 },
    stepDot: { width: 6.5, height: 6.5, borderRadius: 3.25 },
    railLine: {
      flex: 1,
      width: StyleSheet.hairlineWidth,
      backgroundColor: C.borderStrong,
      marginTop: 3,
    },
    stepMain: { flex: 1, paddingBottom: 6, paddingLeft: 6 },
    // 按住时的底色比文字宽一圈，文字的位置不变。
    step: { marginHorizontal: -STEP_INSET, borderRadius: tv.radius.md },
    stepRowTrigger: { minHeight: 36, paddingHorizontal: STEP_INSET, paddingVertical: 4 },
    stepTitleLine: { flexDirection: 'row', alignItems: 'center', gap: STEP_ICON_GAP },
    stepTool: { flex: 1, color: C.text, fontSize: tv.type.xs, fontWeight: '600' },
    stepDuration: {
      color: C.textTertiary,
      fontSize: tv.type.micro,
      fontVariant: ['tabular-nums'],
    },
    stepDetail: {
      color: C.textSecondary,
      fontSize: tv.type.micro + 0.5,
      lineHeight: (tv.type.micro + 0.5) * 1.48,
      marginTop: 2,
      marginLeft: STEP_ICON + STEP_ICON_GAP,
    },
    disclosureBox: {
      marginTop: 4,
      marginBottom: 6,
      marginHorizontal: STEP_INSET,
      padding: 12,
      borderRadius: tv.radius.md,
      backgroundColor: C.fillControl,
      gap: 10,
    },
    disclosureSection: { gap: 4 },
    disclosureHeader: {
      flexDirection: 'row',
      alignItems: 'center',
      justifyContent: 'space-between',
    },
    disclosureLabel: {
      color: C.textTertiary,
      fontSize: tv.type.micro,
      fontWeight: '600',
    },
    copyStepBtn: {
      minHeight: 28,
      paddingLeft: 9,
      justifyContent: 'center',
    },
    copyStepText: {
      color: C.brand,
      fontSize: tv.type.micro,
      fontWeight: '600',
    },
    disclosureCode: {
      color: C.textSecondary,
      fontSize: tv.type.micro,
      lineHeight: tv.type.micro * 1.55,
      fontFamily: 'monospace',
    },
    footerBar: {
      borderTopWidth: StyleSheet.hairlineWidth,
      borderTopColor: C.border,
      paddingHorizontal: tv.space.md + 2,
      paddingVertical: tv.space.sm,
      flexDirection: 'row',
    },
    shortcutBtn: {
      minHeight: 44,
      paddingHorizontal: 14,
      borderRadius: tv.radius.md,
      backgroundColor: C.fillControl,
      alignItems: 'center',
      justifyContent: 'center',
    },
    shortcutBtnBrand: { backgroundColor: C.brandWash },
    shortcutText: { color: C.brand, fontSize: tv.type.xs + 0.5, fontWeight: '600' },
    shortcutBrandText: { color: C.brand, fontSize: tv.type.xs + 0.5, fontWeight: '600' },
  });
}
