package com.dshpocket.agent.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

class MiniAppEditTest {
    @get:Rule val tmp = TemporaryFolder()
    private val page = "<style>\n.btn { font-size: 14px; }\n</style>\n<button class=\"btn\">打卡</button>\n<script>\nconst goal = 2000;\n</script>"
    private fun def(html: String = page, name: String = "喝水") = buildJsonObject {
        put("id", "water"); put("name", name); put("icon", "杯"); put("description", "本地记录"); put("html", html)
    }
    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
    private fun fails(part: String, body: () -> Unit) {
        val error = assertThrows(IllegalArgumentException::class.java) { body() }
        assertTrue("${error.message}", error.message!!.contains(part))
    }
    private fun policy(tool: AgentTool, call: ToolCall) = ActionSafetyPolicy.evaluate(ActionSafetyPolicy.ActionContext(call.name, tool.risk, call.arguments))
    private fun executor(store: MiniAppStore, asked: MutableList<ApprovalRequest> = mutableListOf(), answer: ApprovalDecision = ApprovalDecision.ALLOW_ONCE) =
        ActionExecutor(ToolRegistry(miniAppTools(store)), ApprovalGate { asked += it; answer }, safetyPolicy = ::policy)
    private fun MiniAppStore.html() = export("water").text("html")

    @Test fun editsReplaceOnlyTheNamedPieceOrNothing() {
        assertEquals(page.replace("14px", "22px"), MiniAppSource.apply(page, listOf(MiniAppEdit("font-size: 14px", "font-size: 22px"))))
        // Later edits see the result of earlier ones.
        assertTrue(MiniAppSource.apply(page, listOf(MiniAppEdit("2000", "2500"), MiniAppEdit("goal = 2500", "goal = 3000"))).contains("goal = 3000"))
        // "$" and "\\" are ordinary text, not a pattern.
        assertTrue(MiniAppSource.apply(page, listOf(MiniAppEdit("2000", "`\$1\\n`"))).contains("goal = `\$1\\n`"))
        fails("没有这段原文") { MiniAppSource.apply(page, listOf(MiniAppEdit("2000", "1"), MiniAppEdit("不存在", "x"))) }
        fails("出现了 2 次") { MiniAppSource.apply(page, listOf(MiniAppEdit("btn", "big"))) }
        assertFalse(MiniAppSource.apply(page, listOf(MiniAppEdit("btn", "big", all = true))).contains("btn"))
        fails("不成对") { MiniAppSource.apply(page, listOf(MiniAppEdit("</script>", ""))) }
        fails("相同") { MiniAppSource.apply(page, listOf(MiniAppEdit("2000", "2000"))) }
        fails("1 到") { MiniAppSource.apply(page, emptyList()) }
    }

    @Test fun aNearMissReportsTheRealTextAndWindowsLineEndsStillMatch() {
        fails(".btn { font-size: 14px; }") { MiniAppSource.apply(page, listOf(MiniAppEdit(".btn {\n  font-size: 14px;\n}", "x"))) }
        val windows = page.replace("\n", "\r\n")
        val changed = MiniAppSource.apply(windows, listOf(MiniAppEdit("<script>\nconst goal = 2000;", "<script>\nconst goal = 1;\nconst b = 2;")))
        assertTrue(changed.contains("<script>\r\nconst goal = 1;\r\nconst b = 2;\r\n</script>"))
    }

    @Test fun sourceIsReadInPartsThatJoinWithoutLoss() {
        val long = (1..3000).joinToString("\n") { "<p>第 $it 行 😀</p>" }
        val whole = StringBuilder()
        var offset: Int? = 0
        while (offset != null) {
            val part = MiniAppSource.read(long, offset)
            assertTrue(part.length < AgentLoop.MAX_TOOL_RESULT_CHARS - 200)
            whole.append(part.substringAfter('\n'))
            offset = Regex("next_offset=(\\d+)").find(part.substringBefore('\n'))?.groupValues?.get(1)?.toInt()
        }
        assertEquals(long, whole.toString())
        val oneLine = "😀".repeat(20_000)
        assertFalse(MiniAppSource.read(oneLine).last().isHighSurrogate())

        val found = MiniAppSource.search(long, "第 1500 行")
        assertTrue(found.contains("matches=1") && found.contains("<p>第 1501 行 😀</p>") && found.length < 2_000)
        assertTrue(MiniAppSource.search(page, "FONT-SIZE").contains("font-size: 14px"))
        assertTrue(MiniAppSource.search(long, "<p>").length < AgentLoop.MAX_TOOL_RESULT_CHARS)
        assertTrue(MiniAppSource.search(page, "没有的字").contains("matches=0"))
    }

    @Test fun patchKeepsDataAndAsksWithADiffAfterCheckingTheEdit() {
        val store = MiniAppStore(tmp.newFolder().toPath())
        store.define(def(), false); store.append("water", JsonPrimitive(250))
        val asked = mutableListOf<ApprovalRequest>()
        fun patch(vararg edits: Map<String, Any?>) = executor(store, asked).execute("chat", ToolCall("p", "miniapp_patch",
            mapOf("miniappId" to "water", "note" to "打卡按钮改大", "edits" to edits.toList())))

        // An edit that cannot work never bothers the user.
        val missing = patch(mapOf("find" to "nope", "replace" to "x"))
        assertEquals(ToolStatus.ERROR, missing.status); assertTrue(missing.content.startsWith("tool error: 第 1 处：现有代码里没有这段原文")); assertTrue(asked.isEmpty())

        assertEquals(ToolStatus.OK, patch(mapOf("find" to "14px", "replace" to "22px")).status)
        val diff = asked.single().fileDiff!!
        assertEquals("喝水 · 打卡按钮改大", diff.path)
        assertEquals(1, diff.added); assertEquals(1, diff.removed)
        assertEquals(page.replace("14px", "22px"), store.html())
        assertEquals(1, store.data("water").getValue("records").jsonArray.size)

        val rename = executor(store, asked).execute("chat", ToolCall("r", "miniapp_patch", mapOf("miniappId" to "water", "note" to "改名", "name" to "每日喝水")))
        assertEquals(ToolStatus.OK, rename.status); assertEquals("每日喝水", store.export("water").text("name"))
        assertTrue(asked.last().fileDiff!!.note!!.contains("名称 改为 每日喝水"))
        assertEquals(ToolStatus.DENIED, executor(store, answer = ApprovalDecision.REJECT).execute("chat",
            ToolCall("n", "miniapp_patch", mapOf("miniappId" to "water", "note" to "x", "name" to "y"))).status)
        assertEquals("每日喝水", store.export("water").text("name"))
        for (bad in listOf(mapOf("miniappId" to "water", "note" to "x"), mapOf("miniappId" to "water", "name" to "y"),
            mapOf("miniappId" to "water", "note" to "x", "edits" to listOf(mapOf("find" to "a"))), mapOf("miniappId" to "../water", "note" to "x", "name" to "y"))) {
            assertEquals("$bad", ToolStatus.ERROR, executor(store).execute("chat", ToolCall("b", "miniapp_patch", bad)).status)
        }
    }

    @Test fun anAppChangedWhileTheUserDecidesIsNotOverwritten() {
        val store = MiniAppStore(tmp.newFolder().toPath()); store.define(def(), false)
        val slow = ActionExecutor(ToolRegistry(miniAppTools(store)), ApprovalGate { store.define(def("<p>别处改过</p>"), true); ApprovalDecision.ALLOW_ONCE }, safetyPolicy = ::policy)
        val result = slow.execute("chat", ToolCall("p", "miniapp_patch", mapOf("miniappId" to "water", "note" to "x",
            "edits" to listOf(mapOf("find" to "14px", "replace" to "22px")))))
        assertEquals(ToolStatus.ERROR, result.status); assertTrue(result.content.contains("刚刚被改过"))
        assertEquals("<p>别处改过</p>", store.html())
    }

    @Test fun readingNeedsNoApprovalButScheduledTasksCannotChangeAPage() {
        val store = MiniAppStore(tmp.newFolder().toPath()); store.define(def(), false); store.define(def("<p>二</p>"), true)
        val asked = mutableListOf<ApprovalRequest>()
        val read = executor(store, asked).execute("chat", ToolCall("r", "miniapp_read_source", mapOf("miniappId" to "water")))
        assertTrue(read.content.startsWith("id=water version=2 chars=") && read.content.endsWith("<p>二</p>")); assertTrue(asked.isEmpty())
        for (call in listOf(ToolCall("p", "miniapp_patch", mapOf("miniappId" to "water", "note" to "x", "name" to "y")), ToolCall("u", "miniapp_undo", mapOf("miniappId" to "water")))) {
            val verdict = ActionSafetyPolicy.evaluate(ActionSafetyPolicy.ActionContext(toolName = call.name, arguments = call.arguments, risk = ToolRisk.WRITE, unattended = true))
            assertNotEquals(call.name, ActionSafetyPolicy.Tier.AUTONOMOUS, verdict.tier)
            assertEquals(ActionSafetyPolicy.Tier.REQUIRE_APPROVAL, ActionSafetyPolicy.evaluate(ActionSafetyPolicy.ActionContext(toolName = call.name, arguments = call.arguments, risk = ToolRisk.WRITE)).tier)
        }
    }

    @Test fun undoStepsBackEachTimeAndAnyVersionCanComeBack() {
        val dir = tmp.newFolder().toPath(); val store = MiniAppStore(dir)
        fun undo(vararg more: Pair<String, Any?>) = executor(store).execute("chat", ToolCall("u", "miniapp_undo", mapOf("miniappId" to "water") + more))
        store.define(def("<p>一</p>"), false)
        assertEquals(ToolStatus.ERROR, undo().status)
        store.define(def("<p>二</p>", "改名"), true, "第二次修改"); store.define(def("<p>三</p>"), true)
        store.append("water", JsonPrimitive(1))
        assertEquals(ToolStatus.OK, undo().status); assertEquals("<p>二</p>", store.html()); assertEquals("改名", store.export("water").text("name"))
        assertEquals(ToolStatus.OK, undo().status); assertEquals("<p>一</p>", store.html())
        assertTrue(undo().content.contains("没有更早的版本"))
        assertEquals(ToolStatus.OK, undo("version" to 3).status); assertEquals("<p>三</p>", store.html())
        assertEquals("6", store.export("water").text("version"))
        assertEquals(1, store.data("water").getValue("records").jsonArray.size)
        val versions = MiniAppStore(dir).versions("water").map { it.jsonObject }
        assertEquals(listOf("5", "4", "3", "2", "1"), versions.map { it.text("version") })
        assertEquals("第二次修改", versions.last().text("note")); assertEquals("恢复到第 3 版", versions.first().text("note"))
        assertEquals("5", store.list().single().jsonObject.text("olderVersions"))
        // A new change after a restore is undone first.
        store.define(def("<p>新</p>"), true); undo(); assertEquals("<p>三</p>", store.html())
    }

    @Test fun permissionsFollowTheVersionAndAReturningOneMustBeGrantedAgain() {
        val store = MiniAppStore(tmp.newFolder().toPath())
        val asks = JsonObject(def() + ("permissions" to Json.parseToJsonElement("""{"ai":{"enabled":true,"vision":false,"reason":"写评语"}}""")))
        store.define(asks, false)
        store.setGrantJson("water", """{"aiMode":"full","networkAllowed":false,"allowedDomains":[]}""")
        store.define(JsonObject(def() + ("permissions" to JsonNull)), true)
        assertFalse("permissions" in store.export("water"))
        store.restoreVersion("water")
        assertTrue("permissions" in store.export("water"))
        assertNotEquals("full", store.getGrant("water").toJson().text("aiMode"))
    }

    @Test fun historyIsBoundedIgnoresDamageAndGoesWithTheApp() {
        val dir = tmp.newFolder().toPath(); val store = MiniAppStore(dir)
        val history = dir.resolve(MiniAppStore.HISTORY_DIR_NAME).resolve("water")
        fun files(): List<Path> = if (Files.isDirectory(history)) Files.newDirectoryStream(history).use { it.toList() } else emptyList()
        store.define(def("<p>0</p>"), false)
        store.define(def("<p>0</p>"), true); assertTrue("the same page is not a version", files().isEmpty())
        for (i in 1..15) store.define(def("<p>$i</p>"), true)
        assertEquals(MiniAppStore.HISTORY_VERSIONS, files().size); assertEquals("<p>15</p>", store.html())
        val newest = store.versions("water").first().jsonObject.text("version")
        Files.write(history.resolve("$newest.json"), "{".toByteArray())
        assertEquals(MiniAppStore.HISTORY_VERSIONS - 1, store.versions("water").size)
        store.restoreVersion("water"); assertEquals("<p>13</p>", store.html())
        // Data writes and the main file stay free of old pages.
        store.append("water", JsonPrimitive(1)); assertFalse(String(Files.readAllBytes(dir.resolve("mini-apps.json"))).contains("<p>12</p>"))
        store.clear("water"); assertTrue(files().isNotEmpty())
        store.delete("water"); assertTrue(files().isEmpty())
        store.define(def(), false); store.define(def("<p>x</p>"), true)
        store.restore(store.snapshot()); assertTrue(store.versions("water").isEmpty())
    }
}
