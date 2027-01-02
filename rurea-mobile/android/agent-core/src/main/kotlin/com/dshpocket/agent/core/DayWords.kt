package com.dshpocket.agent.core

import java.math.BigDecimal
import java.text.Normalizer
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * Reads “每月22号”, “腊月十七” or “下周六” and “25块”. The companion only passes on the words, the date and the amount come from here.
 * What the words leave open is asked for, never guessed.
 */
internal object DayWords {
    /** One message of the user, and the day it was written. */
    class Said(val text: String, val on: LocalDate)

    /** Tells the companion what to ask. */
    class Unclear(message: String) : IllegalArgumentException(message)

    data class Spot(val first: LocalDate, val dayOfMonth: Int = first.dayOfMonth, val lunar: LunarDay? = null, val since: Int? = null)

    private const val HAN = "[〇零一二三四五六七八九十百千万两]"
    private val year = Regex("((?:19|20)\\d{2})\\s?年?[-/.]?\\s?")
    private val lunarWords = Regex("[农農阴陰旧舊][历曆]|[正冬腊臘]月|初[一二三四五六七八九十]|廿|大年|除夕|春节|春節|元宵|端午|七夕|中秋|重阳|重陽|旧暦")
    private val lastNight = Regex("除夕|大年三十")
    private val monthEnd = Regex("月底|月末|最后一天|最後一天|last day|end of (?:the|each|every) month", RegexOption.IGNORE_CASE)
    private val dayNumber = Regex("(?<![\\d.])(\\d{1,2})(?![\\d.])|($HAN{1,3})")
    private val weekday = Regex("(?:周|星期|礼拜|禮拜)([一二三四五六日天])|([月火水木金土日])曜|\\b(mon|tues|wednes|thurs|fri|satur|sun)days?\\b", RegexOption.IGNORE_CASE)

    private fun plain(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC)

    fun day(words: String, repeat: DayRepeat, today: LocalDate): Spot = withoutHours(words).trim().let { text ->
        when (repeat) {
            DayRepeat.ONCE -> once(text, today)
            DayRepeat.WEEK -> weekly(text, today)
            DayRepeat.YEAR -> yearly(text, today)
            else -> monthly(text, repeat, today)
        }
    }

    private fun once(text: String, today: LocalDate): Spot {
        val all = SpokenDates.find(text, today).filter { !it.span && it.days().isNotEmpty() }
        val written = all.filter { it.written }
        val found = written.ifEmpty { all }.map { it.days() }
        if (found.isEmpty()) throw Unclear("NO_DAY: “$text” does not name one day. Ask the user for the day.")
        val open = found.reduce { days, next -> days intersect next }.filter { it >= today }
        val named = weekdays(text)
        if (written.isNotEmpty() && named.isNotEmpty() && open.isNotEmpty() && open.none { it.dayOfWeek in named })
            throw Unclear("WRONG_WEEKDAY: ${open.first()} is a ${open.first().dayOfWeek}, but “$text” names another weekday. Ask the user which one is right.")
        if (open.isEmpty()) throw Unclear("DAY_OVER: “$text” is not a day to come. Ask the user which day is meant.")
        return Spot(open.singleOrNull() ?: throw Unclear("WHICH_DAY: “$text” can be ${open.sorted().joinToString(" or ")}. Ask the user."))
    }

    private fun weekly(text: String, today: LocalDate): Spot {
        val named = weekdays(text).singleOrNull() ?: throw Unclear("WHICH_WEEKDAY: name exactly one weekday in `when`. Several weekdays are several entries.")
        return Spot(today.with(TemporalAdjusters.nextOrSame(named)))
    }

    private fun weekdays(text: String): Set<DayOfWeek> = weekday.findAll(plain(text)).map { match ->
        val (chinese, japanese, english) = match.destructured
        DayOfWeek.of(1 + when {
            chinese.isNotEmpty() -> "一二三四五六日天".indexOf(chinese).coerceAtMost(6)
            japanese.isNotEmpty() -> "月火水木金土日".indexOf(japanese)
            else -> listOf("mon", "tues", "wednes", "thurs", "fri", "satur", "sun").indexOf(english.lowercase(Locale.ROOT))
        })
    }.toSet()

    private fun monthly(text: String, repeat: DayRepeat, today: LocalDate): Spot {
        if (monthEnd.containsMatchIn(text) && repeat == DayRepeat.MONTH) return Spot(today.withDayOfMonth(today.lengthOfMonth()), 31)
        // A whole date says where the months are counted from: 1月22号起.
        SpokenDates.find(text, today).flatMap { it.days() }.takeIf { dates -> dates.distinctBy { it.monthValue to it.dayOfMonth }.size == 1 }?.let { dates ->
            return Spot(dates.filter { it >= today }.minOrNull() ?: after(Spot(dates.max()), repeat, today), dates.maxOf { it.dayOfMonth })
        }
        if (repeat != DayRepeat.MONTH) throw Unclear("WHICH_MONTH: “$text” does not say in which month it is next. Ask the user for the date it comes next.")
        val number = numbers(text).filter { it in 1..31 }.distinct().singleOrNull() ?: throw Unclear("WHICH_DAY: “$text” does not name one day of the month. Ask the user.")
        val first = (0L..2L).map { today.plusMonths(it) }.map { it.withDayOfMonth(minOf(number, it.lengthOfMonth())) }.first { it >= today }
        return Spot(first, number)
    }

    private fun after(spot: Spot, repeat: DayRepeat, today: LocalDate): LocalDate =
        KeptDay("-", "-", repeat, spot.first, spot.dayOfMonth, ahead = 1, onTheDay = true, made = today).next(today)!!

    private fun yearly(text: String, today: LocalDate): Spot {
        val began = year.find(text)?.groupValues?.get(1)?.toInt()
        // A year of birth is before the first year of the lunar table, and it says nothing about the next birthday.
        val found = SpokenDates.find(text, today).filterNot { it.span }.filter { it.days().isNotEmpty() }
            .ifEmpty { SpokenDates.find(text.replace(year, ""), today).filterNot { it.span }.filter { it.days().isNotEmpty() } }
        val dates = found.flatMap { it.days() }.ifEmpty { throw Unclear("NO_DAY: “$text” does not name a day of the year. Ask the user for the month and the day.") }
        val since = (began ?: found.singleOrNull { it.words.contains(Regex("[去前]年")) }?.points?.first()?.year)?.takeIf { it < today.year }
        if (found.any { lunarWords.containsMatchIn(it.words) }) {
            val named = if (lastNight.containsMatchIn(text)) LunarDay(12, 30) else dates.mapNotNull(LunarCalendar::of).distinct().singleOrNull()?.let { LunarDay(it.first, it.second) }
            named ?: throw Unclear("WHICH_DAY: “$text” can be several days. Ask the user.")
            return Spot((today.year - 1..today.year + 1).firstNotNullOf { year -> named.inYear(year)?.takeIf { it >= today } }, lunar = named, since = since)
        }
        if (dates.distinctBy { it.monthValue to it.dayOfMonth }.size > 1) throw Unclear("WHICH_DAY: “$text” can be several days. Ask the user for the month and the day.")
        val date = dates.filter { it >= today }.minOrNull() ?: Spot(dates.first()).let { after(it, DayRepeat.YEAR, today) }
        return Spot(date, dates.maxOf { it.dayOfMonth }, since = since)
    }

    private fun SpokenDates.Found.days(): Set<LocalDate> = points.filter { it.day != null }.map { LocalDate.of(it.year!!, it.month!!, it.day!!) }.toSet()

    /** The numbers of a text, also those written with Chinese characters. */
    private fun numbers(text: String): List<Int> = dayNumber.findAll(plain(text)).mapNotNull { match -> match.groupValues[1].toIntOrNull() ?: han(match.groupValues[2])?.toInt() }.toList()

    /** 二十五, 一百二 (120), 两千五 (2500). */
    fun han(text: String): Long? {
        if (text.isEmpty() || text.any { it !in "〇零一二三四五六七八九十百千万两" }) return null
        var whole = 0L; var part = 0L; var digit = -1L; var unit = 0L; var gap = false
        for (char in text) when (char) {
            '十', '百', '千' -> {
                unit = when (char) { '十' -> 10L; '百' -> 100L; else -> 1000L }
                part += (if (digit < 0) 1 else digit) * unit
                digit = -1; gap = false
            }
            '万' -> { whole = (part + maxOf(digit, 0)) * 10_000; part = 0; digit = -1; unit = 10_000; gap = false }
            '零', '〇' -> { digit = 0; gap = true }
            else -> digit = if (char == '两') 2 else "零一二三四五六七八九".indexOf(char).toLong()
        }
        return whole + part + if (digit < 0) 0 else if (unit > 10 && !gap && text.length > 2) digit * unit / 10 else digit
    }

    // The time of day

    /**
     * A time in a message. [open]: the words leave open whether it is morning or evening; it is then read as written and shown to be looked at.
     * [wish]: the time the user wants to be told, “五点提醒我”.
     */
    class Hour(val minutes: Int, val open: Boolean, val wish: Boolean, val range: IntRange)

    private val morning = Regex("凌晨|清晨|早上|早晨|上午|今早|明早|每早|半夜|午前|朝|早$|in the morning", RegexOption.IGNORE_CASE)
    private val noon = Regex("中午|正午|noon", RegexOption.IGNORE_CASE)
    private val evening = Regex("下午|傍晚|晚上|今晚|明晚|每晚|周[一二三四五六日天]晚|夜里|夜晚|午后|午後|夕方|夜|晚$|in the (?:afternoon|evening)|at night", RegexOption.IGNORE_CASE)
    private val colon = Regex("(?<![\\d:.])([01]?\\d|2[0-3]):([0-5]\\d)(?![\\d:])(?:\\s?(am|pm|a\\.m\\.|p\\.m\\.))?", RegexOption.IGNORE_CASE)
    private val english = Regex("(?<![\\d:.])(1[0-2]|[1-9])\\s?(am|pm|a\\.m\\.|p\\.m\\.)(?![a-z])", RegexOption.IGNORE_CASE)
    private val oclock = Regex("(?<![\\d.:])(?:(2[0-4]|1?\\d)\\s?[点點时時]|($HAN{1,3})\\s?[点點])(?:(半)|([一二三123])刻|(\\d{2}|[零〇]$HAN|[二三四五]?十$HAN?)(?!$HAN)分?|($HAN{1,3}|\\d{1,2})分)?(钟|鐘|整)?")
    private val noHour = Regex("^\\s?(?:建议|意见|要求|注意|原因|理由|想法|看法|内容|好处|坏处|不同|问题|感受|[儿个])")
    private val toTell = Regex("^[^，。；,;!！?？\\n]{0,3}(?:提醒|叫我|告诉我|喊我|通知我|跟我说|说一声)")

    fun hours(message: String): List<Hour> {
        // 周三七点: the weekday is no part of the hour.
        val text = weekday.replace(plain(message)) { if (it.groupValues[1].isEmpty()) it.value else it.value.dropLast(1) + " " }
        val late = evening.containsMatchIn(plain(message)) || noon.containsMatchIn(text)
        val early = morning.containsMatchIn(text)
        fun hour(match: MatchResult, hour: Int, minute: Int, sure: Boolean, half: String = ""): Hour? {
            val before = text.substring(0, match.range.first).takeLast(8).split(Regex("[，。；,;!！?？\\n]")).last()
            // The nearest word counts; without one the only one in the message does.
            val near = listOf(0 to morning, 1 to noon, 2 to evening).mapNotNull { (part, words) -> words.findAll(before).lastOrNull()?.let { it.range.first to part } }.maxByOrNull { it.first }?.second
            val part = near ?: when { half.startsWith("a", true) -> 0; half.startsWith("p", true) -> 2; early != late -> if (early) 0 else 2; else -> null }
            val night = Regex("夜里|半夜|深夜|夜").containsMatchIn(before)
            val real = when {
                hour !in 0..24 || minute !in 0..59 -> return null
                hour > 12 || hour == 0 -> hour % 24
                part == 0 || night && hour < 5 -> hour % 12
                part == 2 || part == 1 && hour < 5 -> if (hour == 12) (if (part == 2 && half.isEmpty()) 0 else 12) else hour + 12
                else -> hour
            }
            return Hour(real * 60 + minute, part == null && !sure && hour in 1..12 || part == 2 && hour == 12 && half.isEmpty(), toTell.containsMatchIn(text.substring(match.range.last + 1)), match.range)
        }
        val found = colon.findAll(text).mapNotNull { m -> hour(m, m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[1].startsWith("0"), m.groupValues[3]) } +
            english.findAll(text).mapNotNull { m -> hour(m, m.groupValues[1].toInt(), 0, false, m.groupValues[2]) } +
            oclock.findAll(text).mapNotNull { m ->
                val (digits, spoken, half, quarter, minutes, more) = m.destructured
                val hour = digits.toIntOrNull() ?: han(spoken)?.toInt() ?: return@mapNotNull null
                val exact = half.isNotEmpty() || quarter.isNotEmpty() || minutes.isNotEmpty() || more.isNotEmpty() || m.groupValues[7].isNotEmpty()
                val told = Regex("(?:${morning.pattern}|${noon.pattern}|${evening.pattern})[^，。；,;\\n]{0,4}$", RegexOption.IGNORE_CASE).containsMatchIn(text.substring(0, m.range.first))
                // 早一点, 有两点建议, 差一点: no time.
                if (digits.isEmpty() && !exact && !told && (hour < 3 || noHour.containsMatchIn(text.substring(m.range.last + 1)) || Regex("[这那前后有以第]$").containsMatchIn(text.substring(0, m.range.first)))) return@mapNotNull null
                if (spoken == "一" && !exact && Regex("[早晚快慢有差多少好大小]$").containsMatchIn(text.substring(0, m.range.first))) return@mapNotNull null
                if (digits.isNotEmpty() && !exact && noHour.containsMatchIn(text.substring(m.range.last + 1))) return@mapNotNull null
                val minute = when {
                    half.isNotEmpty() -> 30
                    quarter.isNotEmpty() -> "一二三".indexOf(quarter).let { if (it < 0) quarter.toInt() else it + 1 } * 15
                    else -> (minutes + more).let { rest -> if (rest.isEmpty()) 0 else rest.toIntOrNull() ?: han(rest.trimStart('零', '〇'))?.toInt() ?: 0 }
                }
                hour(m, hour, minute, false)
            }
        return found.sortedBy { it.range.first }.toList()
    }

    /** The words without the times in them: the 3 of “每月5号下午3点” is no day. */
    fun withoutHours(words: String): String = plain(words).let { text -> hours(text).fold(text) { left, hour -> left.replaceRange(hour.range, " ".repeat(hour.range.count())) } }

    /** The times in the part of a message that is about the day named by [marks], the one of the day itself first. */
    fun hoursFor(message: String, marks: List<String>): List<Hour> = hours(about(message, marks)).sortedBy { it.wish }

    fun heardHour(minutes: Int, said: List<Said>): Boolean = said.any { message -> hours(message.text).any { it.minutes == minutes || it.open && it.minutes + 12 * 60 == minutes } }

    // Money

    private val currencies = listOf(
        DayMoney.Currency.JPY to "日元|日圆|日円|日币|円|yen|jpy", DayMoney.Currency.USD to "美元|美金|美刀|刀|us\\$|usd|dollars?|ドル|\\$",
        DayMoney.Currency.EUR to "欧元|歐元|ユーロ|euros?|eur|€", DayMoney.Currency.HKD to "港币|港元|港幣|香港ドル|hk\\$|hkd", DayMoney.Currency.GBP to "英镑|英鎊|ポンド|pounds?|gbp|£",
        DayMoney.Currency.KRW to "韩元|韓元|韩币|ウォン|\\bwon\\b|krw|₩", DayMoney.Currency.TWD to "台币|台幣|新台币|新台幣|台湾ドル|nt\\$|twd", DayMoney.Currency.CNY to "人民币|人民幣|元|块|塊|rmb|cny|yuan",
    )
    /** hk$ before $, 日元 before 元. */
    private val signs = currencies.sortedBy { (currency, _) -> listOf(DayMoney.Currency.HKD, DayMoney.Currency.TWD).indexOf(currency).let { if (it < 0) 9 else it } }
        .map { (currency, words) -> currency to Regex("(?:$words)", RegexOption.IGNORE_CASE) }
    private const val PLAIN = "\\d{1,3}(?:,\\d{3})+(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2})?"
    private val spoken = Regex("($PLAIN|$HAN+)\\s*(?:[块塊]|元)\\s*(\\d|$HAN)(?!\\d|$HAN|号|月|日|个|年)")
    private val number = Regex(PLAIN)
    private val written = Regex("$HAN+")

    private fun value(text: String): BigDecimal? = text.replace(",", "").toBigDecimalOrNull() ?: han(text)?.toBigDecimal()

    /** [home] is meant by ¥ and by a bare number. */
    fun money(words: String, home: DayMoney.Currency = DayMoney.Currency.CNY): DayMoney {
        val text = plain(words).trim()
        val amount = amounts(text).distinct().singleOrNull()?.takeIf { it > BigDecimal.ZERO } ?: throw Unclear("WHICH_AMOUNT: “$text” does not name one amount. Ask the user, or leave the amount out.")
        return DayMoney(amount.movePointRight(2).toLong(), signs.firstOrNull { (_, sign) -> sign.containsMatchIn(text) }?.first ?: home)
    }

    private fun amounts(text: String): List<BigDecimal> {
        spoken.find(text)?.let { match -> // 25块5
            val rest = value(match.groupValues[2]) ?: return@let
            return listOf((value(match.groupValues[1]) ?: return@let) + rest.movePointLeft(1))
        }
        return (number.findAll(text).map { it.value }.toList().ifEmpty { written.findAll(text).map { it.value }.toList() }).mapNotNull(::value).map { it.stripTrailingZeros() }
    }

    // What the user really said

    /** Whether a message of the user names this day. Anything else is shown to the user as something to look at twice. */
    fun heard(spot: Spot, repeat: DayRepeat, said: List<Said>): Boolean = said.any { message ->
        val found = (SpokenDates.find(message.text, message.on) + SpokenDates.find(plain(message.text).replace(year, " "), message.on)).flatMap { it.days() }
        when (repeat) {
            DayRepeat.ONCE -> spot.first in found
            DayRepeat.WEEK -> spot.first.dayOfWeek in weekdays(message.text) || found.any { it.dayOfWeek == spot.first.dayOfWeek }
            DayRepeat.YEAR -> if (spot.lunar == null) found.any { it.monthValue == spot.first.monthValue && it.dayOfMonth == spot.dayOfMonth }
                else lunarWords.containsMatchIn(message.text) && found.any { it == spot.first || LunarCalendar.of(it) == spot.lunar.month to spot.lunar.day }
            else -> found.any { it.dayOfMonth == spot.dayOfMonth } || spot.dayOfMonth in numbers(withoutHours(message.text)) || (spot.dayOfMonth == 31 && monthEnd.containsMatchIn(message.text))
        }
    }

    fun heard(money: DayMoney, said: List<Said>): Boolean = said.any { message ->
        val text = plain(message.text)
        val all = (listOfNotNull(spoken.find(text)?.value) + number.findAll(text).map { it.value } + written.findAll(text).map { it.value }).flatMap(::amounts)
        all.any { it.movePointRight(2).toLong() == money.cents }
    }

    private val before = Regex("提前\\s?(\\d{1,2}|$HAN{1,3})\\s?(天|日|周|个?星期|个?月)|(\\d{1,2})\\s?(days?|weeks?) (?:before|ahead|earlier|in advance)", RegexOption.IGNORE_CASE)
    private val sameDay = Regex("当天(?:再|就|也)?(?:提醒|告诉|说|叫|喊)|on the day", RegexOption.IGNORE_CASE)

    private val dated = Regex("(?:\\d|$HAN)\\s?(?:号|號|日|月)|(?:周|週|星期|礼拜)[一二三四五六日天末]|今天|明天|后天|後天|月底|月末|\\b(?:mon|tues|wednes|thurs|fri|satur|sun)day|\\d(?:st|nd|rd|th)\\b", RegexOption.IGNORE_CASE)
    /** Whether a message speaks of a day at all. */
    fun names(text: String): Boolean = plain(text).let { dated.containsMatchIn(it) || lunarWords.containsMatchIn(it) }

    private val forAll = Regex("都|全部|\\b(?:all|both)\\b", RegexOption.IGNORE_CASE)

    /** The part of a message with several days that is about the one named by [marks]. “4号取快递，当天说就行；7号交稿” wants the first told on the day, not the second. */
    private fun about(text: String, marks: List<String>): String {
        val parts = text.split(Regex("[，,；;。！!\\n]")).filter { it.isNotBlank() }
        fun has(part: String) = names(plain(part).replace(before, " "))
        if (parts.count(::has) < 2) return text
        val own = marks.filter { it.isNotBlank() }.firstNotNullOfOrNull { mark -> parts.indexOfFirst { mark in it }.takeIf { it >= 0 } }
        // Not found: only what was said for all of them, rather than the wish for another day.
        val mine = if (own == null) emptyList() else parts.subList(own, (own + 1..parts.lastIndex).firstOrNull { has(parts[it]) } ?: parts.size)
        val general = parts.filterIndexed { i, part -> !has(part) && (forAll.containsMatchIn(part) || i < parts.indexOfFirst(::has)) }
        return (mine + general).joinToString("，")
    }

    /** “提前一天告诉我”: how many days before, and whether on the day itself. Null for what was not said. [marks]: the words for the day and the name. */
    fun wish(message: String, marks: List<String> = emptyList()): Pair<Int?, Boolean?> {
        val text = about(message, marks)
        val match = before.find(plain(text))
        val days = match?.let { (it.groupValues[1] + it.groupValues[3]).let { n -> n.toIntOrNull() ?: han(n)?.toInt() } }?.times(
            (match.groupValues[2] + match.groupValues[4]).lowercase(Locale.ROOT).let { if (it.startsWith("周") || it.endsWith("星期") || it.startsWith("week")) 7 else if (it.endsWith("月")) 30 else 1 })
        return days to if (sameDay.containsMatchIn(text)) true else null
    }

    private val justYou = Regex("""(?:只|仅)(?:能|想|准|许|打算)?(?:告诉你(?!们)|(?:跟|和|对)你(?:一个人?)?(?:说|讲|提|聊)|(?:让|给)你(?:一个人?)?(?:知道|看|听)|有你(?:一个人?)?(?:知道|能看|能听))(?!一?[次遍下声])|就你(?:一个人?)?知道|(?<!不用|不必|无需|不需要|别)保密|(?:我们|咱们?)(?:俩|两个?|两人)(?:之间|知道|的?秘密)|(?:别|不要|不许|不准|(?<!能)不能)(?:再)?告诉(?!我)|""" +
        """(?:别|不要|不许|不准|(?<!能)不能)(?:再)?(?:(?:跟|和|对)(?!我).{1,8}?(?:说|讲|提)|让(?!我).{1,8}?(?:知道|看到|看见))|\bonly (?:tell(?:ing)? |for )?you\b|\bjust (?:tell(?:ing)? you|between (?:us|you and me))\b|\b(?:don't|do not) tell (?!me\b)\w|\bkeep (?:it|this) (?:a )?(?:secret|private|between us)\b|""" +
        """二人だけ|内緒|(?:あなた|君)だけ|誰にも(?:言わ|教え|話さ)""", RegexOption.IGNORE_CASE)
    private val anyone = Regex("""(?:不用|不必|无需|不需要|别)保密|(?<!不|别)(?:可以|能)(?:告诉|跟)(?!我|你)|(?:大家|谁|别人)都?(?:可以|能)知道|\b(?:not|isn't) (?:a )?secret\b""", RegexOption.IGNORE_CASE)

    /** “这个只跟你说”: whether the day is for the ears of one companion only. Null when nothing was said about it. */
    fun only(message: String, marks: List<String> = emptyList()): Boolean? = plain(about(message, marks)).let { if (anyone.containsMatchIn(it)) false else if (justYou.containsMatchIn(it)) true else null }
}
