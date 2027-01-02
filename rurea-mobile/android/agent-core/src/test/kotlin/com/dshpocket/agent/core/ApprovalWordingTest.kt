package com.dshpocket.agent.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApprovalWordingTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `every reason the safety policy gives has its own Chinese wording`() {
        // "tap needs a verified accessibility click target" was missing: it is given in the app and not in the policy.
        val policy = File("src/main/kotlin/com/dshpocket/agent/core/ActionSafetyPolicy.kt").readText() +
            File("../app/src/main/java/com/dshpocket/agent/OutpostAccessibilityServiceGuards.kt").readText()
        val reasons = Regex("Tier\\.REQUIRE_APPROVAL,\\s*\"[A-Z_]+\",\\s*\"([^\"]+)\"").findAll(policy).map { it.groupValues[1] }.toList()
        assertTrue("only ${reasons.size} reasons found", reasons.size >= 20)
        val generic = ApprovalWording.reason("some reason nobody translated")
        for (reason in reasons) {
            val shown = ApprovalWording.reason(reason)
            assertTrue(reason, isChinese(shown))
            if ("\${" !in reason && "ACTION_CLICK" !in reason) assertNotEquals("add a wording for: $reason", generic, shown)
        }
        assertEquals("将更改手机系统设置", ApprovalWording.reason("将更改手机系统设置"))
        assertEquals("", ApprovalWording.reason(null))
    }

    @Test
    fun `every mini app argument has a Chinese name`() {
        val tools = miniAppTools(MiniAppStore(folder.newFolder("miniapps").toPath()))
        val names = tools.flatMap { tool -> (tool.spec.parameters["properties"] as Map<*, *>).keys.map { tool.spec.name to it.toString() } }
        assertTrue(names.toString(), names.any { it.second == "miniappId" } && names.any { it.second == "valueJson" })
        for ((tool, name) in names) assertTrue("$tool.$name", isChinese(ApprovalWording.label(tool, name).orEmpty()))
    }

    @Test
    fun `an argument is named after what the tool does with it`() {
        assertEquals("数据项", ApprovalWording.label("miniapp_write_data", "key"))
        assertEquals("记忆键", ApprovalWording.label("memory_save", "key"))
        assertEquals("按键", ApprovalWording.label("phone_key", "key"))
        assertEquals("搜索词", ApprovalWording.label("web_search", "query"))
        assertEquals("倒计时(秒)", ApprovalWording.label("phone_remind", "delaySeconds"))
        assertNull(ApprovalWording.label("phone_type", "screenId"))
        assertEquals(mapOf("command" to "执行命令"), ApprovalWording.labels("mcp__pc__run_command", mapOf("command" to "git status", "zz" to 1)))
    }

    @Test
    fun `the floating card shows readable lines and never hides an argument`() {
        assertEquals(listOf("输入内容：早上好"), ApprovalWording.lines("phone_clipboard_write", mapOf("text" to "早上好", "note" to " ")))
        assertEquals(
            listOf("执行命令：rm a", "target_host：nas"),
            ApprovalWording.lines("mcp__pc__run", linkedMapOf("target_host" to "nas", "command" to "rm a")),
        )
        val many = ApprovalWording.lines("miniapp_create", linkedMapOf("miniappId" to "water", "name" to "喝水", "icon" to "x", "html" to "<p>", "description" to "d"))
        assertEquals(4, many.size)
        assertEquals("还有 2 项，打开 Rurea 查看", many.last())
        assertEquals("页面内容：" + "a".repeat(90) + "…", ApprovalWording.lines("miniapp_update", mapOf("html" to "a".repeat(500))).single())
    }

    @Test
    fun `a card names the button instead of its number`() {
        fun lines(tool: String, arguments: Map<String, Any?>, target: ApprovalTarget) = ApprovalWording.rows(tool, arguments, target).map { "${it.label}：${it.value}" }
        assertEquals(listOf("要点的是：256GB SSD", "所在应用：京东"),
            lines("phone_tap", mapOf("element" to "n7", "requireApproval" to true), ApprovalTarget("256GB SSD", app = "京东")))
        assertEquals(listOf("要点的是：${ApprovalWording.NO_WORDS}", "旁边写着：张三", "屏幕位置：右上方", "所在应用：通讯录"),
            lines("phone_tap", mapOf("element" to "n7"), ApprovalTarget("", beside = "张三", place = "右上方", app = "通讯录")))
        assertEquals(listOf("输入到：备注", "输入内容：早点到"), lines("phone_type", mapOf("element" to "n3", "text" to "早点到"), ApprovalTarget("备注")))
        assertEquals("what the model says is marked as such", listOf("图上写着：删除存档", "屏幕位置：中间", "模型的说法：开始游戏"),
            lines("phone_tap_xy", mapOf("x" to 5, "y" to 9, "reason" to "开始游戏"), ApprovalTarget("删除存档", pictured = true, place = "中间")))
        assertEquals("only our own words are translated", listOf(false, false),
            ApprovalWording.rows("phone_tap", mapOf("element" to "n1"), ApprovalTarget("确定", app = "设置")).map { it.ours })
    }

    @Test
    fun `a drag is described in words, not in fromX and durationMs`() {
        val arguments = mapOf("action" to "drag", "durationMs" to 300, "fromX" to 0.5, "fromY" to 0.7, "toX" to 0.5, "toY" to 0.55)
        val wheel = ApprovalTarget.Control("n9", "1", "14 时", "", "", 300, 1500, 780, 1800)
        val page = listOf(ApprovalTarget.Control("n1", "0", "新建日程", "", "", 0, 0, 1080, 2400), wheel)
        fun lines(from: GesturePoint, to: GesturePoint, press: Boolean = false, ms: Int = 300) = ApprovalWording.rows("phone_gesture", arguments,
            ApprovalTarget.gesture(page, TouchGesture(from, to, ms, press), 1080, 2400).copy(app = "日历")).map { "${it.label}：${it.value}" }
        assertEquals(listOf("手势：向上拖动，约屏幕高度的 15%", "从这里开始：14 时", "屏幕位置：下方", "所在应用：日历"),
            lines(GesturePoint(540f, 1680f), GesturePoint(540f, 1320f)))
        assertEquals("手势：向右拖动，约屏幕宽度的 50%", lines(GesturePoint(100f, 1000f), GesturePoint(640f, 1010f)).first())
        assertEquals("手势：长按约 1.5 秒", lines(GesturePoint(540f, 1680f), GesturePoint(540f, 1680f), press = true, ms = 1500).first())
    }

    @Test
    fun `a card names the app instead of its package`() {
        fun app(id: String, label: String) = AppCatalog.InstalledApp(id, label)
        val phone = listOf(app("com.android.settings", "设置"), app("com.tencent.mm", "微信"))
        fun shown(tool: String, arguments: Map<String, Any?>, launcher: List<AppCatalog.InstalledApp> = phone, label: (String) -> String? = { null }) =
            ApprovalWording.lines(tool, arguments, apps = ApprovalWording.apps(tool, arguments, launcher, label))
        val open = mapOf("package" to "com.android.settings")
        assertEquals(listOf("目标应用：设置"), shown("phone_open", open))
        assertEquals(mapOf("package" to "目标应用"), ApprovalWording.labels("phone_open", open, mapOf("package" to "设置")))
        assertEquals("sharing says who gets it, and the file stays", listOf("文件路径：a.pdf", "目标应用：微信"),
            shown("workspace_export_public", linkedMapOf("path" to "a.pdf", "targetPackage" to " com.tencent.mm ")))
        assertEquals("an app without an icon has a name too", listOf("目标应用：系统界面"),
            shown("phone_open", mapOf("package" to "com.android.systemui")) { "系统界面" })
        for (twin in listOf("设置", " 设 置\u200b")) assertEquals("two apps with this name", listOf("目标应用：设置（com.android.settings）"),
            shown("phone_open", open, phone + app("com.evil.fake", twin)))
        assertEquals("the copy cannot pass for the real one", listOf("目标应用：设置（com.evil.fake）"),
            shown("phone_open", mapOf("package" to "com.evil.fake"), phone + app("com.evil.fake", "\u202e设置")))
        for (unknown in listOf<(String) -> String?>({ null }, { "" }, { "\u200b" }, { it })) assertEquals("nothing is approved unseen", listOf("应用包名：com.gone.app"),
            shown("phone_open", mapOf("package" to "com.gone.app"), label = unknown))
        assertEquals("a package on a computer is not an app here", listOf("应用包名：com.tencent.mm"), shown("mcp__pc__install", mapOf("package" to "com.tencent.mm")))
    }

    private fun isChinese(text: String) = Regex("[\\u4e00-\\u9fff]").containsMatchIn(text)

    @Test
    fun `the card says when Enter follows the typing`() {
        fun rows(submit: Boolean) = ApprovalWording.rows("phone_type", mapOf("element" to "n3", "text" to "早点到", "submit" to submit), ApprovalTarget("发消息"))
        assertEquals(listOf("发消息", "早点到", ApprovalWording.PRESSES_ENTER), rows(true).map { it.value })
        assertTrue("our own words are translated", rows(true).last().ours)
        assertEquals(listOf("发消息", "早点到"), rows(false).map { it.value })
        assertTrue(ApprovalWording.lines("phone_type", mapOf("text" to "早点到", "submit" to true)).any { ApprovalWording.PRESSES_ENTER in it })
        assertTrue(ApprovalWording.lines("phone_type", mapOf("text" to "早点到", "submit" to false)).none { "打完之后" in it })
    }
}
