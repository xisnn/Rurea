package com.dshpocket.agent.core

import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MonthPlanTest {
    private val months = generateSequence(YearMonth.of(2026, 1)) { it.plusMonths(1) }.takeWhile { it.year < 2034 }.toList()

    @Test fun everyDayHasItsOwnPlaceOnThePage() {
        assertEquals(listOf(4, 5, 6), months.map { MonthPlan(it).rows }.distinct().sorted())
        for (month in months) {
            val plan = MonthPlan(month)
            val spots = (1..month.lengthOfMonth()).map { plan.spot(it) }
            assertEquals(month.toString(), spots.size, spots.map { it.x to it.top }.distinct().size)
            assertTrue(month.toString(), spots.all { it.x - MonthPlan.WIDE / 2 >= 0 && it.x + MonthPlan.WIDE / 2 <= 1080 && it.top >= MonthPlan.TOP })
            assertTrue("$month leaves room for what comes next", MonthPlan.TOP + plan.rows * plan.high <= 1270)
            spots.forEachIndexed { i, spot -> assertEquals("$month ${i + 1}", month.atDay(i + 1).dayOfWeek.value - 1, ((spot.x - MonthPlan.LEFT) / MonthPlan.WIDE).toInt()) }
        }
    }

    @Test fun theDaysOfTheUserAreOnlyAhead() {
        val today = LocalDate.of(2027, 1, 19)
        val plan = MonthPlan(YearMonth.of(2027, 1))
        fun kind(on: LocalDate, written: Boolean, kept: Boolean) = plan.kind(on, today, written, kept)
        assertEquals("what is over is the journal's", MonthPlan.Kind.NOTHING, kind(today.minusDays(1), false, true))
        assertEquals(MonthPlan.Kind.PAGE, kind(today.minusDays(1), true, true))
        assertEquals("until the page of today is written", MonthPlan.Kind.DAYS, kind(today, false, true))
        assertEquals(MonthPlan.Kind.PAGE, kind(today, true, true))
        assertEquals("a clock that was set back writes nothing into the future", MonthPlan.Kind.DAYS, kind(today.plusDays(3), true, true))
        assertEquals(MonthPlan.Kind.NOTHING, kind(today.plusDays(3), true, false))
    }
}
