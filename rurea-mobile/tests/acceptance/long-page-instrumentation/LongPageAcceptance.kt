package com.dshpocket.agent

import android.app.UiAutomation
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.dshpocket.agent.background.BackgroundModeStore
import com.dshpocket.agent.core.ApprovalDecision
import com.dshpocket.agent.core.ApprovalNodeBinding
import com.dshpocket.agent.core.ApprovalRequest
import com.dshpocket.agent.core.BrowsingTrail
import com.dshpocket.agent.core.CollectionBudgetGuard
import com.dshpocket.agent.core.PhoneGesture
import com.dshpocket.agent.core.ScreenGuard
import com.dshpocket.agent.core.ToolCall
import com.dshpocket.agent.core.ToolOutput
import com.dshpocket.agent.core.ToolStatus
import java.util.regex.Pattern
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Emulator only: pictures of pages with more controls than the model is shown, judged by the real service. */
@RunWith(AndroidJUnit4::class)
class LongPageAcceptance {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val ui by lazy { UiDevice.getInstance(inst) }
    private val page = inst.context.packageName

    private fun until(label: String, ms: Long = 20_000, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (ready()) return; Thread.sleep(100) }
        error(label)
    }

    @Before fun connect() {
        check(ui.executeShellCommand("getprop ro.kernel.qemu").trim() == "1") { "emulator only" }
        Configurator.getInstance().uiAutomationFlags = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        BackgroundModeStore(app).setEnabled(false)
        if (PhoneBridge.isConnected()) return
        ui.executeShellCommand("settings put secure enabled_accessibility_services null")
        ui.executeShellCommand("settings put secure enabled_accessibility_services " +
            app.packageName + "/com.dshpocket.agent.OutpostAccessibilityService")
        ui.executeShellCommand("settings put secure accessibility_enabled 1")
        until("accessibility") { PhoneBridge.isConnected() }
    }

    private fun open(kind: String, count: Int) {
        ui.executeShellCommand("am start -W -n $page/com.dshpocket.agent.LongPage --es kind $kind --ei count $count")
        until("page $kind") { PhoneBridge.snapshot().let { s -> s.packageName == page && s.elements.any { it.text == "page $kind" } } }
        Thread.sleep(1_500)
    }

    private fun picture(kind: String, count: Int = 300): ToolOutput {
        open(kind, count)
        ScreenGuard.beginModelTurn()
        val start = SystemClock.elapsedRealtime()
        return PhoneScreenshotTool(app) { null }.execute(ToolCall(kind, "phone_screenshot", mapOf("annotate" to false)))
            .also { Log.i("LongPageRun", "$kind $count -> ${it.status} images=${it.images.size} ${SystemClock.elapsedRealtime() - start} ms ${it.content.take(120)}") }
    }

    private fun lastColor(output: ToolOutput): Int {
        val bytes = Base64.decode(output.images.single().base64Data, Base64.DEFAULT)
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        val service = OutpostAccessibilityService.instance!!
        val last = service.wholePage(PhoneBridge.snapshot()).elements.last().bounds
        val scale = bitmap.width.toFloat() / ui.displayWidth
        return bitmap.getPixel(((last.right - 30) * scale).toInt(), (last.centerY() * scale).toInt()).also { bitmap.recycle() }
    }

    @Test fun aLongShopPageCanBeSeen() {
        val output = picture("plain")
        val shown = PhoneBridge.snapshot()
        assertTrue("the page must be longer than what the model is shown", shown.truncated && shown.elements.size == 120)
        assertEquals(output.content, ToolStatus.OK, output.status)
        assertTrue("the last label is yellow", Color.red(lastColor(output)) > 200)
        val whole = OutpostAccessibilityService.instance!!.wholePage(shown)
        assertEquals("ids mean the same in both", shown.elements.map { it.id to it.bounds }, whole.elements.take(120).map { it.id to it.bounds })
        assertEquals(302, whole.elements.size)
    }

    @Test fun aLongLabelDoesNotHideThePicture() = assertEquals(ToolStatus.OK, picture("long", 40).status)

    @Test fun aBalanceBelowTheShownPartIsBlackedOut() {
        val output = picture("masked")
        assertTrue("the model was not told about it", PhoneBridge.snapshot().elements.none { it.masked })
        assertEquals(output.content, ToolStatus.OK, output.status)
        assertTrue(Integer.toHexString(lastColor(output)), Color.red(lastColor(output)) < 30)
    }

    @Test fun passwordsAndPaymentsBelowTheShownPartRefuseThePicture() {
        for (kind in listOf("secret", "final")) {
            val output = picture(kind)
            assertEquals(kind + output.content, ToolStatus.DENIED, output.status)
            assertTrue(output.images.isEmpty())
        }
    }

    /** JD's front page: about 900 nodes, but fewer controls than the model may be shown. The search box was missing. */
    @Test fun aPageOfManyBoxesIsReadToTheEnd() {
        open("boxes", 100)
        val shown = PhoneBridge.snapshot()
        assertTrue("controls=${shown.elements.size}", !shown.truncated && shown.elements.size == 102)
        assertEquals("Mac mini 5099", shown.elements.last().text)
        assertEquals(ToolStatus.OK, picture("boxes", 100).status)
    }

    private fun tapLast(): String {
        val service = OutpostAccessibilityService.instance!!
        // A cold emulator can need several tries to read a page within the time limit. 1,800 controls never fit.
        var page = service.wholePage(PhoneBridge.snapshot())
        repeat(5) { if (page.truncated && page.elements.size < 600) page = service.wholePage(PhoneBridge.snapshot()) }
        val last = page.elements.last().bounds
        return service.tapCoordinates(last.exactCenterX(), last.exactCenterY()).also { Log.i("LongPageRun", "tap -> $it") }
    }

    @Test fun aPointOnALongPageIsTappedUnlessItPays() {
        for ((kind, count) in listOf("boxes" to 100, "plain" to 300)) {
            open(kind, count)
            assertEquals(kind, "OK_GESTURE", tapLast())
            until("opened $kind") { PhoneBridge.snapshot().elements.any { it.text == "opened $kind" } }
        }
        open("final", 300)
        assertTrue("the model was not told about it", PhoneBridge.snapshot().elements.none { it.paymentTarget })
        assertEquals("PAYMENT_HARD_DENIED", tapLast())
        open("secret", 300)
        assertEquals("SENSITIVE_SCREEN", tapLast())
        open("plain", 1_800)
        assertEquals(OutpostAccessibilityService.PAGE_NOT_READ, tapLast())
    }

    /** The answer said that no product page was opened. Android's window numbers have to tell a new page from a way back. */
    @Test fun onlyTheProductPageCountsAsOpened() {
        val trail = BrowsingTrail()
        val guard = CollectionBudgetGuard(32, trail)
        fun screen() = PhoneBridge.snapshot().let { s ->
            CollectionBudgetGuard.Screen(s.packageName!!, OutpostAccessibilityService.fingerprintOf(s), OutpostAccessibilityService.collectionPageFingerprint(s), s.displayId, s.windowId)
        }
        fun shows(title: String) = until(title) { PhoneBridge.snapshot().elements.any { it.text == title } }
        fun step(name: String, title: String, element: String? = null, act: () -> Unit) {
            val before = screen()
            act()
            shows(title)
            val after = screen()
            Log.i("LongPageRun", "$name $title -> window ${before.windowId} to ${after.windowId}")
            guard.after(ToolCall(title, name, mapOf("element" to element)), ToolStatus.OK, before, after, 1)
        }
        fun tap(label: String, title: String, element: String) = step("phone_tap", title, element) {
            val target = PhoneBridge.snapshot().elements.first { it.text == label }.bounds
            ui.click(target.centerX(), target.centerY())
        }
        ui.executeShellCommand("am start -W -S -n $page/com.dshpocket.agent.LongPage\$Step --es kind home")
        shows("step home")
        tap("to search", "step search", "n1")
        step("phone_type", "step search") { }
        tap("to results", "step results", "n2")
        tap("sort", "step results sorted", "n3")
        assertEquals("searching and sorting", emptyList<String>(), trail.openings)
        tap("to product", "step product", "n41")
        step("phone_key", "step results sorted") { ui.pressBack() }
        assertEquals(listOf("phone_tap n41"), trail.openings)
        tap("to product", "step product", "n42")
        assertEquals("a second product", listOf("phone_tap n41", "phone_tap n42"), trail.openings)
    }

    /** JD's results: "down" moved the row of filters, and the swipe that should help was refused on a long page. */
    @Test fun downMovesTheGoodsAndNotTheFilters() {
        val service = OutpostAccessibilityService.instance!!
        for ((kind, way) in listOf("goods" to "OK", "goods-stubborn" to "OK_GESTURE")) {
            open(kind, 0)
            val before = PhoneBridge.snapshot()
            assertTrue("more controls than the model is shown", before.truncated)
            assertTrue(before.elements.any { it.text == "goods 0" } && before.elements.any { it.text == "filter 0" })
            PhoneBridge.publishScreen(before)
            fun last() = service.wholePage(PhoneBridge.snapshot()).elements.filter { it.bounds.height() > 0 }.filter { it.text.startsWith("goods ") }.maxOfOrNull { it.text.removePrefix("goods ").toInt() }
            val seen = last()
            assertEquals(kind, way, service.scroll("down"))
            Thread.sleep(1_000)
            val after = service.wholePage(PhoneBridge.snapshot())
            val first = after.elements.first { it.text.startsWith("goods ") }.text.removePrefix("goods ").toInt()
            Log.i("LongPageRun", "$kind -> seen up to $seen, now from $first")
            assertTrue("$kind: nothing is passed over", seen != null && first <= seen + 1)
            assertTrue("$kind: the list has moved", after.elements.none { it.text == "goods 0" })
            assertTrue("$kind: the filters have not", after.elements.any { it.text == "filter 0" })
        }
    }

    /** Needs a page of numbered lines (第 1 条 …) at 127.0.0.1:3428. On a phone one scroll in a browser came three lines further, of fourteen that are shown. */
    @Test fun aBrowserMovesMostOfAPageAndSkipsNothing() {
        val service = OutpostAccessibilityService.instance!!
        val numbered = Regex("第 (\\d+) 条：")
        fun lines() = PhoneBridge.snapshot().elements.mapNotNull { numbered.find(it.text)?.groupValues?.get(1)?.toInt() }.toSortedSet()
        ui.executeShellCommand("am force-stop com.android.chrome")
        ui.executeShellCommand("am start -W -a android.intent.action.VIEW -d http://127.0.0.1:3428/ -p com.android.chrome")
        until("page in the browser", 30_000) { lines().size > 5 }
        Thread.sleep(1_500)
        var shown = lines()
        for (way in listOf("down", "down", "down", "up")) {
            PhoneBridge.publishScreen(PhoneBridge.snapshot())
            val start = SystemClock.elapsedRealtime()
            assertEquals("OK", service.scroll(way))
            val took = SystemClock.elapsedRealtime() - start
            Thread.sleep(500)
            val now = lines()
            Log.i("LongPageRun", "browser $way ${shown.first()}..${shown.last()} -> ${now.first()}..${now.last()} in $took ms")
            val far = kotlin.math.abs(now.first() - shown.first())
            assertTrue("$way: $far of ${shown.size} lines", far * 2 > shown.size)
            assertTrue("$way: a line is passed over", if (way == "down") now.first() <= shown.last() + 1 else now.last() >= shown.first() - 1)
            shown = now
        }
    }

    @Test fun aSwipeOnALongPageIsJudgedOnAllOfIt() {
        val service = OutpostAccessibilityService.instance!!
        fun drag(kind: String): OutpostAccessibilityService.GestureBinding {
            open(kind, 300)
            PhoneBridge.publishScreen(PhoneBridge.snapshot())
            ScreenGuard.beginModelTurn()
            return service.gestureBinding(PhoneGesture.parse(mapOf("action" to "drag", "durationMs" to 500,
                "fromX" to 0.5, "fromY" to 0.98, "toX" to 0.5, "toY" to 0.3)), 0)
        }
        drag("plain").let { assertTrue("${it.error} ${it.verdict}", it.error == null && it.touch != null) }
        drag("final").let { assertTrue("over a payment button: ${it.error} ${it.verdict}", it.touch == null) }
    }

    private fun openChoices(count: Int) {
        ui.executeShellCommand("am start -W -S -n $page/com.dshpocket.agent.LongPage\$Choices --ei count $count")
        until("page choices") { PhoneBridge.snapshot().let { s -> s.packageName == page && s.elements.any { it.text == "page choices" } } }
        Thread.sleep(1_000)
        ScreenGuard.beginModelTurn()
        PhoneBridge.publishScreen(PhoneBridge.snapshot())
    }

    /** The control that would be pressed for these words. */
    private fun pressed(words: String): PhoneElement {
        val all = PhoneBridge.snapshot().elements
        val label = all.first { it.text == words }
        return if (label.clickable) label else all.last { it.clickable && label.path.startsWith(it.path + "/") }
    }

    /** The card said only "n7". It has to say what that is, and the approval must hold for just that. */
    @Test fun theCardNamesWhatWouldBePressed() {
        val service = OutpostAccessibilityService.instance!!
        val runtime = AgentRuntime.get(app)
        val tool = PhoneTapTool({ true }, runtime.workspaceDocuments)
        fun subject(element: PhoneElement) = service.approvalSubject(element.id, 0)
        openChoices(0)
        val disk = pressed("256GB SSD")
        assertEquals("the box has no words of its own", "", disk.text)
        val before = subject(disk)
        assertEquals("256GB SSD", before.target.words)
        assertEquals("Long page", before.target.app)
        val deletes = PhoneBridge.snapshot().elements.filter { it.text == "删除" }
        assertEquals(listOf("地址 1", "地址 2"), deletes.map { subject(it).target.beside })
        val icon = PhoneBridge.snapshot().elements.last { it.clickable }
        val call = ToolCall("icon", "phone_tap", mapOf("element" to icon.id))
        tool.prepare(call)
        Log.i("LongPageRun", "icon -> ${runtime.approvalSubject(call, tool)?.target}")
        assertEquals("张三", runtime.approvalSubject(call, tool)?.target?.beside)
        // A sale with a clock is still the same offer a few seconds later.
        val sale = pressed("限时")
        val offer = subject(sale)
        Thread.sleep(2_500)
        assertEquals(offer.target.words + " / " + subject(sale).target.words, offer.identity, subject(sale).identity)
        assertTrue(offer.target.words, offer.target.words.startsWith("限时 01:02:") && offer.target.words.endsWith("¥6199"))
        // An option is asked about, and the card says why.
        val option = ToolCall("option", "phone_tap", mapOf("element" to pressed("16GB").id))
        // The clock changes the page every second, and a page that changed is asked about for that reason.
        val verdict = generateSequence { PhoneBridge.publishScreen(PhoneBridge.snapshot()); runtime.evaluateActionSafety(tool, option) }
            .take(5).firstOrNull { it.reason != "tap target or screen requires user approval" } ?: error("never verified")
        assertEquals("REQUIRE_APPROVAL/tap would check or switch an option", "${verdict.tier}/${verdict.reason}")
        ui.click(ui.displayWidth / 2, PhoneBridge.snapshot().elements.first { it.text == "page choices" }.bounds.centerY())
        until("page changed") { PhoneBridge.snapshot().elements.any { it.text == "page changed" } }
        val after = subject(disk)
        assertEquals("2TB SSD", after.target.words)
        assertTrue("same box, other words", before.identity != null && after.identity != null && before.identity != after.identity)
        openChoices(118)
        val cut = PhoneBridge.snapshot()
        assertTrue("the label is past what the model is shown", cut.truncated && cut.elements.last().let { it.clickable && it.text.isEmpty() })
        assertEquals("256GB SSD", subject(cut.elements.last()).target.words)
    }

    /** The real card in the app, allowed with a finger. The approval is no longer good once the button says something else. */
    @Test fun theCardIsShownInTheApp() {
        val runtime = AgentRuntime.get(app)
        val tool = PhoneTapTool({ true }, runtime.workspaceDocuments)
        fun find(pattern: String, ms: Long) = ui.wait(Until.findObject(By.text(Pattern.compile(pattern))), ms)
        for ((name, shown) in listOf("disk" to "256GB SSD", "icon" to "张三")) {
            openChoices(0)
            val target = if (name == "disk") pressed(shown) else PhoneBridge.snapshot().elements.last { it.clickable }
            val call = ToolCall(name, "phone_tap", mapOf("element" to target.id))
            tool.prepare(call)
            runtime.runId = name; runtime.active = true; runtime.runStartedAt = System.currentTimeMillis()
            var answer: ApprovalDecision? = null
            val asking = Thread {
                answer = runtime.awaitApproval(ApprovalRequest(name, call, tool.spec, tool.risk, "0123456789abcdef", runtime.evaluateActionSafety(tool, call).reason), tool)
            }
            try {
                asking.start()
                until("pending") { !runtime.snapshot().isNull("pendingApproval") }
                Log.i("LongPageRun", "$name -> ${runtime.snapshot().getJSONObject("pendingApproval").getJSONObject("target")}")
                fun held() = ApprovalNodeBinding.decision(runtime.approvalNodeIdentity, runtime.approvalSubject(call, tool)?.identity)
                assertEquals(ApprovalNodeBinding.Binding.ALLOW, held())
                if (name == "disk") {
                    ui.click(ui.displayWidth / 2, PhoneBridge.snapshot().elements.first { it.text == "page choices" }.bounds.centerY())
                    until("page changed") { PhoneBridge.snapshot().elements.any { it.text == "page changed" } }
                    assertEquals("2TB SSD is not what was shown", ApprovalNodeBinding.Binding.STALE_NODE, held())
                }
                if (name == "icon") {
                    ui.executeShellCommand("appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow")
                    lateinit var overlay: AgentOverlayController
                    inst.runOnMainSync { overlay = AgentOverlayController(app, runtime).also { it.start() } }
                    val floating = ui.wait(Until.findObject(By.textContains("张三").pkg(app.packageName)), 10_000)
                    val words = floating?.text.orEmpty()
                    ui.executeShellCommand("screencap -p /data/local/tmp/card-floating.png")
                    inst.runOnMainSync { overlay.destroy() }
                    assertTrue("floating over the shop: $words", words.lines().size >= 4 && "\n" in words)
                }
                ui.executeShellCommand("am start -W -n ${app.packageName}/com.dshpocket.SplashActivity")
                find("Set up later|稍后设置", 4_000)?.click()
                assertTrue("$name: the card is on the screen", find(shown, 30_000) != null)
                ui.executeShellCommand("screencap -p /data/local/tmp/card-$name.png")
                find("Allow once|允许一次", 5_000).click()
                asking.join(10_000)
                assertEquals(ApprovalDecision.ALLOW_ONCE, answer)
            } finally { runtime.active = false; runtime.pending = null; runtime.runId = null; asking.interrupt() }
        }
    }

    @Test fun theCardNamesTheAppToOpen() {
        val runtime = AgentRuntime.get(app)
        val tool = PhoneTools(app, { emptyList() }, runtime.appPlaybooks, runtime.workspaceDocuments, handoff = { false }).all().first { it.spec.name == "phone_open" }
        val settings = "com.android.settings"
        val name = app.packageManager.run { getApplicationLabel(getApplicationInfo(settings, 0)).toString() }
        assertTrue(name, name.isNotBlank() && "." !in name)
        val call = ToolCall("open", "phone_open", mapOf("package" to settings))
        assertEquals("an app that is not here keeps its package", emptyMap<String, String>(),
            runtime.approvalApps(ToolCall("gone", "phone_open", mapOf("package" to "com.gone.app"))))
        val verdict = runtime.evaluateActionSafety(tool, call)
        assertEquals("SENSITIVE_OR_INVALID_OPEN", verdict.code)
        openChoices(0)
        runtime.runId = "open"; runtime.active = true; runtime.runStartedAt = System.currentTimeMillis()
        var answer: ApprovalDecision? = null
        val asking = Thread { answer = runtime.awaitApproval(ApprovalRequest("open", call, tool.spec, tool.risk, "0123456789abcdef", verdict.reason), tool) }
        try {
            val began = SystemClock.elapsedRealtime()
            asking.start()
            until("pending") { !runtime.snapshot().isNull("pendingApproval") }
            val pending = runtime.snapshot().getJSONObject("pendingApproval")
            Log.i("LongPageRun", "open -> ${pending.getJSONObject("appNames")} ${pending.getJSONObject("argumentLabels")} after ${SystemClock.elapsedRealtime() - began} ms")
            assertEquals(name, pending.getJSONObject("appNames").getString("package"))
            assertEquals("what is approved is still the package", settings, pending.getJSONObject("arguments").getString("package"))
            ui.executeShellCommand("appops set ${app.packageName} SYSTEM_ALERT_WINDOW allow")
            lateinit var overlay: AgentOverlayController
            inst.runOnMainSync { overlay = AgentOverlayController(app, runtime).also { it.start() } }
            val words = ui.wait(Until.findObject(By.textContains(name).pkg(app.packageName)), 10_000)?.text.orEmpty()
            ui.executeShellCommand("screencap -p /data/local/tmp/card-open-floating.png")
            inst.runOnMainSync { overlay.destroy() }
            assertTrue("floating: $words", name in words && settings !in words)
            ui.executeShellCommand("am start -W -n ${app.packageName}/com.dshpocket.SplashActivity")
            ui.wait(Until.findObject(By.text(Pattern.compile("Set up later|稍后设置"))), 4_000)?.click()
            assertTrue("the card is on the screen", ui.wait(Until.hasObject(By.text(Pattern.compile(".+ · " + Pattern.quote(name)))), 30_000))
            ui.executeShellCommand("screencap -p /data/local/tmp/card-open.png")
            assertTrue("the package is only in the details", !ui.hasObject(By.textContains(settings)))
            ui.wait(Until.findObject(By.text(Pattern.compile("Reject|Decline|Deny|拒绝"))), 5_000).click()
            asking.join(10_000)
            assertEquals(ApprovalDecision.REJECT, answer)
        } finally { runtime.active = false; runtime.pending = null; runtime.runId = null; asking.interrupt() }
    }

    @Test fun aPageThatCannotBeReadToItsEndIsRefusedWithAWayOut() {
        val output = picture("plain", 1_800)
        assertEquals(output.content, ToolStatus.DENIED, output.status)
        assertTrue(output.content, output.content.startsWith("SCREEN_REDACTION_UNAVAILABLE: ") && "phone_screen" in output.content)
    }
}
