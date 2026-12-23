/**
 * 根部错误边界：界面渲染报错时换成可重试的页面，而不是白屏或闪退。
 *
 * 出错的可能正是主题、安全区或弹窗，所以这一页只用 react-native 基础组件和静态色板。
 */
import React from 'react';
import { Appearance, ScrollView, StatusBar, StyleSheet, View } from 'react-native';
import { Pressable, Text } from '../i18n/native';
import { recordJsError } from '../core/crashLog';
import { darkPalette, radius, space, type, warmPalette, weight } from '../design/tokens';

interface State {
  failed: boolean;
  attempt: number;
}

export class AppErrorBoundary extends React.Component<React.PropsWithChildren, State> {
  state: State = { failed: false, attempt: 0 };

  static getDerivedStateFromError(): Partial<State> {
    return { failed: true };
  }

  componentDidCatch(error: unknown, info: React.ErrorInfo) {
    recordJsError(error, false, info.componentStack ?? '');
  }

  /** 换 key 会整棵重建，避免沿用出错时留下的状态。 */
  private retry = () => this.setState((state) => ({ failed: false, attempt: state.attempt + 1 }));

  render() {
    if (!this.state.failed) {
      return <React.Fragment key={this.state.attempt}>{this.props.children}</React.Fragment>;
    }
    const dark = Appearance.getColorScheme() === 'dark';
    const colors = dark ? darkPalette : warmPalette;
    const again = this.state.attempt > 0;
    return (
      <View style={[styles.root, { backgroundColor: colors.bg }]}>
        <StatusBar barStyle={dark ? 'light-content' : 'dark-content'} backgroundColor={colors.bg} />
        <ScrollView contentContainerStyle={styles.content}>
          <Text accessibilityRole="header" style={[styles.title, { color: colors.text }]}>
            {again ? '还是没能打开' : '界面出了点问题'}
          </Text>
          <Text style={[styles.body, { color: colors.textSecondary }]}>
            {again
              ? '请从最近任务里划掉 Rurea，再重新打开。对话和设置都还在这台手机上。'
              : '对话和设置都还在这台手机上。点「重试」重新加载界面。'}
          </Text>
          <Pressable
            onPress={this.retry}
            accessibilityRole="button"
            accessibilityLabel="重试"
            style={({ pressed }) => [styles.button, { backgroundColor: pressed ? colors.brandHover : colors.brand }]}
          >
            <Text style={[styles.buttonText, { color: colors.onBrand }]}>重试</Text>
          </Pressable>
          <Text style={[styles.note, { color: colors.textTertiary }]}>
            出错位置已记在本机，不会上传。恢复后可在「设置 › 高级与诊断 › 崩溃记录」查看。
          </Text>
        </ScrollView>
      </View>
    );
  }
}

const styles = StyleSheet.create({
  root: { flex: 1 },
  content: { flexGrow: 1, justifyContent: 'center', padding: space.xxl, gap: space.lg },
  title: { fontSize: type.title, fontWeight: weight.semibold },
  body: { fontSize: type.base, lineHeight: 24 },
  button: {
    minHeight: 48,
    borderRadius: radius.pill,
    alignItems: 'center',
    justifyContent: 'center',
    marginTop: space.sm,
  },
  buttonText: { fontSize: type.base, fontWeight: weight.semibold },
  note: { fontSize: type.sm, lineHeight: 20 },
});
