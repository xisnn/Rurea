package com.dshpocket.agent.core

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** Which day a journal page belongs to and when it is written. Times of day are minutes after midnight. */
object JournalClock {
    const val DEFAULT_MINUTES = 21 * 60 + 30

    /** Until this hour it is still the evening before: a page written at half past midnight tells of the day that just ended. */
    private const val NIGHT_ENDS = 5

    /** The oldest page that is still made up for after the phone was off. */
    private const val CATCH_UP_DAYS = 6L

    fun today(now: ZonedDateTime): LocalDate = now.toLocalDate().minusDays(if (now.hour < NIGHT_ENDS) 1 else 0)

    fun due(day: LocalDate, minutes: Int, zone: ZoneId): Long {
        require(minutes in 0 until 24 * 60)
        val date = day.plusDays(if (minutes < NIGHT_ENDS * 60) 1 else 0)
        return date.atTime(minutes / 60, minutes % 60).atZone(zone).toInstant().toEpochMilli()
    }

    /** The page after [done], but none that is too old to be worth writing. */
    fun after(done: LocalDate, now: ZonedDateTime): LocalDate = maxOf(done.plusDays(1), today(now).minusDays(CATCH_UP_DAYS))

    /**
     * What the page of [day] tells about: everything since the page before, up to its own time. Chats later in the evening
     * go to the next page instead of being lost. [before] is the end of the page before, if there is one.
     */
    fun span(day: LocalDate, minutes: Int, now: ZonedDateTime, before: Long?): LongRange {
        val from = maxOf(due(day.minusDays(1), minutes, now.zone), before ?: 0L)
        val at = now.toInstant().toEpochMilli()
        val until = if (today(now) == day) at else minOf(at, due(day, minutes, now.zone))
        return from + 1..until
    }

    /** Minutes until the next try: the model was out of reach or Rurea was busy. */
    fun retryMinutes(tries: Int): Long = RETRIES[tries.coerceIn(0, RETRIES.lastIndex)]

    private val RETRIES = longArrayOf(10, 30, 60, 120)
}
