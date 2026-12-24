package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class BuddyGreetingTest {
    private val zone = ZoneId.of("Asia/Tokyo")
    private val now = ZonedDateTime.of(2026, 3, 5, 19, 45, 0, 0, zone)
    private fun turn(fromUser: Boolean, text: String, at: ZonedDateTime) = BuddyGreeting.Turn(fromUser, text, at.toInstant().toEpochMilli())

    @Test
    fun oldLinesCarryTheirTimeAndThePresentComesLast() {
        val brief = BuddyGreeting.brief(now, listOf(
            turn(true, "早", now.minusHours(5)),
            turn(false, "早呀，\n今天想做什么？", now.minusHours(5).plusMinutes(1)),
            turn(true, "先去散步", now.minusHours(4)),
        ), "## 散步\n喜欢河边")
        assertEquals("""
            以前的聊天记录：
            [今天 14:45] 对方：早
            [今天 14:46] 你：早呀， 今天想做什么？
            [今天 15:45] 对方：先去散步

            相关记忆：
            ## 散步
            喜欢河边

            现在是 2026-03-05 星期四 19:45，晚上。对方上次说话是 4 小时前，之后没有再发消息。请你主动说一句。
        """.trimIndent(), brief)
    }

    @Test
    fun daysAreCountedByTheCalendarOfThePhone() {
        val lines = BuddyGreeting.brief(now, listOf(
            turn(true, "a", now.minusDays(9)), turn(true, "b", now.minusDays(2)), turn(true, "c", now.minusHours(20)), turn(false, "d", now.minusMinutes(3)),
        ), "").lines()
        assertEquals(listOf("[2026-02-24 19:45] 对方：a", "[前天 19:45] 对方：b", "[昨天 23:45] 对方：c", "[今天 19:42] 你：d"), lines.subList(1, 5))
        assertTrue(lines.last().contains("对方上次说话是 20 小时前"))
        assertTrue(BuddyGreeting.brief(now, listOf(turn(true, "a", now.minusDays(9))), "").contains("9 天前"))
        // A clock that was set back must not produce a time in the future.
        assertTrue(BuddyGreeting.brief(now, listOf(turn(true, "a", now.plusHours(3))), "").contains("上次说话是刚才"))
    }

    @Test
    fun aFirstGreetingNeedsNoHistory() {
        assertEquals("现在是 2026-03-05 星期四 19:45，晚上。对方最近没有说过话。请你主动说一句。", BuddyGreeting.brief(now, emptyList(), " "))
    }

    @Test
    fun aLongLineIsCut() {
        val line = BuddyGreeting.brief(now, listOf(turn(true, "长".repeat(900), now)), "").lines()[1]
        assertEquals(240, line.count { it == '长' })
    }

    @Test
    fun aGreetingHasToFitTheClock() {
        for (text in listOf("早呀～今天起这么早是有什么事呀？", "早安！", "宝宝，早呀", "早。", "早上好呀", "起得真早", "Good morning!", "おはよう")) {
            assertFalse(text, BuddyGreeting.fits(text, 19))
            assertFalse(text, BuddyGreeting.fits(text, 0))
            assertTrue(text, BuddyGreeting.fits(text, 8))
        }
        assertFalse(BuddyGreeting.fits("晚安，好梦", 9))
        assertTrue(BuddyGreeting.fits("晚安，好梦", 23))
        assertFalse(BuddyGreeting.fits("晚上好", 10))
        assertTrue(BuddyGreeting.fits("晚上好", 19))
        assertFalse(BuddyGreeting.fits("下午好呀", 8))
        assertTrue(BuddyGreeting.fits("中午好", 12))
    }

    @Test
    fun otherSentencesAreNotTakenForGreetings() {
        for (text in listOf("今晚可要早点睡哦", "早就想问你了，散步开心吗？", "明早安排好了吗？", "今晚安排了什么？", "今晚安静多了", "时间还早呀，要不要看部电影？",
            "早上好冷，出门记得加衣服", "下午好像要下雨", "昨天睡到下午三点，今天呢？", "忙完了吗？")) {
            for (hour in 0..23) assertTrue("$text at $hour", BuddyGreeting.fits(text, hour))
        }
    }

    @Test
    fun everyHourCanBeGreeted() {
        for (hour in 0..23) assertTrue("$hour", listOf("早上好", "中午好", "下午好", "晚上好").any { BuddyGreeting.fits(it, hour) })
    }

    @Test
    fun theInstructionsSayThatNobodyHasSpoken() {
        // The acceptance server recognises check-ins by this beginning.
        assertTrue(BuddyGreeting.INSTRUCTIONS.startsWith("UNATTENDED。仅用一句"))
        assertTrue("对方现在没有发消息" in BuddyGreeting.INSTRUCTIONS)
    }
}
