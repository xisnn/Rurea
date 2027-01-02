import React, { useEffect, useRef, useState } from 'react';
import { AppState } from 'react-native';

import { AgentStreamingBubble } from './AgentStreamingBubble';
import {
  advanceRevealedLength,
  safeSlice,
  TYPEWRITER_TICK_MS,
  type StreamingBubbleState,
} from '../core/agentStream';

const isAppForeground = () => AppState.currentState === 'active';

export function AgentStreamingReply({
  bubble,
  latestEventSummary,
  active,
  stopDisabled,
  reduceMotion,
  avatarValue,
  settledLabel,
  onStop,
  onAdvance,
}: {
  bubble: StreamingBubbleState;
  latestEventSummary: string | null;
  active: boolean;
  stopDisabled: boolean;
  reduceMotion: boolean;
  avatarValue?: string;
  settledLabel?: string;
  onStop: () => void;
  onAdvance: () => void;
}) {
  const targetLen = bubble.targetText.length;
  const instantReveal = reduceMotion || bubble.mode === 'settling' || bubble.mode === 'stopping';
  const [revealedLen, setRevealedLen] = useState(() => advanceRevealedLength(0, targetLen, instantReveal));
  // 每一步开始时原生端会清空上一句。先留着，等有新的字再换，否则正文每一步都会缩一下再长出来。
  const lastWords = useRef('');
  // 没通过核对的回答不算数，可是一下子抹掉，看的人只觉得字没了。让它淡着留在原处，写明还在核对，新的字来了再换。
  const shown = useRef('');
  const checked = useRef(bubble.rejected ?? 0);
  const checking = useRef(false);
  if ((bubble.rejected ?? 0) > checked.current) {
    checked.current = bubble.rejected ?? 0;
    checking.current = shown.current !== '';
    lastWords.current = '';
  }
  // 核对后常常原样再说一遍：说到同样长之前不动，免得缩回一个字从头打。
  const same = useRef(0);
  if (checking.current && bubble.targetText && !shown.current.startsWith(bubble.targetText)) {
    checking.current = false;
    same.current = bubble.targetText.startsWith(shown.current) ? shown.current.length : 0;
  }
  if (!bubble.targetText) same.current = 0;
  if (bubble.targetText) lastWords.current = bubble.targetText;
  const stillChecking = checking.current && (bubble.mode === 'working' || bubble.mode === 'streaming');
  const text = stillChecking
    ? shown.current
    : !bubble.targetText && (bubble.mode === 'working' || bubble.mode === 'settling')
      ? lastWords.current
      : instantReveal ? bubble.targetText : safeSlice(bubble.targetText, Math.max(1, revealedLen, same.current));
  if (!stillChecking) shown.current = text;

  useEffect(() => {
    if (instantReveal || revealedLen > targetLen) {
      setRevealedLen(targetLen);
      return;
    }
    if (!active || revealedLen === targetLen) return;
    const timer = setTimeout(() => {
      if (isAppForeground()) {
        setRevealedLen((current) => advanceRevealedLength(current, targetLen, false));
      }
    }, TYPEWRITER_TICK_MS);
    return () => clearTimeout(timer);
  }, [active, instantReveal, revealedLen, targetLen]);

  useEffect(() => {
    if (active && text.length > 0) onAdvance();
  }, [active, onAdvance, text.length]);

  if (bubble.mode === 'hidden' || (bubble.mode === 'settling' && !text)) return null;
  const statusLabel =
    bubble.mode === 'settling' && settledLabel
      ? settledLabel
      : stillChecking
        ? '下面这段还在核对，可能会改'
      : latestEventSummary && bubble.mode === 'working'
        ? `${bubble.statusLabel} · ${latestEventSummary}`
        : bubble.statusLabel;
  return (
    <AgentStreamingBubble
      mode={bubble.mode}
      statusLabel={statusLabel}
      text={text}
      checking={stillChecking}
      showCursor={bubble.showCursor && !stillChecking}
      canStop={bubble.canStop}
      stopDisabled={stopDisabled}
      reduceMotion={reduceMotion || !active}
      avatarValue={avatarValue}
      onStop={onStop}
    />
  );
}
