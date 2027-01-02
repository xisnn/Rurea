package com.dshpocket.agent.core

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * A time as the user would say it: "2027-01-08 15:00" on this phone. Models that had to work out epoch milliseconds or
 * the seconds until then were off by a minute and a half, or by a factor of a thousand.
 */
object LocalMoment {
    const val FORMAT = "yyyy-MM-dd HH:mm"
    private val shape = Regex("(\\d{4}-\\d{2}-\\d{2})(?:[ T](\\d{2}):(\\d{2})(?::\\d{2})?)?")
    private val out = DateTimeFormatter.ofPattern(FORMAT)
    /** Milliseconds since 1973 have at least twelve digits, seconds reach that in the year 5138. */
    private const val FIRST_MS = 100_000_000_000L

    /** [dateOnly]: a day without a time means its first minute. A time without that meaning is asked for. */
    fun parse(text: String, name: String, zone: ZoneId = ZoneId.systemDefault(), dateOnly: Boolean = false): Long {
        val match = requireNotNull(shape.matchEntire(text.trim())) { "$name must be local time as $FORMAT" }
        val (day, hour, minute) = match.destructured
        require(dateOnly || hour.isNotEmpty()) { "$name needs a time of day too: $FORMAT" }
        return try {
            val date = LocalDate.parse(day)
            (if (hour.isEmpty()) date.atStartOfDay() else date.atTime(hour.toInt(), minute.toInt())).atZone(zone).toInstant().toEpochMilli()
        } catch (_: DateTimeException) {
            throw IllegalArgumentException("$name is not a real date or time: ${text.trim()}")
        }
    }

    /** [argument] is local text. A number is only taken for milliseconds if it can be one. */
    fun of(argument: Any?, name: String, zone: ZoneId = ZoneId.systemDefault(), dateOnly: Boolean = false): Long = when (argument) {
        is String -> parse(argument, name, zone, dateOnly)
        is Number -> milliseconds(argument.toString().toLongOrNull(), name)
        else -> throw IllegalArgumentException("$name must be local time as $FORMAT")
    }

    fun milliseconds(value: Long?, name: String): Long {
        requireNotNull(value) { "$name must be local time as $FORMAT" }
        require(value >= FIRST_MS) { "$name looks like seconds, not milliseconds. Give local time as $FORMAT instead" }
        return value
    }

    fun text(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone).format(out)
}
