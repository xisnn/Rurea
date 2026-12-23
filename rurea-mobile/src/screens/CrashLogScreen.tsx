import React, { useEffect, useMemo, useState } from 'react';
import { ScrollView, StyleSheet, View } from 'react-native';
import { Text } from '../i18n/native';
import { Header } from '../components/Header';
import { MotionPressable as Pressable } from '../components/MotionPressable';
import { useDialog } from '../components/RureaDialog';
import {
  clearCrashes,
  CRASH_KIND_LABELS,
  crashFacts,
  exportCrashReport,
  listCrashes,
  type CrashEntry,
} from '../core/crashReport';
import { useTheme } from '../design/theme';

export function CrashLogScreen({ active }: { active: boolean }) {
  const tv = useTheme();
  const styles = useMemo(() => makeStyles(tv), [tv]);
  const showDialog = useDialog();
  const [entries, setEntries] = useState<CrashEntry[] | null>(null);
  const [error, setError] = useState(false);
  const [busy, setBusy] = useState(false);
  const [openKey, setOpenKey] = useState<string | null>(null);
  const [revision, setRevision] = useState(0);

  useEffect(() => {
    if (!active) return;
    let mounted = true;
    listCrashes()
      .then((rows) => { if (mounted) { setEntries(rows); setError(false); } })
      .catch(() => { if (mounted) setError(true); });
    return () => { mounted = false; };
  }, [active, revision]);

  const run = async (task: () => Promise<void>, failure: string) => {
    if (busy) return;
    setBusy(true);
    try {
      await task();
    } catch {
      showDialog(failure, '请稍后再试。');
    } finally {
      setBusy(false);
    }
  };
  const save = () => run(async () => {
    if (await exportCrashReport(entries ?? [])) showDialog('已导出', '文件已存到你选的位置。');
  }, '没能导出崩溃记录');
  const clear = () => showDialog('清空崩溃记录？', '清空后无法恢复。', [
    { text: '取消', style: 'cancel' },
    {
      text: '清空',
      style: 'destructive',
      onPress: () => void run(async () => {
        try { await clearCrashes(); } finally { setRevision((n) => n + 1); }
      }, '没能清空崩溃记录'),
    },
  ]);

  return (
    <View style={styles.root}>
      <Header title="崩溃记录" />
      <ScrollView contentContainerStyle={styles.content}>
        <Text style={styles.intro}>
          最近 30 次闪退、无响应和界面错误。只记错误类型和代码位置，不记错误原文、对话、联系人或密钥。记录只存在这台手机上，不会自动上传。
        </Text>
        {error ? <Text style={styles.error}>暂时无法读取崩溃记录</Text> : null}
        {!error && entries?.length === 0 ? <Text style={styles.empty}>还没有崩溃记录</Text> : null}
        {entries?.length ? (
          <View style={styles.actions}>
            <Pressable accessibilityRole="button" accessibilityLabel="导出崩溃记录" accessibilityState={{ disabled: busy }}
              disabled={busy} feedback="button" onPress={save} style={[styles.button, styles.exportButton]}>
              <Text style={styles.exportText}>导出</Text>
            </Pressable>
            <Pressable accessibilityRole="button" accessibilityLabel="清空崩溃记录" accessibilityState={{ disabled: busy }}
              disabled={busy} feedback="button" onPress={clear} style={[styles.button, styles.clearButton]}>
              <Text style={styles.clearText}>清空</Text>
            </Pressable>
          </View>
        ) : null}
        {entries?.map((entry, index) => {
          const key = `${entry.time}-${index}`;
          const detail = [
            ...entry.frames,
            ...(entry.components.length ? [`所在组件：${entry.components.join(' < ')}`] : []),
          ];
          const open = openKey === key;
          const label = CRASH_KIND_LABELS[entry.kind] ?? entry.kind;
          return (
            <View key={key} style={styles.card}>
              <Text style={styles.kind}>{label}</Text>
              <Text style={styles.meta}>{new Date(entry.time).toLocaleString()}</Text>
              {crashFacts(entry).map((fact, line) => (
                <Text key={fact} selectable style={line === 0 ? styles.fact : styles.meta}>{fact}</Text>
              ))}
              {detail.length ? (
                <Pressable accessibilityRole="button" accessibilityState={{ expanded: open }}
                  accessibilityLabel={`${open ? '收起' : '查看'}${label}的代码位置`} feedback="row"
                  onPress={() => setOpenKey(open ? null : key)} style={styles.toggle}>
                  <Text style={styles.toggleText}>{open ? '收起代码位置' : '查看代码位置'}</Text>
                </Pressable>
              ) : null}
              {open ? <Text selectable style={styles.detail}>{detail.join('\n')}</Text> : null}
            </View>
          );
        })}
      </ScrollView>
    </View>
  );
}

function makeStyles(tv: ReturnType<typeof useTheme>) {
  const { colors: C, space, radius, type, weight, layout } = tv;
  return StyleSheet.create({
    root: { flex: 1, backgroundColor: C.bg },
    content: { padding: layout.screenPadding, gap: space.md, paddingBottom: space.xxxl },
    intro: { color: C.textSecondary, fontSize: type.sm, lineHeight: 20 },
    error: { color: C.danger, fontSize: type.sm, fontWeight: weight.medium },
    empty: { color: C.textSecondary, fontSize: type.base, textAlign: 'center', paddingVertical: space.xxxl },
    actions: { flexDirection: 'row', gap: space.sm },
    button: { flex: 1, minHeight: 44, borderRadius: radius.pill, alignItems: 'center', justifyContent: 'center' },
    exportButton: { backgroundColor: C.brandWash },
    exportText: { color: C.brand, fontSize: type.sm, fontWeight: weight.semibold },
    clearButton: { backgroundColor: C.dangerWash },
    clearText: { color: C.danger, fontSize: type.sm, fontWeight: weight.semibold },
    card: {
      padding: space.md + 2,
      borderRadius: radius.lg,
      backgroundColor: C.surfaceElevated,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
      gap: 6,
    },
    kind: { color: C.text, fontSize: type.base, fontWeight: weight.semibold },
    fact: { color: C.text, fontSize: type.sm, lineHeight: 20 },
    meta: { color: C.textSecondary, fontSize: type.xs, lineHeight: 17 },
    toggle: { minHeight: 44, justifyContent: 'center', alignSelf: 'flex-start' },
    toggleText: { color: C.brand, fontSize: type.sm, fontWeight: weight.medium },
    detail: { color: C.text, fontFamily: 'monospace', fontSize: type.xs, lineHeight: 17 },
  });
}
