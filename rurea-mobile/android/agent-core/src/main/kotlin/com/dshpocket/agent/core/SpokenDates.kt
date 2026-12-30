package com.dshpocket.agent.core

import java.text.Normalizer
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs

/**
 * Works out which day is meant by words such as 明天, 下周六, 1月9号 or “in 3 days”, so that no model has to count.
 * Weeks start on Monday. Words it does not know (月底, 过几天) are simply not found.
 */
internal object SpokenDates {
    /** A day, a month or a year. What the words leave open is null. */
    data class Point(val year: Int?, val month: Int? = null, val day: Int? = null) {
        constructor(date: LocalDate) : this(date.year, date.monthValue, date.dayOfMonth)

        /** Whether this names [known], or a part of it such as its month, and nothing beyond it. */
        fun fits(known: Point): Boolean = (year == null || year == known.year) &&
            (month == null || month == known.month) && (day == null || day == known.day)

        override fun toString(): String = listOfNotNull(year?.toString(), month?.let(::two), day?.let(::two)).joinToString("-")
        private fun two(number: Int) = number.toString().padStart(2, '0')
    }

    /**
     * Date words in a text. More than one of [points]: the words can mean each of them, or with [span] all days from the first to the last.
     * [written]: a date of the calendar such as 1月9号, not one counted from the day of speaking.
     */
    data class Found(val words: String, val range: IntRange, val points: List<Point>, val written: Boolean, val span: Boolean) {
        /** The one day these words mean, if there is no doubt. */
        val day: Point? get() = points.singleOrNull()?.takeIf { it.day != null }

        fun meaning(name: (Point) -> String = Point::toString): String = "$words = ${points.joinToString(if (span) " to " else " or ", transform = name)}"
    }

    private class Rule(pattern: String, val written: Boolean = false, val span: Boolean = false, val read: (List<String>, LocalDate) -> List<Point?>) {
        val regex = Regex(pattern, RegexOption.IGNORE_CASE)
    }

    private const val N = "(\\d{1,3}|[一二两三四五六七八九]?十[一二三四五六七八九]?|[一二两三四五六七八九])"
    private const val NOT_AFTER_NUMBER = "(?<![\\d一二两三四五六七八九十])"
    private const val WEEK = "(?:周|星期|礼拜)"
    private const val NOT_LUNAR = "(?<![农阴旧]历)"
    /** Not 下周三次, 下周三天 or 下周一起去. But 下周五回学校, 下周三天津见 and 下周一起飞 name the weekday; 回 as “times” is rare here. */
    private const val WEEKDAY = "(一(?!起(?![飞程床]))|[二三四五六日天])(?![次节遍趟个顿]|天(?![气津黑亮]))"
    private const val MONTHS = "(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"
    private const val WEEKDAYS = "(mon|tues|wednes|thurs|fri|satur|sun)day(?!s)"

    private val rules = listOf(
        // 农历八月十五, 正月初五, 大年初三. A plain 八月十五 can be of either calendar. Not 反正月初一定要交, 9月初三天 or 正月三场雪.
        Rule("(?:(农历|阴历|旧历)的?\\s?)?(?:((?:19|20)\\d{2})年)?(?:(?<![反真闰])(正|冬|腊|$N)月\\s?|大年(?=初))" +
            "(?:初(十|一(?![定直起些样])|[二三四五六七八九](?!十)|\\d{1,2}+)|(廿[一二三四五六七八九]?|(?>$N)))(?!一?(?:[个次周人]|天(?![气津黑亮])))([日号])?") { g, on ->
            val (era, year, month) = g.drop(1)
            val named = month in lunarMonths
            val day = g[5].ifEmpty { g[6] }.let { if (it.startsWith("廿")) 20 + (it.getOrNull(1)?.let { one -> count("$one") } ?: 0) else count(it) }
            val lunar = era.isNotEmpty() || (if (g[5].isEmpty()) named && (day > 10 || g[8].isNotEmpty()) else named || !g[5].first().isDigit())
            fun fallsOn(inYear: Int) = LunarCalendar.dayOf(inYear, lunarMonths[month] ?: count(month), day)
            when {
                !lunar || (g[5].isNotEmpty() && day > 10) -> emptyList()
                year.isNotEmpty() -> listOf(fallsOn(year.toInt())?.let(::Point))
                else -> closest((on.year - 2..on.year + 1).mapNotNull(::fallsOn), on)
            }
        },

        // Holidays. 清明 is not known. 元宵 without 节 is something to eat.
        Rule("(?:(前|去|今|明|[后後])年的?|((?:19|20)\\d{2})年的?)?(元旦|情人节|(?<![初十])五一(?!班)|劳动节|国庆|平安夜|圣诞|(?<![a-z])christmas(?! eve)|春节|元宵(?=节)|端午|七夕|中秋|重阳(?=节)|除夕夜?|大年三十)节?") { g, on ->
            val name = g[3].lowercase(Locale.ROOT)
            when {
                g[2].isNotEmpty() -> listOf(holiday(name, g[2].toInt())?.let(::Point))
                g[1].isNotEmpty() -> holidayIn(name, on.year + yearsFromNow.getValue(g[1]), on)
                else -> closest((on.year - 1..on.year + 1).mapNotNull { holiday(name, it) }, on)
            }
        },

        // Dates of the calendar.
        Rule("(?<!\\d)((?:19|20)\\d{2})\\s?[-/.年]\\s?(\\d{1,2})\\s?[-/.月]\\s?(\\d{1,2})(?!\\d)[日号]?", written = true) { g, _ ->
            listOf(day(g[1].toInt(), g[2].toInt(), g[3].toInt()))
        },
        Rule("(?<!\\d)((?:19|20)\\d{2})(?:年\\s?(\\d{1,2})月|-(0[1-9]|1[0-2]))(?![\\d-])", written = true) { g, _ ->
            listOf(month(g[1].toInt(), (g[2] + g[3]).toInt()))
        },
        Rule("(?<!\\d)((?:19|20)\\d{2})年", written = true) { g, _ -> listOf(Point(g[1].toInt())) },
        Rule("(前|去|今|明|[后後])年\\s?${N}月(?:份)?(?:$N[日号])?") { g, on ->
            val year = on.year + yearsFromNow.getValue(g[1])
            listOf(if (g[3].isEmpty()) month(year, count(g[2])) else day(year, count(g[2]), count(g[3])))
        },
        Rule("(上{1,2}|这|本|下{1,2})个?月\\s?$N[日号]") { g, on ->
            val month = on.plusMonths(stepsFromNow(g[1]))
            listOf(day(month.year, month.monthValue, count(g[2])))
        },
        Rule("$NOT_LUNAR$NOT_AFTER_NUMBER${N}月$N[日号]", written = true) { g, on -> closest(count(g[1]), count(g[2]), on) },
        Rule("$NOT_LUNAR(?:(?<!\\d)(\\d{1,2})月(?:份)?(?![\\d日号])|$NOT_AFTER_NUMBER${N}月份)", written = true) { g, on ->
            closest(count(g[1].ifEmpty { g[2] }), null, on)
        },
        Rule("(?<![a-z])$MONTHS\\.?\\s+(\\d{1,2})(?:st|nd|rd|th)?(?!\\d)(?:,?\\s+((?:19|20)\\d{2}))?", written = true) { g, on ->
            english(g[1], g[2], g[3], on)
        },
        Rule("(?<!\\d)(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:of\\s+)?$MONTHS(?![a-z])(?:,?\\s+((?:19|20)\\d{2}))?", written = true) { g, on ->
            english(g[2], g[1], g[3], on)
        },

        // Weeks.
        Rule("(上{1,2}|这|本|下{1,3})个?$WEEK$WEEKDAY") { g, on -> listOf(Point(week(on, stepsFromNow(g[1])).plusDays("一二三四五六日天".indexOf(g[2]).coerceAtMost(6).toLong()))) },
        Rule("(上{1,2}|这|本|下{1,3})个?${WEEK}末", span = true) { g, on -> week(on, stepsFromNow(g[1])).let { listOf(Point(it.plusDays(5)), Point(it.plusDays(6))) } },
        Rule("(上{1,2}|这|本|下{1,3})个?$WEEK", span = true) { g, on -> wholeWeek(on, stepsFromNow(g[1])) },
        Rule("(再来|先々|先|今|来)週の?([月火水木金土日])曜日?") { g, on -> listOf(Point(week(on, stepsFromNow(g[1])).plusDays("月火水木金土日".indexOf(g[2]).toLong()))) },
        Rule("(再来|先々|先|今|来)週", span = true) { g, on -> wholeWeek(on, stepsFromNow(g[1])) },
        Rule("(?<![每个各隔到至、和上下这本一二两三四五六七八九十几\\d])$WEEK$WEEKDAY(?![到至、和-])") { g, on -> around("一二三四五六日天".indexOf(g[1]).coerceAtMost(6), on) },
        Rule("(?<![毎週のと・])([月火水木金土日])曜日?") { g, on -> around("月火水木金土日".indexOf(g[1]), on) },
        Rule("(?<![a-z])(last|this|next)\\s+(week|month|year)(?![a-z])", span = true) { g, on ->
            val steps = stepsFromNow(g[1].lowercase(Locale.ROOT))
            when (g[2].lowercase(Locale.ROOT)) {
                "week" -> wholeWeek(on, steps)
                "month" -> listOf(on.plusMonths(steps).let { month(it.year, it.monthValue) })
                else -> listOf(Point(on.year + steps.toInt()))
            }
        },
        Rule("(?<![a-z])(last|this|next|on|by)\\s+$WEEKDAYS") { g, on ->
            val weekday = listOf("mon", "tues", "wednes", "thurs", "fri", "satur", "sun").indexOf(g[2].lowercase(Locale.ROOT))
            val coming = on.with(TemporalAdjusters.nextOrSame(DayOfWeek.of(weekday + 1)))
            when (g[1].lowercase(Locale.ROOT)) {
                "this" -> listOf(Point(coming))
                // People disagree on what “next Saturday” is.
                "next" -> listOf(coming, week(on, 1).plusDays(weekday.toLong())).distinct().map(::Point)
                "last" -> listOf(on.with(TemporalAdjusters.previous(DayOfWeek.of(weekday + 1))), week(on, -1).plusDays(weekday.toLong())).distinct().map(::Point)
                else -> around(weekday, on)
            }
        },

        // Days counted from today.
        Rule("$NOT_AFTER_NUMBER${N}(天|周|个?(?:星期|礼拜)|週間|个月|[ヶか]月|年)(?:之|以)?([后後前])") { g, on ->
            val steps = count(g[1]) * if (g[3] == "前") -1L else 1L
            when {
                g[2] == "天" -> listOf(Point(on.plusDays(steps)))
                g[2] == "年" -> listOf(Point(on.year + steps.toInt()))
                g[2].endsWith("月") -> listOf(on.plusMonths(steps).let { month(it.year, it.monthValue) })
                else -> listOf(Point(on.plusWeeks(steps)))
            }
        },
        Rule("$NOT_AFTER_NUMBER${N}日[后後]") { g, on -> listOf(Point(on.plusDays(count(g[1]).toLong()))) },
        Rule("(?<![a-z])in\\s+(\\d{1,3})\\s+days?(?![a-z])|(?<!\\d)(\\d{1,3})\\s+days?\\s+(?:later|from now)|(?<!\\d)(\\d{1,3})\\s+days?\\s+(?:ago)") { g, on ->
            listOf(Point(on.plusDays((g[1] + g[2]).toLongOrNull() ?: -g[3].toLong())))
        },
        Rule("明[后後]两?天") { _, on -> listOf(Point(on.plusDays(1)), Point(on.plusDays(2))) },
        dayWord("大前天", -3), dayWord("大[后後]天", 3),
        dayWord("明後日|あさって|[后後]天(?!性)|(?:the\\s+)?day after tomorrow", 2),
        dayWord("前天|一昨日|おととい|(?:the\\s+)?day before yesterday", -2),
        dayWord("明[天日晚早晨]|あした|(?<![a-z])tomorrow", 1),
        dayWord("昨[天日晚夜]|きのう|(?<![a-z])yesterday", -1),
        dayWord("今[天日晚早晨夜]|きょう|(?<![a-z])(?:today|tonight)", 0),

        // Months and years counted from this one.
        Rule("(上{1,2}|这|本|下{1,2})个?月|(再来|先々|先|今|来)月") { g, on ->
            listOf(on.plusMonths(stepsFromNow(g[1] + g[2])).let { month(it.year, it.monthValue) })
        },
        Rule("(前|去|昨|今|明|来|后|後)年(?![轻级])") { g, on -> listOf(Point(on.year + yearsFromNow.getValue(g[1]))) },

        // 9号 is a day of this month or of one next to it.
        Rule("(?<![\\d第一二两三四五六七八九十])${N}号(?![线楼店馆院门房桌机位车床厅球码仓字铺])") { g, on ->
            val days = (-2L..2L).mapNotNull { steps -> on.plusMonths(steps).let { dateOrNull(it.year, it.monthValue, count(g[1])) } }
            listOfNotNull(days.firstOrNull { it >= on }, days.lastOrNull { it < on }).map(::Point)
        },
    )

    private val yearsFromNow = mapOf("前" to -2, "去" to -1, "昨" to -1, "今" to 0, "明" to 1, "来" to 1, "后" to 2, "後" to 2)

    private val holidays = mapOf("元旦" to (1 to 1), "情人节" to (2 to 14), "五一" to (5 to 1), "劳动节" to (5 to 1),
        "国庆" to (10 to 1), "平安夜" to (12 to 24), "圣诞" to (12 to 25), "christmas" to (12 to 25))
    private val lunarHolidays = mapOf("春节" to (1 to 1), "元宵" to (1 to 15), "端午" to (5 to 5), "七夕" to (7 to 7), "中秋" to (8 to 15), "重阳" to (9 to 9))
    private val lunarMonths = mapOf("" to 1, "正" to 1, "冬" to 11, "腊" to 12)

    /** [name] in the year [year] of our calendar. What is not in the lists is the evening before 春节. */
    private fun holiday(name: String, year: Int): LocalDate? = holidays[name]?.let { (month, day) -> LocalDate.of(year, month, day) }
        ?: lunarHolidays[name]?.let { (month, day) -> LunarCalendar.dayOf(year, month, day) }
        ?: LunarCalendar.dayOf(year, 1, 1)?.minusDays(1)

    /**
     * 今年春节, said in December, can also be the one soon to come. 除夕 ends a lunar year, but lies in the next year of our calendar,
     * so 去年除夕 can be either.
     */
    private fun holidayIn(name: String, year: Int, on: LocalDate): List<Point?> {
        val day = holiday(name, year) ?: return emptyList()
        val next = holiday(name, year + 1) ?: return emptyList()
        val passed = year == on.year && day < on
        val both = if (name.startsWith("除夕") || name.endsWith("三十")) year != on.year || passed else passed && ChronoUnit.DAYS.between(on, next) <= 60
        return (if (both) listOf(next, day) else listOf(day)).map(::Point)
    }

    private fun dayWord(pattern: String, days: Long) = Rule(pattern) { _, on -> listOf(Point(on.plusDays(days))) }

    private fun stepsFromNow(word: String): Long = when (word) {
        "再来" -> 2
        "来", "next" -> 1
        "先", "last" -> -1
        "先々" -> -2
        else -> when (word.first()) { '下' -> word.length.toLong(); '上' -> -word.length.toLong(); else -> 0 }
    }

    private fun count(raw: String): Int = raw.toIntOrNull() ?: run {
        fun digit(char: Char) = if (char == '两') 2 else "零一二三四五六七八九".indexOf(char)
        val ten = raw.indexOf('十')
        if (ten < 0) digit(raw.single())
        else (if (ten == 0) 1 else digit(raw.first())) * 10 + (if (ten == raw.lastIndex) 0 else digit(raw.last()))
    }

    private fun week(on: LocalDate, steps: Long): LocalDate = on.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(steps)
    private fun wholeWeek(on: LocalDate, steps: Long): List<Point> = week(on, steps).let { listOf(Point(it), Point(it.plusDays(6))) }

    /** A weekday without “this” or “next” can lie on either side. */
    private fun around(weekday: Int, on: LocalDate): List<Point> = DayOfWeek.of(weekday + 1).let {
        listOf(Point(on.with(TemporalAdjusters.nextOrSame(it))), Point(on.with(TemporalAdjusters.previous(it))))
    }

    private fun dateOrNull(year: Int, month: Int, day: Int): LocalDate? = runCatching { LocalDate.of(year, month, day) }.getOrNull()
    private fun day(year: Int, month: Int, day: Int): Point? = dateOrNull(year, month, day)?.let(::Point)
    private fun month(year: Int, month: Int): Point? = if (month in 1..12) Point(year, month) else null

    /** A date without a year. Within two months of [on] it is clear which year is meant; further away it may be the last or the next one. */
    private fun closest(month: Int, day: Int?, on: LocalDate): List<Point> =
        closest((on.year - 1..on.year + 1).mapNotNull { dateOrNull(it, month, day ?: 15) }, on).map { if (day == null) it.copy(day = null) else it }

    private fun closest(dates: List<LocalDate>, on: LocalDate): List<Point> = dates.filter { abs(ChronoUnit.DAYS.between(on, it)) <= 60 }
        .ifEmpty { listOfNotNull(dates.firstOrNull { it >= on }, dates.lastOrNull { it < on }) }.map(::Point)

    private fun english(name: String, day: String, year: String, on: LocalDate): List<Point?> {
        val month = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec").indexOf(name.lowercase(Locale.ROOT).take(3)) + 1
        return if (year.isEmpty()) closest(month, day.toInt(), on) else listOf(day(year.toInt(), month, day.toInt()))
    }

    /** Full-width digits and signs as plain ones. Every character keeps its place. */
    private fun plain(text: String) = String(CharArray(text.length) { i ->
        Normalizer.normalize(text[i].toString(), Normalizer.Form.NFKC).singleOrNull() ?: text[i]
    })

    /** All date words of [text], which was written on the day [on]. */
    fun find(text: String, on: LocalDate, writtenOnly: Boolean = false): List<Found> {
        val normal = plain(text)
        val taken = mutableListOf<Found>()
        for (rule in rules) {
            if (writtenOnly && !rule.written) continue
            for (match in rule.regex.findAll(normal)) {
                if (taken.any { it.range.first <= match.range.last && match.range.first <= it.range.last }) continue
                val points = rule.read(match.groupValues, on)
                if (points.isEmpty() || points.any { it == null }) continue
                taken += Found(match.value, match.range, points.filterNotNull(), rule.written, rule.span)
            }
        }
        return taken.sortedBy { it.range.first }
    }

    /** The dates which [text], a note, has in it. One without a year stays without. */
    private fun named(text: String): List<Pair<IntRange, Point>> = find(text, ANY_DAY, writtenOnly = true).map { found ->
        val point = found.points.first()
        found.range to if (hasYear(found)) point else point.copy(year = null)
    }

    private val year = Regex("(?:19|20)\\d{2}")
    private fun hasYear(found: Found) = year.containsMatchIn(found.words)

    fun withoutDates(note: String): String =
        named(note).asReversed().fold(note) { text, (range, _) -> text.replaceRange(range, " ") }

    /** Whether a day, month or year is named in [text]. */
    fun any(text: String): Boolean = find(text, ANY_DAY).isNotEmpty()

    /** What a model has to know to read the date words of [message], or null if there are none to explain. */
    fun explain(message: String, on: LocalDate): String? = find(message, on).filterNot { it.written && hasYear(it) }
        .distinctBy { it.words }.take(MAX_EXPLAINED).joinToString("; ") { it.meaning() }.ifEmpty { null }

    /** The same for an answer in a chat, where the weekday is of use too. The model has today's date already. */
    fun explainInChat(message: String, on: LocalDate): String? {
        // What is asked stands before or after a long text pasted in.
        val asked = if (message.length <= MAX_READ) message else message.take(MAX_READ / 2) + "\n" + message.takeLast(MAX_READ / 2)
        return find(asked, on).filterNot { it.written && hasYear(it) && it.day == null }
            .filterNot { it.points.singleOrNull()?.fits(Point(on)) == true }
            .distinctBy { it.words }.take(MAX_EXPLAINED).joinToString("; ") { it.meaning(::withWeekday) }.ifEmpty { null }
    }

    private fun withWeekday(point: Point): String = if (point.day == null) "$point" else
        "$point (${LocalDate.parse("$point").dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)})"

    /** [note] with the date in front of each word that will mean another day later on: “2027-01-09（下周六）”. */
    fun dated(note: String, on: LocalDate): String {
        if (note.length > MAX_READ) return note
        val names = named(note).map { it.second }
        return find(note, on).filterNot { it.written || (it.points.size > 1 && !it.span) }
            .filterNot { found -> names.any { name -> found.points.any(name::fits) } }
            .distinctBy { it.points }.asReversed().fold(note) { text, found ->
                val han = found.words.any { it.code > 0x2E7F }
                val date = found.points.joinToString(if (han) " 至 " else " to ") { if (han && it.month == null) "${it}年" else it.toString() }
                text.replaceRange(found.range, if (han) "$date（${found.words}）" else "$date (${found.words})")
            }
    }

    /**
     * Checks the dates of a note against a [message] written on the day [on]. The note rests on [quote], a part of the message.
     * [old] is what was noted before.
     */
    class Said(private val quote: String, message: String, private val on: LocalDate, old: String = "") {
        private val quoted = find(quote, on)
        private val known = (quoted + find(message, on)).flatMap { it.points } + Point(on) +
            find(old, on, writtenOnly = true).flatMap { it.points }

        private fun List<Pair<IntRange, Point>>.invented() = filterNot { (_, date) -> known.any(date::fits) }

        /** No date in [note] is invented, and if the quote names a day, that one is among them. */
        fun agrees(note: String): Boolean {
            val dates = named(note)
            return dates.invented().isEmpty() && (quoted.isEmpty() || dates.isEmpty() ||
                dates.any { (_, date) -> quoted.any { it.points.any(date::fits) } })
        }

        /** [note] with the date of each date word, and a miscounted day set right. Null if it is not clear what belongs there. */
        fun checked(note: String): String? {
            if (agrees(note)) return dated(note, on)
            val meant = quoted.map { it.day }.distinct().singleOrNull() ?: return null
            val dates = named(note)
            val wrong = dates.invented()
            if (wrong.map { it.second }.distinct().singleOrNull()?.day == null || dates.any { it.second.fits(meant) }) return null
            return wrong.asReversed().fold(note) { text, (range, _) -> text.replaceRange(range, meant.toString()) }
        }

        /** The quote itself, with its dates. If none can be worked out, it says when it was written. */
        fun ownWords(): String = quote.trim().trimEnd('。', '，', '；', '.', ',', ';').let { words ->
            dated(words, on).takeIf { it != words } ?: "$words（$on 说的）"
        }
    }

    /** [ownWords] can end with the day of speaking, which is not a day the note is about. */
    fun withoutSayingDay(note: String): String = note.replace(Regex("（\\d{4}-\\d{2}-\\d{2} 说的）"), "")

    private const val MAX_EXPLAINED = 12
    private const val MAX_READ = 4_000
    private val ANY_DAY = LocalDate.of(2026, 1, 1)
}
