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

    private fun shell(command: String) =
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command)).bufferedReader().use { it.readText().trim() }

    private fun until(label: String, ms: Long = 20_000, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (!ready()) { assertTrue("$label · ${controller.status()} · visited $visited", SystemClock.elapsedRealtime() < end); SystemClock.sleep(100) }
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
            val next = script.getOrNull(done)
            val delta = if (next == null) JSONObject().put("content", "做完了。") else JSONObject().put("tool_calls", JSONArray().put(JSONObject()
                .put("index", 0).put("id", "call-$done").put("type", "function")
                .put("function", JSONObject().put("name", next.first).put("arguments", next.second.toString()))))
            "text/event-stream" to "data: " + JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", delta)
                .put("finish_reason", if (next == null) "stop" else "tool_calls"))) + "\n\ndata: [DONE]\n\n"
        } else {
            visited += path
            "text/html; charset=utf-8" to "<!doctype html><meta name=viewport content='width=device-width'><title>page</title><h1>page ${path.substringBefore('?')}</h1>" +
                "<form action=/found><input type=search name=q id=search_box placeholder=搜索 style='font-size:24px'></form>" +
                "<form action=/sent><input name=t id=chat_box placeholder=发消息 style='font-size:24px'></form>"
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
        return snapshot().optJSONObject("pendingApproval").also { say("card ${it?.optString("code")} ${it?.optJSONArray("rows")}") }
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
}
