package com.dshpocket.agent

import android.graphics.Bitmap
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.dshpocket.agent.core.ToolCall
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern

/** Emulator only: mini apps that fail while the user has them open, in the real screen. The emulator speaks English. */
@RunWith(AndroidJUnit4::class)
class MiniAppNoticeAcceptance {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val ui = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val runtime = AgentRuntime.get(app)
    private val store = runtime.miniApps
    private val notice = "Something in this mini app went wrong. Parts of it may not respond."

    private fun see(text: String, ms: Long = 20_000): UiObject2 =
        ui.wait(Until.findObject(By.text(Pattern.compile(".*" + Pattern.quote(text) + ".*", Pattern.DOTALL))), ms) ?: run { shot("missing"); error("not on the screen: $text") }
    private fun gone(text: String) = assertNull(ui.findObject(By.text(text)))
    private fun shot(name: String) = ui.takeScreenshot(File(app.filesDir, "notice-$name.png"))
    private fun open(id: String, html: String) {
        store.define(buildJsonObject {
            put("id", id); put("name", id); put("icon", "杯"); put("description", "测试"); put("html", html)
        }, id in store.list().map { it.jsonObject.getValue("id").jsonPrimitive.content })
        app.startActivity(MiniAppShortcuts.launchIntent(app, id))
    }
    private fun prepare() {
        assertEquals("com.dshoutpost.p1.miniappcheck", app.packageName)
        AgentSettingsStore(app).confirmOverlayDataNotice()
        // A fresh install greets first, and that page would lie over the chat.
        if (greeted) return
        greeted = true
        app.startActivity(app.packageManager.getLaunchIntentForPackage(app.packageName)!!.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        ui.wait(Until.findObject(By.text("Set up later")), 8_000)?.click()
        Thread.sleep(500)
    }

    @Test fun aFailureIsShownOnceAndLeadsToTheChat() {
        prepare()
        open("notice_a", "<h1>坏按钮</h1><button onclick=\"n.textContent='好的'\">没坏</button><p id=n></p>\n<button onclick=\"save()\">保存</button>\n<script>function save(){ addItem('水'); }</script>")
        see("没坏").click(); see("好的")
        gone(notice)
        // The line that appeared moved the button down: press it where it is now.
        Thread.sleep(800)
        val place = see("保存").visibleBounds
        see("保存").click(); see(notice)
        Thread.sleep(500); shot("shown")
        assertEquals("the notice moved the page", place, see("保存").visibleBounds)
        val kept = runtime.miniAppProblems.of("notice_a").single()
        assertEquals("ReferenceError: addItem is not defined", kept.message); assertEquals(3, kept.line); assertEquals("保存", kept.after)
        // Closed once, it stays away until the app is opened again.
        see("Not now").click()
        ui.wait(Until.gone(By.text(notice)), 5_000)
        see("保存").click(); Thread.sleep(1_500); gone(notice)
        assertEquals(2, runtime.miniAppProblems.of("notice_a").single().times)
        ui.pressHome(); open("notice_b", "<h1>乙</h1><button onclick=\"nothing()\">坏的</button>")
        see("坏的").click(); see(notice)
        see("Fix it in the chat").click()
        val draft = see("miniapp_read_source").text
        shot("chat")
        assertTrue(draft, draft.contains("notice_b") && draft.contains("errors_while_used"))
        // Nothing is sent by itself: the user still decides.
        assertFalse(runtime.hasActiveRun())
        val tools = com.dshpocket.agent.core.miniAppTools(store, problems = runtime.miniAppProblems) { }
        val source = tools.single { it.spec.name == "miniapp_read_source" }.execute(ToolCall("c", "miniapp_read_source", mapOf("miniappId" to "notice_b"))).content
        Log.i("MiniAppCheck", source)
        assertTrue(source, source.contains("nothing is not defined"))
    }

    @Test fun lostMessagesAndRefusalsDoNotDisturb() {
        prepare()
        open("quiet_a", "<h1>静</h1><button onclick=\"alert('好了');r.textContent='记下了'\">记</button><p id=r></p><button onclick=\"i.src='https://example.com/a.png'\">图</button><img id=i>")
        see("记").click(); see("记下了"); see("图").click()
        Thread.sleep(1_500)
        gone(notice)
        assertEquals(2, runtime.miniAppProblems.of("quiet_a").size)
    }

    /** The page's own process ends: before, Android ended the whole app with it. */
    @Test fun aPageThatDiesLeavesTheAppAlive() {
        prepare()
        open("dies", "<h1>会停</h1><button onclick=\"const a=[];for(;;)a.push(new Array(5e6).fill(1.5))\">吃光内存</button>")
        see("吃光内存").click()
        see("The mini app stopped. Open it again.", 40_000)
        see(notice); shot("stopped")
        assertTrue(runtime.miniAppProblems.of("dies").single().message.contains("memory"))
        ui.pressHome(); open("alive", "<h1>还在</h1>"); see("还在")
    }

    private companion object { var greeted = false }
}
