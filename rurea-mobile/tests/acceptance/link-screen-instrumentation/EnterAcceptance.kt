package com.dshpocket.agent

import android.app.UiAutomation
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dshpocket.agent.background.BackgroundDisplayBinderProvider
import com.dshpocket.agent.background.BackgroundDisplayController
import com.dshpocket.agent.background.BackgroundModeStore
import com.dshpocket.agent.core.AppPlaybookStore
import com.dshpocket.agent.core.FloatingReplyPrompt
import com.dshpocket.agent.core.FloatingReplyResult
import com.dshpocket.agent.core.ReplyCandidate
import com.dshpocket.agent.core.ScreenGuard
import com.dshpocket.agent.core.ToolCall
import com.dshpocket.agent.core.ToolOutput
import com.dshpocket.agent.core.ToolStatus
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Emulator only, with Chrome: the five faults of the run on the K70, 2 January 2027. */
@RunWith(AndroidJUnit4::class)
class EnterAcceptance {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val ui = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private val controller = BackgroundDisplayController.get(app)
    private val chrome = "com.android.chrome"
    private val server = ServerSocket(0)
    private val host = "127.0.0.1:${server.localPort}"
    private val visited = CopyOnWriteArrayList<String>()
    private val asked = CopyOnWriteArrayList<JSONObject>()
    /** What the scripted model calls, one after the other. Then it answers. */
    private val script = CopyOnWriteArrayList<Pair<String, JSONObject>>()
    /** What happens on the phone just before the model's call with this number. */
    private val meanwhile = java.util.concurrent.ConcurrentHashMap<Int, () -> Unit>()
    /** What the model says, word by word, to the request with this number, whatever the script has next. */
    private val words = java.util.concurrent.ConcurrentHashMap<Int, String>()

    private fun shell(command: String) =
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command)).bufferedReader().use { it.readText().trim() }

    private fun until(label: String, ms: Long = 20_000, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (!ready()) { assertTrue("$label · ${controller.status()} · visited $visited", SystemClock.elapsedRealtime() < end); SystemClock.sleep(100) }
    }

    /** "{发消息}" stands for the number this field had when the model looked last. */
    private fun JSONObject.named(request: JSONObject): JSONObject {
        Regex("\\{(.+)\\}").matchEntire(optString("ref"))?.groupValues?.get(1)?.let { label ->
            val rows = request.getJSONArray("messages")
            val page = (0 until rows.length()).map { rows.getJSONObject(it).optString("content") }.last { "\"controls\"" in it }
                .let { JSONObject(it.substring(it.indexOf('{'), it.lastIndexOf('}') + 1)).getJSONArray("controls") }
            return JSONObject(toString()).put("ref", (0 until page.length()).map(page::getJSONObject).first { it.optString("label") == label }.getString("ref"))
        }
        val name = Regex("\\{(.+)\\}").matchEntire(optString("element"))?.groupValues?.get(1) ?: return this
        val rows = request.getJSONArray("messages")
        val screen = (0 until rows.length()).map { rows.getJSONObject(it) }.last { it.optString("role") == "tool" && "\"elements\"" in it.optString("content") }
            .getString("content").let { JSONObject(it.substring(it.indexOf('{'), it.lastIndexOf('}') + 1)) }.getJSONArray("elements")
        val id = (0 until screen.length()).map(screen::getJSONArray).first { row -> (0 until row.length()).any { row.opt(it) == name } }.getString(0)
        return JSONObject(toString()).put("element", id)
    }

    private fun say(text: String) = Log.i("LinkScreen", text)

    private fun serve(socket: Socket) = socket.use {
        val input = it.getInputStream()
        fun line() = buildString { while (true) { val c = input.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) append(c.toChar()) } }
        val (method, path) = line().split(' ').let { parts -> parts.getOrElse(0) { "" } to parts.getOrElse(1) { "" } }
        var length = 0
        while (true) { val header = line(); if (header.isEmpty()) break; if (header.startsWith("content-length:", true)) length = header.substringAfter(':').trim().toInt() }
        val body = ByteArray(length).also { bytes -> var read = 0; while (read < length) read += input.read(bytes, read, length - read).coerceAtLeast(1) }
        val (type, answer) = if (method == "POST") {
            val request = JSONObject(String(body)).also(asked::add)
            val done = request.getJSONArray("messages").let { rows -> (0 until rows.length()).count { i -> rows.getJSONObject(i).optString("role") == "tool" } }
            meanwhile.remove(done)?.invoke()
            words[asked.size - 1]?.let { text ->
                it.getOutputStream().apply {
                    write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray())
                    fun piece(delta: JSONObject, end: Any) { write(("data: " + JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0)
                        .put("delta", delta).put("finish_reason", end))) + "\n\n").toByteArray()); flush() }
                    text.chunked(5).forEach { part -> piece(JSONObject().put("content", part), JSONObject.NULL); SystemClock.sleep(60) }
                    piece(JSONObject(), "stop"); write("data: [DONE]\n\n".toByteArray()); flush()
                }
                return@use
            }
            val next = script.getOrNull(done)?.let { (tool, arguments) -> tool to arguments.named(request) }
            val delta = if (next == null) JSONObject().put("content", "做完了。") else JSONObject().put("tool_calls", JSONArray().put(JSONObject()
                .put("index", 0).put("id", "call-$done").put("type", "function")
                .put("function", JSONObject().put("name", next.first).put("arguments", next.second.toString()))))
            "text/event-stream" to "data: " + JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", delta)
                .put("finish_reason", if (next == null) "stop" else "tool_calls"))) + "\n\ndata: [DONE]\n\n"
        } else {
            visited += path
            "text/html; charset=utf-8" to if (path == "/batches") BATCHES else if (path == "/novel") NOVEL else if (path == "/garden") GARDEN else "<!doctype html><meta name=viewport content='width=device-width'><title>page</title><h1>page ${path.substringBefore('?')}</h1>" +
                "<form action=/found><input type=search name=q id=search_box placeholder=搜索 style='font-size:24px'></form>" +
                "<form action=/sent><input name=t id=chat_box placeholder=发消息 style='font-size:24px'></form>" +
                (if (path == "/prices") "<p>玫瑰 · 一束 38 元<p>百合 · 一束 41 元" else "") +
                (if (path != "/long") "" else (1..60).joinToString("") { "<p>第 $it 行</p>" } + "<p id=more></p><script>let n=0;addEventListener('scroll',()=>{" +
                    "if(scrollY+innerHeight>=document.documentElement.scrollHeight-20&&n<1){n++;more.textContent='又来了一行'}});" +
                    "setInterval(()=>{search_box.placeholder='看到 '+innerWidth+'x'+innerHeight+' 在 '+Math.round(scrollY)},50)</script>")
        }
        val bytes = answer.toByteArray()
        it.getOutputStream().apply {
            write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
            write(bytes); flush()
        }
    }

    @Before fun connect() {
        assertEquals("com.dshoutpost.p1.linkscreen", app.packageName)
        thread(isDaemon = true) { while (!server.isClosed) runCatching { val s = server.accept(); thread(isDaemon = true) { runCatching { serve(s) } } } }
        shell("settings put secure enabled_accessibility_services ${app.packageName}/com.dshpocket.agent.OutpostAccessibilityService")
        shell("settings put secure accessibility_enabled 1")
        until("accessibility") { OutpostAccessibilityService.instance != null }
        AgentSettingsStore(app).apply { save("openai_compat", "http://$host/v1", "scripted", "none"); setApprovalMode("full_access") }
    }

    private fun backgroundScreen() {
        val registration = requireNotNull(BackgroundDisplayBinderProvider.armPendingToken(app))
        val launch = controller.buildDaemonLaunchCommand(app.packageName, app.applicationInfo.sourceDir, registration.authority, registration.token)
        val pipes = ui.executeShellCommandRw("sh")
        ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).bufferedWriter().use { it.write(launch); it.newLine() }
        ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use { it.readBytes() }
        requireNotNull(registration.await(12_000)) { "helper" }
        controller.start(false)
        until("background screen") { controller.activeDisplayId() > 0 && controller.status().optBoolean("frameAvailable") }
    }

    @After fun restore() {
        PhoneBridge.endRun()
        controller.stop()
        server.close()
        shell("am force-stop $chrome")
        shell("settings delete secure enabled_accessibility_services")
        shell("settings put secure accessibility_enabled 0")
    }

    private val runtime get() = AgentRuntime.get(app)
    private val typing by lazy { phoneTools().first { it.spec.name == "phone_type" } }
    private fun phoneTools() = PhoneTools(app, { emptyList() }, AppPlaybookStore(File(app.cacheDir, "enter-playbooks")), runtime.workspaceDocuments, HandoffGate { true }).all()

    /** What the real rule says about typing [text] into the field called [name], and what happens when it is done. */
    private fun type(name: String, text: String, submit: Boolean = true, tries: Int = 4): Pair<String, ToolOutput> {
        ScreenGuard.beginModelTurn()
        val screen = PhoneBridge.stableSnapshot()
        PhoneBridge.publishScreen(screen)
        val field = requireNotNull(screen.elements.firstOrNull { it.editable && name in listOf(it.text, it.description, it.hintText, it.resourceId.substringAfterLast('/')) }) {
            "$name not in " + screen.elements.filter { it.editable }.map { listOf(it.text, it.hintText, it.resourceId) } }
        val call = ToolCall("type-${SystemClock.elapsedRealtime()}", "phone_type", mapOf("element" to field.id, "text" to text, "submit" to submit))
        val verdict = runtime.evaluateActionSafety(typing, call)
        val output = typing.execute(call, verdict)
        say("$name <- $text: ${verdict.tier}/${verdict.code} · ${output.status} ${output.content.take(260)}")
        // A page that is still moving has to be looked at again, as the model is told. Nothing was typed.
        if (output.content.startsWith("STALE_") && tries > 1) { SystemClock.sleep(1_000); return type(name, text, submit, tries - 1) }
        return "${verdict.tier}/${verdict.code}" to output
    }

    private fun enterPage(display: Int) {
        shell("am start -W --display $display -n ${inst.context.packageName}/com.dshpocket.agent.EnterPage")
        until("practice page") { PhoneBridge.snapshot().packageName == inst.context.packageName }
        SystemClock.sleep(1_000)
        shell("logcat -c")
    }
    private fun entered() = shell("logcat -d -v raw -s EnterPage").lines().filter { it.startsWith("ENTER") }.map { it.removePrefix("ENTER ") }

    private fun nativeFields(display: Int) {
        enterPage(display)
        type("搜索商品", "雨伞", submit = false).let { assertEquals(it.second.content, ToolStatus.OK, it.second.status) }
        assertEquals("typing alone hands nothing over", emptyList<String>(), entered())
        type("搜索商品", "雨伞").let { assertEquals("AUTONOMOUS/FULL_ACCESS_AUTONOMOUS", it.first); assertEquals(it.second.content, ToolStatus.OK, it.second.status) }
        assertEquals(listOf("搜索商品 雨伞"), entered())
        // The verdict here is "ask". Carrying it out is what follows a yes on the card.
        type("发消息", "早点到").let { assertEquals("REQUIRE_APPROVAL/ENTER_APPROVAL", it.first); assertEquals(it.second.content, ToolStatus.OK, it.second.status) }
        assertEquals(listOf("搜索商品 雨伞", "发消息 早点到"), entered())
        type("备注", "无事发生").second.let { assertEquals(ToolStatus.ERROR, it.status); assertTrue(it.content, it.content.startsWith("ENTER_UNCONFIRMED")) }
    }

    @Test fun enterInNativeFieldsOnTheMainScreen() {
        BackgroundModeStore(app).setEnabled(false)
        nativeFields(0)
    }

    @Test fun enterInNativeFieldsOnTheBackgroundScreen() {
        backgroundScreen(); PhoneBridge.beginRun(true)
        nativeFields(controller.activeDisplayId())
    }

    private fun web(display: Int) {
        shell("am start -W --display $display -a android.intent.action.VIEW -d http://$host/start -p $chrome")
        until("the page") { "/start" in visited && PhoneBridge.snapshot().elements.any { it.editable && "search_box" in it.resourceId } }
        SystemClock.sleep(1_000)
        type("search_box", "umbrella").let { assertEquals("AUTONOMOUS/FULL_ACCESS_AUTONOMOUS", it.first); assertEquals(it.second.content, ToolStatus.OK, it.second.status) }
        until("searched") { visited.any { it.startsWith("/found?q=umbrella") } }
        SystemClock.sleep(1_500)
        type("chat_box", "hello").let { assertEquals("REQUIRE_APPROVAL/ENTER_APPROVAL", it.first); assertEquals(it.second.content, ToolStatus.OK, it.second.status) }
        until("sent") { visited.any { it.startsWith("/sent?t=hello") } }
        assertEquals("sent once", 1, visited.count { it.startsWith("/sent") })
        SystemClock.sleep(1_500)
        type("url_bar", "$host/typed").let { assertEquals("AUTONOMOUS/FULL_ACCESS_AUTONOMOUS", it.first); assertEquals(it.second.content, ToolStatus.OK, it.second.status) }
        until("the typed address") { "/typed" in visited }
    }

    @Test fun enterInChromeOnTheMainScreen() { BackgroundModeStore(app).setEnabled(false); web(0) }

    @Test fun enterInChromeOnTheBackgroundScreen() { backgroundScreen(); PhoneBridge.beginRun(true); web(controller.activeDisplayId()) }

    private fun run(goal: String): AgentRuntime {
        val runtime = AgentRuntime.get(app, AgentRuntime.get(app).createSession("enter").getString("activeSessionId"))
        runtime.startCloud(goal)
        return runtime
    }

    private fun AgentRuntime.card(): JSONObject? {
        until("the card or the end", 40_000) { !snapshot().isNull("pendingApproval") || !hasActiveRun() }
        return snapshot().optJSONObject("pendingApproval").also { say("card ${it?.toString()?.take(500)}") }
    }

    private fun receipts() = asked.last().getJSONArray("messages").let { m -> (0 until m.length()).map(m::getJSONObject) }
        .filter { it.optString("role") == "tool" }.map { it.getString("content") }.onEach { say("receipt ${it.take(240)}") }

    @Test fun aLinkThatCannotBeOpenedAsksNobody() {
        AgentSettingsStore(app).setApprovalMode("balanced")
        BackgroundModeStore(app).setEnabled(false)
        script += "use_pack" to JSONObject().put("pack", "phone")
        script += "app_shortcut_open" to JSONObject().put("package", chrome).put("url", "http://$host/menu")
        script += "app_shortcut_open" to JSONObject().put("package", "com.example.missing").put("url", "https://example.com/menu")
        script += "phone_open_url" to JSONObject().put("url", "javascript:alert(1)")
        val runtime = run("用 Chrome 打开菜单")
        assertEquals("no card", null, runtime.card())
        val said = receipts()
        assertTrue(said.toString(), "SHORTCUT_REJECTED" in said[1] && "phone_open_url" in said[1])
        assertTrue(said.toString(), "APP_NOT_INSTALLED" in said[2])
        assertEquals(emptyList<String>(), visited.filter { "favicon" !in it })
    }

    /** Seen on the vivo: a toolbar came late, and the card asked about "工具箱" instead of "发消息". */
    @Test fun aPageThatMovedIsLookedAtAgainBeforeTheUserIsAsked() {
        BackgroundModeStore(app).setEnabled(false)
        val page = "${inst.context.packageName}/com.dshpocket.agent.EnterPage"
        script += "use_pack" to JSONObject().put("pack", "phone")
        script += "phone_screen" to JSONObject()
        script += "phone_type" to JSONObject().put("element", "{发消息}").put("text", "早点到").put("submit", true)
        script += "phone_screen" to JSONObject()
        script += "phone_type" to JSONObject().put("element", "{发消息}").put("text", "早点到").put("submit", true)
        meanwhile[1] = { enterPage(0) }
        meanwhile[2] = { shell("am start --activity-single-top -n $page"); SystemClock.sleep(1_500) }
        val runtime = run("给店员发一句早点到")
        val card = requireNotNull(runtime.card())
        assertEquals("one look too old, then the right name", 5, asked.size)
        assertTrue(card.toString(), "发消息" in card.toString() && "工具箱" !in card.toString())
        assertEquals(emptyList<String>(), entered())
        runtime.decide(card.getString("callId"), card.getString("digest"), true)
        until("the end", 40_000) { !runtime.hasActiveRun() }
        assertTrue(receipts()[2], receipts()[2].let { "STALE_SCREEN" in it && "was not asked" in it })
        assertEquals(listOf("发消息 早点到"), entered())
    }

    private fun tool(name: String, vararg arguments: Pair<String, Any>): ToolOutput {
        ScreenGuard.beginModelTurn()
        PhoneBridge.publishScreen(PhoneBridge.stableSnapshot())
        val tool = phoneTools().first { it.spec.name == name }
        return tool.execute(ToolCall("$name-${SystemClock.elapsedRealtime()}", name, mapOf(*arguments))).also { say("$name ${it.status} ${it.content.take(160)}") }
    }

    private fun keep(name: String, bytes: ByteArray) = File(app.getExternalFilesDir(null), name).writeBytes(bytes)

    /** Seen on the K70: a scroll put a "6" into the message field, and no picture could be taken. */
    @Test fun theOpenKeyboardIsLeftAlone() {
        BackgroundModeStore(app).setEnabled(false)
        shell("settings put secure show_ime_with_hard_keyboard 1")
        enterPage(0)
        fun field() = PhoneBridge.stableSnapshot().elements.first { it.editable && it.hintText == "发消息" }
        fun text() = field().let { if (it.text == it.hintText) "" else it.text }
        val service = requireNotNull(OutpostAccessibilityService.instance)
        shell("input tap ${field().bounds.centerX()} ${field().bounds.centerY()}")
        until("keyboard") { service.keyboardUp() }
        SystemClock.sleep(1_000)
        for (way in listOf("down", "up", "down")) tool("phone_scroll", "direction" to way).let { assertEquals(it.content, ToolStatus.OK, it.status); assertTrue(it.content, "gesture" in it.content) }
        assertTrue("still open", service.keyboardUp())
        assertEquals("nothing was typed", "", text())
        val (width, height) = requireNotNull(service.resolveDisplaySize(0))
        assertEquals("a touch on a key", OutpostAccessibilityService.KEYBOARD_IN_THE_WAY, service.dispatchTouch(width / 2f, height * .85f, width / 2f, height * .85f, 60, 0))
        assertEquals("", text())
        val shot = tool("phone_screenshot")
        assertEquals(shot.content, ToolStatus.OK, shot.status)
        // The same swipe as before the repair, to see that this check would notice.
        shell("input swipe ${width / 2} ${(height * .72).toInt()} ${width / 2} ${(height * .28).toInt()} 350"); SystemClock.sleep(800)
        say("the old swipe leaves: '${text()}'")
        shell("input tap ${width / 2} ${(height * .85).toInt()}"); SystemClock.sleep(800)
        say("a tap on a key leaves: '${text()}'")
        assertTrue("the keyboard takes touches there", text().isNotEmpty())
    }

    /** While waking on demand was on, a task for the main screen went to the background one. */
    @Test fun theMainScreenTheUserNamedIsUsed() {
        backgroundScreen()
        BackgroundModeStore(app).setEnabled(true)
        script += "use_pack" to JSONObject().put("pack", "phone")
        script += "phone_open_url" to JSONObject().put("url", "http://$host/garden")
        script += "phone_wait_for" to JSONObject().put("expectText", "page /garden").put("timeoutSeconds", 15)
        val runtime = run("用 Chrome 在主屏打开 http://$host/garden")
        assertEquals(null, runtime.card())
        until("the end") { !runtime.hasActiveRun() }
        receipts().let {
            say(it.toString().take(900))
            assertTrue(it[1], "手机主屏" in it[1])
            assertTrue(it[2], "TEXT_FOUND" in it[2] && "\"displayId\":0" in it[2])
        }
        // What the user says next names no screen, but the page is there.
        script.clear()
        script += "phone_screen" to JSONObject()
        asked.clear()
        runtime.startCloud("页面上写了什么？")
        until("the second answer", 40_000) { asked.size >= 2 && !runtime.hasActiveRun() }
        val second = receipts().last()
        assertTrue(second.take(400), "\"displayId\":0" in second && "page /garden" in second)
        // And back again when it is named. Chrome is not taken off the user's screen, so they leave it first.
        shell("input keyevent KEYCODE_HOME"); SystemClock.sleep(1_500)
        script.clear()
        script += "phone_open_url" to JSONObject().put("url", "http://$host/pond")
        asked.clear()
        runtime.startCloud("再到后台屏打开 http://$host/pond")
        until("the third answer", 40_000) { asked.size >= 2 && !runtime.hasActiveRun() }
        val third = receipts().last()
        assertTrue(third, "已在后台屏" in third)
    }

    /** A blinking cursor froze the small window in the chat. The pictures are for the eye: the second one has to show 工具箱 and 菜单. */
    @Test fun theSmallWindowFollowsTheBackgroundScreen() {
        backgroundScreen()
        BackgroundModeStore(app).setEnabled(true)
        val display = controller.activeDisplayId()
        val page = "${inst.context.packageName}/com.dshpocket.agent.EnterPage"
        shell("am start -W --display 0 -n ${app.packageName}/com.dshpocket.SplashActivity")
        SystemClock.sleep(6_000)
        shell("am start -W --display $display -n $page")
        PhoneBridge.beginRun(true)
        until("practice page") { PhoneBridge.snapshot().packageName == inst.context.packageName }
        val field = PhoneBridge.snapshot().elements.first { it.editable }
        assertEquals("OK", PhoneBridge.backgroundTap(display, field.bounds.centerX(), field.bounds.centerY()))
        PhoneBridge.endRun()
        SystemClock.sleep(9_000)
        fun picture(name: String) = keep(name, java.io.ByteArrayOutputStream().also { ui.takeScreenshot().compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray())
        picture("window-before.jpg")
        shell("am start --activity-single-top --display $display -n $page"); SystemClock.sleep(4_000)
        picture("window-after.jpg")
    }

    /** Edge tells no name of a field. The card then said what was typed in it. */
    @Test fun aFieldWithoutANameIsNotCalledByItsContent() {
        BackgroundModeStore(app).setEnabled(false)
        enterPage(0)
        script += "use_pack" to JSONObject().put("pack", "phone")
        script += "phone_screen" to JSONObject()
        script += "phone_type" to JSONObject().put("element", "{周三开门吗}").put("text", "周三开门吗").put("submit", true)
        meanwhile[1] = { enterPage(0) }
        val runtime = run("留言")
        val rows = requireNotNull(runtime.card()).getJSONObject("target").getJSONArray("rows").let { r -> (0 until r.length()).map(r::getJSONObject).map { it.getString("label") to it.getString("value") } }
        assertEquals(listOf("输入到" to "一个没有名字的输入框", "框里已经写着" to "周三开门吗", "旁边写着" to "给店员留言"), rows.take(3))
        runtime.stop("test")
    }

    /** Rurea's own browser had no Enter, so the model put the address of the results together by itself. */
    @Test fun enterInRureasOwnBrowser() {
        BackgroundModeStore(app).setEnabled(false)
        script += "use_pack" to JSONObject().put("pack", "browser")
        script += "browser_open" to JSONObject().put("url", "http://$host/start")
        script += "browser_read_page" to JSONObject()
        script += "browser_type" to JSONObject().put("ref", "{搜索}").put("text", "绣球").put("submit", true)
        script += "browser_read_page" to JSONObject()
        script += "browser_type" to JSONObject().put("ref", "{发消息}").put("text", "早点到").put("submit", true)
        script += "browser_read_page" to JSONObject()
        val runtime = run("在网页里搜绣球，再留言")
        val card = runtime.card()
        say("browser " + receipts().joinToString("\n") { it.take(400) })
        assertTrue("searched without a card: $visited", visited.any { it.startsWith("/found?q=") })
        assertTrue("nothing sent yet: $visited", visited.none { it.startsWith("/sent") })
        requireNotNull(card).let { assertTrue(it.toString(), "这里不是搜索框" in it.getString("reason")); runtime.decide(it.getString("callId"), it.getString("digest"), true) }
        until("sent") { visited.any { it.startsWith("/sent?t=") } }
        until("the end", 40_000) { !runtime.hasActiveRun() }
        assertEquals("sent once", 1, visited.count { it.startsWith("/sent") })
    }

    /** Seen in Edge on the K70: a price list with the keyboard open was taken for a payment page. */
    @Test fun aPriceListWithTheKeyboardOpenIsNoPayment() {
        BackgroundModeStore(app).setEnabled(false)
        shell("settings put secure show_ime_with_hard_keyboard 1")
        shell("am start -W -a android.intent.action.VIEW -d http://$host/prices -p $chrome")
        until("the page") { PhoneBridge.snapshot().elements.any { it.editable && "chat_box" in it.resourceId } }
        SystemClock.sleep(1_000)
        val service = requireNotNull(OutpostAccessibilityService.instance)
        val field = PhoneBridge.snapshot().elements.first { it.editable && "chat_box" in it.resourceId }
        shell("input tap ${field.bounds.centerX()} ${field.bounds.centerY()}")
        until("keyboard") { service.keyboardUp() }
        SystemClock.sleep(2_500)
        val screen = PhoneBridge.stableSnapshot()
        val bar = screen.elements.filter { it.fillBar }
        say("bar ${bar.map { "${it.resourceId}|${it.description}|${it.actionablePayment}" }} reason ${screen.sensitiveReason}")
        keep("prices.jpg", java.io.ByteArrayOutputStream().also { ui.takeScreenshot().compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray())
        assertTrue("the prices are on the screen", screen.elements.any { "38 元" in it.text })
        assertEquals(null, screen.sensitiveReason)
        // The same screen as it was judged before the repair, to see that this check would notice.
        val before = com.dshpocket.agent.core.ScreenSensitivity.classify(chrome, app.packageName, false, screen.elements.map {
            com.dshpocket.agent.core.ScreenSensitivity.Node(it.text, if (it.actionablePayment) "显示已保存的付款方式" else it.description, clickable = it.clickable) })
        say("before the repair: ${before.sensitiveReason}")
        assertTrue("nothing in the page is the bar", bar.none { "元" in it.text || it.editable })
        org.junit.Assume.assumeTrue("this browser shows no payment button there", bar.any { it.actionablePayment })
        assertEquals("the button itself stays closed", ToolStatus.DENIED, tool("phone_tap", "element" to bar.first { it.actionablePayment }.id).status)
    }

    /** Seen on the K70: the answer was there, was gone at once, and came back some steps later. The pictures are for the eye. */
    @Test fun anAnswerThatIsCheckedStaysInPlace() {
        BackgroundModeStore(app).setEnabled(false)
        val claim = "绣球一束 68 元，还有 7 束。页面上写着本周营业到周日，周一休息，要买的话周日之前去比较稳妥。店里没有别的花。"
        val last = "绣球一束 68 元，还有 7 束。页面上写着本周营业到周日。我只看了这一页，别的花没看到，不等于店里没有。"
        script += "use_pack" to JSONObject().put("pack", "browser")
        script += "browser_open" to JSONObject().put("url", "http://$host/start")
        script += "browser_read_page" to JSONObject()
        repeat(2) { script += "browser_read_page" to JSONObject() }
        fun picture(name: String) = keep(name, java.io.ByteArrayOutputStream().also { ui.takeScreenshot().compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray())
        words[3] = claim
        meanwhile[3] = { SystemClock.sleep(1_500); picture("check-1.jpg"); SystemClock.sleep(1_500) }
        meanwhile[4] = { SystemClock.sleep(1_000); picture("check-2.jpg") }
        words[6] = last
        val runtime = AgentRuntime.get(app, AgentRuntime.get(app).createSession("enter").getString("activeSessionId"))
        shell("am start -W -n ${app.packageName}/com.dshpocket.SplashActivity")
        SystemClock.sleep(7_000)
        val film = thread { shell("screenrecord --bit-rate 8000000 --time-limit 25 /data/local/tmp/check.mp4") }
        SystemClock.sleep(1_000)
        asked.clear() // The app itself asked a few things while it opened.
        runtime.startCloud("看看这家花店有什么")
        until("the end", 40_000) { asked.size == 7 && !runtime.hasActiveRun() }
        SystemClock.sleep(1_500); picture("check-3.jpg")
        film.join()
        assertEquals(1, runtime.snapshot().optInt("repliesRejected"))
    }

    /** Nobody looks at the browser while she works in it. The page had no height then, and scrolling moved nothing. */
    @Test fun aPageNobodyLooksAtCanBeScrolled() {
        BackgroundModeStore(app).setEnabled(false)
        script += "use_pack" to JSONObject().put("pack", "browser")
        script += "browser_open" to JSONObject().put("url", "http://$host/long")
        script += "browser_read_page" to JSONObject()
        repeat(8) { script += "browser_scroll" to JSONObject().put("direction", "down") }
        script += "browser_read_page" to JSONObject()
        val runtime = run("看看这一页有什么")
        until("the end", 40_000) { asked.size >= 13 && !runtime.hasActiveRun() }
        val pages = receipts().filter { "\"controls\"" in it }.map(::JSONObject)
        val seen = pages.map { it.getJSONArray("controls").getJSONObject(0).getString("label") }
        say("seen $seen whole ${pages.map { it.optBoolean("whole") }} more ${pages.map { "又来了一行" in it.getString("text") }}")
        assertTrue(seen.toString(), !seen[0].startsWith("看到 0x") && "x0 " !in seen[0] && seen[0] != seen[1])
        assertEquals(listOf(false, true), pages.map { it.optBoolean("whole") })
        assertTrue("what comes late was loaded", "又来了一行" in pages[1].getString("text"))
    }

    /** Sixty rows that come twenty at a time, a moment after the end is reached: a scroll tells when to read again and when to stop. */
    @Test fun aScrollTellsWhenThereIsNothingMore() {
        BackgroundModeStore(app).setEnabled(false)
        script += "use_pack" to JSONObject().put("pack", "browser")
        script += "browser_open" to JSONObject().put("url", "http://$host/batches")
        script += "browser_read_page" to JSONObject()
        repeat(12) { script += "browser_scroll" to JSONObject().put("direction", "down") }
        script += "browser_read_page" to JSONObject()
        script += "browser_scroll" to JSONObject().put("direction", "down")
        words[17] = "第 57 条的暗号是蓝风铃，一共 60 条。页面上没有其他按钮。"
        val runtime = run("看看这一页有什么")
        until("the end", 60_000) { asked.size >= 18 && !runtime.hasActiveRun() }
        val scrolls = receipts().filter { "\"screensBelow\"" in it }.map(::JSONObject)
        say("scrolls " + scrolls.joinToString { "${it.getBoolean("atEnd")}/${it.getDouble("screensBelow")}/${it.getBoolean("newText")}" })
        assertEquals(13, scrolls.size)
        assertFalse("nothing new on the first screens", scrolls[0].getBoolean("newText"))
        val came = scrolls.indexOfFirst { it.getBoolean("newText") }
        assertTrue("waited for the next rows", came > 0 && !scrolls[came].getBoolean("atEnd"))
        val end = scrolls.indexOfFirst { it.getBoolean("atEnd") }
        assertTrue("no end before the last rows are there", scrolls.drop(end).all { it.getBoolean("atEnd") } && scrolls.none { it.has("grew") })
        assertTrue("the end, with rows nobody read", scrolls[11].getBoolean("atEnd") && scrolls[11].getBoolean("newText") && !scrolls[11].has("whole"))
        assertTrue("the end, and all of it read", scrolls[12].getBoolean("atEnd") && !scrolls[12].getBoolean("newText") && scrolls[12].getBoolean("whole"))
        assertEquals("the answer is taken", 0, runtime.snapshot().optInt("repliesRejected"))
    }

    /** Only with "-e real": it took a dozen scrolls and as many readings when a scroll only answered "ok". */
    @Test fun aRealModelStopsAtTheEndOfAPage() {
        val address = InstrumentationRegistry.getArguments().getString("real")
        org.junit.Assume.assumeTrue("no real model", address != null)
        AgentSettingsStore(app).save("openai_compat", address!!, InstrumentationRegistry.getArguments().getString("model")!!, "none")
        BackgroundModeStore(app).setEnabled(false)
        val runtime = run("用你自带的浏览器打开 http://$host/batches ，往下翻到底，告诉我第 57 条里的暗号是什么，一共有多少条。")
        until("the end", 100_000) { !runtime.hasActiveRun() }
        val events = runtime.snapshot().optJSONArray("events") ?: JSONArray()
        val steps = (0 until events.length()).map(events::getJSONObject).filter { it.optString("type") == "tool_finished" }.map { it.optString("toolName") }
        say("scrolled ${steps.count { it == "browser_scroll" }} read ${steps.count { it == "browser_read_page" }} $steps")
        assertTrue(steps.toString(), steps.count { it == "browser_read_page" } <= 5)
    }

    /** More links than were ever named before, and behind them a section that is folded up: it can be seen and opened. */
    @Test fun aSectionBehindManyLinksCanBeOpened() {
        BackgroundModeStore(app).setEnabled(false)
        script += "use_pack" to JSONObject().put("pack", "browser")
        script += "browser_open" to JSONObject().put("url", "http://$host/garden")
        script += "browser_read_page" to JSONObject().put("part", 99)
        script += "browser_click" to JSONObject().put("ref", "{外部链接}")
        script += "browser_read_page" to JSONObject().put("part", 99)
        script += "browser_scroll" to JSONObject().put("direction", "end")
        script += "browser_open" to JSONObject().put("url", "http://$host/batches")
        script += "browser_scroll" to JSONObject().put("direction", "end")
        script += "browser_read_page" to JSONObject()
        val runtime = run("看看这一页有什么")
        until("the end", 60_000) { asked.size >= 10 && !runtime.hasActiveRun() }
        val said = receipts()
        val before = JSONObject(said[2]); val after = JSONObject(said[4])
        say("garden ${before.getInt("parts")} parts, unread ${before.optJSONArray("unread")}, end ${said[5]}, rows ${said[7]}")
        assertTrue(said[3], said[3] == "{\"ok\":true}")
        assertFalse("深蓝色的灯" in before.getString("text"))
        assertTrue("the section is open", "深蓝色的灯" in after.getString("text"))
        assertTrue("further down" in before.getJSONArray("unread").toString() && "picture" in before.getJSONArray("unread").toString())
        JSONObject(said[5]).let { assertTrue("one call to the end, and a picture that came late is nothing new: $it", it.getBoolean("atEnd")) }
        JSONObject(said[7]).let { assertTrue("one call through all that loads: $it", it.getBoolean("atEnd") && it.getBoolean("newText")) }
        assertTrue("第 60 条" in said[8])
    }

    /** Only with "-e real": it scrolled eight screens after all was read, and could not open the last section. */
    @Test fun aRealModelReadsAnArticleWithSections() {
        val address = InstrumentationRegistry.getArguments().getString("real")
        org.junit.Assume.assumeTrue("no real model", address != null)
        AgentSettingsStore(app).save("openai_compat", address!!, InstrumentationRegistry.getArguments().getString("model")!!, "none")
        BackgroundModeStore(app).setEnabled(false)
        val runtime = run("用你自带的浏览器打开 http://$host/garden ，把文章读完，用两句话说说主要内容，再告诉我最后一节讲什么。")
        until("the end", 110_000) { !runtime.hasActiveRun() }
        val events = runtime.snapshot().optJSONArray("events") ?: JSONArray()
        val steps = (0 until events.length()).map(events::getJSONObject).filter { it.optString("type") == "tool_finished" }.map { it.optString("toolName") }
        say("steps scrolled ${steps.count { it == "browser_scroll" }} read ${steps.count { it == "browser_read_page" }} $steps")
        assertTrue(steps.toString(), steps.count { it == "browser_scroll" } <= 3)
    }

    /** An article of about 50000 characters: it is read to its end, and the link down there can be pressed. */
    @Test fun aLongArticleIsReadToItsEnd() {
        BackgroundModeStore(app).setEnabled(false)
        script += "use_pack" to JSONObject().put("pack", "browser")
        script += "browser_open" to JSONObject().put("url", "http://$host/novel")
        script += "browser_read_page" to JSONObject()
        for (part in 2..4) script += "browser_read_page" to JSONObject().put("part", part)
        script += "browser_click" to JSONObject().put("ref", "{下一篇}")
        script += "browser_read_page" to JSONObject()
        val runtime = run("把这一篇读完，再点下一篇")
        until("the end", 60_000) { asked.size >= 9 && !runtime.hasActiveRun() }
        // What the model itself was given, which is cut when it is too long.
        // Older ones are shortened later when its window is small, so each is taken from the request that brought it.
        val parts = asked.mapNotNull { request -> request.getJSONArray("messages").let { it.getJSONObject(it.length() - 1) }.takeIf { it.optString("role") == "tool" }
            ?.optString("content")?.takeIf { "\"parts\"" in it } }.map(::JSONObject)
        say("parts ${parts.map { it.getInt("part") to it.toString().length }} whole ${parts.map { it.optBoolean("whole") }} next ${parts.map { it.optInt("nextPart") }}")
        val days = parts.flatMap { part -> Regex("第 (\\d+) 天").findAll(part.getString("text")).map { it.groupValues[1].toInt() } }
        assertEquals((1..3000).toList(), days)
        assertEquals(listOf(4, 4, 4, 4), parts.map { it.getInt("parts") })
        assertTrue("the last words", "蓝风铃" in parts.last().getString("text"))
        assertTrue("it was not scrolled to its end, so more could load there", parts.none { it.has("whole") })
        until("the next page") { "/next" in visited }
    }

    /** Only with "-e real": does a real model read on by itself? */
    @Test fun aRealModelReadsALongArticle() {
        val address = InstrumentationRegistry.getArguments().getString("real")
        org.junit.Assume.assumeTrue("no real model", address != null)
        AgentSettingsStore(app).save("openai_compat", address!!, InstrumentationRegistry.getArguments().getString("model")!!, "none")
        BackgroundModeStore(app).setEnabled(false)
        val runtime = run("用你自带的浏览器打开 http://$host/novel ，把全文读完，告诉我结尾写的暗号是什么，然后点开“下一篇”。")
        until("the end", 100_000) { !runtime.hasActiveRun() }
        val events = runtime.snapshot().optJSONArray("events") ?: JSONArray()
        say("steps " + (0 until events.length()).map(events::getJSONObject).filter { it.optString("type") == "tool_finished" }.map { it.optString("toolName") } + " visited ${visited.filter { "favicon" !in it }}")
        assertTrue(visited.toString(), "/next" in visited)
    }

    /** The same page, read whole: what is said about the page itself is not taken back. */
    @Test fun aPageReadWholeNeedsNoSecondLook() {
        BackgroundModeStore(app).setEnabled(false)
        script += "use_pack" to JSONObject().put("pack", "browser")
        script += "browser_open" to JSONObject().put("url", "http://$host/start")
        script += "browser_read_page" to JSONObject()
        words[3] = "这页有两个输入框。页面上没有其他按钮或链接，也没有下单入口。"
        val runtime = run("看看这一页有什么")
        until("the end", 40_000) { asked.size >= 4 && !runtime.hasActiveRun() }
        assertTrue(receipts().last(), "\"whole\":true" in receipts().last())
        assertEquals("answered at once", 4, asked.size)
        assertEquals(0, runtime.snapshot().optInt("repliesRejected"))
    }

    @Test fun theBackgroundScreenTheUserNamedIsUsed() {
        backgroundScreen(); BackgroundModeStore(app).setEnabled(true)
        script += "use_pack" to JSONObject().put("pack", "browser")
        script += "browser_open" to JSONObject().put("url", "http://$host/garden")
        script += "use_pack" to JSONObject().put("pack", "phone")
        script += "phone_open_url" to JSONObject().put("url", "http://$host/garden")
        val runtime = run("在后台屏打开 http://$host/garden 看看写了什么")
        runtime.card()?.let { runtime.decide(it.getString("callId"), it.getString("digest"), true) }
        until("the end", 40_000) { !runtime.hasActiveRun() }
        val said = receipts()
        assertTrue(said.toString(), "USER_NAMED_BACKGROUND_SCREEN" in said[1])
        assertTrue(said.toString(), "后台屏" in said[3])
        assertEquals(chrome, controller.packageOfTask(controller.topTaskId(controller.activeDisplayId())))
    }

    /** Only with "-e real <address of a model>": does a real model find Enter and the named screen by itself? */
    @Test fun aRealModelSearchesOnTheBackgroundScreen() {
        val address = InstrumentationRegistry.getArguments().getString("real")
        org.junit.Assume.assumeTrue("no real model", address != null)
        AgentSettingsStore(app).save("openai_compat", address!!, InstrumentationRegistry.getArguments().getString("model")!!, "none")
        backgroundScreen(); BackgroundModeStore(app).setEnabled(true)
        val runtime = run("在后台屏打开 http://$host/start ，在页面的搜索框里搜 umbrella，搜完告诉我结果页的标题写了什么。")
        val end = SystemClock.elapsedRealtime() + 150_000
        while (runtime.hasActiveRun() && SystemClock.elapsedRealtime() < end) {
            runtime.snapshot().optJSONObject("pendingApproval")?.let { card ->
                say("card ${card.optString("code")} ${card.optJSONArray("rows")}")
                runtime.decide(card.getString("callId"), card.getString("digest"), true)
            }
            SystemClock.sleep(300)
        }
        say("visited ${visited.filter { "favicon" !in it }} after ${(SystemClock.elapsedRealtime() - end + 150_000) / 1000} s")
        val events = runtime.snapshot().optJSONArray("events") ?: JSONArray()
        say("steps " + (0 until events.length()).map(events::getJSONObject).filter { it.optString("type") == "tool_finished" }.joinToString { it.optString("toolName") + ":" + it.optString("status") })
        assertTrue(visited.toString(), visited.any { it.startsWith("/found?q=umbrella") })
        assertEquals(chrome, controller.packageOfTask(controller.topTaskId(controller.activeDisplayId())))
    }

    /** Only with "-e real": Enter in Rurea's own browser, and not an address put together by the model. */
    @Test fun aRealModelPressesEnterInRureasOwnBrowser() {
        val address = InstrumentationRegistry.getArguments().getString("real")
        org.junit.Assume.assumeTrue("no real model", address != null)
        AgentSettingsStore(app).save("openai_compat", address!!, InstrumentationRegistry.getArguments().getString("model")!!, "none")
        BackgroundModeStore(app).setEnabled(false)
        val runtime = run("用你自带的浏览器打开 http://$host/start ，在页面的搜索框里搜 umbrella，搜完告诉我结果页的标题写了什么。")
        until("the end", 100_000) { !runtime.hasActiveRun() || !runtime.snapshot().isNull("pendingApproval") }
        assertTrue("no card for a search", runtime.snapshot().isNull("pendingApproval"))
        val events = runtime.snapshot().optJSONArray("events") ?: JSONArray()
        val steps = (0 until events.length()).map(events::getJSONObject).filter { it.optString("type") == "tool_finished" }.map { it.optString("toolName") }
        say("steps $steps visited ${visited.filter { "favicon" !in it }}")
        assertTrue(visited.toString(), visited.any { it.startsWith("/found?q=umbrella") })
        assertEquals("one address only", 1, steps.count { it == "browser_open" })
    }

    @Test fun theButtonsOfTheReplyCardAreWhole() {
        val service = requireNotNull(OutpostAccessibilityService.instance)
        val cards = listOf(
            "blank" to FloatingReplyResult(listOf(ReplyCandidate("你来填", "我明天${FloatingReplyPrompt.BLANK}点到"), ReplyCandidate("你来填", "大概${FloatingReplyPrompt.BLANK}点能到"),
                ReplyCandidate("晚点回", "我确认下明天的安排，晚点回你")), openQuestion = "明天几点到"),
            "choice" to FloatingReplyResult(listOf(ReplyCandidate("能吃", "能吃辣，正常辣度都没问题"), ReplyCandidate("不能吃", "不太能吃辣，帮我点个不辣的吧"),
                ReplyCandidate("晚点回", "能不能吃辣我晚点回你")), openQuestion = "能不能吃辣"),
            "plain" to FloatingReplyResult(listOf(ReplyCandidate("温和", "收到，你也早点休息"), ReplyCandidate("干脆", "好，辛苦了"), ReplyCandidate("轻松", "好嘞，早点睡～"))),
        )
        val cut = mutableListOf<String>()
        for ((name, result) in cards) {
            lateinit var overlay: FloatingReplyOverlay
            fun field(name: String) = FloatingReplyOverlay::class.java.getDeclaredField(name).apply { isAccessible = true }
            inst.runOnMainSync {
                overlay = FloatingReplyOverlay(service, AccessibilityOverlayUi(service), FloatingReplyService(app), AgentPeopleStore(app), { _, _, _, _, _, _, _ -> }, {}, {})
                field("result").set(overlay, result)
                field("phase").let { f -> f.set(overlay, f.type.enumConstants!!.first { it.toString() == "RESULTS" }) }
                FloatingReplyOverlay::class.java.getDeclaredMethod("render").apply { isAccessible = true }.invoke(overlay)
            }
            SystemClock.sleep(900)
            inst.runOnMainSync {
                fun walk(view: View) {
                    val parent = view.parent
                    if (parent is ViewGroup && parent !is ScrollView && (view.bottom > parent.height || view.right > parent.width || view.top < 0)) cut += "$name: ${view.contentDescription ?: view.javaClass.simpleName} ends at ${view.bottom} of ${parent.height}"
                    if (view is ViewGroup) (0 until view.childCount).forEach { walk(view.getChildAt(it)) }
                }
                walk(field("window").get(overlay) as FrameLayout)
            }
            requireNotNull(ui.takeScreenshot()).let { picture -> File(app.filesDir, "card-$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 90, it) } }
            inst.runOnMainSync { overlay.close() }
        }
        assertEquals(emptyList<String>(), cut)
    }

    private companion object {
        val GARDEN = "<!doctype html><meta name=viewport content='width=device-width'><title>牡丹</title><nav><a href=/m1>首页</a> <a href=/m2>随机</a></nav><main><h1>牡丹</h1>" +
            "<p>牡丹原产中国，栽培已有一千五百多年，洛阳和菏泽种得最多。</p>" + (1..8).joinToString("") { s -> "<h2>第 $s 节</h2><p>" +
            (1..50).joinToString("") { i -> "这一节说到<a href=/t$s-$i>品种 $s-$i</a>，花色深浅不同，喜欢干燥的土。" } + "</p><p><a href=/p$s><img width=300 height=120 loading=lazy data-n=$s></a></p>" } +
            "<h2 role=button aria-expanded=false onclick=\"more.hidden=!more.hidden;this.setAttribute('aria-expanded',!more.hidden)\">外部链接</h2><div id=more hidden><p>花会的官网有一盏深蓝色的灯，每年四月点亮。</p></div></main><footer><a href=/about>关于</a></footer>" +
            "<script>addEventListener('scroll',()=>document.querySelectorAll('img').forEach(i=>{if(i.getBoundingClientRect().top<innerHeight)i.alt='牡丹图 '+i.dataset.n}))</script>"
        val NOVEL = "<!doctype html><meta name=viewport content='width=device-width'><title>养花日记</title><h1>养花日记</h1><p>" +
            (1..3000).joinToString("") { "第 $it 天，浇水看盆土，干了再浇。" + if (it % 20 == 0) "</p><p>" else "" } + "结尾的暗号是“蓝风铃”。</p><a href=/next>下一篇</a>"
        val BATCHES = """<!doctype html><meta name=viewport content="width=device-width"><title>花期手册</title><h1>花期手册</h1><div id=a></div><script>
            let n = 0;
            function more() { for (let i = 0; i < 20 && n < 60; i++) { n++; const p = document.createElement('p'); p.style.minHeight = '90px';
                p.textContent = '第 ' + n + ' 条：' + (n === 57 ? '这一条的暗号是“蓝风铃”。' : '浇水看盆土，干了再浇。'); a.appendChild(p); } }
            more(); addEventListener('scroll', () => { if (innerHeight + scrollY >= document.documentElement.scrollHeight - 200) setTimeout(more, 500); });
            </script>""".trimIndent()
    }
}
