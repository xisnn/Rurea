package com.dshpocket.agent.core

import java.time.LocalDate
import java.time.YearMonth

/** Where the days of a month lie on a page of 1080 × 1440, and what lies on them: the journal behind today, the days to remember from today on. */
class MonthPlan(val month: YearMonth) {
    class Spot(val x: Float, val top: Float, val column: Int, val row: Int)
    /** Where the moods are counted, in free cells or below a month without any. */
    class Legend(val x: Float, val y: Float, val columns: Int, val step: Float)

    /** Free cells before the first day. Weeks start on Monday. */
    val lead = month.atDay(1).dayOfWeek.value - 1
    val rows = (lead + month.lengthOfMonth() + 6) / 7
    private val free = rows * 7 - lead - month.lengthOfMonth()
    val high = minOf(ROOM / rows, TALL)
    /** 1 when a week has all the height it wants, less in a month of six weeks. */
    val size = high / TALL

    fun spot(day: Int): Spot = (lead + day - 1).let { Spot(LEFT + (it % 7 + 0.5f) * WIDE, TOP + it / 7 * high, it % 7, it / 7) }

    val legend: Legend = when {
        lead >= 3 -> Legend(LEFT + 34f, TOP + 56f * size, 2, 54f * size)
        free >= 3 -> Legend(LEFT + (7 - free) * WIDE + 34f, TOP + (rows - 1) * high + 56f * size, 2, 54f * size)
        rows == 4 -> Legend(LEFT + 34f, TOP + 4 * high + 60f, 3, 54f)
        else -> (if (lead >= free) LEFT else LEFT + (7 - free) * WIDE).let { Legend(it + 30f, (if (lead >= free) TOP else TOP + (rows - 1) * high) + 34f * size, 1, 36f * size) }
    }

    /** What a day of this month shows. Behind today only the journal; today the page as soon as it is there. */
    enum class Kind { PAGE, DAYS, NOTHING }

    fun kind(on: LocalDate, today: LocalDate, written: Boolean, kept: Boolean): Kind = when {
        written && on <= today -> Kind.PAGE
        kept && on >= today -> Kind.DAYS
        else -> Kind.NOTHING
    }

    companion object {
        const val LEFT = 40f
        const val WIDE = 1000f / 7
        const val TOP = 276f
        private const val TALL = 197f
        private const val ROOM = 985f
    }
}
