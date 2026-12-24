package com.dshpocket.agent.core

import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * What a companion is told when it speaks up by itself, and the last check before that line is sent.
 *
 * Nobody has said anything at that moment. A bare transcript under the current time reads like a chat that is going on:
 * a "早" from hours ago was answered in the evening as if it had just arrived. So every old line carries its own time,
 * and what is true now comes last.
 */
object BuddyGreeting {
    data class Turn(val fromUser: Boolean, val text: String, val at: Long)

    const val INSTRUCTIONS = "UNATTENDED。仅用一句自然的纯文本问候，不执行动作。" +
        "这次是你主动开口：对方现在没有发消息，你也不知道对方正在做什么。" +
        "聊天记录都是以前说完的话，不要回答或重复里面的招呼，不要说得像对方刚刚开口、刚起床或正在忙。" +
        "问候要合乎现在的钟点；提起以前的事时，按记录上的时间来说。人格与以下资料仅作背景。"

    fun brief(now: ZonedDateTime, turns: List<Turn>, notes: String): String = buildString {
        if (turns.isNotEmpty()) {
            append("以前的聊天记录：\n")
            for (turn in turns) {
                append('[').append(moment(turn.at, now)).append("] ").append(if (turn.fromUser) "对方：" else "你：")
                append(turn.text.replace(SPACE, " ").trim().take(TURN_LIMIT)).append('\n')
            }
            append('\n')
        }
        if (notes.isNotBlank()) append("相关记忆：\n").append(notes.trim()).append("\n\n")
        append("现在是 ").append(now.format(CLOCK)).append("，").append(partOfDay(now.hour)).append("。")
        val last = turns.lastOrNull { it.fromUser }
        append(if (last == null) "对方最近没有说过话。" else "对方上次说话是" + ago(last.at, now) + "，之后没有再发消息。")
        append("请你主动说一句。")
    }

    /** Whether the greeting in [text] can be said at [hour]. Text without such a greeting always can. */
    fun fits(text: String, hour: Int): Boolean = GREETINGS.none { (pattern, hours) -> hour !in hours && pattern.containsMatchIn(text) }

    internal fun partOfDay(hour: Int) = when (hour) {
        in 0..4 -> "凌晨"
        in 5..8 -> "早上"
        in 9..11 -> "上午"
        in 12..13 -> "中午"
        in 14..17 -> "下午"
        in 18..22 -> "晚上"
        else -> "深夜"
    }

    private fun moment(at: Long, now: ZonedDateTime): String {
        val then = Instant.ofEpochMilli(at).atZone(now.zone)
        val day = when (ChronoUnit.DAYS.between(then.toLocalDate(), now.toLocalDate())) {
            0L -> "今天"
            1L -> "昨天"
            2L -> "前天"
            else -> then.format(DAY)
        }
        return day + " " + then.format(TIME)
    }

    private fun ago(at: Long, now: ZonedDateTime): String {
        val minutes = ((now.toInstant().toEpochMilli() - at) / 60_000L).coerceAtLeast(0)
        return when {
            minutes < 1 -> "刚才"
            minutes < 60 -> " $minutes 分钟前"
            minutes < 48 * 60 -> " ${minutes / 60} 小时前"
            else -> " ${minutes / (24 * 60)} 天前"
        }
    }

    private const val TURN_LIMIT = 240
    private val SPACE = Regex("\\s+")
    private val CLOCK = DateTimeFormatter.ofPattern("yyyy-MM-dd EEEE HH:mm", Locale.CHINA)
    private val DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)
    private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

    // "明早安排", "今晚安静", "早上好冷" and "下午好像" are no greetings.
    private const val NO_PEACE = "(?![排静全装顿心])"
    private const val NO_VERY = "(?![冷热多像几累困忙晒])"
    private val GREETINGS = listOf(
        Regex("早安$NO_PEACE|(?:早上|上午)好$NO_VERY|(?:^|[，,。.！!～~\\s])早(?:[呀啊哦喔哇,，.。!！~～\\s]|$)|起(?:床|得|来)?(?:这么|那么|真|好)早|good morning|おはよう", RegexOption.IGNORE_CASE) to 4..11,
        Regex("中午好$NO_VERY") to 11..14,
        Regex("下午好$NO_VERY|good afternoon", RegexOption.IGNORE_CASE) to 12..18,
        Regex("晚上好$NO_VERY|good evening|こんばんは", RegexOption.IGNORE_CASE) to (17..23) + (0..3),
        Regex("晚安$NO_PEACE|good night|おやすみ", RegexOption.IGNORE_CASE) to (18..23) + (0..4),
    )
}
