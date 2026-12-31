package com.dshpocket.agent.core

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JournalPageTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val day = LocalDate.of(2026, 12, 31)
    private fun at(hour: Int, minute: Int = 0, on: LocalDate = day) = on.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
    private fun ok(name: String) = JournalRun.Tool(name, true)
    private fun said(vararg texts: String) = texts.mapIndexed { i, text -> JournalLine(at(9 + i), text) }
    private fun run(hour: Int, goal: String, answer: String, vararg tools: String, phase: RunPhase = RunPhase.COMPLETED, apps: List<String> = emptyList()) =
        JournalRun(at(hour), goal, answer, phase, tools.map(::ok), apps)

    private fun page(facts: JournalDay, answer: String, past: List<JournalPage> = emptyList()) =
        JournalWriter(facts, past, ChatSearchText::safe) { it }.page(requireNotNull(JournalAnswer.parse(answer)), 1L)

    private val busy = JournalDay.of(day, zone, said("今晚想出去跨年，冷不冷啊", "哈哈哈三次都是火锅，那就火锅"), 26, listOf(
        run(9, "今晚天气怎么样，冷不冷", "今晚晴，最低零下3度", "web_search"),
        run(14, "做个今天吃什么的小工具", "做好了，扭一下就出一道菜", "miniapp_create", apps = listOf("今天吃什么")),
        run(18, "比比三家店的保温杯", "最便宜的那家能省 12 元", "phone_open", "phone_tap"),
        JournalRun(at(20), "帮我把保温杯买了", "到付款页面我就停下了", RunPhase.COMPLETED,
            listOf(ok("phone_open"), JournalRun.Tool("phone_tap", false, "PAYMENT_HARD_DENIED: payment or banking action is hard-denied"))),
        run(21, "你喜欢什么颜色", "紫色呀", "memory_search"),
    ))

    @Test fun `the program sorts the day and counts it`() {
        assertEquals(listOf(JournalKind.WEATHER, JournalKind.MINI_APP, JournalKind.SHOPPING, JournalKind.PAYMENT), busy.events.map { it.kind })
        assertEquals(listOf("上午", "下午", "晚上", "晚上"), busy.events.map { busy.part(it.at) })
        val page = page(busy, """{"标题":["今年的最后一页"],"事":[]}""")
        assertEquals(mapOf(JournalCount.CHATS to 26, JournalCount.DONE to 3, JournalCount.MINI_APPS to 1, JournalCount.HELD to 1), page.counts)
        assertEquals("做了「今天吃什么」", page.rows[1].title)
        assertEquals("停在了付款那一步", page.rows[3].title)
        assertEquals("without a title from the companion the program has one", "看了天气", page.rows[0].title)
    }

    @Test fun `only four things fit and the payment stop is one of them`() {
        val runs = (8..15).map { run(it, "查一下第 $it 件事", "查到了", "web_search") } +
            JournalRun(at(7), "买一个", "停下了", RunPhase.COMPLETED, listOf(JournalRun.Tool("phone_tap", false, "PAYMENT_HARD_DENIED: x")))
        val facts = JournalDay.of(day, zone, emptyList(), 0, runs)
        assertEquals(4, facts.events.size)
        assertEquals(JournalKind.PAYMENT, facts.events.first().kind)
        assertEquals(listOf(13, 14, 15).map { at(it) }, facts.events.drop(1).map { it.at })
        assertEquals("the ones without room still count", 8, page(facts, """{"标题":["忙"]}""").counts[JournalCount.DONE])
    }

    @Test fun `a sentence that says more than the day shows is left out`() {
        val quiet = JournalDay.of(day, zone, said("今天没啥事，就是在家躺着", "快递让他放3栋1202门口就行", "外面下雨了，挺舒服的"), 5, emptyList())
        val page = page(quiet, """好的：{"心情":"平常","标题":["快递我收好了","雨天在家"],"聊到":[
            {"原话":"外面下雨了，挺舒服的","话":["快递我记着放门口啦","听着雨声躺着最好了"]},
            {"原话":"外面出太阳了","话":["晒晒太阳"]},{"原话":"放3栋1202门口","话":["知道啦"]}],
            "结尾":["给你记上啦","明早我提醒你带伞","这样的日子也很好"],"样子":{"动作":"拿笔写","眼睛":"睁眼","嘴":"得意","点缀":"小花"}}""")
        assertEquals("雨天在家", page.title)
        assertEquals("这样的日子也很好", page.end)
        assertEquals(listOf(JournalRow(JournalKind.TALK, "上午", "“外面下雨了，挺舒服的”", "听着雨声躺着最好了")), page.rows)
        assertEquals(mapOf(JournalCount.CHATS to 5), page.counts)
    }

    @Test fun `who did it decides whether it is a claim`() {
        for (text in listOf("快递我记着放门口啦", "一行一行对完", "给你记上", "你想说的都还在", "文件帮你存好了", "你的照片整理好了", "明天提醒你交水费", "搞定！",
            "I've saved it for you", "資料は片付けました")) assertTrue(text, JournalWriter.claims(text))
        for (text in listOf("你写完了申请信，真棒", "听着雨声躺着最好了", "今天就写到这里", "记得多穿一点", "慢慢来就好", "我一直都在", "陪你聊天很高兴", "明年见，其实就是明天见",
            "懂了，吃火锅！", "谢谢你常来找我说话", "You worked hard today")) assertFalse(text, JournalWriter.claims(text))
        for (text in JournalWriter.PLAIN_TITLES.values.flatten() + JournalWriter.PLAIN_ENDS.values.flatten()) {
            assertFalse(text, JournalWriter.claims(text))
            assertTrue(text, ChatSearchText.safe(text) && JournalText.units(text) <= JournalWriter.END)
        }
        assertTrue(JournalWriter.PLAIN_TITLES.values.flatten().all { JournalText.units(it) <= JournalWriter.TITLE })
    }

    @Test fun `numbers must have been there`() {
        assertEquals(setOf(3, 12, 20, 25, 10), JournalText.numbers("三次，十二块，二十个，二十五分钟，１０点"))
        assertTrue(JournalText.numbers("一起吃一下，十分开心").isEmpty())
        val page = page(busy, """{"标题":["省了50元"],"事":[{"id":3,"题":["比了五家店","比了三家店"],"话":["能省 88 块","能省 12 块，划算"]}],"结尾":["聊了26句呢"]}""")
        assertEquals("比了三家店", page.rows[2].title)
        assertEquals("能省 12 块，划算", page.rows[2].note)
        assertEquals("聊了26句呢", page.end)
        assertTrue(page.title in JournalWriter.PLAIN_TITLES.getValue(JournalMood.PLAIN))
    }

    @Test fun `nothing that leads to a person or a door gets on a page`() {
        val facts = JournalDay.of(day, zone, said("寄到幸福路 18 号 3 栋 1202，电话 13800138000"), 2, emptyList())
        val page = page(facts, """{"标题":["3栋1202的一天"],"聊到":[{"原话":"13800138000","话":["好的"]},{"原话":"幸福路 18 号","话":["好"]}],"结尾":["幸福路 18 号见","电话13800138000","就这样"]}""")
        assertEquals("就这样", page.end)
        assertTrue(page.rows.isEmpty())
        assertFalse(page.title.contains("1202"))
    }

    @Test fun `what did not work out is not called done`() {
        val facts = JournalDay.of(day, zone, said("帮我比一下耳机"), 6, listOf(
            run(10, "帮我比一下耳机的价格", "其中一家弹出安全验证，没看到价格", "phone_open"),
            run(11, "查一下组会时间", "", "web_search", phase = RunPhase.FAILED),
            run(12, "提醒我明天交水费", "定好了，明早 8 点", "phone_remind"),
        ))
        assertEquals(listOf(JournalState.OPEN, JournalState.FAILED, JournalState.DONE), facts.events.map { it.state })
        val page = page(facts, """{"心情":"不顺","标题":["磕绊"],"事":[{"id":1,"题":["耳机比价搞定","想比耳机"],"话":["成功比好啦","那家不让看，没比成"],"办成":false},
            {"id":2,"题":["查到了组会时间"],"话":["查到了，放心"],"办成":true},{"id":3,"题":["定了水费提醒"],"话":["这件办好了"],"办成":true}]}""")
        assertEquals(listOf("想比耳机" to true, "想查点资料" to true, "定了水费提醒" to false), page.rows.map { it.title to it.failed })
        assertEquals(listOf("那家不让看，没比成", "", "这件办好了"), page.rows.map { it.note })
        assertEquals(1, page.counts[JournalCount.DONE])
    }

    @Test fun `a thing whose outcome nobody told is neither done nor failed`() {
        val facts = JournalDay.of(day, zone, said("看看耳机"), 2, listOf(run(10, "比比耳机价格", "有一家没找到", "phone_open")))
        val page = page(facts, """{"标题":["耳机"],"事":[{"id":1,"题":[],"话":[]}]}""")
        assertFalse(page.rows.single().failed)
        assertEquals("想比比价格", page.rows.single().title)
        assertNull(page.counts[JournalCount.DONE])
    }

    /** A real model wrote this about a shop that showed nothing, and called it done. */
    @Test fun `the companion cannot make a thing done that the run does not show`() {
        fun one(run: JournalRun, answer: String) = page(JournalDay.of(day, zone, emptyList(), 2, listOf(run)), """{"标题":["今天"],"事":[{"id":1,"题":["比保温杯的价格"],"话":$answer,"办成":true}]}""")
        val shop = one(run(10, "帮我比比保温杯的价格", "有一家弹出安全验证，没看到价格", "phone_open"), """["有一家弹出安全验证，价格没看到，别家比过了。","只差那一家没看到"]""")
        assertEquals("比保温杯的价格" to "只差那一家没看到", shop.rows.single().title to shop.rows.single().note)
        assertNull(shop.counts[JournalCount.DONE])
        val silent = one(JournalRun(at(10), "查一下比价网站", "今天就看到这里", RunPhase.COMPLETED, listOf(JournalRun.Tool("web_search", false, "timeout"))), """["网页都打不开"]""")
        assertNull("no step worked", silent.counts[JournalCount.DONE])
        // What is there is there, whatever the answer sounds like.
        assertEquals(1, one(run(10, "做个抽签小工具", "做好了，没找到合适的图标，先用文字代替", "miniapp_create", apps = listOf("抽签")), "[]").counts[JournalCount.DONE])
        assertEquals(1, one(run(10, "明早 8 点叫我", "没办法叫两次，只设了一个", "phone_alarm_set"), "[]").counts[JournalCount.DONE])
        for (text in listOf("查到了，放心", "别家比过了", "It worked!", "没想到吧，搞定啦")) assertTrue(text, JournalWriter.succeeded(text))
        for (text in listOf("没查到，下次再说", "还没办好", "这次不成功", "看到这里就停了", "成功率不高")) assertFalse(text, JournalWriter.succeeded(text))
    }

    @Test fun `a payment is never told as paid`() {
        val page = page(busy, """{"标题":["跨年"],"事":[{"id":4,"题":["买好了保温杯"],"话":["帮你付好啦","这个按钮只有你能按"],"办成":true}]}""")
        assertEquals("停在了付款那一步" to "这个按钮只有你能按", page.rows[3].title to page.rows[3].note)
    }

    @Test fun `nobody smiles on a sad day`() {
        val facts = JournalDay.of(day, zone, said("论文被拒了", "改了三个月，有点难受"), 18, emptyList())
        val page = page(facts, """{"心情":"开心","标题":["加油！","抱抱你"],"结尾":["一切都会好的","哈哈没事","今天先歇着吧"],"样子":{"动作":"拿锤子","眼睛":"闭眼笑","嘴":"大笑","点缀":"小花"}}""")
        assertEquals(JournalMood.SAD, page.mood)
        assertEquals("抱抱你" to "今天先歇着吧", page.title to page.end)
        assertEquals(JournalLook(JournalPose.SQUAT, JournalEyes.OPEN, JournalMouth.WAVY, JournalExtra.NONE), page.look)
        assertEquals(JournalMood.GOOD, page(JournalDay.of(day, zone, said("笑哭了哈哈"), 2, emptyList()), """{"心情":"开心","标题":["笑一天"]}""").mood)
    }

    private fun words(vararg w: String) = listOf("动作", "眼睛", "嘴", "点缀").zip(w).toMap()

    @Test fun `the look goes with the day and changes from page to page`() {
        val before = JournalLook(JournalPose.WRITE, JournalEyes.OPEN, JournalMouth.SMILE, JournalExtra.FLOWER)
        assertEquals(JournalPose.REST, JournalLooks.choose(words("拿笔写", "睁眼", "得意", "小花"), JournalMood.PLAIN, emptySet(), listOf(before)).pose)
        assertEquals(JournalPose.HAMMER, JournalLooks.choose(words("拿锤子", "认真", "得意", "星星"), JournalMood.GOOD, setOf(JournalKind.MINI_APP), listOf(before)).pose)
        assertEquals("nothing was built", JournalPose.SEARCH, JournalLooks.choose(words("拿锤子", "认真", "得意", "星星"), JournalMood.GOOD, setOf(JournalKind.WEB), emptyList()).pose)
        assertEquals(JournalLook(JournalPose.JUMP, JournalEyes.CLOSED, JournalMouth.LAUGH, JournalExtra.STAR), JournalLooks.choose(words("跳舞", "星星眼", "微笑", "彩带"), JournalMood.GOOD, emptySet(), listOf(before)))
        for (mood in JournalMood.entries) for (pose in JournalPose.entries) for (eyes in JournalEyes.entries) for (mouth in JournalMouth.entries) for (extra in JournalExtra.entries) {
            val look = JournalLooks.choose(words(pose.word, eyes.word, mouth.word, extra.word), mood, JournalKind.entries.toSet(), listOf(before))
            assertNotEquals(before.pose, look.pose)
            assertFalse(look.eyes == JournalEyes.SLEEPY && look.mouth == JournalMouth.LAUGH)
            if (mood != JournalMood.GOOD && mood != JournalMood.PLAIN) assertNotEquals("arms up look like joy", JournalPose.OPEN, look.pose)
            if (mood != JournalMood.GOOD) assertNotEquals("nobody jumps on such a day", JournalPose.JUMP, look.pose)
            if (mood == JournalMood.SAD) assertTrue(look.mouth in setOf(JournalMouth.WAVY, JournalMouth.ROUND) && look.eyes != JournalEyes.CLOSED && look.extra in setOf(JournalExtra.NONE, JournalExtra.TEARS))
            else assertNotEquals(JournalExtra.TEARS, look.extra)
            look.pose.face?.let { assertTrue(look.eyes == it.eyes && look.mouth == it.mouth && (look.extra in it.signs || look.extra == JournalExtra.NONE)) }
            assertEquals("a look that was allowed stays allowed", look, JournalLooks.choose(words(*look.words.toTypedArray()), mood, JournalKind.entries.toSet(), emptyList()))
        }
    }

    /** The companion likes to write the same word every day. */
    @Test fun `every pose gets its turn`() {
        fun days(mood: JournalMood, wish: String, kinds: Set<JournalKind> = emptySet()) = (1..8).fold(emptyList<JournalLook>()) { past, _ ->
            listOf(JournalLooks.choose(words(wish), mood, kinds, past.take(3))) + past
        }.map { it.pose }
        assertEquals(setOf(JournalPose.SQUAT, JournalPose.HUG, JournalPose.HIDE, JournalPose.WRITE), days(JournalMood.SAD, "拿笔写").toSet())
        for (poses in listOf(days(JournalMood.SAD, "蹲着画圈圈"), days(JournalMood.GOOD, "蹦起来"), days(JournalMood.STUCK, "")))
            assertTrue("$poses", poses.windowed(4).all { it.toSet().size == 4 })
        assertTrue("three fit, so one comes back after two others", days(JournalMood.TIRED, "打瞌睡").windowed(3).all { it.toSet().size == 3 })
    }

    @Test fun `a title does not come back`() {
        val first = page(busy, """{"标题":["今年的最后一页"]}""")
        assertNotEquals("今年的最后一页", page(busy, """{"标题":["今年的最后一页"]}""", listOf(first)).title)
        assertTrue(JournalWriter(busy, listOf(first), ChatSearchText::safe).brief().contains("今年的最后一页"))
    }

    @Test fun `an answer that is no answer`() {
        for (text in listOf("", "今天很开心", "{", "{}", "[1]", """{"标题":3}""")) assertNull(text, JournalAnswer.parse(text))
        requireNotNull(JournalAnswer.parse("```json\n{\"标题\":\"一个就好\"}\n```"))
        val page = JournalWriter(busy, emptyList(), ChatSearchText::safe) { it }.page(null, 5L)
        assertEquals(4, page.rows.size)
        assertEquals(5L, page.until)
    }

    @Test fun `a page survives being stored`() {
        val page = page(busy, """{"标题":["引号\"和\\反斜杠"],"聊到":[]}""").copy(hidden = setOf("end", "0"))
        assertEquals(page, JournalPage.parse(page.toJson()))
        assertEquals(listOf("title", "0", "1", "2", "3", "end"), page.lines.map { it.first })
        for (broken in listOf("{}", "[]", page.toJson().replace("\"WRITE\"", "\"FLY\"").replace("\"OPEN\"", "\"FLY\""), page.toJson().replace("2026-12-31", "../x")))
            assertTrue(broken, runCatching { JournalPage.parse(broken) }.isFailure)
    }

    @Test fun `the evening before is part of the page`() {
        val facts = JournalDay.of(day, zone, emptyList(), 0, emptyList())
        assertEquals("昨晚", facts.part(at(22, on = day.minusDays(1))))
        assertEquals("深夜", facts.part(at(0, 20, on = day.plusDays(1))))
        assertTrue(facts.empty)
    }

    @Test fun `when a page is due and what it covers`() {
        fun time(hour: Int, minute: Int = 0, on: LocalDate = day) = on.atTime(hour, minute).atZone(zone)
        assertEquals(at(21, 30), JournalClock.due(day, JournalClock.DEFAULT_MINUTES, zone))
        assertEquals(at(0, 30, day.plusDays(1)), JournalClock.due(day, 30, zone))
        assertEquals(day, JournalClock.today(time(2, on = day.plusDays(1))))
        assertEquals(day.plusDays(1), JournalClock.after(day, time(22)))
        assertEquals(day.minusDays(6), JournalClock.after(day.minusDays(40), time(22)))

        val evening = JournalClock.span(day, JournalClock.DEFAULT_MINUTES, time(21, 41), null)
        assertEquals(at(21, 30, day.minusDays(1)) + 1..at(21, 41), evening)
        assertEquals(at(23, on = day.minusDays(1)) + 1, JournalClock.span(day, JournalClock.DEFAULT_MINUTES, time(21, 41), at(23, on = day.minusDays(1))).first)
        val later = JournalClock.span(day, JournalClock.DEFAULT_MINUTES, time(9, on = day.plusDays(2)), null)
        assertEquals("made up later it still ends at its own time", at(21, 30), later.last)
        assertTrue(JournalClock.retryMinutes(0) < JournalClock.retryMinutes(99))
    }
}
