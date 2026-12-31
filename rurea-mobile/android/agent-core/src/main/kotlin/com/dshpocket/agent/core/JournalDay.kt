package com.dshpocket.agent.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** What a thing on the page was. [did] and [tried] stand in when the model finds no fitting title. */
enum class JournalKind(val did: String, val tried: String) {
    PAYMENT("停在了付款那一步", "停在了付款那一步"),
    MINI_APP("做了个小工具", "想做个小工具"),
    DOCUMENT("写了份文件", "想写份文件"),
    REMINDER("定了提醒", "想定个提醒"),
    WEATHER("看了天气", "想看看天气"),
    SHOPPING("比了比价格", "想比比价格"),
    PHOTO("理了照片", "想理理照片"),
    WEB("查了资料", "想查点资料"),
    PHONE("在手机上办了件事", "想在手机上办件事"),
    CODE("动手算了算", "想动手算一算"),
    TALK("聊了会儿天", "聊了会儿天"),
}

/** DONE and FAILED are known from the run. OPEN ended normally, but nothing shows that it worked, and something sounds as if it did not. */
enum class JournalState { DONE, OPEN, FAILED, HELD }

/** One finished run as the journal sees it. */
class JournalRun(
    val at: Long, val goal: String, val answer: String, val phase: RunPhase,
    val tools: List<Tool>, val miniApps: List<String> = emptyList(), val files: List<String> = emptyList(),
) {
    class Tool(val name: String, val ok: Boolean, val detail: String = "")
}

class JournalLine(val at: Long, val text: String)

data class JournalEvent(val id: Int, val at: Long, val kind: JournalKind, val state: JournalState, val about: String, val title: String?)

/** Everything a page may tell. All numbers on it are counted here. */
class JournalDay(val day: LocalDate, val zone: ZoneId, val said: List<JournalLine>, val chats: Int, val all: List<JournalEvent>) {
    /** The page has room for four; what is most worth telling comes first, and then they stand in the order of the day. */
    val events = all.sortedWith(compareBy<JournalEvent> { weight(it.kind) }.thenByDescending { it.at }).take(MAX_ROWS).sortedBy { it.at }

    val empty get() = said.isEmpty() && all.isEmpty()

    /** "上午" on the day itself; the end of the evening before belongs to this page too. */
    fun part(at: Long): String {
        val then = Instant.ofEpochMilli(at).atZone(zone)
        val date = then.toLocalDate()
        return when {
            date.isAfter(day) -> "深夜"
            date.isBefore(day) -> if (then.hour >= 18) "昨晚" else "昨天"
            else -> BuddyGreeting.partOfDay(then.hour)
        }
    }

    companion object {
        const val MAX_ROWS = 4

        fun of(day: LocalDate, zone: ZoneId, said: List<JournalLine>, chats: Int, runs: List<JournalRun>): JournalDay {
            val events = runs.sortedBy { it.at }.mapNotNull { run -> kindOf(run)?.let { it to run } }.mapIndexed { i, (kind, run) ->
                JournalEvent(i + 1, run.at, kind, stateOf(kind, run), aboutOf(run), titleOf(kind, run))
            }
            return JournalDay(day, zone, said.sortedBy { it.at }, chats, events)
        }

        /** Null for a run that was only talk. */
        internal fun kindOf(run: JournalRun): JournalKind? {
            if (run.tools.any { !it.ok && it.detail.startsWith("PAYMENT_HARD_DENIED") }) return JournalKind.PAYMENT
            val names = run.tools.map { it.name }
            fun used(vararg starts: String) = names.any { name -> starts.any(name::startsWith) }
            return when {
                run.miniApps.isNotEmpty() || used("miniapp_create", "miniapp_patch", "miniapp_update") -> JournalKind.MINI_APP
                used("doc_create", "doc_edit") -> JournalKind.DOCUMENT
                used(*REMINDERS) -> JournalKind.REMINDER
                !used(*DEEDS) -> null
                WEATHER.containsMatchIn(run.goal) -> JournalKind.WEATHER
                SHOPPING.containsMatchIn(run.goal) -> JournalKind.SHOPPING
                used("phone_gallery", "video_inspect", "workspace_export_media", "media_latest") -> JournalKind.PHOTO
                used("web_", "browser_", "research_collect", "mcp__") -> JournalKind.WEB
                used("phone_", "app_shortcut", "assistant_") -> JournalKind.PHONE
                else -> JournalKind.CODE
            }
        }

        private fun stateOf(kind: JournalKind, run: JournalRun) = when {
            kind == JournalKind.PAYMENT -> JournalState.HELD
            run.phase != RunPhase.COMPLETED -> JournalState.FAILED
            // A mini app, a file or an alarm that is there counts more than any words.
            run.miniApps.isNotEmpty() || run.files.isNotEmpty() || run.tools.any { it.ok && REMINDERS.any(it.name::startsWith) } -> JournalState.DONE
            TROUBLE.containsMatchIn(run.answer) || run.tools.none { it.ok } -> JournalState.OPEN
            else -> JournalState.DONE
        }

        private fun titleOf(kind: JournalKind, run: JournalRun): String? = when (kind) {
            JournalKind.PAYMENT -> kind.did
            JournalKind.MINI_APP -> run.miniApps.firstOrNull()?.takeIf { it.isNotBlank() && JournalText.units(it) <= 8 && run.phase == RunPhase.COMPLETED }?.let {
                (if (run.tools.any { tool -> tool.name == "miniapp_create" && tool.ok }) "做了" else "改好") + "「" + it + "」"
            }
            else -> null
        }

        private fun aboutOf(run: JournalRun) = buildString {
            append("用户要的：").append(JournalText.line(run.goal).take(90))
            if (run.miniApps.isNotEmpty()) append("；小工具：").append(run.miniApps.joinToString("、").take(40))
            if (run.files.isNotEmpty()) append("；文件：").append(run.files.joinToString("、").take(60))
            append("；你当时的回答：").append(JournalText.line(run.answer).ifBlank { "没有答完" }.take(180))
        }

        private fun weight(kind: JournalKind) = when (kind) {
            JournalKind.PAYMENT -> 0
            JournalKind.MINI_APP, JournalKind.DOCUMENT -> 1
            JournalKind.CODE, JournalKind.PHONE -> 3
            else -> 2
        }

        /** Looking something up in memory or getting a tool ready is not a thing that was done. */
        private val DEEDS = arrayOf("web_", "browser_", "research_collect", "mcp__", "phone_", "app_shortcut", "assistant_", "video_inspect",
            "workspace_write", "workspace_append", "workspace_export", "media_latest", "sandbox_exec", "do_each", "doc_")
        private val REMINDERS = arrayOf("phone_remind", "phone_alarm_set", "phone_calendar_create", "schedule_task")
        private val WEATHER = Regex("天气|气温|几度|下雨|下雪|降温|冷不冷|热不热|(?i:weather|forecast)|天気")
        private val SHOPPING = Regex("比价|价格|多少钱|便宜|优惠|打折|[哪几两三四五]家|(?i:price|cheap)|値段|価格")
        private val TROUBLE = Regex("没能|未能|没办法|无法|失败|没有成功|没成功|没找到|找不到|没查到|查不到|没看到|看不到|打不开|做不到|不能完成|没完成|被拦|" +
            "(?i:could ?n.t|failed|unable|not able|can.t)|できません|失敗|見つかりません")
    }
}

/** Short texts on a page: how long they look and what they contain. */
object JournalText {
    /** A Chinese character counts one, a letter half: about how wide it is on paper. */
    fun units(text: String): Int = (text.sumOf { if (it.code < 0x2E80) 1L else 2L }.toInt() + 1) / 2

    fun line(text: String) = text.replace(SPACE, " ").trim()

    /** The numbers in [text]: digits, and small Chinese ones that count something. */
    fun numbers(text: String): Set<Int> {
        val found = DIGITS.findAll(text).mapNotNullTo(mutableSetOf()) { match -> match.value.map { it.digitToInt() }.joinToString("").toIntOrNull() }
        COUNTED.findAll(text).mapNotNullTo(found) { small(it.groupValues[1]) }
        return found
    }

    private fun small(word: String): Int? {
        fun digit(char: Char) = when (char) { '两' -> 2; '〇', '零' -> 0; else -> "一二三四五六七八九".indexOf(char) + 1 }
        val tens = word.indexOf('十')
        if (tens < 0) return word.singleOrNull()?.let(::digit)
        if (tens > 1 || word.length > tens + 2) return null
        return (if (tens == 1) digit(word[0]) else 1) * 10 + (word.getOrNull(tens + 1)?.let(::digit) ?: 0)
    }

    private val SPACE = Regex("\\s+")
    private val DIGITS = Regex("\\p{Nd}+")
    /** "一下" and "一起" count nothing, so a lone 一 is left out. */
    private val COUNTED = Regex("([二两三四五六七八九十][一二两三四五六七八九十]*)(?:[次遍个件家份块元度句张本篇行页条岁年月天点号]|分钟|小时|星期)")
}
