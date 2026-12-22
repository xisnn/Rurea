package com.dshpocket.agent.core

import com.dshpocket.agent.core.ScreenSettle.Marks
import org.junit.Assert.*
import org.junit.Test

class ScreenSettleTest {
    private val limits = ScreenSettle.Limits(leastMs = 0, idleMs = 300, busyMs = 500, pageMs = 1_500, quietMs = 200)
    private val before = Marks(10, 3)

    /** Runs one wait: [changes] and [pages] are the times at which something moves or a window opens. */
    private fun wait(changes: List<Long> = emptyList(), pages: List<Long> = emptyList(), limits: ScreenSettle.Limits = this.limits,
        stopAt: Long = Long.MAX_VALUE, loadedAt: Long = 0, asked: MutableList<Long> = mutableListOf()): Pair<Boolean, Long> {
        var time = 0L
        val all = (changes + pages).sorted()
        val result = ScreenSettle.await(limits, before,
            marks = { Marks(10L + all.count { it <= time }, 3L + pages.count { it <= time }) }, now = { time },
            loaded = { asked += time; time >= loadedAt },
            pause = { ms ->
                assertTrue(ms > 0)
                // An event wakes the wait, exactly like the monitor does on the phone.
                time = minOf(time + ms, all.firstOrNull { it > time } ?: Long.MAX_VALUE)
                time < stopAt
            })
        return result to time
    }

    @Test fun nothingHappensKeepsTheUsualWait() = assertEquals(true to 300L, wait())

    @Test fun aQuietScreenIsReadEarlyAndEachChangeStartsTheQuietTimeAgain() {
        assertEquals(true to 230L, wait(listOf(30)))
        assertEquals(true to 350L, wait(listOf(30, 90, 150)))
        // The change happened during the action itself, before the wait began.
        assertEquals(true to 200L, wait(listOf(0)))
        assertEquals(true to 350L, wait(listOf(30), limits = limits.copy(leastMs = 350)))
    }

    @Test fun aRunningClockOrVideoCannotHoldTheActionUp() =
        assertEquals(true to 500L, wait((0L..5_000L step 40).toList()))

    @Test fun aNewPageGetsTimeToLoadUpToItsOwnLimit() {
        assertEquals(true to 1_000L, wait(changes = (100L..800L step 100).toList(), pages = listOf(50)))
        assertEquals(true to 1_500L, wait(changes = (100L..5_000L step 100).toList(), pages = listOf(50)))
    }

    @Test fun anEmptyNewPageIsNotTakenAsFinishedAndIsAskedOncePerChange() {
        val asked = mutableListOf<Long>()
        assertEquals(true to 900L, wait(changes = listOf(700), pages = listOf(50), loadedAt = 700, asked = asked))
        assertEquals(listOf(250L, 900L), asked)
        assertEquals(true to 1_500L, wait(pages = listOf(50), loadedAt = 9_000))
    }

    @Test fun stoppingTheRunEndsTheWaitAtOnce() = assertEquals(false to 60L, wait(listOf(60), stopAt = 60))
}
