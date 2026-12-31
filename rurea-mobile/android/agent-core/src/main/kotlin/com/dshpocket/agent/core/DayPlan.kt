package com.dshpocket.agent.core

import java.time.LocalDate

/**
 * When the user is told about a day. Once before it, and once more on the day itself where that was chosen; what was told is never
 * told again. There is at most one message a day, and what would come up in the next two days is told along with it, so that a
 * full month does not turn into a message every morning.
 */
object DayPlan {
    class Due(val day: KeptDay, val on: LocalDate)

    /** The day to tell about [on] beforehand. Nobody needs to hear about it on the day they wrote it down. */
    private fun KeptDay.telling(on: LocalDate): LocalDate? =
        if (ahead == 0 || toldAhead == on) null else maxOf(on.minusDays(ahead.toLong()), made.plusDays(1)).takeIf { it < on }

    /** Also on the day itself when the phone was off all the days before. */
    private fun KeptDay.dueOnTheDay(on: LocalDate) = toldDay != on && made < on && (onTheDay || telling(on) != null)

    private fun KeptDay.due(today: LocalDate): Due? {
        val on = next(today) ?: return null
        return Due(this, on).takeIf { if (on == today) dueOnTheDay(on) else telling(on)?.let { it <= today } == true }
    }

    /** What to tell about on [today], the nearest first. */
    fun due(days: List<KeptDay>, today: LocalDate): List<Due> {
        val now = days.mapNotNull { it.due(today) }
        if (now.isEmpty()) return now
        val soon = (days - now.map { it.day }.toSet()).mapNotNull { day ->
            day.next(today)?.takeIf { on -> on > today && day.telling(on)?.let { it <= today.plusDays(TOGETHER) } == true }?.let { Due(day, it) }
        }
        return (now + soon).sortedBy { it.on }
    }

    fun told(day: KeptDay, on: LocalDate, today: LocalDate): KeptDay = if (on == today) day.copy(toldAhead = on, toldDay = on) else day.copy(toldAhead = on)

    /**
     * Who says it. One companion speaks for all, the one of the nearest day, but nobody tells what only another one knows.
     * [here]: whether a companion still exists; the empty name is the ordinary chat.
     */
    fun speakers(due: List<Due>, here: (String) -> Boolean): Map<String, List<Due>> {
        fun Due.teller() = day.teller.takeIf(here).orEmpty()
        val first = due.firstOrNull { !it.day.only }?.teller()
        return due.groupBy { if (it.day.only) it.teller() else first!! }
    }

    /** The next date from [from] on with something to tell. */
    fun nextDate(days: List<KeptDay>, from: LocalDate): LocalDate? = days.mapNotNull { day ->
        generateSequence(day.next(from)) { day.next(it.plusDays(1)) }.take(3).firstNotNullOfOrNull { on ->
            day.telling(on)?.let { maxOf(it, from) } ?: on.takeIf { day.dueOnTheDay(it) }
        }
    }.minOrNull()

    /** The first time the user will hear about [day]. */
    fun firstWord(day: KeptDay, today: LocalDate): LocalDate? = nextDate(listOf(day), today)

    private const val TOGETHER = 2L
}
