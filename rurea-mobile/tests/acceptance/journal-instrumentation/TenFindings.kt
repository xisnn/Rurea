package com.dshpocket.agent

import android.app.Notification
import android.app.NotificationManager
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.dshpocket.agent.core.DocCreateExcelTool
import com.dshpocket.agent.core.DocEditExcelTool
import com.dshpocket.agent.core.OwnDocuments
import com.dshpocket.agent.core.ToolCall
import com.dshpocket.agent.core.WorkspaceReadTool
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Emulator only: the heavy faults of the run on the vivo, 1 January 2027. The sentences of a call are typed in, and a small server plays the model. */
@RunWith(AndroidJUnit4::class)
class TenFindings {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val ui = UiDevice.getInstance(inst)
    private val notices get() = app.getSystemService(NotificationManager::class.java).activeNotifications.toList()
    private val asked = Collections.synchronizedList(mutableListOf<String>())
    private lateinit var server: ServerSocket
    private val fixtures get() = File(app.filesDir, "voice-call-test")
    private val call get() = VoiceCallController.get(app)

    private fun waitUntil(what: String, ms: Long = 20_000, done: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (!done()) { check(SystemClock.elapsedRealtime() < end) { "$what; call: ${snapshot()}; asked: ${asked.size}" }; SystemClock.sleep(50) }
    }
    private fun snapshot(): JSONObject { var value = ""; inst.runOnMainSync { value = call.snapshot() }; return JSONObject(value) }
    private fun state() = snapshot().getString("state")
    private fun say(kind: String, words: String) {
        val input = File(fixtures, "input"); waitUntil("the sentence before was taken") { !input.exists() }
        File(fixtures, "next").apply { writeText("$kind\n$words") }.renameTo(input); waitUntil("taken") { !input.exists() }
    }

    /** Answers slowly enough to be interrupted. What it says depends on the newest words of the user. */
    private fun answer(body: String): List<Pair<Long, String>> {
        val rows = JSONObject(body).getJSONArray("messages")
        val last = rows.getJSONObject(rows.length() - 1).let { it.opt("content") }.let { if (it is JSONArray) it.getJSONObject(0).getString("text") else it.toString() }
        // A new model is tried out first. Those questions are not the user's.
        if (!Regex("Reply with OK|Name the three|Call confirm_sample").containsMatchIn(last.take(60))) asked += last
        Log.i("JournalRun", "   asked: ${last.take(60).replace('\n', ' ')}")
        return when {
            last.startsWith("讲个故事") -> listOf(0L to "从前有一座很高的山。", 700L to "山脚下住着一位老木匠。", 9_000L to "他每天都要上山砍柴。")
            last.startsWith("慢慢想") -> listOf(9_000L to "想好了，是四十二。")
            else -> listOf(0L to "好，听你的。")
        }
    }

    @Before fun ready() {
        assertEquals("com.dshoutpost.p1.journal", app.packageName)
        for (right in listOf("POST_NOTIFICATIONS", "RECORD_AUDIO")) ui.executeShellCommand("pm grant ${app.packageName} android.permission.$right")
        fixtures.mkdirs(); File(fixtures, "timed-voice").createNewFile(); File(fixtures, "input").delete()
        server = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) { while (!server.isClosed) runCatching { val one = server.accept(); thread(isDaemon = true) { runCatching { one.use(::serve) } } } }
        AgentSettingsStore(app).run { save("OPENAI_COMPAT", "http://127.0.0.1:${server.localPort}/v1", "plays-the-model", "local-fixture"); confirmOverlayDataNotice() }
        ui.executeShellCommand("am start -W -n ${app.packageName}/com.dshpocket.SplashActivity")
        ui.wait(Until.findObject(By.text("稍后设置")), 4_000)?.click()
        waitUntil("Rurea in front") { com.dshpocket.AppForegroundTracker.isForeground }
    }

    private fun serve(one: java.net.Socket) {
        val input = one.getInputStream().buffered(); val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) { val next = input.read(); if (next < 0) return; head.append(next.toChar()) }
        val length = Regex("(?i)content-length: *([0-9]+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
        val body = ByteArray(length); var read = 0
        while (read < length) { val count = input.read(body, read, length - read); if (count < 0) return; read += count }
        val out = one.getOutputStream()
        out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray()); out.flush()
        fun send(delta: JSONObject, end: String?) {
            val row = JSONObject().put("id", "x").put("object", "chat.completion.chunk").put("model", "plays-the-model")
                .put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", delta).put("finish_reason", end ?: JSONObject.NULL)))
            out.write("data: $row\n\n".toByteArray()); out.flush()
        }
        for ((wait, words) in answer(String(body))) { SystemClock.sleep(wait); send(JSONObject().put("role", "assistant").put("content", words), null) }
        send(JSONObject(), "stop"); out.write("data: [DONE]\n\n".toByteArray()); out.flush()
    }

    @After fun clean() {
        inst.runOnMainSync { call.finish() }
        runCatching { server.close() }; fixtures.deleteRecursively()
        app.getSystemService(NotificationManager::class.java).cancelAll()
    }

    private fun dial() {
        AgentRuntime.get(app).createSession("电话")
        inst.runOnMainSync { call.start() }
        waitUntil("connected") { state() == "Listening" }
    }

    @Test fun theSentenceThatInterruptsIsTheNextTurn() {
        dial()
        say("final", "讲个故事"); waitUntil("speaks") { state() == "Speaking" }
        assertTrue("the model knows it is a call", "live voice call" in asked.single())
        say("partial", "从前有一座很高"); SystemClock.sleep(500)
        assertEquals("her own voice interrupts nothing", "Speaking", state())
        say("partial", "换个话"); waitUntil("silent at once", 2_000) { state() == "Listening" }
        assertEquals("已打断，在听你说。", snapshot().getString("status"))
        say("final", "换个话题，聊聊天气"); waitUntil("answered") { asked.size == 2 }
        assertTrue(asked[1], asked[1].startsWith("换个话题，聊聊天气"))
        waitUntil("speaks again") { state() == "Speaking" }
        // Only "stop": silence, and no question about it.
        say("partial", "停"); waitUntil("silent") { state() == "Listening" }
        say("final", "停一下"); SystemClock.sleep(2_500)
        assertEquals("Listening", state()); assertEquals(2, asked.size)
        // Her own words at the start of what the microphone heard are not the user's.
        say("final", "讲个故事"); waitUntil("speaks") { state() == "Speaking" }
        say("partial", "从前有一座很高的山等等我想问明天"); waitUntil("silent") { state() == "Listening" }
        say("final", "从前有一座很高的山等等我想问明天冷不冷"); waitUntil("answered") { asked.size == 4 }
        assertTrue(asked[3], asked[3].startsWith("等等我想问明天冷不冷"))
        Log.i("JournalRun", "captions: ${snapshot().getJSONArray("captions")}")
    }

    @Test fun aCallGoesOnInAnotherAppAndSaysWhenItEnds() {
        dial()
        ui.pressHome(); waitUntil("left") { !com.dshpocket.AppForegroundTracker.isForeground }; SystemClock.sleep(2_500)
        assertEquals("Listening", state()); assertTrue(notices.any { it.id == 4210 })
        say("final", "慢慢想"); waitUntil("asked in the background") { asked.size == 1 }
        val since = SystemClock.elapsedRealtime()
        waitUntil("the silence is broken", 8_500) { state() == "Speaking" }
        Log.i("JournalRun", "said something after ${SystemClock.elapsedRealtime() - since} ms: ${snapshot().optString("partial")}")
        waitUntil("and then the answer", 30_000) { snapshot().getJSONArray("captions").toString().contains("四十二") }
        waitUntil("listens again", 30_000) { state() == "Listening" }
        say("advance", "300000"); waitUntil("ends") { state() == "Ended" }
        waitUntil("the user hears of it") { notices.any { it.id == 4203 } }
        val words = notices.first { it.id == 4203 }.notification.extras.run { getString(Notification.EXTRA_TITLE) + " / " + getCharSequence(Notification.EXTRA_TEXT) }
        Log.i("JournalRun", words); assertTrue(words, "通话结束" in words && "五分钟没有说话" in words)
        waitUntil("the call notice is gone") { notices.none { it.id == 4210 } }
    }

    @Test fun aFinishedTaskIsSaidAndItsNoticeOpensTheChat() {
        val home = AgentRuntime.get(app)
        val chat = home.createSession("帮我算").getString("activeSessionId")
        ui.pressHome(); waitUntil("left") { !com.dshpocket.AppForegroundTracker.isForeground }
        AgentService.launchCloud(app, "慢慢想", null, threadId = chat).let { assertTrue(it.toString(), it.optBoolean("ok")) }
        waitUntil("the notice", 40_000) { notices.any { it.id == 4203 && it.tag == chat } }
        val notice = notices.first { it.id == 4203 && it.tag == chat }.notification
        Log.i("JournalRun", notice.extras.run { getString(Notification.EXTRA_TITLE) + " / " + getCharSequence(Notification.EXTRA_TEXT) })
        assertTrue("想好了，是四十二。" in notice.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        home.createSession("别的对话")
        ui.openNotification()
        val row = ui.wait(Until.findObject(By.textContains("想好了，是四十二")), 8_000); requireNotNull(row) { "not in the shade" }.click()
        waitUntil("Rurea in front") { com.dshpocket.AppForegroundTracker.isForeground }
        waitUntil("the chat it is about") { AgentThreadStore(app).activeSessionId() == chat }
        waitUntil("the notice is gone") { notices.none { it.tag == chat } }
        assertTrue(ui.wait(Until.hasObject(By.textContains("想好了，是四十二")), 20_000))
        SystemClock.sleep(600); ui.executeShellCommand("screencap -p /data/local/tmp/days-ten-chat.png")
    }

    /** The XML parser of Android is not the one of the tests on the computer. */
    @Test fun aTableIsCalculatedReadBackAndCorrectedInPlace() {
        val lane = AgentRuntime.get(app); val own = OwnDocuments { it == "ten-bill.xlsx" }
        File(lane.workspace.root.toFile(), "ten-bill.xlsx").delete(); File(lane.workspace.root.toFile(), "previous-versions").deleteRecursively()
        fun rows(amount: Int) = mapOf("path" to "ten-bill", "replace" to (amount > 2), "sheets" to listOf(mapOf("name" to "账单", "headers" to listOf("东西", "数量", "单价", "小计"),
            "rows" to listOf(listOf("咖啡", amount, 9.9, "=B2*C2"), listOf("牛奶", 3, 13.3, "=B3*C3"), listOf(null, null, "合计", "=SUM(D2:D3)")))))
        fun read() = WorkspaceReadTool(lane.workspace, lane.attachmentStore.workspaceRichReader()).execute(ToolCall("r", "workspace_read", mapOf("path" to "ten-bill.xlsx"))).content
        val made = DocCreateExcelTool(lane.workspace, own).execute(ToolCall("c", "doc_create_excel", rows(2)))
        Log.i("JournalRun", made.deliverable!!.summary + " || " + read().replace('\n', '|'))
        assertTrue(read(), "合计\t59.7" in read() && "D2:D3 =B2*C2" in read())
        File(app.filesDir, "pages").apply { mkdirs() }.resolve("ten-bill.jpg").writeBytes(android.util.Base64.decode(made.images.single().base64Data, 0))
        val again = DocCreateExcelTool(lane.workspace, own).execute(ToolCall("c", "doc_create_excel", rows(5)))
        assertTrue(again.deliverable!!.summary, "已更新原文件" in again.deliverable!!.summary); assertTrue(read(), "合计\t89.4" in read())
        DocEditExcelTool(lane.workspace, own).execute(ToolCall("e", "doc_edit_excel", mapOf("sourcePath" to "ten-bill.xlsx", "outputPath" to "ten-bill.xlsx", "replace" to true,
            "operations" to listOf(mapOf("type" to "set_cell", "sheet" to "账单", "cell" to "B3", "value" to 0)))))
        assertTrue(read(), "合计\t49.5" in read())
        assertEquals(listOf("ten-bill-1.xlsx", "ten-bill-2.xlsx"), File(lane.workspace.root.toFile(), "previous-versions").list()!!.sorted())
        assertFalse(File(lane.workspace.root.toFile(), "ten-bill-2.xlsx").exists())
    }
}
