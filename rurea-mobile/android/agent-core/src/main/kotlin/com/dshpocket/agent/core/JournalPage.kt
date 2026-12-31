package com.dshpocket.agent.core

import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

data class JournalRow(val kind: JournalKind, val part: String, val title: String, val note: String, val failed: Boolean = false)

enum class JournalCount(val label: String) { CHATS("句聊天"), DONE("件事办好"), MINI_APPS("个小工具"), FILES("份文件"), HELD("次付款拦下") }

/** One finished page. [hidden] are the keys of the lines the user has crossed out: "title", "end", "counts" or the number of a row. */
data class JournalPage(
    val day: LocalDate, val until: Long, val mood: JournalMood, val title: String, val end: String, val look: JournalLook,
    val rows: List<JournalRow>, val counts: Map<JournalCount, Int>, val hidden: Set<String> = emptySet(),
) {
    /** What can be crossed out, in the order it stands on the page. */
    val lines: List<Pair<String, String>>
        get() = listOf("title" to title) + rows.mapIndexed { i, row -> i.toString() to listOf(row.title, row.note).filter { it.isNotEmpty() }.joinToString("　") } + ("end" to end)

    fun toJson(): String = buildJsonObject {
        put("day", day.toString()); put("until", until); put("mood", mood.name); put("title", title); put("end", end)
        putJsonArray("look") { listOf(look.pose, look.eyes, look.mouth, look.extra).forEach { add(JsonPrimitive(it.name)) } }
        putJsonArray("rows") {
            for (row in rows) add(buildJsonObject {
                put("kind", row.kind.name); put("part", row.part); put("title", row.title); put("note", row.note); put("failed", row.failed)
            })
        }
        putJsonObject("counts") { for ((count, number) in counts) put(count.name, number) }
        putJsonArray("hidden") { hidden.forEach { add(JsonPrimitive(it)) } }
    }.toString()

    companion object {
        /** Throws for anything that is not a page: also used for pages that come out of a backup. */
        fun parse(text: String): JournalPage = Json.parseToJsonElement(text).jsonObject.let { page ->
            fun word(key: String, from: JsonObject = page) = from.getValue(key).jsonPrimitive.content.also { require(it.length <= 200 && it.none(Char::isISOControl)) }
            val look = page.getValue("look").jsonArray.map { it.jsonPrimitive.content }
            val rows = page.getValue("rows").jsonArray.map { it.jsonObject }
            require(rows.size <= JournalDay.MAX_ROWS)
            JournalPage(
                LocalDate.parse(word("day")), page.getValue("until").jsonPrimitive.long, JournalMood.valueOf(word("mood")), word("title"), word("end"),
                JournalLook(JournalPose.valueOf(look[0]), JournalEyes.valueOf(look[1]), JournalMouth.valueOf(look[2]), JournalExtra.valueOf(look[3])),
                rows.map { JournalRow(JournalKind.valueOf(word("kind", it)), word("part", it), word("title", it), word("note", it), it["failed"]?.jsonPrimitive?.booleanOrNull == true) },
                page.getValue("counts").jsonObject.entries.associate { (key, number) -> JournalCount.valueOf(key) to number.jsonPrimitive.int },
                page.getValue("hidden").jsonArray.map { it.jsonPrimitive.content }.toSet(),
            )
        }
    }
}

/** What the companion wrote, before anything was checked. Where one text could fail a check, it was asked for several. */
class JournalAnswer private constructor(
    val mood: JournalMood?, val titles: List<String>, val ends: List<String>, val events: Map<Int, Event>, val talks: List<Talk>, val look: Map<String, String>,
) {
    class Event(val titles: List<String>, val notes: List<String>, val done: Boolean?)
    class Talk(val quote: String, val notes: List<String>)

    companion object {
        fun parse(text: String): JournalAnswer? {
            val body = text.substringAfter('{', "").substringBeforeLast('}', "").ifEmpty { return null }
            val root = runCatching { Json.parseToJsonElement("{$body}").jsonObject }.getOrNull() ?: return null
            fun words(value: JsonElement?): List<String> = when (value) {
                is JsonPrimitive -> listOfNotNull(value.content.takeIf { value.isString && it.isNotBlank() })
                is JsonArray -> value.flatMap(::words)
                else -> emptyList()
            }
            fun rows(key: String) = (root[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            val answer = JournalAnswer(
                words(root["心情"]).firstOrNull()?.let { word -> JournalMood.entries.find { it.word == word.trim() } },
                words(root["标题"]), words(root["结尾"]),
                rows("事").mapNotNull { row ->
                    val id = (row["id"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
                    id to Event(words(row["题"]), words(row["话"]), (row["办成"] as? JsonPrimitive)?.booleanOrNull)
                }.toMap(),
                rows("聊到").mapNotNull { row -> words(row["原话"]).firstOrNull()?.let { Talk(it, words(row["话"])) } },
                (root["样子"] as? JsonObject).orEmpty().mapValues { words(it.value).firstOrNull().orEmpty().trim() },
            )
            return answer.takeIf { it.titles.isNotEmpty() || it.ends.isNotEmpty() || it.events.isNotEmpty() || it.talks.isNotEmpty() }
        }
    }
}

/**
 * Asks a companion for one page and keeps only what holds. The numbers, the outcome of each thing and the user's own words come
 * from the program; the companion adds a few short sentences and picks how it looks. A sentence that says something the day does
 * not show is left out rather than corrected.
 */
class JournalWriter(
    private val day: JournalDay,
    /** Earlier pages, the latest first. */
    private val past: List<JournalPage>,
    private val safe: (String) -> Boolean,
    /** Puts the program's own sentences into the language of the page. */
    private val own: (String) -> String = UiText::of,
) {
    private val sad = day.said.any { SAD_WORDS.containsMatchIn(it.text) }
    private val known = JournalText.numbers(day.events.joinToString("\n") { it.about } + "\n" + day.said.joinToString("\n") { it.text }) +
        setOf(day.day.year, day.day.monthValue, day.day.dayOfMonth, day.chats, day.all.size, 2)

    fun brief(): String = question(past.take(3)).toString()

    private fun question(before: List<JournalPage>): JsonObject = buildJsonObject {
        put("日期", "${day.day.monthValue}月${day.day.dayOfMonth}日 星期${"一二三四五六日"[day.day.dayOfWeek.value - 1]}")
        put("聊天句数", day.chats)
        putJsonArray("今天的事") {
            for (event in day.events) add(buildJsonObject {
                put("id", event.id); put("时段", day.part(event.at)); put("类", event.kind.did); put("经过", event.about)
                put("结果", when (event.state) {
                    JournalState.DONE -> "办完了"
                    JournalState.OPEN -> "看经过判断"
                    JournalState.FAILED -> "没办成"
                    JournalState.HELD -> "到付款那一步停下了，没有付款，由用户自己决定"
                })
            })
        }
        putJsonArray("用户说过") { for (line in day.said.takeLast(MAX_LINES)) add(JsonPrimitive("[${day.part(line.at)}] " + JournalText.line(line.text).take(MAX_LINE))) }
        if (before.isNotEmpty()) putJsonArray("前几天的页") {
            for (page in before) add(buildJsonObject { put("标题", page.title); put("样子", page.look.words.joinToString("+")) })
        }
    }

    /** [until]: the end of what the page tells about. */
    fun page(answer: JournalAnswer?, until: Long): JournalPage {
        val mood = (answer?.mood ?: JournalMood.PLAIN).let { if (sad && it != JournalMood.TIRED && it != JournalMood.STUCK) JournalMood.SAD else it }
        val used = mutableSetOf<String>()
        fun first(options: List<String>?, limit: Int, holds: (String) -> Boolean): String? = options.orEmpty().map(::tidy).firstOrNull {
            it.isNotEmpty() && JournalText.units(it) <= limit && it !in used && holds(it) && common(it, mood)
        }?.also { used += it }

        val done = mutableMapOf<Int, Boolean>()
        val rows = day.events.map { event ->
            val told = answer?.events?.get(event.id)
            // The companion may say that something did not work. That it did has to be seen in the run.
            val worked = event.state == JournalState.DONE && told?.done != false
            done[event.id] = worked
            // Nothing is said about the outcome when neither the run nor the companion knows it.
            val failed = event.state == JournalState.FAILED || told?.done == false && event.state != JournalState.HELD
            val honest: (String) -> Boolean = { (worked || !succeeded(it)) && (event.state != JournalState.HELD || !PAID.containsMatchIn(it)) }
            val title = event.title?.takeUnless { failed } ?: first(told?.titles, TITLE_OF_ROW, honest) ?: own(if (worked) event.kind.did else event.kind.tried)
            event.at to JournalRow(event.kind, day.part(event.at), title, first(told?.notes, NOTE, honest).orEmpty(), failed)
        }.toMutableList()

        val room = if (rows.isEmpty()) QUIET_ROWS else JournalDay.MAX_ROWS - rows.size
        for (talk in answer?.talks.orEmpty()) {
            if (rows.count { it.second.kind == JournalKind.TALK } >= room) break
            val quote = tidy(talk.quote)
            val line = day.said.lastOrNull { quote.length >= 2 && quote in tidy(it.text) } ?: continue
            if (JournalText.units(quote) > QUOTE || !clean(quote) || !used.add(quote)) continue
            val note = first(talk.notes, NOTE) { !claims(it) } ?: continue
            rows += line.at to JournalRow(JournalKind.TALK, day.part(line.at), "“$quote”", note)
        }

        val titles = past.take(30).map { it.title }.toSet()
        val title = first(answer?.titles, TITLE) { it !in titles && !claims(it) } ?: own(pick(PLAIN_TITLES.getValue(mood)))
        val end = first(answer?.ends, END) { !claims(it) } ?: own(pick(PLAIN_ENDS.getValue(mood)))
        val kinds = day.events.map { it.kind }.toSet()
        return JournalPage(day.day, until, mood, title, end, JournalLooks.choose(answer?.look.orEmpty(), mood, kinds, past.take(FRESH_POSES).map { it.look }),
            rows.sortedBy { it.first }.map { it.second }, counts(done))
    }

    private fun counts(done: Map<Int, Boolean>): Map<JournalCount, Int> {
        fun all(kind: JournalKind) = day.all.count { it.kind == kind && (done[it.id] ?: (it.state == JournalState.DONE)) }
        return linkedMapOf(
            JournalCount.CHATS to day.chats,
            JournalCount.DONE to day.all.count { done[it.id] ?: (it.state == JournalState.DONE) },
            JournalCount.MINI_APPS to all(JournalKind.MINI_APP),
            JournalCount.FILES to all(JournalKind.DOCUMENT),
            JournalCount.HELD to day.all.count { it.kind == JournalKind.PAYMENT },
        ).filterValues { it > 0 }
    }

    /** What every sentence has to pass, whatever it is about. */
    private fun common(text: String, mood: JournalMood) = clean(text) && JournalText.numbers(text).all { it in known } &&
        (mood != JournalMood.SAD || !CHEER.containsMatchIn(text))

    /** Pages are meant to be shown to others: nothing that leads to a person or a door. */
    private fun clean(text: String) = safe(text) && !OutgoingPrivacy.inText(text) && !PLACE.containsMatchIn(text) && !LONG_NUMBER.containsMatchIn(text) && !MARKUP.containsMatchIn(text)

    private fun pick(options: List<String>) = options[(day.day.toEpochDay() % options.size).toInt()]

    companion object {
        const val TITLE = 10
        const val TITLE_OF_ROW = 12
        const val NOTE = 26
        const val END = 30
        private const val QUOTE = 13
        private const val QUIET_ROWS = 2
        private const val FRESH_POSES = 3
        private const val MAX_LINES = 40
        private const val MAX_LINE = 120

        fun instructions(name: String, persona: String, language: String) = """你是「$name」，住在用户手机里的伙伴。$persona

你要写今天的手账，一页纸，会画成图片给用户看。
规矩：
1. 只写“今天的事”和“用户说过”里有的内容，不添没发生过的事。数字照抄，不要自己算。
2. “没办成”就老实写没办成。“看经过判断”的事，你按经过判断，写进“办成”。经过里说没看到、没做到的，不要写成看过、做过。
3. 不写住址、门牌、电话、账号、姓名这类私人信息。
4. 用户难过的日子不开玩笑、不讲大道理、不说“加油”。
5. “标题”“结尾”和“聊到”里的话，只说心情和陪伴。不要说你记下了、放好了、查过了什么，也不要答应明天提醒什么：你并没有做。
6. 用你自己的语气，像写给用户看的，不要写成工作报告。每页都要和“前几天的页”不一样。
7. 用${language}写。
再从菜单里给自己选一个今天的样子，只能选菜单里有的词，要和今天的心情相符，动作别和前几天一样。
菜单：
${JournalLooks.menu}
只输出一个 JSON，不要别的字。标题和结尾各写三个不同的，话各写两个，程序会挑一个：
{"心情":"${JournalMood.entries.joinToString("|") { it.word }}","标题":["最多${TITLE}个字"],"事":[{"id":事情的id,"题":["这件事叫什么，最多${TITLE_OF_ROW}个字"],"话":["你的感想，最多${NOTE}个字"],"办成":true}],"聊到":[{"原话":"从“用户说过”里照抄一小段，最多${QUOTE}个字","话":["你想回的一句，最多${NOTE}个字"]}],"结尾":["最多${END}个字"],"样子":{"动作":"","眼睛":"","嘴":"","点缀":""}}
“今天的事”每件都要写。“聊到”挑一两句最像今天的，没有就空着。"""

        internal fun tidy(text: String) = JournalText.line(text).trim('"', '“', '”', '「', '」', ' ')

        /** Says that the companion did or will do something. On a page only the program says that. */
        fun claims(text: String): Boolean = CLAIM_ENGLISH.containsMatchIn(text) || CLAIM_JAPANESE.containsMatchIn(text) || CLAUSES.split(text).any { raw ->
            val clause = FOR_YOU.replace(raw, "◇")
            if (PROMISE.containsMatchIn(clause) || KEPT.containsMatchIn(clause)) return@any true
            val deed = DEED.find(clause)
            val before = deed?.let { clause.take(it.range.first) }.orEmpty()
            val me = maxOf(before.lastIndexOf('我'), before.lastIndexOf('◇'))
            if (deed != null && me >= 0 && !before.drop(me + 1).contains('你')) return@any true
            val bare = FINISHED.find(clause) ?: return@any false
            "你" !in YOURS.replace(clause.take(bare.range.first), "")
        }

        private val CLAUSES = Regex("[，,。！!？?；;、~～…\\s—]+")
        private val FOR_YOU = Regex("(?:帮|给|替|为|陪|跟|和|同|对)你们?")
        private val YOURS = Regex("你们?的")
        private const val WORK = "整理|归档|备份|核对|检查|安排|准备|收拾|打扫|记|存|收|放|对|查|找|修|改|做|写|弄|办|订|约|定|买|寄|发|回|设|盯|守|留"
        /** Needs "我" or "帮你" before it. "写到这里" is about the page itself. */
        private val DEED = Regex("(?:$WORK)(?:着|好|完|妥|上|下|在|到(?!这)|过|成|了)")
        /** Said without a subject it is still the companion who speaks. */
        private val FINISHED = Regex("(?:$WORK)(?:好|完|妥)(?:了|啦|咯|$)|搞定|办妥")
        private val PROMISE = Regex("提醒你|叫你起|喊你|催你|叫醒你|(?:明天|明早|到时候|下次|回头)我?(?:来)?(?:提醒|叫|喊|催)")
        private val KEPT = Regex("都还在|还在我这|都在我这")
        private val CLAIM_ENGLISH = Regex("(?i)\\bI(?:.ve| have|.ll| will)? (?:saved|noted|put|set|organi[sz]ed|remind|reminded|checked|fixed|wrote|sent|booked|bought|kept)\\b")
        private val CLAIM_JAPANESE = Regex("ておい|ておき|リマインド|片付けた|片付けました")

        /** "没办好" and "没查到" are fine for a thing that did not work, "查到了" and "比过了" are not. */
        internal fun succeeded(text: String) = CLAUSES.split(text).any { clause -> SUCCESS.findAll(clause).any { !NOT.containsMatchIn(clause.take(it.range.first)) } }
        private val NOT = Regex("[没不未]|别想")
        private val SUCCESS = Regex("搞定|办好|办妥|成功(?!率)|完成了|弄好|修好|(?:[比看查找问挑选做写改弄办定订设算记理存])(?:好|完|妥|过|到|成|出来)(?:了|啦|咯)|" +
            "(?i:\\b(?:done|worked|found|finished|succeeded|solved)\\b)|できた|できました|見つかりました")
        private val PAID = Regex("付好|付完|付了|付过|买好|买到|买下|下单了|下好单|入手")
        private val SAD_WORDS = Regex("难过|伤心|想哭|(?<!笑)哭了|大哭|难受|失恋|分手|去世|崩溃|撑不住|委屈|绝望|心碎|被拒|落榜|挂科|孤单|抑郁|好丧|" +
            "(?i:\\bsad\\b|heartbroken|depressed|crying)|悲しい|つらい|辛い|泣い")
        private val CHEER = Regex("哈哈|嘻嘻|耶|太棒|开心|加油|别难过|不要难过|会好的|会过去|坚强|想开|干杯|好耶|万岁|(?i:cheer up|yay)|頑張|元気出")
        private val PLACE = Regex("[0-9一二三四五六七八九十]+\\s*(?:栋|幢|单元|室|号楼|弄|号门)|(?:路|街|道|巷)\\s*[0-9]+\\s*号")
        private val LONG_NUMBER = Regex("\\p{Nd}{5,}")
        private val MARKUP = Regex("[{}<>\\[\\]|`#*_\\\\]|https?:")

        internal val PLAIN_TITLES = mapOf(
            JournalMood.GOOD to listOf("今天真开心", "好日子一页", "笑着过完一天"),
            JournalMood.PLAIN to listOf("平平常常的一天", "今天也在一起", "普通的好日子"),
            JournalMood.TIRED to listOf("今天辛苦啦", "忙完的一天"),
            JournalMood.SAD to listOf("今天有点沉", "慢一点的一天"),
            JournalMood.STUCK to listOf("今天不太顺", "磕磕绊绊的一天"),
        )
        internal val PLAIN_ENDS = mapOf(
            JournalMood.GOOD to listOf("能一起过今天，真好。", "希望明天也这样。"),
            JournalMood.PLAIN to listOf("平平常常，也挺好。", "明天也在这里。"),
            JournalMood.TIRED to listOf("今天辛苦了，早点歇着。", "累了就先靠一会儿。"),
            JournalMood.SAD to listOf("不用急着好起来，我在。", "今天就先这样，也可以。"),
            JournalMood.STUCK to listOf("不顺的事，先放一放。", "明天再慢慢来。"),
        )
    }
}
