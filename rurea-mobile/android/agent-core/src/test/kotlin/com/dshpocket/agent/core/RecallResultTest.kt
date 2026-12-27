package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What was cleared or folded to save room can be looked at again, exactly as it was. */
class RecallResultTest {
    private val budget = ContextBudget(contextWindowTokens = 16_000, reserveOutputTokens = 4_096, keepRecentToolResults = 12)

    private fun page(shop: Any?) = "第${shop}家店：" + "台灯评价，亮度可调，底座稳当。".repeat(110) + "页尾：第${shop}家送灯泡"

    private fun reads(count: Int): List<(ModelRequest) -> ToolCall> =
        (1..count).map { shop -> { _: ModelRequest -> ToolCall("c$shop", "shop_read", mapOf("shop" to shop)) } }

    private fun recall(id: String, arguments: Map<String, Any?>): (ModelRequest) -> ToolCall = { ToolCall(id, "recall_result", arguments) }

    private fun run(
        script: List<(ModelRequest) -> ToolCall>,
        goal: String = "帮我挑一个台灯，看看各家的评价再告诉我",
        withRecall: Boolean = true,
        budget: ContextBudget = this.budget,
        read: (ToolCall) -> ToolOutput = { ToolOutput(ToolStatus.OK, page(it.arguments["shop"])) },
    ): List<ModelRequest> {
        val requests = mutableListOf<ModelRequest>()
        val shop = object : AgentTool {
            override val risk = ToolRisk.READ
            override val spec = ToolSpec("shop_read", "Read one shop")
            override fun execute(call: ToolCall) = read(call)
        }
        val model = object : ModelClient {
            override fun complete(request: ModelRequest): ModelReply {
                requests += request
                val next = script.getOrNull(requests.size - 1) ?: return ModelReply.Text("挑好了")
                return ModelReply.Calls(listOf(next(request)))
            }
        }
        val result = AgentLoop(
            model,
            ActionExecutor(ToolRegistry(listOfNotNull(shop, if (withRecall) RecallResultTool() else null)), ApprovalGate { ApprovalDecision.ALLOW_ONCE }),
            MemoryRunStore(),
            contextBudget = budget,
        ).run(RunSpec("recall", goal, maxSteps = script.size + 1))
        assertEquals(RunPhase.COMPLETED, result.phase)
        return requests
    }

    private fun ModelRequest.lastTool() = messages.filterIsInstance<AgentMessage.Tool>().last()
    private fun ModelRequest.text() = messages.joinToString("\n") {
        when (it) {
            is AgentMessage.User -> it.text
            is AgentMessage.Tool -> it.content
            else -> ""
        }
    }

    @Test fun `a result folded into the summary comes back whole by the number written there`() {
        var number = 0
        val requests = run(reads(14) + { request ->
            assertFalse("the page must be gone before it is recalled", request.text().contains("页尾：第3家送灯泡"))
            val line = request.text().lines().single { it.startsWith("- [tool(") && "第3家店" in it }
            number = Regex("#(\\d+)").find(line)!!.groupValues[1].toInt()
            ToolCall("again", "recall_result", mapOf("number" to number))
        })
        assertEquals(3, number)
        val back = requests.last().lastTool()
        assertTrue(back.content.contains(page(3)))
        assertTrue("it must say that this is old", back.content.contains("may have changed"))
    }

    @Test fun `a cleared result says which number brings it back`() {
        val roomy = budget.copy(contextWindowTokens = 200_000, keepRecentToolResults = 4)
        val requests = run(reads(14), budget = roomy)
        val cleared = requests.last().messages.filterIsInstance<AgentMessage.Tool>().first()
        assertTrue(cleared.content, cleared.content.contains("omitted to fit the context window"))
        assertTrue(cleared.content, cleared.content.contains("recall_result(number=1)"))
    }

    @Test fun `an old screenshot comes back with the same picture`() {
        val roomy = budget.copy(contextWindowTokens = 200_000, keepRecentToolResults = 4)
        val requests = run(reads(14) + recall("again", mapOf("number" to 2)), budget = roomy) {
            ToolOutput(ToolStatus.OK, "截图 ${it.arguments["shop"]}", listOf(ModelImagePart("image/png", "PIC${it.arguments["shop"]}")))
        }
        val before = requests[14].messages.filterIsInstance<AgentMessage.Tool>()
        assertTrue(before.none { tool -> tool.images.any { it.base64Data == "PIC2" } })
        assertEquals(listOf("PIC2"), requests.last().lastTool().images.map { it.base64Data })
    }

    @Test fun `a recalled result that is cleared again still points at the original`() {
        val roomy = budget.copy(contextWindowTokens = 200_000, keepRecentToolResults = 4)
        val more = (20..40).map { shop -> { _: ModelRequest -> ToolCall("c$shop", "shop_read", mapOf("shop" to shop)) } }
        val requests = run(reads(14) + recall("again", mapOf("number" to 2)) + more, budget = roomy)
        val recalled = requests.last().messages.filterIsInstance<AgentMessage.Tool>().single { it.callId == "again" }
        assertTrue(recalled.content, recalled.content.contains("omitted to fit the context window"))
        assertTrue(recalled.content, recalled.content.contains("recall_result(number=2)"))
        // The numbers of the results that came later are not shifted by the recall.
        assertTrue(requests.last().text().contains("recall_result(number=15)"))
    }

    @Test fun `an offset reads on in a long result`() {
        val requests = run(reads(3) + recall("rest", mapOf("number" to 1, "offset" to 900)))
        val back = requests.last().lastTool().content
        assertTrue(back.endsWith(page(1).substring(900)))
        assertFalse(back.contains("第1家店："))
    }

    @Test fun `without a number it lists every result and a wrong number is refused`() {
        val requests = run(reads(14) + recall("list", emptyMap()) + recall("wrong", mapOf("number" to 99)))
        val list = requests[15].lastTool().content
        for (shop in 1..14) assertTrue(list, list.lines().any { it.startsWith("#$shop ") && "第${shop}家店" in it })
        assertTrue(requests.last().lastTool().content.contains("no result #99"))
    }

    @Test fun `what names a password cannot be recalled`() {
        val secret = run(reads(3) + recall("list", emptyMap()) + recall("guess", mapOf("number" to 1)), goal = "我的密码是 abc12345，帮我登录后看台灯")
        assertFalse(secret[4].lastTool().content.contains("家店"))
        assertTrue(secret.last().lastTool().content.contains("no result #1"))

        val one = run(reads(3) + recall("list", emptyMap())) {
            ToolOutput(ToolStatus.OK, if (it.arguments["shop"] == 2) "你的密码是 abc12345" else page(it.arguments["shop"]))
        }
        val list = one.last().lastTool().content
        assertFalse(list.contains("abc12345"))
        assertTrue(list.contains("第1家店") && list.contains("第3家店"))
    }

    @Test fun `after an old phone screen is shown a tap needs a fresh look`() {
        val tool = RecallResultTool { ScreenGuard.reset() }
        tool.results = {
            listOf(AgentMessage.Tool("a", "shop_read", "一家店", number = 1), AgentMessage.Tool("b", "phone_screen", "n5 去看看", number = 2))
        }
        fun show(number: Int?) = tool.execute(ToolCall("r", RecallResultTool.NAME, mapOf("number" to number)))
        try {
            ScreenGuard.publish("now")
            show(1)
            show(null)
            assertFalse("a web page or the list does not touch the screen", ScreenGuard.isStale("now"))
            assertTrue(show(2).content.contains("n5 去看看"))
            assertTrue("n5 may be another button by now", ScreenGuard.isStale("now"))
        } finally {
            ScreenGuard.reset()
        }
    }

    @Test fun `item numbers and model names do not count as secrets`() {
        val shops = listOf(
            "URL: https://item.example.com/item.htm?id=652345871\n台灯 79 元",
            "https://www.example.com/post/how-to-choose-a-desk-lamp-for-reading\n看照度",
            """{"screenId":12,"elements":[{"id":"n1","text":"iPhone15 手机壳","resourceId":"com.example.shop:id/recommend_feed_list_container"}]}""",
            "内存 12GB+256GB，型号 MUE139AAA",
        )
        val requests = run(reads(4) + recall("list", emptyMap()), goal = "帮我挑一个 iPhone15 手机壳") {
            ToolOutput(ToolStatus.OK, shops[(it.arguments["shop"] as Int) - 1])
        }
        assertEquals(listOf("#1", "#2", "#3", "#4"), requests.last().lastTool().content.lines().map { it.substringBefore(' ') })
    }

    @Test fun `without the tool nothing mentions it`() {
        assertTrue(run(reads(20), withRecall = false).none { "recall_result" in it.text() || Regex("tool\\(#").containsMatchIn(it.text()) })
    }

    @Test fun `asking for the same page over and over is stopped`() {
        val requests = run(reads(3) + (1..3).map { recall("r$it", mapOf("number" to 1)) })
        assertTrue(requests.last().lastTool().content.contains("LOOP_GUARD"))
    }
}
