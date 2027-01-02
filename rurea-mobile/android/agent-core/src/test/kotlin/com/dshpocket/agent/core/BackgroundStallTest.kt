package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundStallTest {
    private fun StallWatch.beats(from: Long, to: Long, screenOn: Boolean) =
        (from..to step 500).mapNotNull { beat(it, screenOn) }

    /** As measured on the vivo: twenty seconds after the lock everything stands still until the phone is unlocked. */
    @Test fun gapBetweenTwoBeatsIsAStandstill() {
        val watch = StallWatch()
        assertTrue(watch.beats(0, 10_000, true).isEmpty())
        assertTrue(watch.beats(10_500, 30_500, false).isEmpty())
        assertEquals(StallWatch.Finding.Stalled(180_000), watch.beat(210_500, true))
        assertNull("told once", watch.beat(211_000, true))
    }

    @Test fun goingOnBehindTheLockedScreenProvesThatItWorks() {
        val watch = StallWatch()
        assertTrue(watch.beats(0, 5_000, true).isEmpty())
        assertTrue("the twenty seconds after which the vivo stops are not enough", watch.beats(5_500, 45_000, false).isEmpty())
        assertEquals(listOf(StallWatch.Finding.Proven), watch.beats(45_500, 400_000, false))
        assertEquals("and a later standstill counts", StallWatch.Finding.Stalled(60_000), watch.beat(460_000, false))
        val interrupted = StallWatch()
        assertTrue("a short look at the phone starts it again", (interrupted.beats(0, 40_000, false) +
            interrupted.beats(40_500, 41_000, true) + interrupted.beats(41_500, 80_000, false)).isEmpty())
    }

    @Test fun timeWithoutATaskIsNoStandstill() {
        val watch = StallWatch()
        watch.beat(0, false); watch.rest()
        assertNull(watch.beat(900_000, false))
        assertNull("the clock of the locked screen starts again too", watch.beat(929_000, false))
    }

    @Test fun onlyVivoHasItsOwnPage() {
        assertTrue(BackgroundPowerGuide.isVivo("vivo") && BackgroundPowerGuide.isVivo("VIVO", "iQOO") && BackgroundPowerGuide.isVivo("", "iqoo"))
        assertFalse(BackgroundPowerGuide.isVivo("Xiaomi", "Redmi") || BackgroundPowerGuide.isVivo(""))
        assertEquals(listOf(1L, 1L, 3L), listOf(1_000L, 80_000L, 181_000L).map(BackgroundPowerGuide::minutes))
    }

    @Test fun noticeShowsPlainWordsFromTheAnswer() {
        assertEquals("做好了 三份文件都在这里： 报价.xlsx 合计 128 元",
            RunDoneText.of("## 做好了\n\n三份文件都在这里：\n- **报价.xlsx**\n\n| a | b |\n|---|---|\n\n1. 合计 `128` 元"))
        assertEquals("看说明", RunDoneText.of("看[说明](https://example.com/a)\n```\ncode\n```"))
        assertEquals("", RunDoneText.of("```\nonly code\n```")); assertEquals("", RunDoneText.of(null))
        val long = RunDoneText.of("😀".repeat(300))
        assertEquals("never half an emoji", "😀".repeat(110) + "…", long)
        assertEquals("a minus in a sum stays", "剩 5 - 3 = 2", RunDoneText.of("剩 5 - 3 = 2"))
    }
}
