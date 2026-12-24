import { isDefaultTitle } from '../core/agentPersistence';
import React, {useEffect, useMemo, useState} from 'react';
import { ScrollView, StyleSheet, View } from 'react-native';
import { Text } from '../i18n/native';
import {agentClient, type ChatHit} from '../core/agent';
import {HAND_CLEAR, useHand, type HandLook} from '../design/handLook';
import {useTheme} from '../design/theme';
import {handFace} from '../design/typography';
import {InkBox, InkIcon} from './Ink';
import {MotionPressable as Pressable} from './MotionPressable';
import {ThemedTextInput} from './ThemedTextInput';
import { LineIcon } from './LineIcon';

export function ChatSearch({onHit}: {onHit: (hit: ChatHit) => void}) {
  const tv = useTheme();
  const hand = useHand();
  const styles = useMemo(() => makeStyles(tv, hand), [hand, tv]);
  const glass = hand?.soft ?? tv.colors.textTertiary;
  const [open, setOpen] = useState(false);
  const [query, setQuery] = useState('');
  const [hits, setHits] = useState<ChatHit[]>([]);
  const [status, setStatus] = useState('');

  useEffect(() => {
    let current = true;
    setHits([]);
    setStatus('');
    if (!open || !query.trim()) return;
    const timer = setTimeout(() => {
      agentClient
        .searchChat(query.trim())
        .then(rows => {
          if (current) {
            setHits(rows);
            setStatus(rows.length ? '' : '没有找到相关消息');
          }
        })
        .catch(() => {
          if (current) setStatus('搜索暂不可用');
        });
    }, 150);
    return () => {
      current = false;
      clearTimeout(timer);
    };
  }, [open, query]);

  return (
    <View style={styles.wrap}>
      {!open ? (
        <Pressable
          accessibilityRole="button"
          accessibilityLabel="搜索聊天"
          accessibilityState={{expanded: false}}
          feedback="button"
          onPress={() => setOpen(true)}
          style={styles.trigger}
        >
          {hand ? <InkBox seed={31} radius={21} stroke={1.3} over={14} slip={0} lifted={false} fill={hand.wash} /> : null}
          <LineIcon name="search" size={16} color={glass} />
          <Text style={styles.triggerText}>搜索聊天</Text>
        </Pressable>
      ) : (
        <View style={styles.openBox}>
          {hand ? <InkBox seed={32} radius={16} stroke={1.3} slip={2} /> : null}
          <View style={styles.inputRow}>
            <LineIcon name="search" size={16} color={glass} />
            <ThemedTextInput
              autoFocus
              value={query}
              onChangeText={setQuery}
              maxLength={160}
              placeholder="搜索原话、文件名或卡片"
              placeholderTextColor={tv.colors.textFaint}
              accessibilityLabel="聊天搜索词"
              style={styles.input}
            />
            <Pressable
              accessibilityRole="button"
              accessibilityLabel="关闭聊天搜索"
              feedback="icon"
              onPress={() => {
                setQuery('');
                setHits([]);
                setStatus('');
                setOpen(false);
              }}
              style={styles.closeBtn}
            >
              {hand ? <InkIcon name="close" size={16} color={glass} /> : <Text style={styles.closeText}>✕</Text>}
            </Pressable>
          </View>
          {status ? <Text style={styles.status}>{status}</Text> : null}
          {hits.length > 0 ? (
            <ScrollView keyboardShouldPersistTaps="handled" style={styles.results}>
              {hits.map((hit, idx) => (
                <Pressable
                  key={hit.sessionId + hit.anchor}
                  accessibilityRole="button"
                  feedback="row"
                  onPress={() => onHit(hit)}
                  style={[styles.hitRow, idx > 0 ? styles.hitSep : null]}
                >
                  <Text raw={!isDefaultTitle(hit.title)} numberOfLines={1} style={styles.hitTitle}>
                    {hit.title}
                  </Text>
                  <Text raw numberOfLines={2} style={styles.hitSnippet}>
                    {hit.snippet}
                  </Text>
                </Pressable>
              ))}
            </ScrollView>
          ) : null}
        </View>
      )}
    </View>
  );
}

function makeStyles(tv: ReturnType<typeof useTheme>, hand: HandLook | null) {
  const C = tv.colors;
  const bare = hand ? {backgroundColor: HAND_CLEAR, borderWidth: 0} : null;
  return StyleSheet.create({
    wrap: {marginHorizontal: tv.space.md + 2, marginBottom: tv.space.sm},
    trigger: {
      minHeight: 42,
      flexDirection: 'row',
      alignItems: 'center',
      gap: 8,
      paddingHorizontal: 13,
      borderRadius: tv.radius.pill,
      backgroundColor: C.fillControl,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.border,
      ...bare,
    },
    triggerText: hand
      ? {...handFace, color: hand.soft, fontSize: tv.type.sm}
      : {color: C.textSecondary, fontSize: tv.type.xs + 0.5, fontWeight: '500'},
    openBox: {
      overflow: 'hidden',
      borderRadius: tv.radius.lg,
      backgroundColor: C.surfaceElevated,
      borderWidth: StyleSheet.hairlineWidth,
      borderColor: C.borderStrong,
      paddingHorizontal: 10,
      paddingVertical: 6,
      gap: 6,
      ...bare,
      ...(hand ? {overflow: 'visible'} : null),
    },
    inputRow: {
      flexDirection: 'row',
      alignItems: 'center',
      gap: 6,
    },
    input: {
      flex: 1,
      minHeight: 38,
      color: C.text,
      fontSize: tv.type.sm,
      paddingVertical: 6,
    },
    closeBtn: {
      minWidth: 36,
      minHeight: 36,
      alignItems: 'center',
      justifyContent: 'center',
      borderRadius: 18,
    },
    closeText: {color: C.textTertiary, fontSize: 13, fontWeight: '700'},
    status: {
      color: C.textTertiary,
      fontSize: tv.type.xs,
      paddingHorizontal: 4,
      paddingBottom: 4,
    },
    results: {maxHeight: 200, marginHorizontal: hand ? -4 : -10, marginBottom: hand ? 0 : -6},
    hitRow: {
      minHeight: 46,
      paddingVertical: 8,
      paddingHorizontal: 14,
      gap: 3,
    },
    hitSep: {
      borderTopWidth: StyleSheet.hairlineWidth,
      borderTopColor: C.border,
    },
    hitTitle: {color: C.brand, fontSize: tv.type.xs + 0.5, fontWeight: '700'},
    hitSnippet: {color: C.text, fontSize: tv.type.xs, lineHeight: 17},
  });
}
