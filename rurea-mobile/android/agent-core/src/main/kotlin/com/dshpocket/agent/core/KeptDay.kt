package com.dshpocket.agent.core

import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** How often a day comes back. [most] is how many days ahead it can be told about, so that two rounds never overlap. */
enum class DayRepeat(val label: String, val months: Int, val most: Int) {
    ONCE("只这一次", 0, 30), WEEK("每周", 0, 3), MONTH("每月", 1, 14), QUARTER("每 3 个月", 3, 30), HALF("每半年", 6, 30), YEAR("每年", 12, 30)
}

/** Money that goes out, somebody to celebrate, or anything else. It decides when the user is told, unless the user says so. */
enum class DayKind(val ahead: Int, val onTheDay: Boolean) {
    PAY(3, false), PARTY(7, true), PLAN(1, true);

    /** What comes every week is told about once. */
    fun ahead(repeat: DayRepeat) = if (repeat != DayRepeat.WEEK) ahead else if (this == PAY) 1 else 0

    companion object {
        private val party = Regex("生日|诞辰|誕生|纪念|紀念|記念|周年|週年|认识|相识|在一起|结婚|领证|birthday|anniversary", RegexOption.IGNORE_CASE)
        private val pay = Regex("会员|會員|订阅|訂閱|续费|續費|扣费|扣款|试用|房租|租金|家賃|[水电網网话燃]气?费|宽带|流量|套餐|云盘|保险|还款|信用卡|花呗|白条|贷|物业|停车费|" +
            "年费|月费|学费|サブスク|subscription|\\brent\\b|\\bbills?\\b|\\bfees?\\b|premium|renewal|insurance|trial", RegexOption.IGNORE_CASE)

        fun of(name: String, paid: Boolean): DayKind = if (party.containsMatchIn(name)) PARTY else if (paid || pay.containsMatchIn(name)) PAY else PLAN
    }
}

/** The small drawing on the tag of a day. It is picked from the name. */
enum class DayIcon(private val words: String) {
    CAKE("生日|诞辰|誕生日|birthday"), HEART("纪念|紀念|記念|周年|认识|相识|在一起|结婚|领证|恋爱|anniversary|wedding"),
    PAW("猫|狗|宠|喵|驱虫|犬|\\b(?:cat|dog|pet|vet)\\b"),
    MUSIC("音乐|音樂|听歌|music|spotify"), VIDEO("视频|影视|电影|追剧|哔哩|b站|优酷|爱奇艺|動画|video|netflix|youtube|disney|movie"),
    CLOUD("云盘|网盘|云存储|云服务|雲端|クラウド|cloud|google drive|dropbox"), HOUSE("(?<!健身)房|租|物业|家賃|\\brent\\b|house"),
    BULB("电费|水费|燃气|煤气|宽带|网费|電気|光熱|electric|utility|water bill"), PHONE("话费|手机|流量|套餐|携帯|phone|mobile"),
    PLANE("机票|航班|旅行|旅游|出发|回国|回家|高铁|火车|签证|护照|flight|trip|travel|visa|passport"),
    PILL("药|医|体检|复诊|看病|牙|疫苗|病院|doctor|dentist|medicine|checkup|vaccin"),
    PEN("写作|软件|稿|论文|作业|办公|office|writing|notion|adobe|paper"), BOOK("考试|考研|书|课|学|答辩|exam|book|class|course|study|試験"),
    COIN(""), STAR("");

    companion object {
        private val rules = entries.filter { it.words.isNotEmpty() }.map { it to Regex(it.words, RegexOption.IGNORE_CASE) }

        fun of(name: String, kind: DayKind): DayIcon = rules.firstOrNull { (_, words) -> words.containsMatchIn(name) }?.first
            ?: when (kind) { DayKind.PAY -> COIN; DayKind.PARTY -> HEART; DayKind.PLAN -> STAR }
    }
}

/** An amount in one currency. Different currencies are never added up. */
data class DayMoney(val cents: Long, val currency: Currency) {
    enum class Currency(val label: String) { CNY("元"), JPY("日元"), USD("美元"), EUR("欧元"), HKD("港元"), GBP("英镑"), KRW("韩元"), TWD("台币") }

    /** “25” or “9.9”, without the currency. */
    val number: String get() = (cents / 100).toString() + if (cents % 100 == 0L) "" else "." + (cents % 100).toString().padStart(2, '0').trimEnd('0')

    override fun toString() = "$number ${currency.label}"

    companion object {
        /** What the user typed, such as “25”, “¥9.9” or “1490 日元”. */
        fun read(text: String, home: Currency): DayMoney = try { DayWords.money(text, home) } catch (_: DayWords.Unclear) { throw IllegalArgumentException("金额没看懂，写成 25 或 1490 日元 这样") }

        fun total(amounts: List<DayMoney>): List<DayMoney> = amounts.groupBy { it.currency }.map { (currency, all) -> DayMoney(all.sumOf { it.cents }, currency) }.sortedBy { it.currency }
    }
}

/** A day of the Chinese calendar. The 30th of a month that has only 29 days is its last one. */
data class LunarDay(val month: Int, val day: Int) {
    init { require(month in 1..12 && day in 1..30) }

    fun inYear(year: Int): LocalDate? = LunarCalendar.dayOf(year, month, day) ?: if (day == 30) LunarCalendar.dayOf(year, month, 29) else null

    override fun toString(): String = when (month) { 1 -> "正"; 11 -> "冬"; 12 -> "腊"; else -> DIGITS[month].toString() } + "月" + when (day) {
        in 1..10 -> "初" + (if (day == 10) "十" else DIGITS[day])
        20 -> "二十"
        30 -> "三十"
        else -> (if (day > 20) "廿" else "十") + DIGITS[day % 10]
    }

    companion object {
        private const val DIGITS = "〇一二三四五六七八九十"

        fun of(date: LocalDate): LunarDay? = LunarCalendar.of(date)?.let { (month, day) -> LunarDay(month, day) }
    }
}

/** A day the user wants to remember. It belongs to the user; [teller] is only the companion that speaks up. */
data class KeptDay(
    val id: String, val name: String, val repeat: DayRepeat,
    /** The first time it comes, and the day of the month as it was meant: the 31st stays the 31st after a shorter month. */
    val first: LocalDate, val dayOfMonth: Int = first.dayOfMonth, val lunar: LunarDay? = null,
    /** The year it began, for counting: “认识三年”. */
    val since: Int? = null, val money: DayMoney? = null,
    val ahead: Int, val onTheDay: Boolean, val teller: String = "",
    /** Only [teller] knows about it. */
    val only: Boolean = false,
    val made: LocalDate,
    /** For which time the user has been told already, before it and on the day itself. */
    val toldAhead: LocalDate? = null, val toldDay: LocalDate? = null,
    /** The time of day, in minutes after midnight. It is shown; the user is told at the same time of day for all days. */
    val at: Int? = null,
    /** The single times that fall out. */
    val skip: Set<LocalDate> = emptySet(),
) {
    init {
        require(id.length in 1..60 && name.isNotBlank() && name.length <= MAX_NAME && name.none(Char::isISOControl)) { "名字请写 1 到 $MAX_NAME 个字" }
        require(dayOfMonth in 1..31 && first.year in 1900..2100 && (lunar == null || repeat == DayRepeat.YEAR))
        require(ahead in 0..repeat.most) { "这个日子最多提前 ${repeat.most} 天说" }
        require(ahead > 0 || onTheDay) { "提前说和当天说，至少选一个" }
        require(money == null || money.cents in 1..MAX_CENTS) { "金额不对，请再看一下" }
        require(at == null || at in 0 until 24 * 60)
        require(skip.size <= MAX_SKIP && (skip.isEmpty() || repeat != DayRepeat.ONCE)) { "跳过的次数太多了" }
    }

    val kind: DayKind get() = DayKind.of(name, money != null)
    val icon: DayIcon get() = DayIcon.of(name, kind)

    /** The first time from [from] on that does not fall out. Null when it does not come any more. */
    fun next(from: LocalDate): LocalDate? = generateSequence(round(from)) { round(it.plusDays(1)) }.firstOrNull { it !in skip }

    /** The first time from [from] on, also one that falls out. */
    fun round(from: LocalDate): LocalDate? {
        val start = maxOf(from, first)
        return when {
            repeat == DayRepeat.ONCE -> first.takeIf { it >= from }
            repeat == DayRepeat.WEEK -> start.with(TemporalAdjusters.nextOrSame(first.dayOfWeek))
            lunar != null -> (start.year - 1..start.year + 1).firstNotNullOfOrNull { year -> lunar.inYear(year)?.takeIf { it >= start } }
            else -> {
                val month = YearMonth.from(first)
                val rounds = ChronoUnit.MONTHS.between(month, YearMonth.from(start)) / repeat.months
                (rounds..rounds + 1).firstNotNullOf { round ->
                    month.plusMonths(round * repeat.months).let { it.atDay(minOf(dayOfMonth, it.lengthOfMonth())) }.takeIf { it >= start }
                }
            }
        }
    }

    /** Every time from [from] to [to]. */
    fun between(from: LocalDate, to: LocalDate): List<LocalDate> = generateSequence(next(from)) { next(it.plusDays(1)) }.takeWhile { it <= to }.toList()

    /** How many years it is on the day [on]. */
    fun years(on: LocalDate): Int? = since?.let { on.year - it }?.takeIf { it > 0 }

    fun toJson(): JsonObject = buildJsonObject {
        put("id", id); put("name", name); put("repeat", repeat.name); put("first", first.toString()); put("dayOfMonth", dayOfMonth)
        lunar?.let { put("lunarMonth", it.month); put("lunarDay", it.day) }
        since?.let { put("since", it) }
        money?.let { put("cents", it.cents); put("currency", it.currency.name) }
        put("ahead", ahead); put("onTheDay", onTheDay); put("teller", teller); put("only", only); put("made", made.toString())
        at?.let { put("at", it) }
        if (skip.isNotEmpty()) putJsonArray("skip") { skip.sorted().forEach { add(JsonPrimitive(it.toString())) } }
        put("toldAhead", toldAhead?.let { JsonPrimitive(it.toString()) } ?: JsonNull); put("toldDay", toldDay?.let { JsonPrimitive(it.toString()) } ?: JsonNull)
    }

    companion object {
        const val MAX_NAME = 20
        private const val MAX_CENTS = 100_000_000_00L
        private const val MAX_SKIP = 60

        /** “19:00”. */
        fun clock(minutes: Int) = "%02d:%02d".format(java.util.Locale.ROOT, minutes / 60, minutes % 60)

        /** Throws for anything that is no day to keep: also used for what comes out of a backup. */
        fun parse(row: JsonObject): KeptDay {
            fun word(key: String) = row[key]?.jsonPrimitive?.contentOrNull
            fun day(key: String) = word(key)?.let(LocalDate::parse)
            return KeptDay(
                requireNotNull(word("id")), requireNotNull(word("name")), DayRepeat.valueOf(requireNotNull(word("repeat"))), requireNotNull(day("first")),
                row.getValue("dayOfMonth").jsonPrimitive.int, row["lunarMonth"]?.let { LunarDay(it.jsonPrimitive.int, row.getValue("lunarDay").jsonPrimitive.int) },
                row["since"]?.jsonPrimitive?.int, row["cents"]?.let { DayMoney(it.jsonPrimitive.long, DayMoney.Currency.valueOf(requireNotNull(word("currency")))) },
                row.getValue("ahead").jsonPrimitive.int, row.getValue("onTheDay").jsonPrimitive.boolean, word("teller").orEmpty(), row.getValue("only").jsonPrimitive.boolean,
                requireNotNull(day("made")), day("toldAhead"), day("toldDay"),
                row["at"]?.jsonPrimitive?.int, row["skip"]?.jsonArray.orEmpty().map { LocalDate.parse(it.jsonPrimitive.content) }.toSet(),
            )
        }

        fun parse(text: String): KeptDay = parse(Json.parseToJsonElement(text).jsonObject)
    }
}
