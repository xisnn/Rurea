package com.dshpocket.agent.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * The Chinese calendar from 2020 to 2050, needed for 春节 or 中秋. The calendar built into Android is not used, because it can be a day off:
 * Android 15 puts 春节 2027 on 7 February instead of the 6th, as that new moon comes only minutes before midnight in Beijing.
 * Every month of this list agrees with the tables of the Hong Kong Observatory (hko.gov.hk, T2020c.txt to T2050c.txt).
 */
internal object LunarCalendar {
    /** For each year the day of 春节, then its months with 30 (1) or 29 (0) days. A leap month is x or o. */
    private val years = listOf(
        "2020-01-25 0111o10010101", "2021-02-12 011010101010", "2022-02-01 101011010101", "2023-01-22 01o0110110101",
        "2024-02-10 010010110110", "2025-01-29 101001o101110", "2026-02-17 101001001110", "2027-02-06 110100100110",
        "2028-01-26 11101o0100110", "2029-02-13 110101010011", "2030-02-03 010110101010", "2031-01-23 011o101101010",
        "2032-02-11 100101101101", "2033-01-31 01001010111o1", "2034-02-19 010010101101", "2035-02-08 101001001101",
        "2036-01-28 110100x001011", "2037-02-15 110100100101", "2038-02-04 110101010010", "2039-01-24 11011o1010100",
        "2040-02-12 101101011010", "2041-02-01 010101101101", "2042-01-22 01o0101011011", "2043-02-10 010010011011",
        "2044-01-30 1010010o10111", "2045-02-17 101001001011", "2046-02-06 101010100101", "2047-01-26 10110x0100101",
        "2048-02-14 011011010010", "2049-02-02 101011011010", "2050-01-23 010x010110110",
    ).associate { it.take(4).toInt() to (LocalDate.parse(it.take(10)) to it.drop(11)) }

    /** The day of [month] and [day] in the lunar year that begins in [year], not in a leap month. Null if there is no such day or it is not known. */
    fun dayOf(year: Int, month: Int, day: Int): LocalDate? {
        val (newYear, months) = years[year] ?: return null
        var start = newYear
        var number = 0
        for (length in months) {
            val days = if (length in "1x") 30 else 29
            if (length in "01" && ++number == month) return if (day in 1..days) start.plusDays(day - 1L) else null
            start = start.plusDays(days.toLong())
        }
        return null
    }

    /** The month and the day of [date]. A leap month has the number of the month before it. */
    fun of(date: LocalDate): Pair<Int, Int>? {
        val year = if (years[date.year]?.let { it.first <= date } == true) date.year else date.year - 1
        val (newYear, months) = years[year] ?: return null
        var left = ChronoUnit.DAYS.between(newYear, date)
        var number = 0
        for (length in months) {
            if (length in "01") number++
            val days = if (length in "1x") 30 else 29
            if (left < days) return number to left.toInt() + 1
            left -= days
        }
        return null
    }
}
