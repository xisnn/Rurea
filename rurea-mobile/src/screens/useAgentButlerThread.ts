import type React from 'react';
import { useCallback, useRef, useState } from 'react';

import { agentClient, type AgentThreadMessage } from '../core/agent';
import { reconcileAgentThread } from '../core/agentScreenRefresh';

/** The messages of the open chat. */
export function useAgentButlerThread(): {
  thread: AgentThreadMessage[];
  setThread: React.Dispatch<React.SetStateAction<AgentThreadMessage[]>>;
  /** False until the open chat has been read: a chat that is still loading is not an empty one. */
  threadRead: boolean;
  refreshThread: () => Promise<void>;
  /** Another chat was opened. `empty` when it is known to have no messages. */
  leaveThread: (empty: boolean) => void;
} {
  const [thread, setThread] = useState<AgentThreadMessage[]>([]);
  const [threadRead, setThreadRead] = useState(false);
  const readId = useRef(0);

  const refreshThread = useCallback(async () => {
    const id = ++readId.current;
    try {
      const next = await agentClient.thread();
      if (id === readId.current) setThread((previous) => reconcileAgentThread(previous, next));
    } catch {
      // Live status remains usable even if thread read fails.
    } finally {
      if (id === readId.current) setThreadRead(true);
    }
  }, []);

  const leaveThread = useCallback((empty: boolean) => {
    ++readId.current;
    setThread([]);
    setThreadRead(empty);
  }, []);

  return { thread, setThread, threadRead, refreshThread, leaveThread };
}
