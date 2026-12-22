package com.dshpocket.agent.core

import com.dshpocket.agent.core.TcpKeepalivePolicy.CloseOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TcpKeepalivePolicyTest {

    private var requests = 0
    private var waitedMs = 0L

    /** [listening] answers successive probes; the last answer repeats. */
    private fun close(
        vararg listening: Boolean,
        paired: Boolean = true,
        inUse: Boolean = false,
        sent: Boolean = true,
    ): CloseOutcome {
        var probe = 0
        return TcpKeepalivePolicy.close(
            listening = { listening[minOf(probe++, listening.lastIndex)] },
            paired = paired,
            daemonInUse = { inUse },
            requestClose = { requests++; sent },
            pause = { waitedMs += it },
        )
    }

    @Test
    fun staysOffForNewUsersAndUpgradesThatNeverTouchedTheSwitch() {
        assertFalse(TcpKeepalivePolicy.enabled(null))
    }

    @Test
    fun upgradesKeepAnExplicitChoice() {
        assertTrue(TcpKeepalivePolicy.enabled(true))
        assertFalse(TcpKeepalivePolicy.enabled(false))
    }

    @Test
    fun nothingIsSentWhenThePortIsAlreadyClosed() {
        assertEquals(CloseOutcome.NOT_LISTENING, close(false, inUse = true))
        assertEquals(0, requests)
    }

    @Test
    fun aLiveDaemonIsNeverInterrupted() {
        assertEquals(CloseOutcome.IN_USE, close(true, inUse = true))
        assertEquals(0, requests)
    }

    @Test
    fun anUnpairedKeyOrAReenabledSwitchLeavesThePortAlone() {
        assertEquals(CloseOutcome.FAILED, close(true, paired = false))
        assertEquals(0, requests)
        assertEquals(CloseOutcome.FAILED, close(true, sent = false))
        assertEquals(0L, waitedMs)
    }

    @Test
    fun reportsClosedOnceThePortStaysShut() {
        assertEquals(CloseOutcome.CLOSED, close(true, true, false))
        assertEquals(1, requests)
    }

    @Test
    fun aPortThatComesBackAfterTheRestartIsNotReportedClosed() {
        assertEquals(CloseOutcome.FAILED, close(true, false, false, true))
        assertEquals(1, requests)
        assertTrue(waitedMs <= 4_000L)
    }
}
