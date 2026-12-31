package com.dshpocket.agent

import android.app.UiAutomation
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dshpocket.agent.background.BackgroundDisplayBinderProvider
import com.dshpocket.agent.background.BackgroundDisplayController
import com.dshpocket.agent.background.BackgroundModeStore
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
import kotlin.math.abs

/** Emulator only, with Chrome: links and apps open where Rurea works, and the user keeps what is on their own screen. */
@RunWith(AndroidJUnit4::class)
class LinkScreenAcceptance {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val ui = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private val controller = BackgroundDisplayController.get(app)
    private val chrome = "com.android.chrome"
    private val dialer = "com.google.android.dialer"
    private val contacts = "com.google.android.contacts"
    private val server = ServerSocket(0)
    private val at = "http://127.0.0.1:${server.localPort}"
    private val visited = CopyOnWriteArrayList<String>()
    private val asked = CopyOnWriteArrayList<JSONObject>()

    private fun shell(command: String) =
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command)).bufferedReader().use { it.readText().trim() }

    private fun until(label: String, ms: Long = 20_000, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (!ready()) { assertTrue("$label · ${controller.status()}", SystemClock.elapsedRealtime() < end); SystemClock.sleep(100) }
    }

    private fun top(display: Int): Pair<Int, String?> = controller.topTaskId(display).let { it to if (it > 0) controller.packageOfTask(it) else null }

    private fun call(tool: String, arguments: JSONObject) = JSONObject().put("tool_calls", JSONArray().put(JSONObject().put("index", 0).put("id", "call-$tool")
        .put("type", "function").put("function", JSONObject().put("name", tool).put("arguments", arguments.toString()))))

    /** Web pages, and a model that takes the phone tools, opens the link or the app it is given and then answers. */
    private fun serve(socket: Socket) = socket.use {
        val input = it.getInputStream()
        fun line() = buildString { while (true) { val c = input.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) append(c.toChar()) } }
        val (method, path) = line().split(' ').let { parts -> parts.getOrElse(0) { "" } to parts.getOrElse(1) { "" } }
        var length = 0
        while (true) { val header = line(); if (header.isEmpty()) break; if (header.startsWith("content-length:", true)) length = header.substringAfter(':').trim().toInt() }
        val body = ByteArray(length).also { bytes -> var read = 0; while (read < length) read += input.read(bytes, read, length - read).coerceAtLeast(1) }
        val (type, answer) = if (method == "POST") {
            val request = JSONObject(String(body)).also(asked::add)
            val messages = request.getJSONArray("messages")
            val wanted = Regex("打开(链接|应用) ([^\\s\"]+)").findAll(messages.toString().replace("\\/", "/")).lastOrNull()?.groupValues
            val open = if (wanted?.get(1) == "应用") "phone_open" to JSONObject().put("package", wanted[2]) else "phone_open_url" to JSONObject().put("url", wanted?.get(2))
            val delta = when {
                wanted == null || "\"tool_call_id\":\"call-${open.first}\"" in messages.toString() -> JSONObject().put("content", "做完了。")
                "\"${open.first}\"" in request.optJSONArray("tools").toString() -> call(open.first, open.second)
                else -> call("use_pack", JSONObject().put("pack", "phone"))
            }
            val chunk = JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", delta)
                .put("finish_reason", if (delta.has("content")) "stop" else "tool_calls")))
            "text/event-stream" to "data: $chunk\n\ndata: [DONE]\n\n"
        } else {
            visited += path
            "text/html; charset=utf-8" to "<!doctype html><title>$path</title><h1>page $path</h1>"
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
        val registration = requireNotNull(BackgroundDisplayBinderProvider.armPendingToken(app))
        val launch = controller.buildDaemonLaunchCommand(app.packageName, app.applicationInfo.sourceDir, registration.authority, registration.token)
        val pipes = ui.executeShellCommandRw("sh")
        ParcelFileDescriptor.AutoCloseOutputStream(pipes[1]).bufferedWriter().use { it.write(launch); it.newLine() }
        ParcelFileDescriptor.AutoCloseInputStream(pipes[0]).use { it.readBytes() }
        requireNotNull(registration.await(12_000)) { "helper" }
        controller.start(false)
        until("background screen") { controller.activeDisplayId() > 0 && controller.status().optBoolean("frameAvailable") }
        // Left open by an earlier test, an app right behind the front one counts as one the user goes back to.
        listOf(chrome, dialer).forEach { shell("am force-stop $it") }
    }

    @After fun restore() {
        PhoneBridge.endRun()
        controller.stop()
        server.close()
        shell("settings delete secure enabled_accessibility_services")
        shell("settings put secure accessibility_enabled 0")
    }

    private fun openUrl(url: String): ToolOutput =
        LocalUtilityTools(app, AgentMemoryStore(app), AgentReminderStore(app)).all().first { it.spec.name == "phone_open_url" }
            .execute(ToolCall("link", "phone_open_url", mapOf("url" to url)))
            .also { Log.i("LinkScreen", "${it.status} ${it.content} · main ${top(0)} background ${top(controller.activeDisplayId())}") }

    /** Runs [act] and looks at the user's screen all the time meanwhile and for two seconds more. Only [allowed] may show up there. */
    private fun <T> mainStays(vararg allowed: String, act: () -> T): T {
        val before = top(0)
        val seen = CopyOnWriteArrayList<Pair<Int, String?>>()
        var watching = true
        val from = SystemClock.elapsedRealtime()
        var last = ""
        val watcher = thread {
            while (watching) {
                val main = top(0)
                if (main != before && main.second !in allowed && main !in seen) seen += main
                "main $main background ${top(controller.activeDisplayId())}".let { if (it != last) { last = it; Log.i("LinkScreen", "${SystemClock.elapsedRealtime() - from} ms $it") } }
                SystemClock.sleep(20)
            }
        }
        return try { act().also { SystemClock.sleep(2_000) } } finally {
            watching = false; watcher.join()
            assertEquals("the user's screen changed from $before", emptyList<Any>(), seen.toList())
        }
    }

    private fun showOnMain(command: String, target: String) {
        shell("am start -W $command")
        until("$target on the main screen") { top(0).second == target }
        SystemClock.sleep(1_000)
    }

    private fun picture(name: String) {
        controller.frameBase64()?.let { File(app.cacheDir, "$name.jpg").writeBytes(Base64.decode(it, Base64.DEFAULT)) }
        shell("screencap -p /data/local/tmp/$name-main.png")
    }

    private fun run(goal: String): AgentRuntime {
        BackgroundModeStore(app).setEnabled(true)
        AgentSettingsStore(app).apply { save("openai_compat", "$at/v1", "scripted", "none"); setApprovalMode("balanced") }
        return AgentRuntime.get(app, AgentRuntime.get(app).createSession("link").getString("activeSessionId")).apply { startCloud(goal) }
    }

    private fun AgentRuntime.ended() = until("the run ends", 40_000) { !hasActiveRun() }

    /** The card, or null when the run ended without one. */
    private fun AgentRuntime.card(): JSONObject? {
        until("the card or the end") { !snapshot().isNull("pendingApproval") || !hasActiveRun() }
        return snapshot().optJSONObject("pendingApproval").also { Log.i("LinkScreen", "card $it") }
    }

    private fun AgentRuntime.answer(card: JSONObject, allow: Boolean) = decide(card.getString("callId"), card.getString("digest"), allow)

    private fun receipt() = asked.flatMap { r -> r.getJSONArray("messages").let { m -> (0 until m.length()).map(m::getJSONObject) } }
        .last { it.getString("role") == "tool" }.getString("content").also { Log.i("LinkScreen", "receipt ${it.take(300)}") }

    @Test fun aLinkOpenedInARunStaysOffTheUsersScreen() {
        showOnMain("-a android.settings.SETTINGS", "com.android.settings")
        mainStays {
            val runtime = run("请帮我打开链接 $at/news 看看")
            val card = requireNotNull(runtime.card()) { "${asked.size} requests, ${runtime.snapshot()}" }
            assertEquals("not before the user agrees", emptyList<String>(), visited.toList())
            runtime.answer(card, true)
            until("the page is fetched", 40_000) { "/news" in visited }
            runtime.ended()
        }
        val receipt = receipt()
        assertTrue(receipt, "已在后台屏用「Chrome」打开链接" in receipt)
        assertEquals(chrome, top(controller.activeDisplayId()).second)
        picture("link-run")
    }

    @Test fun theUsersOwnBrowserPageStaysWhereItIs() {
        showOnMain("-a android.intent.action.VIEW -d $at/mine -p $chrome", chrome)
        until("own page") { "/mine" in visited }
        PhoneBridge.beginRun(true)
        val output = mainStays { openUrl("$at/news") }
        picture("link-chrome")
        assertTrue(output.content, output.status == ToolStatus.ERROR && output.content.startsWith("LINK_APP_IN_USE"))
        assertEquals(listOf("/mine"), visited.filter { "favicon" !in it })
    }

    @Test fun aBrowserTheUserHasLeftMayBeUsed() {
        showOnMain("-a android.intent.action.VIEW -d $at/mine -p $chrome", chrome)
        until("own page") { "/mine" in visited }
        showOnMain("-a android.settings.SETTINGS", "com.android.settings")
        PhoneBridge.beginRun(true)
        val output = mainStays { openUrl("$at/news").also { until("the page is fetched") { "/news" in visited } } }
        assertEquals(output.content, ToolStatus.OK, output.status)
        picture("link-left")
    }

    @Test fun aMapLinkWithoutADefaultAppDoesNotWaitForAChoice() {
        showOnMain("-a android.settings.SETTINGS", "com.android.settings")
        PhoneBridge.beginRun(true)
        val output = mainStays { openUrl("geo:34.07,134.55") }
        picture("link-map")
        assertEquals(output.content, ToolStatus.OK, output.status)
        assertTrue("${top(controller.activeDisplayId())}", top(controller.activeDisplayId()).second in setOf("com.google.android.apps.maps", inst.context.packageName))
    }

    @Test fun aLostBackgroundScreenOpensNothing() {
        showOnMain("-a android.settings.SETTINGS", "com.android.settings")
        PhoneBridge.beginRun(true)
        PhoneBridge.clearBackgroundDisplay()
        val output = mainStays { openUrl("$at/news") }
        assertEquals("BACKGROUND_DISPLAY_LOST", output.content)
        assertEquals(emptyList<String>(), visited.toList())
    }

    @Test fun workOnTheMainScreenOpensLinksThere() {
        showOnMain("-a android.settings.SETTINGS", "com.android.settings")
        PhoneBridge.beginRun(false)
        assertEquals(ToolStatus.OK, openUrl("$at/news").status)
        until("the page is fetched") { "/news" in visited }
        assertEquals(chrome, top(0).second)
    }

    private fun chromeOverSettings() {
        showOnMain("-a android.settings.SETTINGS", "com.android.settings")
        showOnMain("-a android.intent.action.VIEW -d $at/mine -p $chrome", chrome)
        until("own page") { "/mine" in visited }
    }

    @Test fun anAppInUseIsMovedOnlyAfterTheUserAgreesAndTheOneBehindItStays() {
        chromeOverSettings()
        lateinit var runtime: AgentRuntime
        val card = mainStays { runtime = run("请打开应用 $chrome 看看"); runtime.card() }
        requireNotNull(card) { "nobody was asked" }
        assertTrue("$card", "正在主屏上用" in card.getString("reason"))
        mainStays("com.android.settings") {
            runtime.answer(card, true)
            until("on the background screen") { top(controller.activeDisplayId()).second == chrome }
            runtime.ended()
        }
        picture("app-moved")
        assertEquals("com.android.settings", top(0).second)
        receipt().let { assertTrue(it, it.startsWith("OPENED $chrome")) }
    }

    @Test fun anAppInUseStaysWhenTheUserSaysNo() {
        chromeOverSettings()
        mainStays {
            val runtime = run("请打开应用 $chrome 看看")
            val card = requireNotNull(runtime.card()) { "nobody was asked" }
            // In the app its service starts the floating card.
            lateinit var overlay: AgentOverlayController
            inst.runOnMainSync { overlay = AgentOverlayController(app, runtime).also { it.start() } }
            SystemClock.sleep(1_500)
            picture("app-asked")
            inst.runOnMainSync { overlay.destroy() }
            runtime.answer(card, false)
            runtime.ended()
        }
        assertTrue(receipt(), "approval rejected" in receipt())
    }

    @Test fun anAppTheUserHasLeftIsOpenedWithoutAQuestion() {
        showOnMain("-a android.intent.action.VIEW -d $at/mine -p $chrome", chrome)
        until("own page") { "/mine" in visited }
        showOnMain("-a android.settings.SETTINGS", "com.android.settings")
        mainStays {
            val runtime = run("请打开应用 $chrome 看看")
            assertEquals(null, runtime.card())
        }
        assertEquals(chrome, top(controller.activeDisplayId()).second)
    }

    /** What the user does right after an action in the background, without a tap that could be seen. */
    private fun userLeaves(label: String, command: String, target: String) {
        val background = top(controller.activeDisplayId())
        PhoneBridge.beginRun(true)
        // A busy emulator sometimes drops a swipe. Only a screen on which nothing happened at all gets a second one.
        val before = top(0)
        for (attempt in 1..3) {
            PhoneBridge.markBackgroundAction(app)
            shell(command)
            val end = SystemClock.elapsedRealtime() + 3_000
            while (top(0) == before && SystemClock.elapsedRealtime() < end) SystemClock.sleep(50)
            if (top(0) != before) break
            Log.i("LinkScreen", "$label: attempt $attempt did nothing")
        }
        until(label, 3_000) { top(0).second == target }
        val shown = top(0)
        val end = SystemClock.elapsedRealtime() + 4_000
        while (SystemClock.elapsedRealtime() < end) { assertEquals(label, shown, top(0)); SystemClock.sleep(50) }
        assertEquals(background, top(controller.activeDisplayId()))
    }

    @Test fun aSwipeToTheLastAppKeepsIt() {
        chromeOverSettings()
        val (width, height) = app.resources.displayMetrics.let { it.widthPixels to it.heightPixels }
        userLeaves("the last app", "input swipe ${width / 5} ${height - 10} ${width * 9 / 10} ${height - 10} 120", "com.android.settings")
    }

    @Test fun closingAnAppKeepsTheOneBehindIt() {
        showOnMain("-a android.intent.action.VIEW -d $at/mine -p $chrome", chrome)
        showOnMain("-a android.settings.SETTINGS", "com.android.settings")
        userLeaves("the app behind", "input keyevent KEYCODE_BACK", chrome)
    }

    @Test fun anAppThatJumpsOutIsStillFetchedBack() {
        showOnMain("-a android.settings.SETTINGS", "com.android.settings")
        val before = top(0)
        PhoneBridge.beginRun(true)
        PhoneBridge.markBackgroundAction(app)
        shell("am start --display 0 -a android.intent.action.DIAL")
        until("fetched back", 6_000) { top(controller.activeDisplayId()).second.orEmpty().contains("dialer") }
        until("the user's own app is back", 2_000) { top(0) == before }
    }

    /** What the user sees, not only which app the system calls the front one. */
    private fun shown(): List<Int> = requireNotNull(ui.takeScreenshot()).copy(Bitmap.Config.ARGB_8888, false).let { screen ->
        (screen.height / 10 until screen.height * 9 / 10 step 24).flatMap { y -> (0 until screen.width step 24).map { x -> screen.getPixel(x, y) } }
    }

    private fun alike(one: Int, other: Int) = listOf(16, 8, 0).all { abs((one shr it and 255) - (other shr it and 255)) <= 12 }

    /** Android's own opening animation is still running when the app is found: for more than three seconds here, as on a slow phone. */
    @Test fun theUsersScreenIsDrawnAgainAfterAnAppIsFetchedBack() {
        val same = try {
            listOf("new", "open", "new", "open").mapIndexed { round, kind ->
                shell("am force-stop $dialer")
                if (kind == "open") {
                    showOnMain("-a android.intent.action.DIAL", dialer)
                    showOnMain("-a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p $contacts", contacts)
                }
                showOnMain("-a android.settings.SETTINGS", "com.android.settings")
                SystemClock.sleep(1_000)
                val before = top(0)
                val page = shown()
                shell("settings put global transition_animation_scale 7")
                SystemClock.sleep(500)
                PhoneBridge.beginRun(true)
                PhoneBridge.markBackgroundAction(app)
                shell("am start --display 0 -a android.intent.action.DIAL")
                val from = SystemClock.elapsedRealtime()
                until("dialer on the main screen", 3_000) { top(0) != before }
                until("fetched back in round $round", 9_000) { top(controller.activeDisplayId()).second == dialer && top(0) == before }
                val took = SystemClock.elapsedRealtime() - from
                shell("settings put global transition_animation_scale 1")
                SystemClock.sleep(3_000)
                assertEquals(before, top(0))
                picture("fetched-$round")
                PhoneBridge.endRun()
                val now = shown()
                (now.indices.count { alike(now[it], page[it]) } * 100 / now.size)
                    .also { Log.i("LinkScreen", "$kind: gone after $took ms, $it % as before, ${Integer.toHexString(page[0])} ${Integer.toHexString(now[0])}") }
            }
        } finally { shell("settings put global transition_animation_scale 1") }
        assertTrue("part of the user's page that is back: $same %", same.all { it > 90 })
    }

    /** Rurea waits for the animation to end; its next action or the end of the three seconds must not leave the app with the user. */
    @Test fun anAppIsFetchedBackAlsoWhenRureaGoesOnMeanwhile() {
        shell("settings put global transition_animation_scale 3")
        try {
            listOf("next action" to 0L, "late" to 1_500L).forEach { (label, wait) ->
                shell("am force-stop $dialer")
                showOnMain("-a android.settings.SETTINGS", "com.android.settings")
                val before = top(0)
                PhoneBridge.beginRun(true)
                PhoneBridge.markBackgroundAction(app)
                SystemClock.sleep(wait)
                shell("am start --display 0 -a android.intent.action.DIAL")
                until("dialer on the main screen, $label", 3_000) { top(0) != before }
                val spilled = top(0).first
                until("noticed, $label", 3_000) { spilled in PhoneBridge.mainFront.recent(SystemClock.elapsedRealtime()) }
                if (wait == 0L) PhoneBridge.markBackgroundAction(app)
                until("fetched back, $label", 6_000) { top(controller.activeDisplayId()).second == dialer && top(0) == before }
                PhoneBridge.endRun()
            }
        } finally { shell("settings put global transition_animation_scale 1") }
    }
}
