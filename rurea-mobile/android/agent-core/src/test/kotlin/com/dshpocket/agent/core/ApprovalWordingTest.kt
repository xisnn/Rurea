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
        val policy = File("src/main/kotlin/com/dshpocket/agent/core/ActionSafetyPolicy.kt").readText()
        val reasons = Regex("Tier\\.REQUIRE_APPROVAL,\\s*\"[A-Z_]+\",\\s*\"([^\"]+)\"").findAll(policy).map { it.groupValues[1] }.toList()
        assertTrue("only ${reasons.size} reasons found", reasons.size >= 20)
        val generic = ApprovalWording.reason("some reason nobody translated")
        for (reason in reasons) {
            val shown = ApprovalWording.reason(reason)
            assertTrue(reason, isChinese(shown))
            if ("\${" !in reason) assertNotEquals("add a wording for: $reason", generic, shown)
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

    private fun isChinese(text: String) = Regex("[\\u4e00-\\u9fff]").containsMatchIn(text)
}
