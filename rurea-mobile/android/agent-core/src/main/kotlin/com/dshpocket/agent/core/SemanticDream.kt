package com.dshpocket.agent.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import kotlin.math.abs

/**
 * Pure JVM semantic memory consolidation contract and merge engine for background dreaming.
 *
 * Translates natural-language conversation turns into structured topic-card mutations
 * (`upsert`, `temporal_update`, `conflict_resolve`, `remove`) while strictly enforcing
 * privacy filters (`ChatSearchText.safe`) and persona boundaries (`SoulPersonaPolicy.reserved`).
 * Runs exclusively in background consolidation calls and never touches the main chat static prefix.
 *
 * The model only proposes. Every change must quote the user, and [applyPlan] looks the quote up in the chat:
 * what the user never wrote is not saved. Days such as 下周六 are worked out by [SpokenDates], not by the model.
 */
object SemanticDream {
    const val MAX_TURNS = 40
    const val MAX_INPUT_CHARS = 12_000
    /** Chat gets half of the request, the cards the other half. */
    const val MAX_CHAT_CHARS = 6_000
    const val MAX_USER_TURN_CHARS = 2_000
    const val MAX_REPLY_CHARS = 600
    const val MAX_CARD_BODY_IN_PROMPT = 1_200
    const val MAX_ACTIONS = 24
    const val MAX_TITLE_LEN = 48
    const val MAX_KEY_LEN = 40
    const val MAX_VALUE_LEN = 240
    const val MAX_PIN_LEN = 80
    const val MAX_BODY_LEN = 12_000
    const val MAX_QUOTE_LEN = 400
    /** Shorter quotes are found nearly anywhere, so they only count as a whole message. */
    const val MIN_QUOTE_LEN = 3
    const val DREAM_MAX_OUTPUT_TOKENS = 2_048
    const val DREAM_TIMEOUT_MS = 20_000L
    /** Messages of the user which follow each other within this time, without an answer between them, are one thought sent in parts. */
    const val ONE_GO_MS = 180_000L
    /** Chats the model could not read stay unread this long. After that the local rules take them. */
    const val RETRY_MS = 86_400_000L

    data class Card(
        val title: String,
        val body: String,
        val pin: String = "",
    )

    data class Turn(
        val role: String,
        val text: String,
        val at: Long,
        val excludeFromMemory: Boolean = false,
        /** Written by the user before the reply to the message above it was finished. */
        val beforeReply: Boolean = false,
    )

    enum class Op(val wire: String) {
        UPSERT("upsert"),
        TEMPORAL_UPDATE("temporal_update"),
        CONFLICT_RESOLVE("conflict_resolve"),
        REMOVE("remove"),
        ;

        companion object {
            fun parse(raw: String?): Op? {
                val norm = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
                return entries.firstOrNull { it.wire == norm }
            }
        }
    }

    data class Action(
        val op: Op,
        val topic: String,
        val key: String,
        val value: String = "",
        val pin: String? = null,
        val reason: String = "",
        val quote: String = "",
    )

    data class Plan(val actions: List<Action>)

    /** What came of showing a stretch of chat to the model. */
    sealed interface Reading {
        data class Done(val plan: Plan) : Reading

        /** Its answer was of no use: the local rules read this stretch. */
        data object Rules : Reading

        /** The user needs the phone now: the same stretch is due again next time. */
        data object Interrupted : Reading

        /** The model did not answer: due again next time, but only for a while, see [keepForLater]. */
        data object OutOfReach : Reading
    }

    data class ApplyResult(
        val cards: List<Card>,
        val appliedCount: Int,
        val changes: List<String>,
        val skippedCount: Int,
        val removedTitles: Set<String> = emptySet(),
        /** Changes left out because the user never said so. */
        val unprovenCount: Int = 0,
    )

    private const val PAST = "（日期已过）"

    private val json = Json { ignoreUnknownKeys = true; isLenient = false }
    private val codeFence = Regex("""(?s)^```(?:json)?\s*\n?(.*?)\n?\s*```$""")

    private const val SYSTEM_PROMPT =
        "You are a silent background memory consolidator. Given today's date, existing topic cards, and recent conversation turns, " +
            "extract durable, long-term useful facts about the user (preferences, habits, projects, people, device/tool workflows, constraints) " +
            "even when expressed in casual natural language.\n\n" +
            "Rules:\n" +
            "1. Only store facts that will remain useful in future conversations. Skip one-off chit-chat, greetings, transient questions, and assistant speculation.\n" +
            "   What the user wants for one thing only (取快递，当天说就行) stays in the entry of that thing. It becomes a habit or preference only when the user says that it holds from now on or for everything.\n" +
            "2. NEVER store passwords, verification codes, tokens, API keys, bank/card numbers, secrets, or anything referencing SOUL.md or altering assistant persona/tone.\n" +
            "3. Use four exact operation types in `actions`:\n" +
            "   - `upsert`: add a new durable fact or refine an existing fact with the same (topic, key).\n" +
            "   - `temporal_update`: update an existing fact with a date. If the date has passed and the user said nothing more about it, leave `quote` empty; the entry is then marked as past. Never claim that a plan was carried out.\n" +
            "   - `conflict_resolve`: when newer turns contradict an existing card fact, overwrite the outdated fact with the current truth.\n" +
            "   - `remove`: prune an existing entry only when the user says that it no longer holds.\n" +
            "4. Keep `topic` concise (2-12 chars, e.g. 习惯与偏好 / 项目与决定 / 人物 / 工具与分工), `key` concise (<= 40 chars), `value` factual and concise (<= 240 chars). If an existing card covers the subject, use its exact title as `topic`; open a new topic only when none does.\n" +
            "5. Every action needs `quote`: one whole sentence copied word for word from a [user] line, not shortened and not from an [assistant] or [dates] line. Copy numbers into `value` as the user wrote them. An action whose quote cannot be found is thrown away. " +
            "A [user+] line goes on with the user's message before it: read them as one thought, and quote all parts the fact rests on, one after the other.\n" +
            "6. Never count days yourself. The [dates] line below a message says which day its words mean; write that day in `value`. If a word is not explained there, keep the user's word and add no date.\n" +
            "7. Respond ONLY with a single JSON object of shape:\n" +
            "   {\"actions\":[{\"op\":\"upsert|temporal_update|conflict_resolve|remove\",\"topic\":\"...\",\"key\":\"...\",\"value\":\"...\",\"quote\":\"...\",\"pin\":\"optional\"}]}\n" +
            "   If nothing durable should change, respond with {\"actions\":[]}."

    private fun isSafeText(text: String, safe: (String) -> Boolean): Boolean =
        text.isNotBlank() && safe(text) && !SoulPersonaPolicy.reserved(text)

    private fun cleanSingleLine(raw: String): String =
        raw.replace(Regex("[\\r\\n\\t]+"), " ").replace(Regex(" {2,}"), " ").trim()

    private fun readable(turn: Turn, safe: (String) -> Boolean): Boolean =
        turn.role in setOf("user", "assistant") && !turn.excludeFromMemory && isSafeText(turn.text, safe)

    private fun day(at: Long): LocalDate = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()

    /** [note], written at [at], with the date of words such as 明天, which would mean another day later on. */
    fun dated(note: String, at: Long): String = SpokenDates.dated(note, day(at))

    /** What the user wrote in one go: one message, or one thought sent in parts. */
    private class Passage(val parts: List<Turn>) {
        val text = parts.joinToString("\n") { it.text }
        val on = day(parts.first().at)
    }

    private fun passages(turns: List<Turn>, safe: (String) -> Boolean): List<Passage> {
        val found = mutableListOf<MutableList<Turn>>()
        var last: Turn? = null
        var answered = false
        for (turn in turns) {
            if (turn.role != "user") {
                answered = true
                continue
            }
            if (!readable(turn, safe)) {
                last = null
                continue
            }
            val before = last
            if (before != null && turn.at - before.at in 0..ONE_GO_MS && day(turn.at) == day(before.at) && (!answered || turn.beforeReply)) {
                found.last() += turn
            } else {
                found += mutableListOf(turn)
            }
            last = turn
            answered = false
        }
        return found.map(::Passage)
    }

    /** The messages which go on with the one before. */
    private fun laterParts(turns: List<Turn>, safe: (String) -> Boolean): Set<Turn> =
        Collections.newSetFromMap(IdentityHashMap<Turn, Boolean>()).apply { for (passage in passages(turns, safe)) addAll(passage.parts.drop(1)) }

    private fun line(turn: Turn, goesOn: Boolean): String {
        val fromUser = turn.role == "user"
        val text = cleanSingleLine(turn.text).take(if (fromUser) MAX_USER_TURN_CHARS else MAX_REPLY_CHARS)
        val dates = if (fromUser) SpokenDates.explain(text, day(turn.at)) else null
        return "[${turn.role}${if (goesOn) "+" else ""} ${day(turn.at)}] $text" + if (dates == null) "" else "\n[dates] $dates"
    }

    /** How many of [turns], from the oldest on, one request can hold. The others have to wait for the next request. */
    fun batchSize(turns: List<Turn>, safe: (String) -> Boolean = ChatSearchText::safe): Int {
        var shown = 0
        var chars = 0
        val goesOn = laterParts(turns, safe)
        turns.forEachIndexed { index, turn ->
            if (readable(turn, safe)) {
                val size = line(turn, turn in goesOn).length + 1
                if (shown == MAX_TURNS || (shown > 0 && chars + size > MAX_CHAT_CHARS)) {
                    // Not in the middle of a thought, unless it fills the whole request.
                    if (turns.drop(index).firstOrNull { it.role == "user" } !in goesOn) return index
                    val start = (index - 1 downTo 0).first { turns[it].role == "user" && turns[it] !in goesOn }
                    return if (start > 0) start else index
                }
                shown++
                chars += size
            }
        }
        return turns.size
    }

    /** Whether chats the model did not answer to, the newest from [newestAt], are kept for another try. */
    fun keepForLater(newestAt: Long, now: Long): Boolean = now - newestAt < RETRY_MS

    /**
     * Builds a bounded single-turn non-tool consolidation request, or returns null when no
     * eligible user turns exist after privacy & exclusion filtering. Holds the first [batchSize] turns.
     */
    fun buildRequest(
        todayIsoDate: String,
        existingCards: List<Card>,
        recentTurns: List<Turn>,
        safe: (String) -> Boolean = ChatSearchText::safe,
    ): ModelRequest? {
        val cleanDate = cleanSingleLine(todayIsoDate).take(32)
        require(cleanDate.isNotBlank()) { "todayIsoDate required" }

        val safeTurns = recentTurns.take(batchSize(recentTurns, safe)).filter { readable(it, safe) }
        if (safeTurns.none { it.role == "user" }) return null

        val safeCards = existingCards.filter { card ->
            isSafeText(card.title, safe) &&
                (card.body.isBlank() || isSafeText(card.body, safe)) &&
                (card.pin.isBlank() || isSafeText(card.pin, safe))
        }

        val userPayload = buildString {
            append("todayIsoDate: ").append(cleanDate).append("\n\n")
            append("## Existing Topic Cards\n")
            if (safeCards.isEmpty()) {
                append("(none)\n")
            } else {
                for (card in safeCards) {
                    val entry = buildString {
                        append("### ").append(card.title.take(MAX_TITLE_LEN)).append('\n')
                        if (card.pin.isNotBlank()) append("pin: ").append(card.pin.take(MAX_PIN_LEN)).append('\n')
                        append(card.body.take(MAX_CARD_BODY_IN_PROMPT)).append("\n\n")
                    }
                    if (length + entry.length > MAX_INPUT_CHARS - MAX_CHAT_CHARS) break
                    append(entry)
                }
            }
            append("## New Conversation Turns\n")
            val goesOn = laterParts(safeTurns, safe)
            for (turn in safeTurns) append(line(turn, turn in goesOn)).append('\n')
        }

        return ModelRequest(
            messages = listOf(
                AgentMessage.System(SYSTEM_PROMPT),
                AgentMessage.User(userPayload.trim()),
            ),
            tools = emptyList(),
            sessionId = null,
        )
    }

    /**
     * Parses and strictly validates the model's JSON output.
     * Tolerates markdown code fences. Returns null if the output is malformed JSON or missing `actions`
     * so callers can seamlessly fall back to local rule extraction.
     */
    fun parsePlan(
        raw: String,
        safe: (String) -> Boolean = ChatSearchText::safe,
    ): Plan? {
        val stripped = stripFence(raw) ?: return null
        val root = runCatching { json.parseToJsonElement(stripped).jsonObject }.getOrNull() ?: return null
        val actionsEl = root["actions"] as? JsonArray ?: return null

        val accepted = mutableListOf<Action>()
        for (item in actionsEl) {
            if (accepted.size >= MAX_ACTIONS) break
            val obj = item as? JsonObject ?: continue
            val op = Op.parse(obj.stringField("op")) ?: continue
            val topic = cleanSingleLine(obj.stringField("topic").orEmpty())
            val key = cleanSingleLine(obj.stringField("key").orEmpty())
            val value = cleanSingleLine(obj.stringField("value").orEmpty())
            val rawPin = obj.stringField("pin")?.let(::cleanSingleLine)
            val reason = cleanSingleLine(obj.stringField("reason").orEmpty()).take(120)
            val quote = cleanSingleLine(obj.stringField("quote").orEmpty())

            if (!validField(topic, MAX_TITLE_LEN, safe)) continue
            if (!validField(key, MAX_KEY_LEN, safe)) continue
            if (op != Op.REMOVE && !validField(value, MAX_VALUE_LEN, safe)) continue
            val validatedPin = when {
                rawPin == null -> null
                rawPin.isEmpty() -> null
                validField(rawPin, MAX_PIN_LEN, safe) -> rawPin
                else -> continue
            }

            accepted += Action(
                op = op,
                topic = topic,
                key = key,
                value = if (op == Op.REMOVE) "" else value,
                pin = validatedPin,
                reason = reason,
                quote = quote,
            )
        }
        return Plan(accepted)
    }

    /** Letters and digits only, so that a full-width comma or a lost space does not hide a true quote. */
    private fun bare(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

    /** Where a clause ends. A space ends one between Chinese characters only; in English it stands between words. */
    private val clauseEnd = Regex("""[\n,.!?;:。、…()"“”「」《》~\p{So}]+|(?<=\p{IsHan})\s+(?=\p{IsHan})""")

    private fun clauses(text: String): List<String> = Normalizer.normalize(text, Normalizer.Form.NFKC).split(clauseEnd).filter { bare(it).isNotEmpty() }

    /** [quote] as it stands in a [passage], from its part [first] to its part [last]. */
    private class Source(val passage: Passage, val first: Int, val last: Int, private val fromStart: Boolean, private val toEnd: Boolean) {
        val isWhole get() = fromStart && toEnd

        /** The parts of the quote and those next to it that can turn it round: “我以后都不喝” stands before “冰咖啡了”. */
        val withDenials: IntRange by lazy {
            fun reach(steps: IntProgression, clause: (List<String>) -> String?): Int? {
                for (part in steps) {
                    val text = passage.parts[part].text
                    // A sentence that is closed says nothing about its neighbour.
                    if (closed(passage.parts[if (steps.step < 0) part else part - 1].text)) return null
                    if (clause(clauses(text))?.let(::deniesWithoutSayingWhat) == true) return part
                    if (bare(text).length > SHORT_PART) return null
                }
                return null
            }
            val from = if (fromStart) reach(first - 1 downTo 0) { it.lastOrNull() } else null
            val to = if (toEnd) reach(last + 1..passage.parts.lastIndex) { it.firstOrNull() } else null
            (from ?: first)..(to ?: last)
        }

        val partsWithDay: Set<Int> get() = passage.parts.indices.filterTo(mutableSetOf()) { SpokenDates.any(passage.parts[it].text) }

        fun words(parts: Collection<Int>): String = parts.sorted().joinToString(" ") { cleanSingleLine(passage.parts[it].text) }
    }

    private const val SHORT_PART = 2
    private fun closed(text: String): Boolean = text.trimEnd().lastOrNull()?.let { it in "。！？!?." } == true

    /** 不错, 不过, 是不是 and the like deny nothing. */
    private val noDenial = Regex("""(.)不\1|不(?:错|过(?!敏)|好意思|仅|但|光|管|论|久|同(?!意)|断|然|客气|用谢)|对不起|了不起|差不多|要不|没(?:事|问题|关系|准)|[特分区级性告]别|别[人的]""")
    private const val DENIAL = """(?:[不没沒别別戒]|讨厌|反感|受不了|拒绝|取消|算了|(?<![a-z])(?:not?|never|without|hates?|dislikes?|avoids?|quit)(?![a-z])|n['’]t(?![a-z])|ない|ません|嫌い?)"""
    private val denial = Regex(DENIAL, RegexOption.IGNORE_CASE)
    private fun denies(text: String): Boolean = denial.containsMatchIn(noDenial.replace(text, " "))

    /** “我以后都不喝” leaves open what, so it belongs to the part next to it. “我不吃香菜” is complete. */
    private val openDenial = Regex("$DENIAL(?:\\s*(?:怎么|这么|那么|打算|准备|可以|应该|喜欢|习惯|接受|考虑|需要|推荐|参加|支持|相信|感兴趣|允许|" +
        "[太大再是在想要能会會敢爱愛让得到过過喝吃看买買去来來玩用做穿抽碰点點学學养養听聽写寫说說坐住选選订訂信有加行成]|" +
        "(?:really|even|ever|to|do|want|like|love|eat|drink|use|need|go|buy|take|watch|play|have|allow|recommend|stand|bear)(?![a-z])))*\\s*[了啦啊呀呢吧的哦嘛～~]*$",
        RegexOption.IGNORE_CASE)
    private fun deniesWithoutSayingWhat(text: String): Boolean = openDenial.containsMatchIn(noDenial.replace(text, " ").trimEnd())

    /**
     * Where the user wrote [quote] as whole clauses, also across the parts of one thought. Half a clause does not count:
     * “喜欢咖啡” is part of “我不喜欢咖啡”, but says the opposite.
     */
    private fun sources(quote: String, passages: List<Passage>): List<Source> {
        val wanted = bare(quote)
        if (wanted.isEmpty() || quote.length > MAX_QUOTE_LEN) return emptyList()
        return passages.mapNotNull { passage ->
            val pieces = passage.parts.flatMapIndexed { part, turn -> clauses(turn.text).map { part to bare(it) } }
            fun source(from: Int, to: Int) = Source(passage, pieces[from].first, pieces[to].first,
                fromStart = from == 0 || pieces[from - 1].first != pieces[from].first,
                toEnd = to == pieces.lastIndex || pieces[to + 1].first != pieces[to].first)
            fun at(from: Int): Source? {
                val joined = StringBuilder()
                for (to in from until pieces.size) {
                    joined.append(pieces[to].second)
                    if (joined.length >= wanted.length) return if (joined.contentEquals(wanted)) source(from, to) else null
                }
                return null
            }
            // So short that it is found nearly anywhere: it has to be all of a message.
            pieces.indices.firstNotNullOfOrNull { from ->
                at(from)?.takeIf { wanted.length >= MIN_QUOTE_LEN || it.isWhole }
            }
        }
    }

    private val fullDate = Regex("""((?:19|20)\d{2})[-/.年](\d{1,2})[-/.月](\d{1,2})(?!\d)""")
    private val number = Regex("""\d+(?:\.\d+)?""")

    private fun plainNumbers(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC).replace(Regex("""(?<=\d),(?=\d{3})"""), "")

    /** Amounts must come from [known]. Dates are left out here, because “明天” is meant to become one; [SpokenDates] checks them. */
    private fun numbersKnown(text: String, known: String): Boolean {
        val given = number.findAll(plainNumbers(known)).map { it.value }.toSet()
        return number.findAll(plainNumbers(SpokenDates.withoutDates(text))).all { it.value in given }
    }

    private fun isPast(text: String, todayIsoDate: String): Boolean {
        val days = fullDate.findAll(SpokenDates.withoutSayingDay(text)).map { found ->
            found.groupValues.drop(1).joinToString("-") { it.padStart(2, '0') }
        }.toList()
        return days.isNotEmpty() && days.all { it < todayIsoDate }
    }

    private val joint = Regex("""[、,&/+|·・]|与|和|及|(?<![a-z])and(?![a-z])""")

    /** “习惯与偏好” is about two things: 习惯 and 偏好. */
    private fun subjects(title: String): Set<String> = Normalizer.normalize(title, Normalizer.Form.NFKC).lowercase(Locale.ROOT).split(joint)
        .map { part -> part.map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").trim().replace(Regex(" +"), " ") }
        .filterTo(linkedSetOf(), String::isNotEmpty)

    /** 生活习惯 is a kind of 习惯. At least half of the name must be the same, and an English word counts as a whole. */
    private fun narrows(long: String, short: String): Boolean = short.length in 2 until long.length && short.length * 2 >= long.length &&
        if (short.any { it in 'a'..'z' }) " $short " in " $long " else short in long

    private fun near(topic: String, title: String): Boolean {
        val new = subjects(topic)
        val old = subjects(title)
        if (new.isEmpty() || old.isEmpty()) return false
        if (new.containsAll(old) || old.containsAll(new) || bare(new.joinToString("")) == bare(old.joinToString(""))) return true
        if (new.size != old.size) return false
        val newOnly = new - old
        val oldOnly = (old - new).toMutableList()
        // Notes on 学习 do not belong under 机器学习, so a card with the narrower name takes them only if it shares a subject.
        return newOnly.all { subject ->
            val match = oldOnly.firstOrNull { narrows(subject, it) || (newOnly.size < new.size && narrows(it, subject)) }
            match != null && oldOnly.remove(match)
        }
    }

    /** The card for [topic]: the one of [titles] with nearly the same name, so that 生活习惯与偏好 does not open next to 习惯与偏好. */
    fun cardFor(topic: String, titles: Collection<String>): String = if (topic in titles) topic else
        titles.filter { near(topic, it) }.minWithOrNull(compareBy({ abs(it.length - topic.length) }, { it })) ?: topic

    private val telling = Regex("""提醒|通知|告诉|叫我|喊我|说一声|(?<![a-z])(?:remind|notif|tell)|知らせ|リマインド""", RegexOption.IGNORE_CASE)
    private val forGood = Regex("""以后|今后|每次|每回|每件|所有|全部|一律|一直|总是|平时|通常|习惯|(?<![a-z])(?:always|every ?time|from now on|in general|usually)(?![a-z])|いつも|毎回|今後""", RegexOption.IGNORE_CASE)

    private val calendarDate = Regex("""\d{4}-\d{2}-\d{2}""")
    private val thisOne = Regex("""[这那](?:一)?(?:次|回|件|个)|(?<![a-z])(?:this|that) (?:time|one)(?![a-z])|今回""", RegexOption.IGNORE_CASE)

    /**
     * “4号取快递，当天说就行” once became “the user wants every reminder on the day itself”. How to remind of one thing is no habit:
     * it may be noted with that thing, or when the user says that it holds for good. Nor does it change the rule that is noted already.
     */
    private fun madeGeneral(action: Action, passage: Passage, oldLine: String?): Boolean = telling.containsMatchIn(action.key + " " + action.value) &&
        (DayWords.names(passage.text) || thisOne.containsMatchIn(passage.text)) && !(action.key + " " + action.value + " " + oldLine.orEmpty()).let { DayWords.names(it) || calendarDate.containsMatchIn(it) } && !forGood.containsMatchIn(passage.text) && bare(action.key) !in bare(passage.text)

    /**
     * Deterministically applies a validated [Plan] onto [existingCards] while preserving
     * withheld/protected titles and rejecting any mutation that violates safety or length bounds.
     * [turns] are the ones the model was shown. A change is made only if the user really wrote its quote there.
     * A date which does not follow from the words of the user is set right, or their own words are noted in its place.
     */
    fun applyPlan(
        existingCards: List<Card>,
        plan: Plan,
        turns: List<Turn>,
        todayIsoDate: String,
        protectedTitles: Set<String> = emptySet(),
        safe: (String) -> Boolean = ChatSearchText::safe,
    ): ApplyResult {
        val passages = passages(turns, safe)
        val draft = LinkedHashMap<String, Card>()
        for (card in existingCards) {
            draft[card.title] = card
        }
        val changes = mutableListOf<String>()
        val removedTitles = linkedSetOf<String>()
        var applied = 0
        var skipped = 0
        var unproven = 0

        for (proposed in plan.actions) {
            var action = proposed
            if (action.topic in protectedTitles ||
                !validField(action.topic, MAX_TITLE_LEN, safe) ||
                !validField(action.key, MAX_KEY_LEN, safe) ||
                (action.op != Op.REMOVE && !validField(action.value, MAX_VALUE_LEN, safe)) ||
                (action.pin != null && action.pin.isNotEmpty() && !validField(action.pin, MAX_PIN_LEN, safe))
            ) {
                skipped++
                continue
            }

            action = action.copy(topic = cardFor(action.topic, draft.keys - protectedTitles))
            val oldCard = draft[action.topic]
            val oldLine = oldCard?.body?.lines()?.firstOrNull { matchesKeyLine(it, action.key) }
            if (oldLine == "- ${action.key}：${action.value}" && (action.pin.isNullOrBlank() || action.pin == oldCard.pin)) {
                skipped++
                continue
            }
            fun Source.said(words: String) = SpokenDates.Said(words, passage.text, passage.on, SpokenDates.withoutSayingDay(oldLine.orEmpty()))
            val proofs = sources(action.quote, passages)
                .filter { numbersKnown(action.value + " " + action.pin.orEmpty(), it.passage.text + " " + oldLine.orEmpty()) }
                .map { it to it.said(action.quote) }
            val (source, said) = proofs.lastOrNull { (_, said) -> said.agrees(action.value) } ?: proofs.lastOrNull() ?: (null to null)
            if (source == null || said == null) {
                // Without words of the user, the calendar can show one thing only: that a noted date is over.
                if (action.op != Op.TEMPORAL_UPDATE || oldLine == null || !isPast(oldLine, todayIsoDate)) {
                    unproven++
                    continue
                }
                val oldValue = oldLine.trimStart().removePrefix("- ${action.key}").drop(1).trim()
                action = action.copy(value = oldValue.removeSuffix(PAST) + PAST, pin = null)
            } else if (action.op != Op.REMOVE) {
                if (madeGeneral(action, source.passage, oldLine)) {
                    unproven++
                    continue
                }
                fun fits(value: String) = validField(value, MAX_VALUE_LEN, safe)
                val around = source.withDenials
                // A part next to the quote denies something and the note does not: only the user's own words are safe.
                val turnedRound = around != source.first..source.last && !denies(action.key + " " + action.value)
                val ownWords by lazy {
                    // “下周六”, then “去大阪看展”: the day stands in another part.
                    val parts = if (SpokenDates.any(action.value) && !SpokenDates.any(action.quote)) around union source.partsWithDay else around.toSet()
                    if (parts.size == 1) said.ownWords() else source.said(source.words(parts)).ownWords()
                }
                val value = if (turnedRound) ownWords.takeIf(::fits) else
                    listOfNotNull(said.checked(action.value) ?: ownWords, action.value.takeIf(said::agrees), said.ownWords()).firstOrNull(::fits)
                if (value == null) {
                    unproven++
                    continue
                }
                action = action.copy(value = value, pin = action.pin?.takeUnless { turnedRound }?.let(said::checked)?.takeIf { validField(it, MAX_PIN_LEN, safe) })
            }

            when (action.op) {
                Op.REMOVE -> {
                    val current = draft[action.topic]
                    if (current == null) {
                        skipped++
                        continue
                    }
                    val lines = if (current.body.isEmpty()) mutableListOf() else current.body.lines().toMutableList()
                    val beforeSize = lines.size
                    lines.removeAll { matchesKeyLine(it, action.key) }
                    if (lines.size == beforeSize) {
                        skipped++
                        continue
                    }
                    val nextBody = lines.joinToString("\n").trim()
                    if (nextBody.isEmpty() && current.pin.isBlank()) {
                        draft.remove(action.topic)
                        removedTitles += action.topic
                    } else {
                        draft[action.topic] = current.copy(body = nextBody)
                    }
                    applied++
                    changes += "清理「${action.key}」"
                }

                Op.UPSERT, Op.TEMPORAL_UPDATE, Op.CONFLICT_RESOLVE -> {
                    val current = draft[action.topic] ?: Card(action.topic, "", "")
                    val lines = if (current.body.isEmpty()) mutableListOf() else current.body.lines().toMutableList()
                    val canonicalLine = "- ${action.key}：${action.value}"
                    val matchedIndices = lines.indices.filter { matchesKeyLine(lines[it], action.key) }
                    val nextPin = action.pin?.takeIf { it.isNotBlank() } ?: current.pin
                    if (matchedIndices.size == 1 && lines[matchedIndices.first()] == canonicalLine && nextPin == current.pin) {
                        skipped++
                        continue
                    }
                    if (matchedIndices.isEmpty()) {
                        lines.add(canonicalLine)
                    } else {
                        val first = matchedIndices.first()
                        lines[first] = canonicalLine
                        for (idx in matchedIndices.drop(1).asReversed()) {
                            lines.removeAt(idx)
                        }
                    }
                    val nextBody = lines.joinToString("\n")
                    if (nextBody.length > MAX_BODY_LEN || !isSafeText(nextBody, safe)) {
                        skipped++
                        continue
                    }
                    draft[action.topic] = Card(action.topic, nextBody, nextPin)
                    removedTitles.remove(action.topic)
                    applied++
                    changes += when (action.op) {
                        Op.UPSERT -> if (matchedIndices.isEmpty()) "新增「${action.key}」" else "更新「${action.key}」"
                        Op.TEMPORAL_UPDATE -> "演化「${action.key}」"
                        Op.CONFLICT_RESOLVE -> "修正「${action.key}」"
                        Op.REMOVE -> "清理「${action.key}」"
                    }
                }
            }
        }

        return ApplyResult(
            cards = draft.values.sortedBy { it.title },
            appliedCount = applied,
            changes = changes,
            skippedCount = skipped,
            removedTitles = removedTitles,
            unprovenCount = unproven,
        )
    }

    private fun matchesKeyLine(line: String, key: String): Boolean {
        val trimmed = line.trimStart()
        return trimmed.startsWith("- $key：") || trimmed.startsWith("- $key:")
    }

    private fun validField(value: String, maxLen: Int, safe: (String) -> Boolean): Boolean =
        value.isNotBlank() &&
            value.length <= maxLen &&
            value.none(Char::isISOControl) &&
            safe(value) &&
            !SoulPersonaPolicy.reserved(value)

    private fun stripFence(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val unfenced = codeFence.matchEntire(trimmed)?.groupValues?.get(1)?.trim() ?: trimmed
        if (unfenced.startsWith("{") && unfenced.endsWith("}")) return unfenced
        val firstBrace = unfenced.indexOf('{')
        val lastBrace = unfenced.lastIndexOf('}')
        if (firstBrace >= 0 && lastBrace > firstBrace) {
            return unfenced.substring(firstBrace, lastBrace + 1)
        }
        return null
    }

    private fun JsonObject.stringField(name: String): String? =
        (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}
