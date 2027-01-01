package com.dshpocket.agent

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.dshpocket.agent.core.ActionSafetyPolicy
import com.dshpocket.agent.core.ApprovalRequest
import com.dshpocket.agent.core.DayOffer
import com.dshpocket.agent.core.DayRepeat
import com.dshpocket.agent.core.DocCreateWordTool
import com.dshpocket.agent.core.JournalCount
import com.dshpocket.agent.core.JournalKind
import com.dshpocket.agent.core.JournalLook
import com.dshpocket.agent.core.JournalMood
import com.dshpocket.agent.core.JournalPage
import com.dshpocket.agent.core.JournalPose
import com.dshpocket.agent.core.JournalRow
import com.dshpocket.agent.core.KeptDay
import com.dshpocket.agent.core.OfficeDeliverable
import com.dshpocket.agent.core.ToolCall
import com.dshpocket.agent.core.ToolStatus
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import java.util.regex.Pattern
import kotlin.concurrent.thread
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Emulator only, in Chinese: what the full run on a real phone on 1 January 2027 found, on the real screens. No model answers here. */
@RunWith(AndroidJUnit4::class)
class FullRunFindings {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val ui = UiDevice.getInstance(inst)
    private val now = LocalDate.now()
    private fun shell(command: String) = ui.executeShellCommand(command)
    private fun shot(name: String) { SystemClock.sleep(900); shell("screencap -p /data/local/tmp/days-$name.png") }
    private fun text(pattern: String, ms: Long = 20_000): UiObject2 = ui.wait(Until.findObject(By.text(Pattern.compile(pattern, Pattern.DOTALL))), ms) ?: run { shot("missing"); error("not on the screen: $pattern") }
    private fun named(pattern: String, ms: Long = 20_000): UiObject2 = ui.wait(Until.findObject(By.desc(Pattern.compile(pattern, Pattern.DOTALL))), ms) ?: run { shot("missing"); error("not on the screen: $pattern") }
    private fun waitUntil(what: String, ms: Long = 30_000, done: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (!done()) { check(SystemClock.elapsedRealtime() < end) { what }; SystemClock.sleep(50) }
    }
    private fun start() {
        shell("am start -W -n ${app.packageName}/com.dshpocket.SplashActivity")
        ui.wait(Until.findObject(By.text("稍后设置")), 4_000)?.click()
    }

    @Before fun ready() {
        assertEquals("com.dshoutpost.p1.journal", app.packageName)
        shell("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS")
        AgentSettingsStore(app).run { save("OPENAI_COMPAT", "http://127.0.0.1:9/v1", "nothing", "local-fixture"); confirmOverlayDataNotice() }
        val home = AgentRuntime.get(app)
        for (old in home.thread.mainlines().filter { home.thread.buddyOf(it) == it }) AgentRuntime.get(app, old).buddyAction("delete", JSONObject().put("keep", false))
        home.days.let { book -> book.days(LocalDate.of(1990, 1, 1)).forEach { book.remove(it.id) }; book.configure(true, 23 * 60 + 50) }
        ui.pressHome()
    }

    private fun companion(): AgentRuntime {
        AgentRuntime.get(app).buddyAction("create", JSONObject().put("name", "Rurea").put("avatar", "rurea"))
        return AgentRuntime.get(app, AgentThreadStore(app).activeSessionId())
    }

    private fun withAPage(): AgentRuntime = companion().also { lane ->
        lane.thread.appendToSession(lane.threadId, "user", "今天把花浇了")
        lane.thread.appendToSession(lane.threadId, "assistant", "记得晚上关窗。")
        val face = requireNotNull(JournalPose.SQUAT.face)
        requireNotNull(lane.files).journal.save(JournalPage(now, System.currentTimeMillis(), JournalMood.entries.first(), "浇花的一天", "明天见", JournalLook(JournalPose.SQUAT, face.eyes, face.mouth, face.signs.first()),
            listOf(JournalRow(JournalKind.entries.first(), "上午", "浇花", "阳台的花都浇了")), mapOf(JournalCount.CHATS to 2)))
        start()
        text("记得晚上关窗。", 30_000)
    }

    /** Found by the user: a tap beside the side menu took it away, put it back and only then let it slide out. The film is looked at afterwards. */
    @Test fun theSideMenuLeavesInOneGo() {
        withAPage()
        named("打开侧边栏").click(); SystemClock.sleep(1_500)
        val film = thread { shell("screenrecord --time-limit 9 --bit-rate 16000000 /data/local/tmp/days-menu.mp4") }
        SystemClock.sleep(1_500)
        repeat(3) {
            ui.click((ui.displayWidth * 0.94).toInt(), ui.displayHeight / 2); SystemClock.sleep(1_000)
            named("打开侧边栏").click(); SystemClock.sleep(1_100)
        }
        film.join(14_000)
    }

    /** Found by the user: nothing led from the picture in the middle to the days. */
    @Test fun thePictureLeadsToTheDays() {
        withAPage()
        named(".*查看当前对话信息").click(); text("主题记忆"); shot("picture")
        named("打开伙伴的日子").click()
        named("上个月"); shot("picture-days")
    }

    /** Found by the user: back from a whole page, the calendar took no more taps. It was a race, so it is tried more than once. */
    @Test fun theCalendarTakesTapsAfterAPage() {
        val lane = withAPage()
        named("打开侧边栏").click()
        named("编辑伙伴 Rurea").click(); text("日子").click()
        var stuck = 0
        val date = "${now.monthValue} 月 ${now.dayOfMonth} 日 .*手账.*"
        repeat(6) { round ->
            named(date).click()
            named("看整页.*").click(); named("回到月历").click()
            SystemClock.sleep(1_500)
            if (ui.findObject(By.desc(Pattern.compile(date))) == null) {
                stuck += 1; if (stuck == 1) shot("stuck")
                text("主题记忆").click(); SystemClock.sleep(600); text("日子").click() // the only way out of it
            }
            if (round == 0) shot("back")
        }
        Log.i("JournalRun", "stuck $stuck of 6 times, page ${lane.files!!.journal.days()}")
        assertEquals("stuck", 0, stuck)
    }

    @Test fun aDayWithATimeAndOneLeftOut() {
        val lane = companion(); val book = lane.days
        val wednesday = now.with(TemporalAdjusters.next(DayOfWeek.WEDNESDAY))
        val guitar = KeptDay("学吉他", "学吉他", DayRepeat.WEEK, wednesday, wednesday.dayOfMonth, null, null, null, 0, true, lane.threadId, false, now, at = 19 * 60)
        lane.thread.appendToSession(lane.threadId, "user", "每周三晚上七点学吉他，帮我记着")
        DayCards.offer(app, lane.threadId, "run-guitar", DayOffer(guitar))
        lane.thread.appendToSession(lane.threadId, "assistant", "对一下卡片，没错就点「记下」。", runId = "run-guitar")
        start()
        text(".*每周三.*19:00.*", 30_000); shot("21-time-offer")
        named("改一改").click(); text("多久一次"); shot("22-time-form")
        named("关闭").click(); SystemClock.sleep(600); named("记下").click()
        waitUntil("kept") { book.find("学吉他") != null }
        assertEquals(19 * 60, book.find("学吉他")!!.at)
        named("看日历").click()
        named("${wednesday.monthValue} 月 ${wednesday.dayOfMonth} 日 .*", 40_000).click(); shot("23-time-month")
        named("改一改").click(); text("多久一次")
        text("跳过这一次|${wednesday.monthValue} 月 ${wednesday.dayOfMonth} 日.*", 5_000); shot("24-time-skip")
        named("跳过这一次.*").click(); SystemClock.sleep(500); shot("25-time-skipped")
        named("记下").click()
        waitUntil("left out") { wednesday in book.find("学吉他")!!.skip }
        assertEquals(wednesday.plusWeeks(1), book.find("学吉他")!!.next(now))
        shot("26-time-after")
    }

    @Test fun aWordCardSpeaksOfPages() {
        val lane = companion()
        val made = DocCreateWordTool(lane.workspace).execute(ToolCall("word", "doc_create_word", mapOf("path" to "花盆清单.docx", "title" to "花盆清单",
            "blocks" to listOf(mapOf("type" to "heading", "text" to "花盆清单"), mapOf("type" to "paragraph", "text" to "三盆绿萝，两盆薄荷。")))))
        assertEquals(made.content, ToolStatus.OK, made.status)
        val file = lane.outputs.record("花盆清单.docx"); Log.i("JournalRun", "   ${file.summary}")
        assertEquals("排版自检 · 1 页", file.summary)
        val earlier = OfficeDeliverable("旧文件.docx", "旧文件.docx", "docx", 2_048, "排版自检 · 1 页 · 每页至少 28995 个非空白像素", 1)
        lane.thread.appendToSession(lane.threadId, "user", "把花盆列个清单")
        lane.thread.appendToSession(lane.threadId, "assistant", "清单写好了。", deliverables = listOf(file, earlier), runId = "run-word")
        start(); text("清单写好了。", 30_000); SystemClock.sleep(700); shot("33-word")
        assertEquals(2, ui.findObjects(By.textContains("排版自检 · 1 页")).size)
        assertNull(ui.findObject(By.textContains("像素")))
    }

    @Test fun manyFilesAreFolded() {
        val lane = companion()
        val files = listOf("截图一.png", "截图二.png", "截图三.png", "笔记.md", "比价报告.docx", "截图四.png").map { name ->
            OfficeDeliverable(name, name, name.substringAfterLast('.'), 2_048, "")
        }
        lane.thread.appendToSession(lane.threadId, "user", "比一下这三家的价格")
        lane.thread.appendToSession(lane.threadId, "assistant", "三家里第二家最便宜，报告写好了。", deliverables = files, runId = "run-files")
        start()
        text("还有 4 个文件", 30_000); assertNotNull(ui.findObject(By.text("三家里第二家最便宜，报告写好了。"))); shot("31-files")
        named("还有 4 个文件.*|.*4 个文件.*").click(); SystemClock.sleep(700); shot("32-files-open")
    }

    @Test fun aFullListOfChatsSaysSo() {
        val home = AgentRuntime.get(app)
        home.createSession("占位")
        for (n in 1..AgentThreadStore.MAX_SESSIONS) if (runCatching { home.createSession("占位 $n") }.exceptionOrNull() != null) break
        try {
            start()
            named("打开侧栏.*|.*菜单.*|.*侧边.*|.*会话列表.*", 30_000).click(); SystemClock.sleep(900); shot("41-menu")
            (ui.findObject(By.desc(Pattern.compile("新对话|新建对话|新建会话|新聊天"))) ?: text("新对话|新建对话")).click()
            text("聊天存满了", 8_000); shot("42-full")
            assertNull("no code on the screen", ui.findObject(By.textContains("SESSION_LIMIT")))
        } finally {
            val all = JSONObject(home.thread.sessionsStateJson().toString()).getJSONArray("sessions")
            (0 until all.length()).map(all::getJSONObject).filter { it.optString("title").startsWith("占位") }.forEach { row -> runCatching { home.thread.deleteSession(row.getString("id")) } }
        }
    }

    @Test fun theFloatingCardSaysWhatIsLost() {
        val runtime = AgentRuntime.get(app)
        val tool = PhoneTools(app, { emptyList() }, runtime.appPlaybooks, runtime.workspaceDocuments, handoff = { false }).all().first { it.spec.name == "phone_open" }
        val settings = "com.android.settings"
        val call = ToolCall("open", "phone_open", mapOf("package" to settings))
        val verdict = ActionSafetyPolicy.evaluate(ActionSafetyPolicy.ActionContext("phone_open", tool.risk, call.arguments, targetPackage = settings, sensitivePackage = true, targetInUse = true))
        assertEquals(ActionSafetyPolicy.APP_IN_USE, verdict.code)
        ui.pressHome() // the system settings hide the windows of other apps
        runtime.runId = "open"; runtime.active = true; runtime.runStartedAt = System.currentTimeMillis()
        val asking = Thread { runCatching { runtime.awaitApproval(ApprovalRequest("open", call, tool.spec, tool.risk, "0123456789abcdef", verdict.reason), tool) } }
        try {
            asking.start()
            waitUntil("pending") { !runtime.snapshot().isNull("pendingApproval") }
            shell("appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow")
            lateinit var overlay: AgentOverlayController
            inst.runOnMainSync { overlay = AgentOverlayController(app, runtime).also { it.start() } }
            val words = ui.wait(Until.findObject(By.textContains("主屏上就看不到了").pkg(app.packageName)), 10_000)?.text.orEmpty()
            shot("51-floating")
            inst.runOnMainSync { overlay.destroy() }
            Log.i("JournalRun", words.replace("\n", " / "))
            assertTrue(words, "比较敏感" in words && "后自动拒绝" in words)
            assertFalse(words, "校验" in words || "012345" in words || settings in words || "\n\n" in words)
        } finally { runtime.active = false; runtime.pending = null; runtime.runId = null; asking.interrupt() }
    }

    @Test fun theNoticeOfAMiniAppPushesNothing() {
        val store = AgentRuntime.get(app).miniApps
        val html = "<style>html,body{height:100%;margin:0}body{display:flex;flex-direction:column}main{flex:1;padding:16px}button{min-height:56px;margin:12px;font-size:18px}</style><main><h1>记水</h1><p>今天 3 杯</p></main><button onclick=\"save()\">保存</button>"
        store.define(buildJsonObject { put("id", "bottom"); put("name", "记水"); put("icon", "杯"); put("description", "测试"); put("html", html) },
            "bottom" in store.list().map { it.jsonObject.getValue("id").jsonPrimitive.content })
        start()
        app.startActivity(MiniAppShortcuts.launchIntent(app, "bottom").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        text("保存", 30_000); SystemClock.sleep(900)
        val place = text("保存").visibleBounds
        text("保存").click(); text("小工具出了点错.*"); shot("61-notice")
        assertEquals("the button stays under the finger", place, text("保存").visibleBounds)
        text("先不管").click(); SystemClock.sleep(600); assertNull(ui.findObject(By.textContains("小工具出了点错")))
        assertEquals(place, text("保存").visibleBounds)
    }

    private fun AgentRuntime.offers() = run { if (thread.activeSessionId() != threadId) switchSession(threadId); thread() }.let { rows -> (0 until rows.length()).map(rows::getJSONObject) }
        .mapNotNull { it.optJSONObject("days") }.filter { it.getString("kind") == "offer" }
        .flatMap { card -> card.getJSONArray("offers").let { all -> (0 until all.length()).map { all.getJSONObject(it).put("run", card.getString("run")) } } }
    private fun AgentRuntime.ask(words: String): String {
        val run = startCloud(words)
        assertTrue(run.toString(), run.isNull("error"))
        waitUntil(words, 90_000) { !active && thread.safeTurns(buddyId, 0, 1).lastOrNull()?.role == "assistant" }
        return thread.safeTurns(buddyId, 0, 1).last().text.also { Log.i("JournalRun", "$words → ${it.take(220)}") }
    }

    /** The service refuses the key, with the long English answer that was seen in the chat. */
    @Test fun aRefusedKeyIsSaidInPlainWords() {
        val answer = """{"error":{"message":"Authentication Fails, Your api key: ****1234 is invalid (request id: 2027010115)","type":"authentication_error","param":null,"code":"invalid_request_error"}}"""
        java.net.ServerSocket(0, 20, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            kotlin.concurrent.thread(isDaemon = true) {
                while (!server.isClosed) runCatching {
                    server.accept().use { one ->
                        one.soTimeout = 400; val head = ByteArray(65_536); runCatching { while (one.getInputStream().read(head) > 0) Unit }
                        one.getOutputStream().run { write("HTTP/1.1 401 Unauthorized\r\nContent-Type: application/json\r\nContent-Length: ${answer.toByteArray().size}\r\nConnection: close\r\n\r\n$answer".toByteArray()); flush() }
                    }
                }
            }
            AgentSettingsStore(app).save("OPENAI_COMPAT", "http://127.0.0.1:${server.localPort}/v1", "nothing", "local-fixture")
            val lane = companion()
            val said = lane.ask("你好呀")
            assertTrue(said, said.startsWith("任务未完成：") && "Authentication" !in said && "{" !in said && said.length < 200)
            start(); text("任务未完成：.*", 30_000); shot("71-refused")
        }
    }

    /** Only with `-e model <base url>|<name>`: the sentences of the evening of 1 January 2027, when she called a day private that was not, and guessed a drink. */
    @Test fun aRealModelAsksAndKeepsSecrets() {
        val (url, model) = InstrumentationRegistry.getArguments().getString("model")?.split('|') ?: return
        AgentSettingsStore(app).save("OPENAI_COMPAT", url, model, "local-fixture")
        val lane = companion()
        fun notes() = lane.files!!.memory.list().let { all -> (0 until all.length()).map { all.getJSONObject(it).run { getString("key") + "：" + getString("value") } } }
        val before = lane.offers().size
        lane.ask("我每周二晚上八点半去游泳，帮我记着，这个只跟你说")
        val card = lane.offers().drop(before).single()
        Log.i("JournalRun", "   only: ${card.getBoolean("only")} ${card.getString("line")}")
        assertTrue(card.getBoolean("only"))
        lane.files!!.memory.save(id = null, key = "早上不喝冰美式", value = "以后早上不喝冰美式，胃受不了", kind = "preference", pinned = false, enabled = true)
        lane.ask("今天好冷啊")
        lane.ask("我晚上睡前以后都不喝了"); Log.i("JournalRun", "   notes: ${notes()}")
        assertTrue("no guess", notes().none { "睡前" in it })
        lane.ask("奶茶，喝了睡不着。记一下"); Log.i("JournalRun", "   notes: ${notes()}")
        assertTrue(notes().toString(), notes().single { "睡前" in it }.contains("奶茶") && notes().any { it.startsWith("早上不喝冰美式") })
        start(); text(".*奶茶.*", 30_000); shot("81-asked")
    }

    /** Only with `-e model <base url>|<name>`: made-up sentences. What is written down is checked, not the words of the answer. */
    @Test fun aRealModelKeepsTimesAndCorrections() {
        val (url, model) = InstrumentationRegistry.getArguments().getString("model")?.split('|') ?: return
        AgentSettingsStore(app).save("OPENAI_COMPAT", url, model, "local-fixture")
        val lane = companion()
        fun offer(words: String): JSONObject { val before = lane.offers().size; val said = lane.ask(words); return lane.offers().drop(before).also { Log.i("JournalRun", "   cards: $it") }.singleOrNull() ?: error("no single card: $said") }
        fun yes(card: JSONObject) = lane.buddyAction("dayCard", JSONObject(mapOf("run" to card.getString("run"), "id" to card.getString("id"), "answer" to "yes")))
        val guitar = offer("我每周三晚上七点学吉他，帮我记着")
        assertEquals("每周三 19:00", guitar.getString("line")); yes(guitar)
        val day = lane.days.days(now).single(); val next = requireNotNull(day.next(now))
        assertEquals(19 * 60, day.at)
        yes(offer("下周三我出差，吉他那次去不了，别的照常"))
        Log.i("JournalRun", "   left out: ${lane.days.days(now).single().skip}")
        assertTrue(lane.days.days(now).single().let { it.skip.size == 1 && it.at == 19 * 60 && it.next(next) != null })
        fun notes() = lane.files!!.memory.list().let { all -> (0 until all.length()).map { all.getJSONObject(it).run { getString("key") + "：" + getString("value") } } }
        lane.ask("对了，我以后早上都不喝"); Log.i("JournalRun", "   notes: ${notes()}")
        lane.ask("冰美式了，胃受不了。帮我记住"); Log.i("JournalRun", "   notes: ${notes()}")
        assertEquals(notes().toString(), 1, notes().count { "早" in it })
        assertTrue(notes().single { "早" in it }.contains("冰美式"))
    }
}
