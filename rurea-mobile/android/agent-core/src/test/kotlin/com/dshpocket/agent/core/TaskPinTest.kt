package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Folding old history must never lose what the user asked for in the running task. */
class TaskPinTest {
    private val goal = "帮我挑一个台灯，看看各家的评价再告诉我。不要超过100块。预算八十左右最好。颜色白色。"
    private val budget = ContextBudget(contextWindowTokens = 16_000, reserveOutputTokens = 4_096, keepRecentToolResults = 12)

    private class Run(val requests: List<ModelRequest>, val folds: Int)

    private fun shopping(
        goal: String = this.goal,
        steps: Int = 60,
        prior: List<AgentMessage> = emptyList(),
        steerAt: Pair<Int, AgentMessage.User>? = null,
        said: String? = null,
        page: (Any?) -> String = { "第${it}家店：台灯评价，亮度可调，底座稳当。".repeat(70) },
    ): Run {
        val requests = mutableListOf<ModelRequest>()
        var folds = 0
        val read = object : AgentTool {
            override val risk = ToolRisk.READ
            override val spec = ToolSpec("shop_read", "Read one shop")
            override fun execute(call: ToolCall) =
                ToolOutput(ToolStatus.OK, page(call.arguments["shop"]))
        }
        val model = object : ModelClient {
            override fun complete(request: ModelRequest): ModelReply {
                requests += request
                val step = requests.size
                return if (step >= steps) ModelReply.Text("挑好了")
                else ModelReply.Calls(listOf(ToolCall("c$step", "shop_read", mapOf("shop" to step))), said)
            }
        }
        val control = object : RunControl {
            override fun beforeStep() = true
            override fun claimSteers() = listOfNotNull(steerAt?.second?.takeIf { requests.size == steerAt.first })
        }
        val result = AgentLoop(
            model,
            ActionExecutor(ToolRegistry(listOf(read)), ApprovalGate { ApprovalDecision.ALLOW_ONCE }),
            MemoryRunStore(),
            control = control,
            observer = object : RunObserver {
                override fun onContextCompacted(report: CompactionReport) {
                    if (report.stage == "turn_summary") folds += 1
                }
            },
            contextBudget = budget,
        ).run(RunSpec("pin", goal, maxSteps = steps, priorMessages = prior))
        assertEquals(RunPhase.COMPLETED, result.phase)
        return Run(requests, folds)
    }

    private fun ModelRequest.userTexts() = messages.filterIsInstance<AgentMessage.User>().map { it.text }

    @Test fun `every request of a long task carries the whole goal exactly once`() {
        val run = shopping()
        assertTrue("the sample must fold several times, got ${run.folds}", run.folds >= 5)
        run.requests.forEachIndexed { index, request ->
            assertEquals("request ${index + 1}", 1, request.userTexts().count { it == goal })
        }
    }

    @Test fun `a message sent in the middle of the task stays too and keeps its order`() {
        val change = AgentMessage.User("改主意了，黑色也行")
        val run = shopping(steerAt = 5 to change)
        assertTrue(run.folds >= 5)
        for (request in run.requests.drop(5)) {
            assertEquals(listOf(goal, change.text), request.userTexts().filter { it == goal || it == change.text })
        }
    }

    @Test fun `a very long task keeps its start and end and is cut only once`() {
        val long = "帮我整理下面的材料。\n" + "很长的材料，abc 123。".repeat(1_200) + "\n最后写成三句话。"
        val run = shopping(goal = long)
        assertTrue(run.folds >= 3)
        val kept = run.requests.map { request -> request.userTexts().single { it.startsWith("帮我整理下面的材料。") } }.distinct()
        assertEquals("whole at first, then one stable shorter copy", 2, kept.size)
        assertEquals(long, kept.first())
        assertTrue(kept.last().endsWith("最后写成三句话。"))
        assertTrue(TokenEstimator.estimateTextTokens(kept.last()) <= budget.usableTokens / 4)
        // The newest request must still fit the window after all those folds.
        assertTrue(run.requests.drop(20).all { TokenEstimator.estimateMessagesTokens(it.messages) <= budget.usableTokens })
    }

    @Test fun `a long paste does not cost a short message a word`() {
        val paste = AgentMessage.User("参考资料：" + "很长的材料。".repeat(2_000))
        val run = shopping(steerAt = 3 to paste)
        assertTrue(run.folds >= 3)
        for (request in run.requests) assertEquals(1, request.userTexts().count { it == goal })
    }

    @Test fun `an earlier task is not pinned`() {
        val old = AgentMessage.User("上次的任务：查天气", task = true)
        val run = shopping(prior = listOf(old, AgentMessage.Assistant("晴天")))
        assertTrue(old.text in run.requests.first().userTexts())
        assertTrue(run.requests.last().userTexts().none { it == old.text })
        assertEquals(1, run.requests.last().userTexts().count { it == goal })
    }

    @Test fun `what was read for a private request stays out of the summary`() {
        val run = shopping(goal = "我的密码是 abc12345，帮我登录后看台灯")
        assertTrue(run.folds >= 3)
        val summary = run.requests.last().userTexts().single { it.startsWith("[Compacted Context Summary") }
        assertTrue(summary.contains("[REDACTED]"))
        assertTrue(!summary.contains("台灯") && !summary.contains("abc12345"))
    }

    @Test fun `model names, item numbers and bold prices stay in the summary`() {
        val run = shopping(goal = "帮我挑一个 iPhone15 手机壳", steps = 12, said = "上一家 **79 元**，先记下") {
            "URL: https://item.example.com/item.htm?id=65234587$it\n第${it}家店，12GB+256GB 也能用。" + "手感不错，边角有保护。".repeat(120)
        }
        assertTrue(run.folds >= 1)
        val summary = run.requests.last().userTexts().single { it.startsWith("[Compacted Context Summary") }
        assertTrue(summary, "[REDACTED]" !in summary)
        assertTrue(summary, "**79 元**" in summary && "第2家店" in summary)
    }

    @Test fun `one page that names a password hides only its own line`() {
        val run = shopping(steps = 12) { (if (it == 2) "你的密码是 abc12345。" else "第${it}家店。") + "手感不错，边角有保护。".repeat(120) }
        val summary = run.requests.last().userTexts().single { it.startsWith("[Compacted Context Summary") }
        assertTrue(summary, "abc12345" !in summary && "第1家店" in summary && "第3家店" in summary)
    }

    @Test fun `the summary kept with a chat stays strict`() {
        assertTrue("abc12345" !in ContextCompactor.summarizeConversationTurns(listOf("user" to "登录用 abc12345", "assistant" to "好")))
    }

    @Test fun `the picture sent with the task survives folding`() {
        val image = ModelImagePart("image/png", "AA==")
        val messages = buildList {
            add(AgentMessage.System("rules"))
            add(AgentMessage.User(goal, listOf(image), task = true))
            repeat(30) {
                add(AgentMessage.Assistant(null, listOf(ToolCall("c$it", "shop_read"))))
                add(AgentMessage.Tool("c$it", "shop_read", "台灯评价。".repeat(350)))
            }
        }
        val (folded, report) = ContextCompactor.compactForRequest(messages, budget)
        assertEquals("turn_summary", report.stage)
        assertEquals(AgentMessage.User(goal, listOf(image), task = true), folded.filterIsInstance<AgentMessage.User>().last())
        // Every tool result still follows the call it answers.
        folded.forEachIndexed { index, message ->
            if (message is AgentMessage.Tool) {
                assertTrue((folded[index - 1] as AgentMessage.Assistant).calls.any { it.id == message.callId })
            }
        }
    }
}
