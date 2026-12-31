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
    /** “day” and “money” when the user never wrote them: they come from a picture, or were made up. */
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
) : AgentTool {
    // The card asks the user. The tool itself changes nothing.
    override val risk = ToolRisk.READ
    override val spec = ToolSpec(NAME,
        "The user's calendar of days to remember: subscriptions and bills, birthdays and anniversaries, appointments. Rurea speaks up shortly before each one. " +
            "Use this, not memory_save or phone_remind, when the user wants to remember or be reminded of something that has a date (视频会员每月22号扣25块, 我妈生日是腊月十七, 30号带猫打疫苗). " +
            "For a time of day (in two hours, at 7 pm) use phone_remind instead. op=add also changes a day that has the same name; leave out what stays the same. " +
            "op=list tells what is coming up and what is paid each month.",
        mapOf("type" to "object", "properties" to mapOf(
            "op" to mapOf("type" to "string", "enum" to listOf("add", "remove", "list")),
            "name" to mapOf("type" to "string", "description" to "Short name in the user's language, without date or amount: 视频会员, 妈妈生日."),
            "when" to mapOf("type" to "string", "description" to "The words of the user for the day, copied: 每月22号, 腊月十七, 下周六. Never work out a date yourself."),
            "repeat" to mapOf("type" to "string", "enum" to REPEATS.keys.toList()),
            "amount" to mapOf("type" to "string", "description" to "The words of the user for the money, copied: 25块, 1490日元."),
        ), "required" to listOf("op")))

    override fun execute(call: ToolCall): ToolOutput {
        fun word(key: String) = (call.arguments[key] as? String)?.trim().orEmpty()
        return try {
            when (word("op")) {
                "add" -> add(word("name"), word("when"), word("repeat"), word("amount"))
                "remove" -> remove(word("name"))
                "list" -> ToolOutput(ToolStatus.OK, list())
                else -> ToolOutput(ToolStatus.ERROR, "op must be add, remove or list")
            }
        } catch (e: IllegalArgumentException) { ToolOutput(ToolStatus.ERROR, e.message ?: "The day could not be read. Ask the user for the day.") }
    }

    private fun mine() = kept().filter { !it.only || it.teller == teller }

    private fun named(name: String): KeptDay? = mine().let { days ->
        fun key(text: String) = text.lowercase().filter(Char::isLetterOrDigit)
        days.find { key(it.name) == key(name) } ?: days.filter { key(name).length > 1 && (key(it.name) in key(name) || key(name) in key(it.name)) }.singleOrNull()
    }

    private fun add(wish: String, words: String, repeat: String, amount: String): ToolOutput {
        if (wish.isEmpty()) return ToolOutput(ToolStatus.ERROR, "name is missing")
        val on = today()
        val messages = said().map { (text, day) -> DayWords.Said(text, day) }
        val old = named(wish)
        val often = REPEATS[repeat] ?: old?.repeat ?: return ToolOutput(ToolStatus.ERROR, "repeat must be one of ${REPEATS.keys.joinToString()}")
        if (old == null && words.isEmpty()) return ToolOutput(ToolStatus.ERROR, "NO_DAY: `when` is missing. Ask the user for the day.")
        val spot = if (words.isEmpty()) null else DayWords.day(words, often, on)
        val money = if (amount.isEmpty()) null else DayWords.money(amount, home)
        val first = spot?.first ?: requireNotNull(old).first
        val (name, began) = counted(old?.name ?: wish, often, first)
        if (name.length > KeptDay.MAX_NAME) return ToolOutput(ToolStatus.ERROR, "name is too long: ${KeptDay.MAX_NAME} characters at most, without the date and the amount")
        if (!safe(name)) return ToolOutput(ToolStatus.DENIED, "PRIVATE: this name holds something private and is not kept. Ask the user for a plainer name.")
        val kind = DayKind.of(name, (money ?: old?.money) != null)
        val (ahead, sameDay) = DayWords.wish(messages.lastOrNull()?.text.orEmpty(), listOf(words, wish))
        val before = (ahead ?: if (sameDay == true) 0 else old?.ahead ?: kind.ahead(often)).coerceAtMost(often.most)
        val day = KeptDay(
            old?.id ?: newId(), name, often, first, spot?.dayOfMonth ?: old!!.dayOfMonth, if (spot != null) spot.lunar else old!!.lunar.takeIf { often == DayRepeat.YEAR },
            spot?.since ?: began ?: old?.since, money ?: old?.money, before, sameDay ?: ((old?.onTheDay ?: kind.onTheDay) || before == 0),
            old?.teller ?: teller, old?.only ?: false, on,
        )
        val unheard = setOfNotNull("day".takeIf { spot != null && !DayWords.heard(spot, often, messages) }, "money".takeIf { money != null && !DayWords.heard(money, messages) })
        if (old != null && day.copy(made = old.made, toldAhead = old.toldAhead, toldDay = old.toldDay) == old) return ToolOutput(ToolStatus.OK, "ALREADY_KEPT: ${line(old, on)}. Nothing to change. Tell the user.")
        offer(DayOffer(day, before = old, unheard = unheard))
        return ToolOutput(ToolStatus.OK, "NOT_SAVED_YET. Below your answer the user now sees a card: ${line(day, on)}${if (old != null) ", instead of: ${line(old, on)}" else ""}. " +
            "It is kept only after a tap on 记下. Answer with one short sentence that asks to check the card. Do not say it is saved or that you will remind them, and do not repeat the date or the amount.")
    }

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
        day.next(on)?.let { "next $it (${ChronoUnit.DAYS.between(on, it).let { n -> if (n == 0L) "today" else "in $n days" }})" }, day.money?.toString(),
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
        private val anniversary = Regex("^(.{1,12}?)\\s?(\\d{1,2}|[一二三四五六七八九十]{1,3})\\s?(?:周年|年)(?:纪念日|纪念)?$")

        /** “认识三周年” is true once only. The years are counted from the year it began. */
        private fun counted(name: String, repeat: DayRepeat, first: LocalDate): Pair<String, Int?> {
            val (what, years) = anniversary.find(name)?.takeIf { repeat == DayRepeat.YEAR }?.destructured ?: return name to null
            return "${what}纪念日" to (years.toIntOrNull() ?: DayWords.han(years)?.toInt())?.let { first.year - it }
        }
    }
}
