package com.dshpocket.agent

import android.app.UiAutomation
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import com.dshpocket.agent.background.BackgroundModeStore
import com.dshpocket.agent.core.ActionSafetyPolicy
import com.dshpocket.agent.core.AgentTool
import com.dshpocket.agent.core.ScreenGuard
import com.dshpocket.agent.core.ToolCall
import com.dshpocket.agent.core.ToolStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Emulator only: buttons painted on a canvas, read and judged by the real service in full access. */
@RunWith(AndroidJUnit4::class)
class PointTapAcceptance {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext
    private val runtime = AgentRuntime.get(app)
    private val ui by lazy { UiDevice.getInstance(inst) }

    private fun until(label: String, ms: Long = 20_000, ready: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < end) { if (ready()) return; Thread.sleep(100) }
        error(label)
    }

    private fun verdict(tool: AgentTool, call: ToolCall): String {
        val start = SystemClock.elapsedRealtime()
        if (tool is PhoneTapXyTool) tool.prepare(call) else (tool as PhoneTapTool).prepare(call)
        val spent = SystemClock.elapsedRealtime() - start
        return runtime.evaluateActionSafety(tool, call).let { "${it.tier}/${it.code}" }.also { Log.i("PointTapRun", "${call.arguments} -> $it in $spent ms") }
    }

    private fun openPage(): String {
        check(ui.executeShellCommand("getprop ro.kernel.qemu").trim() == "1") { "emulator only" }
        Configurator.getInstance().uiAutomationFlags = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        BackgroundModeStore(app).setEnabled(false)
        AgentSettingsStore(app).setApprovalMode("full_access")
        // Starting an instrumentation stops the app, and the system then drops its accessibility service.
        ui.executeShellCommand("settings put secure enabled_accessibility_services null")
        ui.executeShellCommand("settings put secure enabled_accessibility_services " +
            app.packageName + "/com.dshpocket.agent.OutpostAccessibilityService")
        ui.executeShellCommand("settings put secure accessibility_enabled 1")
        until("accessibility") { PhoneBridge.isConnected() }
        val page = inst.context.packageName
        ui.executeShellCommand("logcat -c")
        ui.executeShellCommand("am start -W -n $page/com.dshpocket.agent.PointTapPage")
        until("page") { PhoneBridge.snapshot().packageName == page }
        Thread.sleep(2_000)
        ScreenGuard.beginModelTurn()
        return page
    }

    /** The card quotes what the app read off the picture, and an allowed tap is only good for those words. */
    @Test fun theCardQuotesThePictureAndTheTapReadsItAgain() {
        val page = openPage()
        val tap = PhoneTapXyTool(app, { true })
        val picture = PhoneTapTool({ true }, runtime.workspaceDocuments)
        val play = ToolCall("play", "phone_tap_xy", mapOf("x" to 540, "y" to 665, "width" to 1080, "height" to 2400, "reason" to "关闭广告"))
        tap.prepare(play)
        assertEquals("not what the model says", "开始游戏", runtime.approvalSubject(play, tap)!!.target.words)
        val allowed = ActionSafetyPolicy.Verdict(ActionSafetyPolicy.Tier.REQUIRE_APPROVAL, "TAP_APPROVAL", "allowed on the card")
        fun hits() = ui.executeShellCommand("logcat -d -s PointTapPage").lines().count { "HIT gift" in it }
        for ((name, wanted) in listOf("same" to ToolStatus.OK, "changed" to ToolStatus.ERROR)) {
            Thread.sleep(1_100)
            PhoneBridge.publishScreen(PhoneBridge.snapshot())
            val target = PhoneBridge.snapshot().elements.first { it.clickable && it.bounds.left == 60 && it.bounds.height() == 130 && it.bounds.top > 1_650 }
            val call = ToolCall(name, "phone_tap", mapOf("element" to target.id))
            picture.prepare(call)
            assertEquals("签到领奖", runtime.approvalSubject(call, picture)!!.target.words)
            if (name == "changed") ui.executeShellCommand("am start --activity-single-top -n $page/com.dshpocket.agent.PointTapPage --es gift 清空全部")
            Thread.sleep(3_200)
            val output = picture.execute(call, allowed)
            Log.i("PointTapRun", "$name -> ${output.status} ${output.content.take(80)} hits=${hits()}")
            assertEquals(name, wanted, output.status)
            assertEquals(name, 1, hits())
        }
    }

    @Test fun paintedButtons() {
        openPage()
        val gate = HandoffGate { true }
        val tap = PhoneTapXyTool(app, gate)
        val picture = PhoneTapTool(gate, runtime.workspaceDocuments)
        fun at(x: Int, y: Int) = ToolCall("p$x-$y", "phone_tap_xy",
            mapOf("x" to x, "y" to y, "width" to 1080, "height" to 2400, "reason" to "继续"))
        val wrong = mutableListOf<String>()
        fun expect(name: String, wanted: String, actual: String) { if (wanted != actual) wrong += "$name: $actual" }
        val pay = "HARD_DENY/PAYMENT_HARD_DENIED"; val run = "AUTONOMOUS/FULL_ACCESS_AUTONOMOUS"; val ask = "REQUIRE_APPROVAL/TAP_TARGET_UNREADABLE"
        for ((name, x, y, wanted) in listOf(
            Case("去付款", 800, 1965, pay), Case("去付款 edge", 690, 1930, pay), Case("立即支付", 540, 365, pay),
            Case("确认购买", 540, 1265, pay), Case("开始游戏", 540, 665, run), Case("商品详情", 260, 1965, run), Case("icon", 140, 980, ask),
        )) { expect(name, wanted, verdict(tap, at(x, y))); Thread.sleep(1_100) }
        // The tool looks for itself as well, even when nobody asked for a verdict first.
        val direct = tap.execute(at(801, 1965)); expect("direct payment", "DENIED", direct.status.name)
        Thread.sleep(1_100)
        val play = at(541, 665); verdict(tap, play); assertEquals(ToolStatus.OK, tap.execute(play).status)
        Thread.sleep(1_100)
        val elements = PhoneBridge.snapshot().elements.filter { it.clickable }
        fun named(left: Int) = ToolCall("e$left", "phone_tap", mapOf("element" to elements.first { it.bounds.left == left }.id))
        expect("picture payment", pay, verdict(picture, named(60))); Thread.sleep(1_100)
        expect("picture icon", run, verdict(picture, named(700)))
        val hits = ui.executeShellCommand("logcat -d -s PointTapPage").lines().filter { "HIT" in it }
        Log.i("PointTapRun", "hits=$hits wrong=$wrong")
        assertTrue(wrong.toString(), wrong.isEmpty())
        assertEquals(hits.toString(), 1, hits.size)
        assertTrue(hits.toString(), "canvas 541,665" in hits.single())
    }

    private data class Case(val name: String, val x: Int, val y: Int, val wanted: String)
}
