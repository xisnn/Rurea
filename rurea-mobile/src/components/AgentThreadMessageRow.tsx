import React, { useCallback, useEffect, useRef, useState } from 'react';
import { Image, View } from 'react-native';
import { Text } from '../i18n/native';

import type {MiniAppSummary} from '../core/miniApps';
import { DataBriefCard } from './DataBriefCard';
import { DayCard } from './DayCard';
import { AgentDeliverableList } from './AgentDeliverableCard';
import { AgentMessageAttachments } from './AgentMessageAttachments';
import { CollapsibleDrawer } from './CollapsibleDrawer';
import { HandRing, InkBox, inkSeed } from './Ink';
import { LineIcon } from './LineIcon';
import { MarkdownView } from './MarkdownView';
import type { MessageMenuTarget } from './MessageMenu';
import { MotionPressable as Pressable } from './MotionPressable';
import { type AgentButlerStyles } from './AgentButlerStyles';
import { useHold } from './useHold';
import { copyTextToClipboard } from './clipboard';
import { useScreenReader } from '../design/useScreenReader';
import { type AgentDeliverable, type AgentQueuedTask, type AgentThreadMessage } from '../core/agent';

import { sketchPaperFor } from '../core/brandArt';
import { useBrandAvatar, useDisplayName } from '../core/useBrand';
import { useHand } from '../design/handLook';
import { useTheme } from '../design/theme';

import {BuddyAvatar} from './BuddyAvatar';

type HistoryRowProps = {
  buddy?: {title: string; avatar?: string};
  onChild?: (id: string) => void;
  index: number;
  message: AgentThreadMessage;
  styles: AgentButlerStyles;
  onSaveToMemory?: (message: AgentThreadMessage) => void;
  onDeleteMessage?: (index: number, message: AgentThreadMessage) => void;
  onOpenMiniApp?: (app: MiniAppSummary) => void;
  onPreviewDeliverable?: (deliverable: AgentDeliverable) => void;
  onBuddyAvatar?: () => void;
  /** 这段对话的 id；日子卡片要告诉原生是哪段对话里的 */
  session?: string;
  onOpenDays?: () => void;
  onFillDraft?: (text: string) => void;
  /** 「复制 / 删除」常驻显示：只给最新一条回复。 */
  pinned?: boolean;
  /** 按住正文：在手指旁边弹出「复制全文 / 删除」。 */
  onMenu?: (target: MessageMenuTarget) => void;
};

export const HISTORY_WINDOW_INITIAL = 40;
export const HISTORY_WINDOW_STEP = 40;

export const AgentThreadHistory = React.memo(function AgentThreadHistory({
  thread, buddy, onChild,
  highlight,
  onHighlightLayout,
  styles,
  onSaveToMemory,
  onDeleteMessage,
  onPreviewDeliverable,
  onOpenMiniApp,
  onBuddyAvatar,
  session,
  onOpenDays,
  onFillDraft,
  onMenu,
}: Omit<HistoryRowProps, 'index' | 'message' | 'pinned'> & { thread: AgentThreadMessage[]; highlight?: string; onHighlightLayout?: (y: number) => void }) {
  const latest = useRef(thread);
  latest.current = thread;
  const [visibleLimit, setVisibleLimit] = useState(HISTORY_WINDOW_INITIAL);
  const firstAnchorRef = useRef<string | undefined>(thread[0]?.anchor);
  useEffect(() => {
    const firstAnchor = thread[0]?.anchor;
    if (thread.length <= HISTORY_WINDOW_INITIAL || (firstAnchor && firstAnchorRef.current && firstAnchor !== firstAnchorRef.current)) {
      setVisibleLimit(HISTORY_WINDOW_INITIAL);
    }
    firstAnchorRef.current = firstAnchor;
  }, [thread]);
  const remove = useCallback((index: number, message: AgentThreadMessage) => {
    const position = message.anchor ? latest.current.findIndex(row => row.anchor === message.anchor) : index;
    if (position >= 0) onDeleteMessage?.(position, message);
  }, [onDeleteMessage]);
  const screenReader = useScreenReader();
  const newest = highlight ? undefined : thread.findLast(row => row.role !== 'voice_marker');
  const startIndex = highlight || thread.length <= visibleLimit ? 0 : thread.length - visibleLimit;
  const visibleThread = startIndex > 0 ? thread.slice(startIndex) : thread;
  const handleShowEarlier = useCallback(() => {
    setVisibleLimit((prev) => prev + HISTORY_WINDOW_STEP);
  }, []);
  return (
    <>
      {startIndex > 0 ? (
        <View style={styles.usagePillWrap}>
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={`加载更早的 ${startIndex} 条消息`}
            feedback="button"
            onPress={handleShowEarlier}
            style={styles.secondaryBtn}
          >
            <Text style={styles.secondaryText}>查看更早 {startIndex} 条消息</Text>
          </Pressable>
        </View>
      ) : null}
      {visibleThread.map((message, localIndex) => {
        const index = startIndex + localIndex;
        const key = message.anchor || [message.role, message.at, index].join('-');
        if (message.role === 'voice_marker') return <View key={key} nativeID={'rurea-row-' + key} style={styles.voiceMarkerWrap}>
          <View style={styles.voiceMarkerPill}><Text style={styles.voiceMarkerText}>{message.text}</Text></View>
        </View>;
        const Bubble = message.role === 'user' ? AgentUserBubble : AgentAssistantBubble;
        const selected = !!highlight && highlight === message.anchor;
        const bubble = (
          <Bubble
            key={key}
            index={message.anchor ? -1 : index}
            buddy={buddy} onChild={onChild}
            message={message}
            styles={styles}
            onSaveToMemory={onSaveToMemory}
            onDeleteMessage={onDeleteMessage ? remove : undefined}
            onOpenMiniApp={onOpenMiniApp}
            onPreviewDeliverable={onPreviewDeliverable}
            onBuddyAvatar={onBuddyAvatar}
            session={session}
            onOpenDays={onOpenDays}
            onFillDraft={onFillDraft}
            onMenu={onMenu}
            pinned={screenReader || (message === newest && message.role !== 'user')}
          />
        );
        return selected ? <View key={message.anchor} onLayout={e => onHighlightLayout?.(e.nativeEvent.layout.y)} style={styles.attentionCard}>
          <Text style={[styles.systemHint, styles.searchHit]}>搜索命中 · 原消息</Text>{bubble}
        </View> : bubble;
      })}
    </>
  );
});

function MessageActions({ text, copyLabel, alignEnd, styles, onDelete }: {
  text: string;
  copyLabel: string;
  alignEnd?: boolean;
  styles: AgentButlerStyles;
  onDelete?: () => void;
}) {
  const [copied, setCopied] = useState(false);
  const copyTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  useEffect(() => () => { if (copyTimer.current) clearTimeout(copyTimer.current); }, []);
  const canCopy = text.trim().length > 0;
  if (!canCopy && !onDelete) return null;
  const copy = () => {
    if (!copyTextToClipboard(text)) return;
    setCopied(true);
    if (copyTimer.current) clearTimeout(copyTimer.current);
    copyTimer.current = setTimeout(() => setCopied(false), 1500);
  };
  return (
    <View style={[styles.messageActions, alignEnd && styles.messageActionsEnd]}>
      {canCopy ? (
        <Pressable onPress={copy} accessibilityRole="button" accessibilityLabel={copyLabel} hitSlop={6} feedback="opacity" style={styles.messageAction}>
          <LineIcon name={copied ? 'check' : 'clipboard'} size={15} color={copied ? styles.messageActionDone.color : styles.messageActionText.color} />
          <Text style={[styles.messageActionText, copied && styles.messageActionDone]}>{copied ? '已复制' : '复制'}</Text>
        </Pressable>
      ) : null}
      {onDelete ? (
        <Pressable onPress={onDelete} accessibilityRole="button" accessibilityLabel="删除这条消息" hitSlop={6} feedback="opacity" style={styles.messageAction}>
          <LineIcon name="trash" size={15} color={styles.messageActionText.color} />
          <Text style={styles.messageActionText}>删除</Text>
        </Pressable>
      ) : null}
    </View>
  );
}

/** 手绘风格里用户气泡的底：一层错开的淡彩、一笔画完的框和一个小尖。 */
export function BubbleInk({ text }: { text: string }) {
  const hand = useHand();
  return hand ? <InkBox seed={inkSeed(text)} radius={15} lifted={false} tail fill={hand.bubble} /> : null;
}

export const AgentUserBubble = React.memo(function AgentUserBubble({
  index,
  message,
  styles,
  onDeleteMessage,
  pinned = false, onMenu,
}: HistoryRowProps) {
  const handleDelete = useCallback(() => onDeleteMessage?.(index, message), [index, message, onDeleteMessage]);
  const hold = useHold(point => onMenu?.({ ...point, text: message.text, onDelete: onDeleteMessage ? handleDelete : undefined }));
  const hasText = message.text.trim().length > 0;
  return (
    <View nativeID={message.anchor && 'rurea-row-' + message.anchor} style={styles.userRow}>
      {message.attachments?.length ? <AgentMessageAttachments attachments={message.attachments} /> : null}
      {hasText ? (
        <View {...hold} style={styles.userBubble}>
          <BubbleInk text={message.text} />
          <Text raw style={styles.userText} selectable>{message.text}</Text>
        </View>
      ) : null}
      {message.steerStatus ? <Text style={styles.bubbleSaveText}>
        {message.steerStatus === 'applied' ? '已加入当前任务' : '当前任务已结束，已排到下一件'}
      </Text> : null}
      {/* 只有附件的消息没有可以按住的正文，按钮直接显示。 */}
      {pinned || !hasText ? <MessageActions text={message.text} copyLabel="复制这条消息" alignEnd styles={styles}
        onDelete={onDeleteMessage ? handleDelete : undefined} /> : null}
    </View>
  );
});

export const QueuedMessageRow = React.memo(function QueuedMessageRow({task, styles, onAction}: {
  task: AgentQueuedTask;
  styles: AgentButlerStyles;
  onAction: (action: 'edit' | 'steer') => void;
}) {
  const [open, setOpen] = useState(false);
  const act = (action: 'edit' | 'steer') => {
    setOpen(false);
    onAction(action);
  };
  return <View style={styles.userRow}>
    {task.attachments?.length ? <AgentMessageAttachments attachments={task.attachments} /> : null}
    {task.goal ? <View style={styles.userBubble}><BubbleInk text={task.goal} /><Text raw selectable style={styles.userText}>{task.goal}</Text></View> : null}
    {task.scheduled ? <View style={styles.queuePill}><Text style={styles.queueStatus}>定时任务 · 已排队</Text></View> : (
      <CollapsibleDrawer open={open} onToggle={() => setOpen(previous => !previous)}
        accessibilityLabel="排队消息操作" header={<Text style={[styles.queueStatus, { flex: 1 }]}>已排队 · 下一轮</Text>}
        style={styles.queueMenu} headerStyle={{ minHeight: 44, paddingVertical: 6 }}>
          <View style={[styles.userActions, {justifyContent: 'flex-end', gap: 8, paddingHorizontal: 8, paddingBottom: 8}]}>
            <Pressable accessibilityRole="button" accessibilityLabel="修改排队消息" feedback="button" onPress={() => act('edit')} style={styles.queueTarget}>
              <Text style={styles.secondaryText}>修改</Text>
            </Pressable>
            <Pressable accessibilityRole="button" accessibilityLabel="将排队消息插话到当前轮" feedback="button" onPress={() => act('steer')} style={[styles.queueTarget, styles.queueSteerTarget]}>
              <Text style={styles.smallActionText}>插话</Text>
            </Pressable>
          </View>
      </CollapsibleDrawer>
    )}
  </View>;
});

export const AgentAssistantBubble = React.memo(function AgentAssistantBubble({
  index, buddy, onChild,
  message,
  styles,
  onDeleteMessage,
  onPreviewDeliverable,
  onOpenMiniApp,
  onBuddyAvatar,
  session, onOpenDays, onFillDraft,
  pinned = false, onMenu,
}: HistoryRowProps) {
  const { text, deliverables } = message;
  const avatar = useBrandAvatar();
  const { isDark } = useTheme();
  const paper = sketchPaperFor(avatar.sketch, isDark);
  const brandName = useDisplayName();
  const displayName = buddy?.title ?? brandName;
  const handleDelete = useCallback(() => onDeleteMessage?.(index, message), [index, message, onDeleteMessage]);
  const hold = useHold(point => onMenu?.({ ...point, text: message.text, onDelete: onDeleteMessage ? handleDelete : undefined }));
  const hasText = text.trim().length > 0;
  return (
    <View nativeID={message.anchor && 'rurea-row-' + message.anchor} style={styles.assistantRow}>
      <View style={styles.assistantEditorial}>
        <View style={styles.assistantHeader}>
          {buddy ? (
            <Pressable
              accessibilityRole="button"
              accessibilityLabel={`${displayName}头像，查看伙伴面板`}
              onPress={onBuddyAvatar}
              disabled={!onBuddyAvatar}
            >
              <HandRing><BuddyAvatar value={buddy.avatar} size={28}/></HandRing>
            </Pressable>
          ) : <HandRing><Image source={avatar.small} style={[styles.historyAvatar, paper && { backgroundColor: paper[1] }]} resizeMode="cover" fadeDuration={0} /></HandRing>}
          <Text raw style={styles.assistantLabel}>{displayName}</Text>
        </View>
        {hasText ? <View {...hold}><MarkdownView text={text} inset={false} reply /></View> : null}
        {message.childId && <Pressable accessibilityRole="button" accessibilityLabel="查看后台任务详情" onPress={() => onChild?.(message.childId!)} style={styles.bubbleSaveBtn}><Text style={styles.smallActionText}>查看任务详情 ›</Text></Pressable>}
        {message.dataBrief && <DataBriefCard card={message.dataBrief} styles={styles} />}
        {message.days && session ? <DayCard session={session} card={message.days} onCalendar={onOpenDays} onAsk={onFillDraft} /> : null}
        {message.miniApps?.map(app => <View key={app.id} style={styles.miniAppCard}>
          <View style={styles.miniAppHead}>
            <View style={styles.miniAppIconBox}>
              {app.iconUri ? (
                <Image source={{ uri: app.iconUri }} style={styles.miniAppIconImage} resizeMode="cover" fadeDuration={0} />
              ) : (
                <Text style={styles.miniAppIcon}>{app.icon}</Text>
              )}
            </View>
            <View style={styles.miniAppMeta}>
              <Text raw style={styles.menuLabel} numberOfLines={1}>{app.name}</Text>
              {app.description ? <Text raw style={styles.menuDesc} numberOfLines={2}>{app.description}</Text> : null}
              {app.checkProblems ? <Text style={[styles.menuDesc, styles.menuTagTextWarn]}>{`做好后试开了一次，有 ${app.checkProblems} 处报错`}</Text> : null}
            </View>
          </View>
          <Pressable accessibilityRole="button" accessibilityLabel="打开小工具" feedback="button" onPress={() => onOpenMiniApp?.(app)}
            style={styles.miniAppOpenBtn}><Text style={styles.miniAppOpenText}>打开小工具</Text></Pressable>
        </View>)}
        {deliverables?.length ? (
          <AgentDeliverableList deliverables={deliverables} onPreview={onPreviewDeliverable} />
        ) : null}
        {pinned || !hasText ? <MessageActions text={text} copyLabel="复制回复全文" styles={styles}
          onDelete={onDeleteMessage ? handleDelete : undefined} /> : null}
      </View>
    </View>
  );
});
