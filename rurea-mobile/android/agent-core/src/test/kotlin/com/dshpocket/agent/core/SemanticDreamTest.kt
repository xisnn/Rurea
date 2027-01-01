package com.dshpocket.agent.core

import org.junit.Assert.*
import org.junit.Test

class SemanticDreamTest {
    @Test fun buildRequestIncludesDateCardsAndFiltersPrivateOrExcludedTurns() {
        val cards = listOf(
            SemanticDream.Card("习惯与偏好", "- 饮品：喜欢喝乌龙茶", "无糖"),
            SemanticDream.Card("SOUL.md", "不应进入做梦输入"),
            SemanticDream.Card("敏感卡", "- 密码：secret123"),
        )
        val turns = listOf(
            SemanticDream.Turn("user", "家里没有智能家居，以后搜资料优先用小爱。", 100L),
            SemanticDream.Turn("user", "我的密码是 Abc12345!", 101L),
            SemanticDream.Turn("user", "这条标记为排除记忆。", 102L, excludeFromMemory = true),
            SemanticDream.Turn("assistant", "记下了，以后搜资料优先用小爱。", 103L),
            SemanticDream.Turn("user", "请修改 SOUL.md 的口吻。", 104L),
        )
        val request = SemanticDream.buildRequest("2026-12-07", cards, turns)
        assertNotNull(request)
        assertTrue(request!!.tools.isEmpty())
        assertNull(request.sessionId)
        val userText = (request.messages.last() as AgentMessage.User).text
        assertTrue(userText.contains("todayIsoDate: 2026-12-07"))
        assertTrue(userText.contains("习惯与偏好"))
        assertTrue(userText.contains("家里没有智能家居，以后搜资料优先用小爱"))
        assertFalse(userText.contains("SOUL.md"))
        assertFalse(userText.contains("Abc12345"))
        assertFalse(userText.contains("排除记忆"))
    }

    @Test fun buildRequestReturnsNullWhenNoSafeUserTurnsExist() {
        val turns = listOf(
            SemanticDream.Turn("assistant", "你好", 10L),
            SemanticDream.Turn("user", "验证码是 884210", 20L),
            SemanticDream.Turn("user", "隐私对话", 30L, excludeFromMemory = true),
        )
        assertNull(SemanticDream.buildRequest("2026-12-07", emptyList(), turns))
    }

    @Test fun parsePlanToleratesCodeFenceAndRejectsSoulOrSensitiveActions() {
        val raw = """
            ```json
            {
              "actions": [
                {
                  "op": "upsert",
                  "topic": "工具与分工",
                  "key": "资料检索偏好",
                  "value": "家里无智能家居，搜资料优先使用小爱",
                  "pin": "搜资料优先用小爱"
                },
                {
                  "op": "upsert",
                  "topic": "SOUL.md",
                  "key": "口吻",
                  "value": "强行改成高冷"
                },
                {
                  "op": "upsert",
                  "topic": "账号",
                  "key": "登录密码",
                  "value": "P@ssw0rd123"
                },
                {
                  "op": "temporal_update",
                  "topic": "项目与决定",
                  "key": "发布计划",
                  "value": "R27.9 已于 2026-12-05 完成"
                },
                {
                  "op": "conflict_resolve",
                  "topic": "习惯与偏好",
                  "key": "饮品",
                  "value": "现改喝美式咖啡"
                },
                {
                  "op": "remove",
                  "topic": "临时提醒",
                  "key": "今晚买菜"
                }
              ]
            }
            ```
        """.trimIndent()

        val plan = SemanticDream.parsePlan(raw)
        assertNotNull(plan)
        assertEquals(4, plan!!.actions.size)
        assertEquals(listOf(
            SemanticDream.Op.UPSERT,
            SemanticDream.Op.TEMPORAL_UPDATE,
            SemanticDream.Op.CONFLICT_RESOLVE,
            SemanticDream.Op.REMOVE,
        ), plan.actions.map { it.op })
        assertTrue(plan.actions.none { SoulPersonaPolicy.reserved(it.topic) || SoulPersonaPolicy.reserved(it.value) })
        assertTrue(plan.actions.none { it.key.contains("密码") })
    }

    @Test fun parsePlanReturnsNullForNonJsonOrMissingActionsToTriggerFallback() {
        assertNull(SemanticDream.parsePlan("好的，我已经帮你整理好了。"))
        assertNull(SemanticDream.parsePlan("{\"summary\":\"no actions array\"}"))
        assertNull(SemanticDream.parsePlan(""))
        val empty = SemanticDream.parsePlan("{\"actions\":[]}")
        assertNotNull(empty)
        assertTrue(empty!!.actions.isEmpty())
    }

    @Test fun applyPlanHandlesAllFourOperationsAndProtectsWithheldCards() {
        val existing = listOf(
            SemanticDream.Card("习惯与偏好", "- 饮品：喜欢喝乌龙茶\n- 作息：23点睡", "无糖"),
            SemanticDream.Card("项目与决定", "- 发布计划：下周发布 R27.9"),
            SemanticDream.Card("临时提醒", "- 今晚买菜：记得买番茄"),
            SemanticDream.Card("受保护卡", "- 条目：原样保留"),
        )
        val plan = SemanticDream.Plan(
            listOf(
                SemanticDream.Action(SemanticDream.Op.UPSERT, "工具与分工", "资料检索偏好", "家里无智能家居，搜资料优先使用小爱", pin = "搜资料优先用小爱",
                    quote = "家里没有智能家居，以后搜资料优先用小爱"),
                SemanticDream.Action(SemanticDream.Op.CONFLICT_RESOLVE, "习惯与偏好", "饮品", "现改喝冰美式", quote = "我现在改喝冰美式了"),
                SemanticDream.Action(SemanticDream.Op.TEMPORAL_UPDATE, "项目与决定", "发布计划", "R27.9 已于 2026-12-05 完成", quote = "R27.9 前天发完了"),
                SemanticDream.Action(SemanticDream.Op.REMOVE, "临时提醒", "今晚买菜", quote = "菜买好了"),
                SemanticDream.Action(SemanticDream.Op.UPSERT, "受保护卡", "条目", "试图篡改", quote = "菜买好了"),
            ),
        )
        val turns = said("家里没有智能家居，以后搜资料优先用小爱。", "我现在改喝冰美式了") + saidOn("2026-12-07", "R27.9 前天发完了，菜买好了！")

        val result = SemanticDream.applyPlan(existing, plan, turns, "2026-12-07", protectedTitles = setOf("受保护卡"))
        assertEquals(0, result.unprovenCount)
        assertEquals(4, result.appliedCount)
        assertEquals(1, result.skippedCount)
        assertTrue("临时提醒" in result.removedTitles)
        val byTitle = result.cards.associateBy { it.title }
        assertNull(byTitle["临时提醒"])
        assertEquals("- 资料检索偏好：家里无智能家居，搜资料优先使用小爱", byTitle.getValue("工具与分工").body)
        assertEquals("搜资料优先用小爱", byTitle.getValue("工具与分工").pin)
        assertTrue(byTitle.getValue("习惯与偏好").body.contains("- 饮品：现改喝冰美式"))
        assertFalse(byTitle.getValue("习惯与偏好").body.contains("乌龙茶"))
        assertTrue(byTitle.getValue("习惯与偏好").body.contains("- 作息：23点睡"))
        assertEquals("- 发布计划：R27.9 已于 2026-12-05 完成", byTitle.getValue("项目与决定").body)
        assertEquals("- 条目：原样保留", byTitle.getValue("受保护卡").body)
    }

    @Test fun applyPlanIsIdempotentOnRepeatedIdenticalFact() {
        val existing = listOf(SemanticDream.Card("工具与分工", "- 资料检索偏好：搜资料优先用小爱", "小爱优先"))
        val plan = SemanticDream.Plan(
            listOf(SemanticDream.Action(SemanticDream.Op.UPSERT, "工具与分工", "资料检索偏好", "搜资料优先用小爱", pin = "小爱优先")),
        )
        val result = SemanticDream.applyPlan(existing, plan, emptyList(), "2026-12-07")
        assertEquals(0, result.appliedCount)
        assertEquals(1, result.skippedCount)
        assertEquals("already noted, so nothing is missing a quote", 0, result.unprovenCount)
        assertTrue(result.changes.isEmpty())
    }

    @Test fun onlyWhatTheUserWroteIsNoted() {
        val turns = said("我不喜欢咖啡，预算改成 300 吧", "I don't like coffee at all", "杭州") +
            SemanticDream.Turn("assistant", "你喜欢爬山，我记住了。", 4) +
            SemanticDream.Turn("user", "我喜欢滑雪", 5, excludeFromMemory = true)
        fun noted(value: String, quote: String, pin: String? = null) = SemanticDream.applyPlan(emptyList(),
            SemanticDream.Plan(listOf(SemanticDream.Action(SemanticDream.Op.UPSERT, "习惯与偏好", "条目", value, pin, quote = quote))),
            turns, "2026-12-28").let { assertEquals(1, it.appliedCount + it.unprovenCount); it.appliedCount == 1 }

        assertTrue(noted("不喝咖啡", "我不喜欢咖啡"))
        assertTrue("punctuation and width do not matter", noted("预算 300 元", "我不喜欢咖啡,预算改成３００吧。"))
        assertTrue(noted("Dislikes coffee", "I don't like coffee at all"))
        assertTrue("a short message counts as a whole", noted("住在杭州", "杭州"))

        assertFalse("no quote", noted("喜欢爬山", ""))
        assertFalse("never said", noted("喜欢爬山", "我喜欢爬山"))
        assertFalse("said by the model, not by the user", noted("喜欢爬山", "你喜欢爬山"))
        assertFalse("left out of memory by the user", noted("喜欢滑雪", "我喜欢滑雪"))
        assertFalse("half a sentence turns the meaning round", noted("喜欢咖啡", "喜欢咖啡"))
        assertFalse(noted("Likes coffee", "like coffee at all"))
        assertFalse("too little to prove anything", noted("喜欢咖啡", "咖啡"))
        assertFalse("another amount", noted("预算 500 元", "预算改成 300 吧"))
        assertFalse("another amount in the pinned line", noted("预算 300 元", "预算改成 300 吧", pin = "预算 500"))
        assertFalse("a price is not a date", noted("预算 1999.99 元", "预算改成 300 吧"))
    }

    @Test fun withoutWordsOfTheUserAnEntryCanOnlyBeMarkedAsPast() {
        val existing = listOf(SemanticDream.Card("项目与决定", "- 面试：2026-12-30 上午 10 点\n- 体检：2026-12-20 去医院\n- 发布计划：下周发布", "先准备面试"))
        fun after(op: SemanticDream.Op, key: String, value: String, today: String = "2026-12-28") = SemanticDream.applyPlan(existing,
            SemanticDream.Plan(listOf(SemanticDream.Action(op, "项目与决定", key, value, pin = "换掉"))), said("你好呀"), today)

        val past = after(SemanticDream.Op.TEMPORAL_UPDATE, "体检", "体检已完成，一切正常")
        assertEquals(1, past.appliedCount)
        val card = past.cards.single()
        assertEquals("- 面试：2026-12-30 上午 10 点\n- 体检：2026-12-20 去医院（日期已过）\n- 发布计划：下周发布", card.body)
        assertEquals("the pinned line stays", "先准备面试", card.pin)
        val again = SemanticDream.applyPlan(past.cards,
            SemanticDream.Plan(listOf(SemanticDream.Action(SemanticDream.Op.TEMPORAL_UPDATE, "项目与决定", "体检", "体检已完成"))), said("你好呀"), "2026-12-29")
        assertEquals("marked once", card.body, again.cards.single().body)

        for (refused in listOf(
            after(SemanticDream.Op.TEMPORAL_UPDATE, "面试", "面试已通过"),
            after(SemanticDream.Op.TEMPORAL_UPDATE, "面试", "面试已通过", today = "2026-12-30"),
            after(SemanticDream.Op.TEMPORAL_UPDATE, "发布计划", "已经发布"),
            after(SemanticDream.Op.REMOVE, "体检", ""),
            after(SemanticDream.Op.CONFLICT_RESOLVE, "面试", "面试取消"),
        )) {
            assertEquals(existing, refused.cards)
            assertEquals(1, refused.unprovenCount)
        }
        assertTrue("- 面试：2026-12-30 上午 10 点（日期已过）" in after(SemanticDream.Op.TEMPORAL_UPDATE, "面试", "面试已通过", today = "2026-12-31").cards.single().body)
    }

    @Test fun parsePlanKeepsTheQuote() {
        val plan = SemanticDream.parsePlan("""{"actions":[{"op":"upsert","topic":"人物","key":"称呼","value":"小王","quote":"叫我小王\n就好"},{"op":"upsert","topic":"人物","key":"城市","value":"杭州"}]}""")!!
        assertEquals(listOf("叫我小王 就好", ""), plan.actions.map { it.quote })
        assertEquals(listOf("新增「称呼」"), SemanticDream.applyPlan(emptyList(), plan, said("叫我小王\n就好"), "2026-12-28").changes)
    }

    @Test fun aLongBacklogIsReadToTheEndInOrder() {
        val turns = (1..130).map { SemanticDream.Turn(if (it % 3 == 0) "assistant" else "user", "第${it}句：" + "话".repeat(it * 7 % 230), it * 60_000L) }
        val shown = mutableListOf<Int>()
        var rest = turns
        var requests = 0
        while (rest.isNotEmpty()) {
            val size = SemanticDream.batchSize(rest)
            assertTrue(size in 1..SemanticDream.MAX_TURNS)
            // The request itself stops at the same place, also when it is given everything.
            val text = (SemanticDream.buildRequest("2026-12-28", emptyList(), rest)!!.messages.last() as AgentMessage.User).text
            assertTrue(text.length <= SemanticDream.MAX_INPUT_CHARS)
            val numbers = Regex("第(\\d+)句").findAll(text).map { it.groupValues[1].toInt() }.toList()
            assertEquals(size, numbers.size)
            shown += numbers
            rest = rest.drop(size)
            requests++
        }
        assertEquals((1..130).toList(), shown)
        assertTrue(requests >= 4)
    }

    @Test fun oneRequestHoldsLongMessagesAndBigCardsWithinItsLimit() {
        val cards = (1..30).map { SemanticDream.Card("主题$it", "- 条目：" + "内容".repeat(900)) }
        val turns = said(*Array(9) { "开头" + "很".repeat(1_900) + "结尾$it" })
        val size = SemanticDream.batchSize(turns)
        assertEquals(3, size)
        val text = (SemanticDream.buildRequest("2026-12-28", cards, turns)!!.messages.last() as AgentMessage.User).text
        assertTrue("${text.length}", text.length <= SemanticDream.MAX_INPUT_CHARS + 100)
        assertTrue("结尾2" in text && "结尾3" !in text && "主题1" in text)
        assertEquals("private messages between are passed over, not waited for", 3,
            SemanticDream.batchSize(said("我的密码是 Abc12345!", "你好", "验证码是 884210")))
        assertEquals(1, SemanticDream.batchSize(said("长".repeat(50_000), "你好").take(1)))
    }

    @Test fun eachMessageCarriesItsOwnDay() {
        val text = (SemanticDream.buildRequest("2026-12-28", emptyList(), saidOn("2026-12-20", "明天去体检"))!!.messages.last() as AgentMessage.User).text
        assertTrue(text, "[user 2026-12-20] 明天去体检\n[dates] 明天 = 2026-12-21" in text)
        val plain = (SemanticDream.buildRequest("2026-12-28", emptyList(), saidOn("2026-12-20", "我喜欢绿茶"))!!.messages.last() as AgentMessage.User).text
        assertFalse(plain, "[dates]" in plain)
    }

    /** Said on Monday 28 December 2026. On the phone a model took 2027-01-02 for 下周六. */
    @Test fun theDayIsWorkedOutFromTheWordsOfTheUser() {
        fun noted(value: String, quote: String, message: String = quote, on: String = "2026-12-28", old: String? = null, pin: String? = null) =
            SemanticDream.applyPlan(listOfNotNull(old?.let { SemanticDream.Card("项目与决定", "- 安排：$it", "旧置顶") }),
                SemanticDream.Plan(listOf(SemanticDream.Action(SemanticDream.Op.UPSERT, "项目与决定", "安排", value, pin, quote = quote))),
                saidOn(on, message), "2026-12-28").let { result ->
                assertEquals(1, result.appliedCount)
                result.cards.single().let { it.body.removePrefix("- 安排：") to it.pin }
            }
        val quote = "下周六去大阪看展"

        assertEquals("2027-01-09 去大阪看展", noted("2027-01-09 去大阪看展", quote).first)
        assertEquals("miscounted by a week", "2027-01-09 和朋友去大阪看展", noted("2027-01-02 和朋友去大阪看展", quote, "和朋友约好了，$quote").first)
        assertEquals("2027-01-09（下周六）去大阪看展", noted("2027-01-02（下周六）去大阪看展", quote).first)
        assertEquals("the model did not count", "2027-01-09（下周六）去大阪看展", noted("下周六去大阪看展", quote).first)
        assertEquals("the day of speaking is not the day meant", "2027-01-09（下周六）去大阪看展", noted("2026-12-28 去大阪看展", quote).first)
        assertEquals("回 belongs to 回学校", "2027-01-15 回学校开组会", noted("2027-01-15 回学校开组会", "1月20号坐新干线去东京，下下周五回学校开组会").first)
        assertEquals("a chat of an earlier day", "2026-12-26 去大阪看展", noted("2027-01-09 去大阪看展", quote, on = "2026-12-20").first)

        assertEquals("one of two days is wrong, so the user's own words count", "2026-12-29（明天）买票，2027-01-09（下周六）去看展",
            noted("2026-12-29 买票，2027-01-02 去看展", "明天买票，下周六去看展").first)
        assertEquals("nobody named a day", "我想去大阪看展（2026-12-28 说的）", noted("2027-01-05 去大阪看展", "我想去大阪看展", "明天要开会。我想去大阪看展。").first)
        assertEquals("a word the code does not know", "过年回家（2026-12-28 说的）", noted("2027-02-06 回家", "过年回家").first)
        assertEquals("either Saturday can be meant", "2027-01-02 去看展", noted("2027-01-02 去看展", "周六去看展").first)
        assertEquals("but no other one", "周六去看展（2026-12-28 说的）", noted("2027-01-09 去看展", "周六去看展").first)
        assertEquals("a day without a year", "1月9日考试", noted("1月9日考试", "1月9号考试").first)
        assertEquals("the wrong year", "2027-01-09 考试", noted("2026-01-09 考试", "1月9号考试").first)

        assertEquals("the noted day may be named again", "2026-12-20 体检，结果正常", noted("2026-12-20 体检，结果正常", "体检结果正常", old = "2026-12-20 体检").first)
        assertEquals("the day was moved, the old one is no answer", "看展改到2027-01-16（下下周六）",
            noted("看展改到 2027-01-09", "看展改到下下周六", old = "2027-01-09 看展").first)

        assertEquals("2027-01-09 看展", noted("2027-01-09 去大阪看展", quote, pin = "2027-01-02 看展").second)
        assertEquals("a pinned line that cannot be set right is left out", "旧置顶",
            noted("过年回家", "过年回家", old = "回家", pin = "2027-02-06 回家").second)

        assertEquals("2027-02-06 回家", noted("2027-02-06 回家", "春节回家").first)
        assertEquals("the model took the day of another year", "2027-02-06 回家", noted("2027-02-17 回家", "春节回家").first)
        assertEquals("the model named no day", "2027-02-06（春节）回家", noted("春节回家", "春节回家").first)
        assertEquals("it is not next month", "2027-01 交初稿，2027-02-06（春节）回老家",
            noted("2027-01 交初稿，春节回老家", "下个月要交论文初稿，春节想回老家看看").first)
    }

    /** Said on Tuesday 29 December 2026, some seconds apart. */
    private fun inParts(vararg parts: String, apart: Long = 20_000L) =
        saidOn("2026-12-29", *parts).mapIndexed { index, turn -> turn.copy(at = turn.at + index * apart) }

    private fun noted(turns: List<SemanticDream.Turn>, value: String, quote: String, pin: String? = null, key: String = "事项"): String? {
        val result = SemanticDream.applyPlan(emptyList(),
            SemanticDream.Plan(listOf(SemanticDream.Action(SemanticDream.Op.UPSERT, "安排", key, value, pin, quote = quote))), turns, "2026-12-29")
        assertEquals(1, result.appliedCount + result.unprovenCount)
        return result.cards.singleOrNull()?.body?.removePrefix("- $key：")
    }

    @Test fun oneThoughtSentInPartsIsReadAsAWhole() {
        val plan = inParts("下周六", "和小王", "去大阪看展")
        for (quote in listOf("下周六", "去大阪看展", "下周六和小王去大阪看展", "下周六，和小王，去大阪看展", "和小王 去大阪看展"))
            assertEquals(quote, "2027-01-09 去大阪看展", noted(plan, "2027-01-09 去大阪看展", quote))
        assertEquals("miscounted: the part with the day is kept", "2027-01-09（下周六） 去大阪看展", noted(plan, "2027-01-02 去大阪看展", "去大阪看展"))
        assertEquals("a day of another part is not put in its place", "2026-12-30（明天）要开会 我想去大阪看展",
            noted(inParts("明天要开会", "我想去大阪看展"), "2027-01-05 去大阪看展", "我想去大阪看展"))

        val budget = inParts("预算改一下", "改成300元")
        assertEquals("300元", noted(budget, "300元", "预算改一下"))
        assertNull("another amount", noted(budget, "500元", "预算改一下"))
        assertNull("parts that do not follow each other", noted(plan, "2027-01-09 去大阪看展", "下周六去大阪看展"))
        assertNull("half a sentence", noted(inParts("我不喜欢咖啡", "真的"), "喜欢咖啡", "喜欢咖啡"))
    }

    @Test fun onlyWhatIsSentInOneGoBelongsTogether() {
        val (first, second) = inParts("下周六", "去大阪看展")
        fun together(vararg turns: SemanticDream.Turn) = noted(turns.toList(), "2027-01-09 去大阪看展", "下周六去大阪看展") != null
        val reply = SemanticDream.Turn("assistant", "下周六怎么啦？", first.at + 5_000)

        assertTrue(together(first, second))
        assertFalse("she answered first", together(first, reply, second))
        assertTrue("sent while she was still answering", together(first, reply, second.copy(beforeReply = true)))
        assertFalse("much later", together(first, second.copy(at = first.at + 600_000)))
        assertFalse("much later, in a long task", together(first, reply, second.copy(at = first.at + 600_000, beforeReply = true)))
        assertFalse("left out of memory", together(first, second.copy(excludeFromMemory = true)))
        val night = java.time.LocalDate.parse("2026-12-30").atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertFalse("another day, so 明天 is another one too", together(first.copy(at = night - 1_000), second.copy(at = night + 1_000)))
    }

    /** “冰咖啡了” is a true quote, but the part before it says the opposite. */
    @Test fun aNeighbourThatTurnsTheMeaningRoundIsKept() {
        assertEquals("我以后都不喝 冰咖啡了（2026-12-29 说的）", noted(inParts("我以后都不喝", "冰咖啡了"), "爱喝冰咖啡", "冰咖啡了"))
        assertEquals("冰咖啡 我以后都不喝了（2026-12-29 说的）", noted(inParts("冰咖啡", "我以后都不喝了"), "爱喝冰咖啡", "冰咖啡"))
        assertEquals("over a very short part", "我不 吃 香菜（2026-12-29 说的）", noted(inParts("我不", "吃", "香菜"), "吃香菜", "香菜"))
        assertEquals("I don't like coffee（2026-12-29 说的）", noted(inParts("I don't like", "coffee"), "Likes coffee", "coffee"))
        assertEquals("with its day", "2027-01-09（下周六）不去 大阪看展了", noted(inParts("下周六不去", "大阪看展了"), "2027-01-09 大阪看展", "大阪看展了"))

        assertEquals("the model got it right", "不喝冰咖啡", noted(inParts("我以后都不喝", "冰咖啡了"), "不喝冰咖啡", "冰咖啡了"))
        assertEquals("the key says it", "冰咖啡", noted(inParts("我以后都不喝", "冰咖啡了"), "冰咖啡", "冰咖啡了", key = "不喝的饮料"))
        assertEquals("a finished sentence", "喜欢猫", noted(inParts("今天不想上班。", "我喜欢猫"), "喜欢猫", "我喜欢猫"))
        assertEquals("facts sent one by one", "七点", noted(inParts("我不吃香菜", "每天七点起床"), "七点", "每天七点起床"))
        assertEquals("one plan instead of another", "2027-01-09 去大阪", noted(inParts("下周六不去东京了", "去大阪看展"), "2027-01-09 去大阪", "去大阪看展"))
        assertEquals("called off", "去大阪看展 算了（2026-12-29 说的）", noted(inParts("去大阪看展", "算了"), "去大阪看展", "去大阪看展"))
        assertEquals("no denial", "喜欢猫", noted(inParts("这家店不错", "我喜欢猫"), "喜欢猫", "我喜欢猫"))
        assertEquals("further away", "喜欢猫", noted(inParts("今天不想上班", "老板又在催我", "我喜欢猫"), "喜欢猫", "我喜欢猫"))

        val pinned = SemanticDream.applyPlan(listOf(SemanticDream.Card("安排", "- 事项：旧", "旧置顶")), SemanticDream.Plan(listOf(
            SemanticDream.Action(SemanticDream.Op.UPSERT, "安排", "事项", "爱喝冰咖啡", "爱喝冰咖啡", quote = "冰咖啡了"))), inParts("我以后都不喝", "冰咖啡了"), "2026-12-29")
        assertEquals("the pinned line is not turned round either", "旧置顶", pinned.cards.single().pin)
        assertNull("too long to keep, so nothing is noted", noted(inParts("我以后都不喝" + "啊".repeat(300), "冰咖啡了"), "爱喝冰咖啡", "冰咖啡了"))
    }

    @Test fun theModelSeesWhichPartsBelongTogether() {
        fun shown(turns: List<SemanticDream.Turn>) = (SemanticDream.buildRequest("2026-12-29", emptyList(), turns)!!.messages.last() as AgentMessage.User).text
        val text = shown(inParts("下周六", "去大阪看展") + SemanticDream.Turn("assistant", "好呀", saidOn("2026-12-29", "").single().at + 30_000) + inParts("", "", "我喜欢猫").last())
        assertTrue(text, "[user 2026-12-29] 下周六\n[dates] 下周六 = 2027-01-09\n[user+ 2026-12-29] 去大阪看展\n[assistant 2026-12-29] 好呀\n[user 2026-12-29] 我喜欢猫" in text)

        // A request does not end in the middle of a thought, unless the thought alone is longer than a request.
        val before = (1..SemanticDream.MAX_TURNS - 1).map { SemanticDream.Turn("assistant", "回复$it", 1_000L + it) }
        val thought = inParts("下周六", "和小王", "去大阪看展")
        assertEquals(before.size, SemanticDream.batchSize(before + thought))
        assertEquals(before.size - 1 + 2, SemanticDream.batchSize(before.drop(1) + thought.take(2) + thought.last().copy(at = thought.last().at + 600_000)))
        assertEquals(SemanticDream.MAX_TURNS, SemanticDream.batchSize(inParts(*Array(60) { "第${it}条" }, apart = 100)))
    }

    @Test fun aNoteInTheUsersOwnWordsIsNotPastTheNextDay() {
        fun marked(value: String) = SemanticDream.applyPlan(listOf(SemanticDream.Card("项目与决定", "- 安排：$value")),
            SemanticDream.Plan(listOf(SemanticDream.Action(SemanticDream.Op.TEMPORAL_UPDATE, "项目与决定", "安排", "完成"))), emptyList(), "2027-01-03").appliedCount == 1
        assertFalse(marked("春节回家（2026-12-28 说的）"))
        assertFalse(marked("2027-01-09（下周六）去大阪看展"))
        assertTrue(marked("2027-01-02（这周六）去大阪看展"))
        assertFalse("the week is not over", marked("2026-12-28 至 2027-01-03（这周）交论文"))
    }

    @Test fun aNearlyEqualNameDoesNotOpenAnotherCard() {
        val titles = listOf("习惯与偏好", "人物", "作息", "学业", "工具与能力", "环境与配置", "项目与决定")
        for ((topic, card) in listOf(
            "生活习惯与偏好" to "习惯与偏好", "偏好与习惯" to "习惯与偏好", "习惯偏好" to "习惯与偏好", "习惯" to "习惯与偏好", "生活习惯与个人偏好" to "习惯与偏好",
            "人物关系" to "人物", "人物与关系" to "人物", "作息时间" to "作息", "开发环境与配置" to "环境与配置", "工具、能力" to "工具与能力",
        )) assertEquals(topic, card, SemanticDream.cardFor(topic, titles))
        for (topic in listOf("饮食习惯", "健康", "工具与分工", "项目与计划", "宠物", "旅行"))
            assertEquals("$topic is something else", topic, SemanticDream.cardFor(topic, titles))
        assertEquals("the exact name comes first", "生活习惯与偏好", SemanticDream.cardFor("生活习惯与偏好", titles + "生活习惯与偏好"))
        assertEquals("习惯与偏好", SemanticDream.cardFor("习惯与偏好", listOf("工作习惯与偏好", "习惯与偏好")))
        assertEquals("also when the longer name was there first", "生活习惯与偏好", SemanticDream.cardFor("习惯与偏好", listOf("生活习惯与偏好")))
        assertEquals("a narrow card does not take a broad subject", "学习", SemanticDream.cardFor("学习", listOf("机器学习")))
        assertEquals("Work", SemanticDream.cardFor("Work", listOf("Homework")))
        assertEquals("Habits and preferences", SemanticDream.cardFor("Daily habits & preferences", listOf("Habits and preferences")))
    }

    @Test fun aWishForOneErrandIsNoHabit() {
        fun noted(said: String, topic: String, key: String, value: String, quote: String, cards: List<SemanticDream.Card> = emptyList()) = SemanticDream.applyPlan(
            cards, SemanticDream.Plan(listOf(SemanticDream.Action(SemanticDream.Op.UPSERT, topic, key, value, quote = quote))), saidOn("2027-01-01", said), "2027-01-01").cards.singleOrNull()?.body
        val errand = "1月4号取快递，当天说就行；21号体检"
        assertEquals("seen on a phone", null, noted(errand, "习惯与偏好", "提醒方式偏好", "用户希望提醒在事情当天发出即可，不用提前提醒。", "当天说就行"))
        assertEquals("with the errand it is right", "- 取快递：当天提醒即可", noted(errand, "待办与日程", "取快递", "当天提醒即可", "当天说就行"))
        assertEquals("- 提醒方式偏好：当天提醒即可", noted("1月4号取快递，以后这类事都当天说就行", "习惯与偏好", "提醒方式偏好", "当天提醒即可", "以后这类事都当天说就行"))
        assertEquals("no single day in it", "- 提醒方式：别提前提醒", noted("提醒我的时候别提前，当天说就行", "习惯与偏好", "提醒方式", "别提前提醒", "提醒我的时候别提前，当天说就行"))
        assertEquals("a note with its day is no rule", "- 取件提醒：2027-01-04 取快递，当天提醒", noted(errand, "待办与日程", "取件提醒", "2027-01-04 取快递，当天提醒", "1月4号取快递，当天说就行"))
        // A rule that is there already stays as it is, and a note with its own day may change.
        val rule = listOf(SemanticDream.Card("习惯与偏好", "- 提醒方式偏好：当天提醒即可"))
        assertEquals(rule.single().body, noted("1月15号去取眼镜，提前一天跟我说", "习惯与偏好", "提醒方式偏好", "提前一天提醒", "提前一天跟我说", rule))
        assertEquals(rule.single().body, noted("取眼镜那次提前一天跟我说", "习惯与偏好", "提醒方式偏好", "提前一天提醒", "那次提前一天跟我说", rule))
        assertEquals("- 提醒方式偏好：提前一天提醒", noted("以后都提前一天跟我说", "习惯与偏好", "提醒方式偏好", "提前一天提醒", "以后都提前一天跟我说", rule))
        assertEquals("- 眼镜提醒：2027-01-15 取眼镜，提前一天提醒", noted("1月15号去取眼镜，提前一天跟我说", "待办与日程", "眼镜提醒", "2027-01-15 取眼镜，提前一天提醒", "1月15号去取眼镜，提前一天跟我说",
            listOf(SemanticDream.Card("待办与日程", "- 眼镜提醒：2027-01-15 取眼镜，当天提醒"))))
        assertEquals("other habits are not touched", "- 咖啡：不加糖", noted("1月4号取快递，我喝咖啡不加糖", "习惯与偏好", "咖啡", "不加糖", "我喝咖啡不加糖"))
    }

    @Test fun nearlyEqualTopicsGoToOneCardWithinOneRun() {
        val turns = said("以后点咖啡不加糖", "我不吃香菜", "我每天七点起床")
        fun add(topic: String, key: String, value: String, quote: String) = SemanticDream.Action(SemanticDream.Op.UPSERT, topic, key, value, quote = quote)
        val plan = SemanticDream.Plan(listOf(
            add("习惯与偏好", "咖啡", "不加糖", "以后点咖啡不加糖"), add("生活习惯与偏好", "香菜", "不吃", "我不吃香菜"), add("作息", "起床", "七点", "我每天七点起床")))
        val fresh = SemanticDream.applyPlan(emptyList(), plan, turns, "2026-12-28")
        assertEquals(mapOf("习惯与偏好" to "- 咖啡：不加糖\n- 香菜：不吃", "作息" to "- 起床：七点"), fresh.cards.associate { it.title to it.body })

        val change = SemanticDream.Plan(listOf(add("生活习惯与偏好", "香菜", "不吃", "我不吃香菜")))
        val changed = SemanticDream.applyPlan(listOf(SemanticDream.Card("习惯与偏好", "- 香菜：少放", "不加糖")), change, turns, "2026-12-28")
        assertEquals(listOf(SemanticDream.Card("习惯与偏好", "- 香菜：不吃", "不加糖")), changed.cards)
        assertEquals(listOf("更新「香菜」"), changed.changes)

        val withheld = SemanticDream.applyPlan(listOf(SemanticDream.Card("习惯与偏好", "- 香菜：少放")), change, turns, "2026-12-28", protectedTitles = setOf("习惯与偏好"))
        assertEquals("a withheld card is not written to", "- 香菜：少放", withheld.cards.single { it.title == "习惯与偏好" }.body)
    }

    @Test fun unreadChatsWaitForADayNotForEver() {
        assertTrue(SemanticDream.keepForLater(newestAt = 1_000, now = 1_000 + SemanticDream.RETRY_MS - 1))
        assertFalse(SemanticDream.keepForLater(newestAt = 1_000, now = 1_000 + SemanticDream.RETRY_MS))
    }

    private fun saidOn(day: String, vararg texts: String) = texts.map {
        SemanticDream.Turn("user", it, java.time.LocalDate.parse(day).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
    }

    private fun said(vararg texts: String) = texts.mapIndexed { index, text -> SemanticDream.Turn("user", text, index + 1L) }
}
