package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The record of what was already done must survive being folded again and again. */
class RollingSummaryTest {
    private val budget = ContextBudget(contextWindowTokens = 16_000, reserveOutputTokens = 4_096, keepRecentToolResults = 12)

    /** Feeds the projection back the way AgentLoop does and returns the last one. */
    private fun fold(
        steps: Int,
        prior: List<AgentMessage> = emptyList(),
        eligible: (String) -> Boolean = ChatSearchText::safeQuote,
        result: (Int) -> String = { "第${it}家店：台灯评价，亮度可调。".repeat(100) },
    ): List<AgentMessage> {
        var history = listOf(AgentMessage.System("rules")) + prior + AgentMessage.User("挑一个台灯", task = true)
        var folds = 0
        for (step in 1..steps) {
            history = history + AgentMessage.Assistant("看第${step}家店", listOf(ToolCall("c$step", "shop_read"))) +
                AgentMessage.Tool("c$step", "shop_read", result(step))
            val (next, report) = ContextCompactor.compactForRequest(history, budget, eligible)
            if (report.stage == "turn_summary") folds += 1
            history = next
        }
        assertTrue("the sample must fold several times, got $folds", folds >= 4)
        return history
    }

    private fun List<AgentMessage>.summary() =
        filterIsInstance<AgentMessage.User>().single { it.text.startsWith("[Compacted Context Summary") }.text

    private fun List<AgentMessage>.shows(step: Int) = summary().contains("看第${step}家店") ||
        any { it is AgentMessage.Assistant && it.text == "看第${step}家店" }

    @Test fun `every step stays on record after many folds and no summary sits inside another`() {
        val history = fold(40)
        assertEquals(emptyList<Int>(), (1..40).filterNot { history.shows(it) })
        assertEquals(1, history.summary().split("Compacted Context Summary").size - 1)
        assertTrue(history.summary().length <= 2_900)
    }

    @Test fun `one hidden result does not hide the steps after it`() {
        val history = fold(40, result = { if (it == 2) "登录口令是 abc" else "第${it}家店：台灯评价，亮度可调。".repeat(100) })
        assertFalse(history.summary().contains("abc"))
        assertEquals(emptyList<Int>(), (1..40).filterNot { history.shows(it) })
    }

    @Test fun `the summary of the earlier chat is carried along with its files and quotes`() {
        val earlier = "[历史对话压缩摘要（已归档 9 条）]\n- 用户在装修书房，桌面是胡桃木\n- 已量好桌宽 120 厘米" +
            "\n【用户原话】\n› 只买能送货上门的。\n\n[归档对话的工作区交付文件: 书房计划.docx]"
        val summary = fold(40, listOf(AgentMessage.User(earlier), AgentMessage.Assistant("已了解。", closesCompactedHistory = true))).summary()
        for (fact in listOf("胡桃木", "120 厘米", "› 只买能送货上门的。", "书房计划.docx")) assertTrue(fact, summary.contains(fact))
        assertFalse(summary.contains("历史对话压缩摘要"))
    }

    @Test fun `a line that may no longer be shown leaves the summary at the next fold`() {
        var hidden = "没有这句"
        val history = fold(40, eligible = { ChatSearchText.safeQuote(it) && hidden !in it }, result = {
            if (it == 30) hidden = "第1家店"
            "台灯评价，亮度可调。".repeat(150)
        })
        assertFalse(history.summary().contains("看第1家店"))
        assertTrue(history.summary().contains("看第2家店"))
    }

    @Test fun `old results are shed first and the newest lines keep their detail`() {
        var summary: String? = null
        for (roll in 1..12) {
            val turns = (1..5).flatMap {
                val step = (roll - 1) * 5 + it
                listOf("assistant" to "做第${step}步", "tool(web_read)" to "结果$step " + "细节".repeat(200))
            }
            summary = ContextCompactor.summarizeConversationTurns(turns, summary, 2_800)
            assertTrue(summary.length <= 2_800)
        }
        val lines = summary!!.lines()
        assertEquals(emptyList<Int>(), (1..60).filterNot { step -> lines.any { it == "- [助手] 做第${step}步" } })
        assertTrue(lines.last().length > 180)
        assertTrue(lines.none { it.startsWith("- [tool(web_read)] 结果1 ") })
    }

    @Test fun `a chat summary keeps more than its first twelve lines`() {
        val first = ContextCompactor.summarizeConversationTurns((1..20).map { "user" to "聊到第${it}件事" })
        val second = ContextCompactor.summarizeConversationTurns(listOf("assistant" to "好的"), first)
        assertEquals(emptyList<Int>(), (1..20).filterNot { second.contains("聊到第${it}件事") })
    }

    @Test fun `long user quotes do not push out the newest lines`() {
        val turns = (1..8).map { "user" to "必须做到第${it}条" + "，要仔细".repeat(30) + "。" } +
            (1..30).map { "assistant" to "做第${it}步" + "，说明".repeat(30) }
        val summary = ContextCompactor.summarizeConversationTurns(turns, maxSummaryChars = 2_000)
        assertTrue(summary.length <= 2_000)
        assertTrue(summary.contains("做第30步"))
        assertTrue(summary.contains("› 必须做到第8条"))
    }
}
