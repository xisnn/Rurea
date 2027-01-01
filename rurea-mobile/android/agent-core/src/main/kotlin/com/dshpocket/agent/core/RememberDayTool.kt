package com.dshpocket.agent.core

import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** What a companion wants to write down or cross out. Nothing happens before the user has agreed. */
data class DayOffer(
    val day: KeptDay, val remove: Boolean = false,
    /** The amount before, when it changes. */
    val before: KeptDay? = null,
    /** “day”, “money” and “time” when the user never wrote them: they come from a picture, or were made up. “half”: morning or evening was not said. */
    val unheard: Set<String> = emptySet(),
) {
    fun toJson() = buildJsonObject {
        put("day", day.toJson()); put("remove", remove); before?.let { put("before", it.toJson()) }
        putJsonArray("unheard") { unheard.forEach { add(JsonPrimitive(it)) } }
    }

    companion object {
        fun parse(text: String) = Json.parseToJsonElement(text).jsonObject.let { row ->
            DayOffer(KeptDay.parse(row.getValue("day").jsonObject), row.getValue("remove").jsonPrimitive.content == "true", row["before"]?.jsonObject?.let { KeptDay.parse(it) },
                row.getValue("unheard").jsonArray.map { it.jsonPrimitive.content }.toSet())
        }
    }
}

/**
 * Lets a companion keep days for the user. It passes on the words of the user; the date and the amount are read by [DayWords], and a card
 * shows them. Only a tap on the card keeps them.
 */
class RememberDayTool(
    private val today: () -> LocalDate, private val teller: String, private val home: DayMoney.Currency,
    /** The messages of the user in this chat with their days, the latest last. */
    private val said: () -> List<Pair<String, LocalDate>>,
    private val kept: () -> List<KeptDay>, private val safe: (String) -> Boolean, private val newId: () -> String, private val offer: (DayOffer) -> Unit,
    /** The days on cards of this chat that still wait for a tap. A new card for one of them takes the place of the old one. */
    private val waiting: () -> List<KeptDay> = { emptyList() },
    /** When the user is told about days, in minutes after midnight. */
    private val tellAt: () -> Int = { 10 * 60 },
) : AgentTool {
    // The card asks the user. The tool itself changes nothing.
    override val risk = ToolRisk.READ
    override val spec = ToolSpec(NAME,
        "The user's calendar of days to remember: subscriptions and bills, birthdays and anniversaries, appointments. Rurea speaks up shortly before each one. " +
            "Use this, not memory_save or phone_remind, when the user wants to remember or be reminded of something that has a date (视频会员每月22号扣25块, 我妈生日是腊月十七, 30号带猫打疫苗). " +
            "A time of day is kept with the day in `time`. When the user names the moment at which they want to be told (in two hours, 明早九点叫我, 1月3日上午9点提醒我带伞), " +
            "use phone_remind from the pack schedule instead: it rings at that minute, a day kept here does not. " +
            "op=add also changes a day that has the same name; leave out what stays the same. op=skip leaves out one single time of a day that comes back (下周三去不了): name, and the words for that day in `when`. " +
            "op=list tells what is coming up and what is paid each month.",
        mapOf("type" to "object", "properties" to mapOf(
            "op" to mapOf("type" to "string", "enum" to listOf("add", "skip", "remove", "list")),
            "name" to mapOf("type" to "string", "description" to "Short name in the user's language, without date or amount: 视频会员, 妈妈生日."),
            "when" to mapOf("type" to "string", "description" to "The words of the user for the day, copied: 每月22号, 腊月十七, 下周六. Never work out a date yourself."),
            "time" to mapOf("type" to "string", "description" to "The words of the user for the time of day, copied: 晚上七点. Leave out if none was said."),
            "repeat" to mapOf("type" to "string", "enum" to REPEATS.keys.toList()),
            "amount" to mapOf("type" to "string", "description" to "The words of the user for the money, copied: 25块, 1490日元."),
            "only" to mapOf("type" to "boolean", "description" to "True when nobody but you shall know of this day (这个只跟你说)."),
        ), "required" to listOf("op")))

    override fun execute(call: ToolCall): ToolOutput {
        fun word(key: String) = (call.arguments[key] as? String)?.trim().orEmpty()
        return try {
            when (word("op")) {
                "add" -> add(word("name"), word("when"), word("repeat"), word("amount"), word("time"), call.arguments["only"] == true)
                "skip" -> skip(word("name"), word("when"))
                "remove" -> remove(word("name"))
                "list" -> ToolOutput(ToolStatus.OK, list())
                else -> ToolOutput(ToolStatus.ERROR, "op must be add, skip, remove or list")
            }
        } catch (e: IllegalArgumentException) { ToolOutput(ToolStatus.ERROR, e.message ?: "The day could not be read. Ask the user for the day.") }
    }

    private fun mine() = kept().filter { !it.only || it.teller == teller }

    private fun named(name: String, among: List<KeptDay> = mine()): KeptDay? = among.let { days ->
        fun key(text: String) = text.lowercase().filter(Char::isLetterOrDigit)
        days.find { key(it.name) == key(name) } ?: days.filter { key(name).length > 1 && (key(it.name) in key(name) || key(name) in key(it.name)) }.singleOrNull()
    }

    private fun add(wish: String, words: String, repeat: String, amount: String, time: String, private: Boolean): ToolOutput {
        if (wish.isEmpty()) return ToolOutput(ToolStatus.ERROR, "name is missing")
        val on = today()
        val messages = said().map { (text, day) -> DayWords.Said(text, day) }
        val kept = named(wish)
        // “不对，是周四”: the card before still waits, so there is nothing kept yet, but its day is the one that is meant.
        val old = kept ?: named(wish, waiting())
        val often = REPEATS[repeat] ?: old?.repeat ?: return ToolOutput(ToolStatus.ERROR, "repeat must be one of ${REPEATS.keys.joinToString()}")
        if (old == null && words.isEmpty()) return ToolOutput(ToolStatus.ERROR, "NO_DAY: `when` is missing. Ask the user for the day.")
        val spot = if (words.isEmpty()) null else DayWords.day(words, often, on)
        val money = if (amount.isEmpty()) null else DayWords.money(amount, home)
        val first = spot?.first ?: requireNotNull(old).first
        val (name, began) = counted(old?.name ?: wish, often, first)
        if (name.length > KeptDay.MAX_NAME) return ToolOutput(ToolStatus.ERROR, "name is too long: ${KeptDay.MAX_NAME} characters at most, without the date and the amount")
        if (!safe(name)) return ToolOutput(ToolStatus.DENIED, "PRIVATE: this name holds something private and is not kept. Ask the user for a plainer name.")
        val latest = messages.lastOrNull()?.text.orEmpty()
        val kind = DayKind.of(name, (money ?: old?.money) != null)
        val (ahead, sameDay) = DayWords.wish(latest, listOf(words, wish))
        // A model once left the time out without a word, so the message is read as well.
        val spoken = DayWords.hoursFor(latest, listOf(words, wish))
        val given = listOf(time, words).firstNotNullOfOrNull { DayWords.hours(it).firstOrNull() }
        val asked = spoken.firstOrNull { it.wish }
        // “晚上七点学吉他，五点提醒我”: seven is the time of the day, whichever of the two was passed on.
        val hour = given?.takeUnless { it.minutes == asked?.minutes && spoken.any { other -> !other.wish } } ?: spoken.firstOrNull()
        if (time.isNotEmpty() && hour == null) return ToolOutput(ToolStatus.ERROR, "NO_TIME: “$time” is not a time of day. Copy the words of the user, or leave `time` out.")
        val at = hour?.minutes ?: old?.at
        // Being told at ten is of no use for what begins at seven.
        val early = at != null && at <= tellAt()
        val before = (ahead ?: if (sameDay == true) 0 else old?.ahead ?: kind.ahead(often)).coerceAtLeast(if (early) 1 else 0).coerceAtMost(often.most)
        // The card shows it, so a wish heard by mistake can be taken back there.
        val only = DayWords.only(latest, listOf(words, wish)) ?: (private || old?.only == true)
        val day = KeptDay(
            old?.id ?: newId(), name, often, first, spot?.dayOfMonth ?: old!!.dayOfMonth, if (spot != null) spot.lunar else old!!.lunar.takeIf { often == DayRepeat.YEAR },
            spot?.since ?: began ?: old?.since, money ?: old?.money, before, !early && (sameDay ?: ((old?.onTheDay ?: kind.onTheDay) || before == 0)),
            if (only) teller else old?.teller ?: teller, only, on, at = at, skip = if (spot == null && old?.repeat == often) old.skip else emptySet(),
        )
        val unheard = setOfNotNull("day".takeIf { spot != null && !DayWords.heard(spot, often, messages) }, "money".takeIf { money != null && !DayWords.heard(money, messages) },
            hour?.let { if (!DayWords.heardHour(it.minutes, messages)) "time" else if (it.open) "half" else null })
        if (kept != null && day.copy(made = kept.made, toldAhead = kept.toldAhead, toldDay = kept.toldDay) == kept) return ToolOutput(ToolStatus.OK, "ALREADY_KEPT: ${line(kept, on)}. Nothing to change. Tell the user.")
        offer(DayOffer(day, before = kept, unheard = unheard))
        return shown(day, kept, on, if (asked != null && asked.minutes != tellAt()) " The user wants to be told at ${KeptDay.clock(asked.minutes)}, but days are only told about at ${KeptDay.clock(tellAt())}. Say that in a second short sentence." else "")
    }

    /** One single time falls out, the day stays. */
    private fun skip(name: String, words: String): ToolOutput {
        val on = today()
        val kept = named(name)
        val day = kept ?: named(name, waiting()) ?: return ToolOutput(ToolStatus.ERROR, "UNKNOWN: no day is called “$name”. Kept days:\n${list()}")
        if (day.repeat == DayRepeat.ONCE) return ToolOutput(ToolStatus.ERROR, "ONCE: “${day.name}” comes only once. Use op=remove if it is off, or op=add with the new day.")
        val spot = if (words.isEmpty() || next.containsMatchIn(words)) null else DayWords.day(words, DayRepeat.ONCE, on)
        val off = spot?.first ?: requireNotNull(day.next(on)) { "OVER: “${day.name}” does not come any more." }
        if (off in day.skip) return ToolOutput(ToolStatus.OK, "ALREADY_SKIPPED: ${line(day, on)}. Nothing to change. Tell the user.")
        if (day.next(off) != off) return ToolOutput(ToolStatus.ERROR, "NOT_THEN: “${day.name}” does not come on $off. It comes on ${generateSequence(day.next(on)) { day.next(it.plusDays(1)) }.take(3).joinToString()}. Ask the user which one falls out.")
        val messages = said().map { (text, date) -> DayWords.Said(text, date) }
        val left = day.copy(skip = day.skip.filter { it >= on }.toSet() + off)
        offer(DayOffer(left, before = kept, unheard = setOfNotNull("day".takeIf { spot != null && !DayWords.heard(spot, DayRepeat.ONCE, messages) })))
        return shown(left, kept, on)
    }

    private fun shown(day: KeptDay, old: KeptDay?, on: LocalDate, more: String = "") = ToolOutput(ToolStatus.OK,
        "NOT_SAVED_YET. Below your answer the user now sees a card: ${line(day, on)}${if (old != null) ", instead of: ${line(old, on)}" else ""}. " +
            "It is kept only after a tap on 记下. Answer with one short sentence that asks to check the card. Do not say it is saved or that you will remind them, and do not repeat the date, the time or the amount.$more")

    private fun remove(name: String): ToolOutput {
        val old = named(name) ?: return ToolOutput(ToolStatus.ERROR, "UNKNOWN: no kept day is called “$name”. Kept days:\n${list()}")
        offer(DayOffer(old, remove = true))
        return ToolOutput(ToolStatus.OK, "NOT_REMOVED_YET. Below your answer the user now sees a card for “${old.name}”. It is removed only after a tap on 删掉. Answer with one short sentence that points to the card.")
    }

    private fun list(): String {
        val on = today()
        val days = mine().mapNotNull { day -> day.next(on)?.let { day to it } }.sortedBy { it.second }
        if (days.isEmpty()) return "No days are kept."
        fun paid(from: LocalDate, to: LocalDate) = DayMoney.total(days.flatMap { (day, _) -> day.between(from, to).mapNotNull { day.money } }).joinToString(" + ").ifEmpty { "nothing" }
        val month = YearMonth.from(on)
        return "Today is $on.\n" + days.joinToString("\n") { (day, _) -> "- " + line(day, on) } +
            "\nStill to be paid this month, today included: ${paid(on, month.atEndOfMonth())}. In the whole of next month: ${month.plusMonths(1).let { paid(it.atDay(1), it.atEndOfMonth()) }}." +
            "\nWhether something was really paid or charged is not known here."
    }

    private fun line(day: KeptDay, on: LocalDate): String = listOfNotNull(
        day.name, REPEATS.entries.first { it.value == day.repeat }.key + (day.lunar?.let { " $it" } ?: ""),
        day.next(on)?.let { "next $it (${ChronoUnit.DAYS.between(on, it).let { n -> if (n == 0L) "today" else "in $n days" }})" }, day.at?.let { "at ${KeptDay.clock(it)}" }, day.money?.toString(),
        day.skip.filter { it >= on }.sorted().takeIf { it.isNotEmpty() }?.joinToString(" and ", "without "),
        "known to you only".takeIf { day.only },
    ).joinToString(", ")

    companion object {
        const val NAME = "remember_day"

        /**
         * How the cards of this chat stand, told along with the next message of the user. A model once said it had remembered a birthday
         * although its card was still waiting. [tapped] is null while a card waits.
         */
        fun note(cards: List<Pair<DayOffer, Boolean?>>): String = if (cards.isEmpty()) "" else cards.joinToString("; ", "\n[App record, not written by the user: calendar cards in this chat as of now: ",
            ". Never say that a day is saved, removed or will be told while its card waits. Do not bring these cards up yourself; the user sees them.]") { (offer, tapped) ->
            offer.day.name + when (tapped) {
                null -> if (offer.remove) " – still waiting for a tap, NOT removed" else " – still waiting for a tap, NOT saved"
                true -> if (offer.remove) " – removed by the user" else " – saved by the user"
                false -> if (offer.remove) " – the user keeps it" else " – the user did not want it saved"
            }
        }
        private val REPEATS = linkedMapOf("once" to DayRepeat.ONCE, "weekly" to DayRepeat.WEEK, "monthly" to DayRepeat.MONTH, "quarterly" to DayRepeat.QUARTER, "half-yearly" to DayRepeat.HALF, "yearly" to DayRepeat.YEAR)
        /** “下次”, “这次”: the one that comes next. */
        private val next = Regex("^(?:[下这這那本]一?[次回]|next (?:time|one)|次回)$", RegexOption.IGNORE_CASE)
        private val anniversary = Regex("^(.{1,12}?)\\s?(\\d{1,2}|[一二三四五六七八九十]{1,3})\\s?(?:周年|年)(?:纪念日|纪念)?$")

        /** “认识三周年” is true once only. The years are counted from the year it began. */
        private fun counted(name: String, repeat: DayRepeat, first: LocalDate): Pair<String, Int?> {
            val (what, years) = anniversary.find(name)?.takeIf { repeat == DayRepeat.YEAR }?.destructured ?: return name to null
            return "${what}纪念日" to (years.toIntOrNull() ?: DayWords.han(years)?.toInt())?.let { first.year - it }
        }
    }
}
