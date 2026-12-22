package com.dshpocket.agent.core

/**
 * Policy for "keep using the background display after leaving Wi-Fi", which makes adbd listen on
 * [PORT]. adbd binds every network interface, so this is opt-in and closed again when switched off.
 */
object TcpKeepalivePolicy {

    const val PORT = 5555

    enum class CloseOutcome {
        NOT_LISTENING,
        CLOSED,
        /** A background daemon is alive; restarting adbd would kill it, so the port was left open. */
        IN_USE,
        FAILED,
    }

    /**
     * [savedChoice] is null when the user never touched the switch. Versions that defaulted to on
     * only saved a value from the switch itself, so upgraded installs without one turn off too.
     */
    fun enabled(savedChoice: Boolean?): Boolean = savedChoice == true

    /**
     * Closes the port unless a daemon depends on it. [requestClose] returns false when the switch
     * was turned back on in the meantime. adbd drops the port while it restarts and may open it
     * again, so CLOSED requires it to stay shut for [SETTLE_MS].
     */
    fun close(
        listening: () -> Boolean,
        paired: Boolean,
        daemonInUse: () -> Boolean,
        requestClose: () -> Boolean,
        pause: (Long) -> Unit,
    ): CloseOutcome {
        if (!listening()) return CloseOutcome.NOT_LISTENING
        if (daemonInUse()) return CloseOutcome.IN_USE
        if (!paired || !requestClose()) return CloseOutcome.FAILED
        var shutFor = 0L
        repeat((TIMEOUT_MS / POLL_MS).toInt()) {
            pause(POLL_MS)
            shutFor = if (listening()) 0L else shutFor + POLL_MS
            if (shutFor >= SETTLE_MS) return CloseOutcome.CLOSED
        }
        return CloseOutcome.FAILED
    }

    private const val POLL_MS = 200L
    private const val SETTLE_MS = 1_000L
    private const val TIMEOUT_MS = 4_000L
}
