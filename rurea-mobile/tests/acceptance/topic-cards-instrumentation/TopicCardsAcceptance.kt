package com.dshpocket.agent

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dshpocket.agent.core.ChatSearchText
import com.dshpocket.agent.core.ModelProtocol
import com.dshpocket.agent.core.SemanticDream
import com.dshpocket.agent.core.SemanticDream.Action
import com.dshpocket.agent.core.SemanticDream.Op
import com.dshpocket.agent.core.SemanticDream.Plan
import com.dshpocket.agent.core.SemanticDream.Reading
import com.dshpocket.agent.core.SemanticDream.Turn
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Emulator only: theme cards in a real database, tidied by a made-up model, and the days counted for chats. */
@RunWith(AndroidJUnit4::class)
class TopicCardsAcceptance {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val now = 1_800_000_000_000L

    @Before fun verifyTarget() = assertEquals("com.dshoutpost.p1.topiccards", app.packageName)

    /** Hands out chats the way the chat index does: oldest first, from the given time on, without those already read. */
    private class Chats(var all: List<AgentThreadMessage>) : (Long, Set<String>) -> List<AgentThreadMessage> {
        override fun invoke(since: Long, seen: Set<String>) =
            all.filter { it.at >= since && !(it.at == since && it.anchor in seen) }.sortedBy { it.at }.take(400)
    }

    private fun said(text: String, at: Long) = AgentThreadMessage("user", text, at)
    private fun note(topic: String, key: String, value: String, quote: String) = Action(Op.UPSERT, topic, key, value, quote = quote)
    private fun open() = BuddyTopics(app, Files.createTempDirectory(app.cacheDir.toPath(), "cards-").toFile()) { "initial" to ChatSearchText::safe }
    private fun JSONObject.cards() = getJSONArray("cards").let { rows ->
        (0 until rows.length()).map(rows::getJSONObject).associate { it.getString("title") to it.getString("body") }
    }

    @Test fun aLongBacklogIsReadOnceAndToTheEnd() = open().use { topics ->
        // Four messages share each point in time, so stretches also end in the middle of one.
        val chats = Chats((1..130).map { said("第${it}句，我喜欢第${it}种茶", now - 200_000 + it / 4 * 1_000L) })
        val seen = mutableListOf<String>()
        val reader = { _: String, _: List<SemanticDream.Card>, turns: List<Turn> ->
            assertTrue(turns.size in 1..SemanticDream.MAX_TURNS)
            seen += turns.map { it.text }
            Reading.Done(Plan(listOf(note("习惯与偏好", "茶${seen.size}", "喜欢第${seen.size}种茶", turns.last().text))))
        }
        val first = topics.dream(chats, "2027-01-15", now, reader)
        assertEquals(120, seen.size)
        assertTrue(first.getString("summary"), "还有聊天没读完" in first.getString("summary"))
        val second = topics.dream(chats, "2027-01-15", now, reader)
        assertEquals(chats.all.map { it.text }, seen)
        assertFalse("还有聊天没读完" in second.getString("summary"))
        assertEquals(4, second.cards().getValue("习惯与偏好").lines().size)
        assertEquals("没有新的可整理对话", topics.dream(chats, "2027-01-15", now, reader).getString("notice"))
        assertEquals(130, seen.size)
    }

    @Test fun undoTakesBackTheWholeRunAndDoesNotReadItAgain() = open().use { topics ->
        topics.edit("人物", "- 称呼：小王", "叫小王")
        val chats = Chats((1..90).map { said("第${it}句，我喜欢爬山", now - 100_000 + it) })
        var requests = 0
        val reader = { _: String, _: List<SemanticDream.Card>, turns: List<Turn> ->
            requests++
            Reading.Done(Plan(listOf(note("习惯与偏好", "爱好$requests", "爬山", "我喜欢爬山"),
                note("人物", "称呼", "老王", turns.last().text.substringBefore('，')))))
        }
        val tidied = topics.dream(chats, "2027-01-15", now, reader)
        assertEquals(3, requests)
        assertTrue(tidied.getBoolean("canUndo"))
        assertEquals("- 称呼：老王", tidied.cards()["人物"])
        assertEquals(3, tidied.cards().getValue("习惯与偏好").lines().size)
        assertTrue(topics.recall("爬山", ChatSearchText::safe).isNotEmpty())

        val undone = topics.undo()
        assertEquals(mapOf("人物" to "- 称呼：小王"), undone.cards())
        assertEquals("叫小王", undone.getJSONArray("cards").getJSONObject(0).getString("pin"))
        assertFalse(undone.getBoolean("canUndo"))
        assertEquals("", topics.recall("爬山", ChatSearchText::safe))
        assertTrue(topics.recall("小王", ChatSearchText::safe).isNotEmpty())
        assertEquals("没有新的可整理对话", topics.dream(chats, "2027-01-15", now, reader).getString("notice"))
        assertEquals("the same mistake is not made twice", 3, requests)
        chats.all += said("我喜欢游泳", now)
        topics.dream(chats, "2027-01-15", now) { _, _, turns -> assertEquals(listOf("我喜欢游泳"), turns.map { it.text }); Reading.Done(Plan(emptyList())) }
        Unit
    }

    @Test fun theLineNextToUndoSaysWhatUndoTakesBack() = open().use { topics ->
        val chats = Chats((1..130).map { said("我喜欢第${it}种茶", now - 200_000 + it) })
        var requests = 0
        val first = topics.dream(chats, "2027-01-15", now) { _, _, turns ->
            Reading.Done(Plan(if (requests++ == 0) listOf(note("习惯与偏好", "饮品", "第1种茶", turns.first().text)) else emptyList()))
        }
        assertEquals("新增「饮品」 · 还有聊天没读完，下次接着读", first.getString("summary"))
        assertFalse(first.has("notice"))

        val second = topics.dream(chats, "2027-01-15", now) { _, _, _ -> Reading.Done(Plan(listOf(note("习惯与偏好", "运动", "爬山", "我喜欢爬山")))) }
        assertEquals("新增「饮品」", second.getString("summary"))
        assertEquals("没有新内容要记 · 1 条没找到你的原话，没有记", second.getString("notice"))
        assertTrue(second.getBoolean("canUndo"))
        assertEquals(0, topics.undo().getJSONArray("cards").length())

        chats.all += said("好的，回头再聊", now)
        val last = topics.dream(chats, "2027-01-15", now) { _, _, _ -> Reading.Done(Plan(emptyList())) }
        assertEquals("没有新内容要记", last.getString("summary"))
        assertFalse(last.getBoolean("canUndo"))
    }

    @Test fun chatsTheModelCouldNotReadAreKept() = open().use { topics ->
        val chats = Chats(listOf(said("我喜欢绿茶。", now - 3_600_000)))
        val out = topics.dream(chats, "2027-01-15", now) { _, _, _ -> Reading.OutOfReach }
        assertEquals("这次没连上模型，聊天先留着，稍后再整理", out.getString("notice"))
        assertEquals(0, out.getJSONArray("cards").length())
        val read = topics.dream(chats, "2027-01-15", now) { _, _, turns -> Reading.Done(Plan(listOf(note("习惯与偏好", "饮品", "绿茶", turns.single().text.trimEnd('。'))))) }
        assertEquals("- 饮品：绿茶", read.cards()["习惯与偏好"])

        chats.all += said("我喜欢红茶。", now - 1_000)
        val later = now + 2 * SemanticDream.RETRY_MS
        topics.dream(chats, "2027-01-17", later) { _, _, _ -> Reading.Interrupted }
        assertEquals("- 饮品：绿茶", topics.state().cards()["习惯与偏好"])
        val rules = topics.dream(chats, "2027-01-17", later) { _, _, _ -> Reading.OutOfReach }
        assertEquals("after a day the simple rules read it", "- 饮品：我喜欢红茶", rules.cards()["习惯与偏好"])
        assertEquals("没有新的可整理对话", topics.dream(chats, "2027-01-17", later) { _, _, _ -> Reading.OutOfReach }.getString("notice"))
        Unit
    }

    @Test fun theSameStretchIsNotNotedTwiceByTwoRunsAtOnce() = open().use { topics ->
        val chats = Chats(listOf(said("我喜欢绿茶", now - 1_000)))
        topics.dream(chats, "2027-01-15", now) { _, _, _ ->
            topics.dream(chats, "2027-01-15", now) { _, _, _ -> Reading.Done(Plan(listOf(note("习惯与偏好", "饮品", "绿茶", "我喜欢绿茶")))) }
            Reading.Done(Plan(listOf(note("习惯与偏好", "茶", "绿茶", "我喜欢绿茶"))))
        }
        assertEquals("- 饮品：绿茶", topics.state().cards()["习惯与偏好"])
    }

    /** Android has its own regular expressions, so the counting of days is also checked here. [now] is Friday 2027-01-15. */
    @Test fun daysAreCountedAndNearlyEqualNamesShareACard() = open().use { topics ->
        topics.edit("习惯与偏好", "- 咖啡：不加糖", "")
        val at = java.time.LocalDate.of(2027, 1, 15).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val chats = Chats(listOf("下周六去大阪看展", "我不吃香菜", "三天后交论文，明年3月答辩", "1月32号之前", "see you tomorrow", "春节想回老家").mapIndexed { i, text -> said(text, at + i) })
        val done = topics.dream(chats, "2027-01-15", at + 60_000) { day, cards, turns ->
            val request = SemanticDream.buildRequest(day, cards, turns)!!.messages.last().toString()
            for (line in listOf("[dates] 下周六 = 2027-01-23", "[dates] 三天后 = 2027-01-18; 明年3月 = 2028-03", "[dates] tomorrow = 2027-01-16", "[dates] 春节 = 2027-02-06")) assertTrue(request, line in request)
            assertEquals(4, request.split("[dates]").size - 1)
            Reading.Done(Plan(listOf(note("项目与决定", "看展", "2027-01-16 去大阪看展", "下周六去大阪看展"),
                note("项目与决定", "论文", "三天后交论文", "三天后交论文"), note("项目与决定", "回家", "2027-01-29 回老家", "春节想回老家"), note("生活习惯与偏好", "香菜", "不吃", "我不吃香菜"))))
        }
        assertEquals(mapOf("习惯与偏好" to "- 咖啡：不加糖\n- 香菜：不吃",
            "项目与决定" to "- 看展：2027-01-23 去大阪看展\n- 论文：2027-01-18（三天后）交论文\n- 回家：2027-02-06 回老家"), done.cards())
        assertEquals(mapOf("习惯与偏好" to "- 咖啡：不加糖"), topics.undo().cards())
    }

    @Test fun theSimpleRulesCountDaysToo() = open().use { topics ->
        topics.edit("生活习惯与偏好", "- 咖啡：不加糖", "")
        val at = java.time.LocalDate.of(2027, 1, 15).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val chats = Chats(listOf(said("我喜欢绿茶", at), said("会议时间改成下周三", at + 1)))
        val done = topics.dream(chats, "2027-01-15", at + 60_000)
        assertEquals(mapOf("生活习惯与偏好" to "- 咖啡：不加糖\n- 饮品：我喜欢绿茶", "项目与决定" to "- 会议时间：2027-01-20（下周三）"), done.cards())
    }

    /** Answers one request after the other, and keeps what was asked. Without an answer the service is “busy”. */
    private inner class FakeModel : AutoCloseable {
        val answers = ConcurrentLinkedQueue<String>()
        val prompts = ConcurrentLinkedQueue<String>()
        @Volatile var hold: CountDownLatch? = null
        private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        private val serving = thread {
            // A client that hangs up ends its own request only.
            while (!server.isClosed) runCatching { server.accept().use(::serve) }
        }

        private fun serve(socket: Socket) {
            socket.soTimeout = 10_000
            val input = DataInputStream(socket.getInputStream().buffered())
            var bytes = 0
            while (true) {
                @Suppress("DEPRECATION") val header = input.readLine() ?: break
                if (header.isEmpty()) break
                if (header.startsWith("Content-Length:", true)) bytes = header.substringAfter(':').trim().toInt()
            }
            prompts += ByteArray(bytes).also(input::readFully).toString(Charsets.UTF_8)
            hold?.await(20, TimeUnit.SECONDS)
            val answer = answers.poll()
            val body = if (answer == null) "{}" else "data: " + JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0)
                .put("delta", JSONObject().put("content", answer)).put("finish_reason", "stop"))) + "\n\ndata: [DONE]\n\n"
            val payload = body.toByteArray()
            socket.getOutputStream().apply {
                write(("HTTP/1.1 " + (if (answer == null) "503 Busy\r\nContent-Type: application/json" else "200 OK\r\nContent-Type: text/event-stream") +
                    "\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n").toByteArray())
                write(payload); flush()
            }
        }

        fun connect() = AgentSettingsStore(app).run {
            save(ModelProtocol.OPENAI_COMPAT.name, "http://127.0.0.1:${server.localPort}/v1", "fixture", "local-fixture")
            confirmOverlayDataNotice()
        }

        override fun close() { hold?.countDown(); server.close(); serving.join(10_000) }
    }

    private fun waitUntil(what: String, done: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 30_000
        while (!done()) { check(SystemClock.elapsedRealtime() < end) { what }; SystemClock.sleep(50) }
    }

    /** The whole way, with the real client: first the service fails, then it answers with one true and one invented note. */
    @Test fun aRealRequestSavesOnlyWhatTheUserSaid() = FakeModel().use { model ->
        model.connect()
        val runtime = AgentRuntime.get(app)
        runtime.buddyAction("create", JSONObject().put("name", "测试伙伴"))
        val store = AgentThreadStore(app)
        val buddy = store.activeSessionId()
        assertTrue(buddy, buddy.startsWith("buddy-"))
        store.appendToSession(buddy, "user", "以后点咖啡不加糖，预算改成 300 元")
        store.appendToSession(buddy, "assistant", "好的，你最爱拿铁，我记住了。")
        val lane = AgentRuntime.get(app, buddy)

        val failed = lane.buddyAction("dream", JSONObject())
        assertEquals("这次没连上模型，聊天先留着，稍后再整理", failed.optString("notice"))
        assertEquals(0, failed.getJSONArray("cards").length())

        fun action(key: String, value: String, quote: String) = JSONObject().put("op", "upsert").put("topic", "习惯与偏好").put("key", key).put("value", value).put("quote", quote)
        model.answers += JSONObject().put("actions", JSONArray()
            .put(action("咖啡", "不加糖", "以后点咖啡不加糖")).put(action("最爱", "拿铁", "你最爱拿铁")).put(action("预算", "500 元", "预算改成 300 元"))).toString()
        val done = lane.buddyAction("dream", JSONObject())
        assertEquals(mapOf("习惯与偏好" to "- 咖啡：不加糖"), done.cards())
        assertEquals("新增「咖啡」 · 2 条没找到你的原话，没有记", done.getString("summary"))
        assertTrue(done.getBoolean("canUndo"))
        assertTrue(model.prompts.all { "以后点咖啡不加糖" in it } && model.prompts.last().contains("quote"))

        val state = lane.buddyAction("undo", JSONObject())
        assertEquals(0, state.getJSONArray("cards").length())
        assertEquals("没有新的可整理对话", lane.buddyAction("dream", JSONObject()).optString("notice"))
    }

    /** In a chat the app counts the days too: in the message itself, when it is repeated in the next turn, and in one sent in between. */
    @Test fun aChatMessageCarriesTheDaysItMeans() = FakeModel().use { model ->
        model.connect()
        val owner = AgentRuntime.get(app, AgentRuntime.get(app).createSession("日期").getString("activeSessionId"))
        val today = LocalDate.now()
        val saturday = "下周六 = ${today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusDays(12)} (Sat)"
        fun start(goal: String, steer: String? = null) = owner.startCloudWithAttachments(goal, null, steer).also { assertTrue(it.toString(), it.optBoolean("ok")) }
        fun finished(run: String) = waitUntil(owner.snapshot().toString()) { owner.snapshot().let { it.optString("phase") == "completed" && !it.getBoolean("active") && it.getString("runId") == run } }

        model.answers += "好的，记下了。"
        finished(start("下周六想去看展").getString("runId"))
        assertTrue(model.prompts.last(), saturday in model.prompts.last())

        model.answers += "春眠不觉晓。"
        finished(start("背一句诗").getString("runId"))
        val next = model.prompts.last()
        assertEquals("only the first message names a day", 1, next.split("days meant in the user's words").size - 1)
        assertTrue(next, next.indexOf(saturday) in 0 until next.indexOf("背一句诗"))

        val asked = model.prompts.size
        model.hold = CountDownLatch(1)
        val run = start("再背一句").getString("runId")
        waitUntil("the request arrives") { model.prompts.size > asked }
        start("算了，后天再背", run)
        model.answers += listOf("好的。", "好的，后天见。")
        model.hold?.countDown()
        finished(run)
        assertTrue(model.prompts.last(), "后天 = ${today.plusDays(2)}" in model.prompts.last())
        assertEquals("the words of the user are shown as they were", "算了，后天再背", AgentThreadStore(app).compactionContext(owner.threadId).messages.last { it.role == "user" }.text)
    }
}
