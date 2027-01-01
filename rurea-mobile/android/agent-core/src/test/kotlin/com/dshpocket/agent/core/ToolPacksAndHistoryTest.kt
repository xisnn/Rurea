package com.dshpocket.agent.core

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class ToolPacksAndHistoryTest {
    private fun tool(name: String) = object : AgentTool {
        override val spec = ToolSpec(name, name, emptyMap())
        override val risk = ToolRisk.READ
        override fun execute(call: ToolCall) = ToolOutput(ToolStatus.OK, "executed")
    }
    @Test fun mountsAppendAndRevocationIsEnforcedByExecutor() {
        val tools = listOf("workspace_read", "doc_b", "doc_a", "browser_open", "memory_search").map(::tool)
        var modes = emptyMap<String,String>(); var order = emptyList<String>()
        val packs = SessionToolPacks(tools, { PackSelection(modes, order) }, { p, add ->
            order = if (add) (order + p).distinct() else order - p; PackSelection(modes, order) })
        val registry = ToolRegistry(tools + packs.controls(), packs)
        val executor = ActionExecutor(registry, ApprovalGate { error("unexpected approval") })
        fun call(name: String, pack: String = "") = executor.execute("run", ToolCall("id", name, mapOf("pack" to pack)))
        fun names() = registry.specs.map { it.name }
        val base = names(); assertEquals(base.sorted(), base)
        assertEquals(ToolStatus.DENIED, call("doc_a").status)
        call("use_pack", "office"); val first = names(); assertEquals(base + listOf("doc_a", "doc_b"), first)
        call("use_pack", "browser"); assertEquals(first + "browser_open", names())
        call("drop_pack", "office"); assertEquals(base + "browser_open", names())
        modes = mapOf("browser" to "off"); assertEquals(base, names()); assertEquals(ToolStatus.DENIED, call("browser_open").status)
        assertEquals(ToolStatus.DENIED, call("use_pack", "browser").status)
    }
    @Test fun theModelIsToldWhatAMiniAppIsUnlessThePackIsOff() {
        val tools = listOf("workspace_write", "miniapp_create", "doc_a").map(::tool)
        var state = PackSelection(emptyMap(), emptyList())
        fun packs(of: List<AgentTool> = tools) = SessionToolPacks(of, { state }, { _, _ -> state })
        val closed = packs().catalog()
        assertTrue(closed, closed.startsWith("\nuse_pack / drop_pack: miniapps,office\n"))
        // Only the name "miniapps" made the model write an HTML file when the user asked for a 小工具.
        for (part in listOf("小工具", "change or repair", "HTML file", "program for a computer")) assertTrue(part, closed.contains(part))
        // The start of every request stays the same while packs are opened, or the model's cache is lost.
        state = PackSelection(emptyMap(), listOf("miniapps")); assertEquals(closed, packs().catalog())
        state = PackSelection(mapOf("miniapps" to "always"), emptyList())
        assertTrue(packs().catalog().startsWith("\nuse_pack / drop_pack: office\n")); assertTrue(packs().catalog().contains("小工具"))
        state = PackSelection(mapOf("miniapps" to "off"), emptyList()); assertEquals("\nuse_pack / drop_pack: office", packs().catalog())
        state = PackSelection(emptyMap(), emptyList()); assertEquals("\nuse_pack / drop_pack: office", packs(tools.filter { it.spec.name != "miniapp_create" }).catalog())
    }

    @Test fun theModelIsToldThatTheCalendarIsInTheDataPack() {
        val tools = listOf("workspace_write", "phone_calendar_create", "phone_contacts_search").map(::tool)
        val text = SessionToolPacks(tools, { PackSelection(emptyMap(), emptyList()) }, { _, _ -> PackSelection(emptyMap(), emptyList()) }).catalog()
        assertTrue(text, text.startsWith("\nuse_pack / drop_pack: data\n"))
        for (part in listOf("日历", "联系人", "相册", "do not open and tap the calendar")) assertTrue(part, text.contains(part))
    }

    @Test fun verifiedAssistantRoutingIsDynamicOnlyWhileMountedAndReversible() {
        val available = listOf(tool("workspace_read"), tool("web_search")) +
            SystemAssistantTool.all { _, _ -> ToolOutput(ToolStatus.OK, "ok") }
        var mounted = false
        val packs = SessionToolPacks(available,
            { PackSelection(emptyMap(), if (mounted) listOf(SystemAssistantMcp.PACK) else emptyList()) },
            { _, add -> mounted = add; PackSelection(emptyMap(), if (mounted) listOf(SystemAssistantMcp.PACK) else emptyList()) },
            { pack -> if (pack == SystemAssistantMcp.PACK) SystemAssistantMcp.COST_ROUTING_GUIDE else "" })
        val registry = ToolRegistry(available + packs.controls(), packs)
        fun names() = registry.specs.map { it.name }
        val prefix = names()
        assertTrue(prefix.none { it.startsWith("assistant_") })
        assertEquals("", SystemAssistantMcp.routingPromptBlock(false, true, emptyList()))
        assertFalse(mounted)
        assertEquals(prefix, names())

        registry.find("use_pack")!!.execute(ToolCall("mount", "use_pack", mapOf("pack" to SystemAssistantMcp.PACK)))
        assertEquals(prefix + SystemAssistantMcp.TOOL_NAMES.sorted(), names())
        assertEquals("\n" + SystemAssistantMcp.COST_ROUTING_GUIDE,
            SystemAssistantMcp.routingPromptBlock(true, true, names()))
        registry.find("drop_pack")!!.execute(ToolCall("drop", "drop_pack", mapOf("pack" to SystemAssistantMcp.PACK)))
        assertEquals(prefix, names())
        assertEquals("", SystemAssistantMcp.routingPromptBlock(false, true, names()))
    }

    @Test fun packModeOffKeepsAssistantToolsOutOfTheTableEvenWhenAutoMounted() {
        val available = listOf(tool("workspace_read"), tool("web_search")) +
            SystemAssistantTool.all { _, _ -> ToolOutput(ToolStatus.OK, "ok") }
        // 用户把包设为 off 后，自动挂载仍然把 system_assistant 写进 mounted 列表。
        val selection = PackSelection(mapOf(SystemAssistantMcp.PACK to "off"), listOf(SystemAssistantMcp.PACK))
        val packs = SessionToolPacks(available, { selection }, { _, _ -> selection })
        val registry = ToolRegistry(available + packs.controls(), packs)
        val names = registry.specs.map { it.name }
        // 工具表与 Prompt Cache 静态前缀都不得出现这 5 颗工具。
        assertTrue(names.none { it.startsWith("assistant_") })
        // 执行面同样拒绝：不能出现「看得见却一调就 PACK_OFF」。
        assertEquals("PACK_OFF: ${SystemAssistantMcp.PACK}", registry.rejection("assistant_search"))
        assertNull(registry.find("assistant_search"))
        // 会话启动侧按「真的在工具表里」判定，所以 off 模式下不会注入路由提示。
        assertEquals("", SystemAssistantMcp.routingPromptBlock(true, true, names))
    }

    private class PackRun(tools: List<AgentTool>, modes: Map<String, String>, vararg replies: ModelReply) {
        val requests = mutableListOf<ModelRequest>()
        private val queue = ArrayDeque(replies.toList())
        private var order = emptyList<String>()
        private val packs = SessionToolPacks(tools, { PackSelection(modes, order) }, { p, add ->
            order = if (add) (order + p).distinct() else order - p; PackSelection(modes, order) })
        val result = AgentLoop(object : ModelClient {
            override fun complete(request: ModelRequest): ModelReply { requests += request; return queue.removeFirst() }
        }, ActionExecutor(ToolRegistry(tools + packs.controls(), packs), ApprovalGate { error("unexpected approval") }), MemoryRunStore())
            .run(RunSpec("packs", "make a sheet", maxSteps = 8))
        fun feedback(callId: String) = requests.last().messages.filterIsInstance<AgentMessage.Tool>().single { it.callId == callId }.content
    }
    private fun calls(id: String, name: String, vararg args: Pair<String, Any?>) = ModelReply.Calls(listOf(ToolCall(id, name, mapOf(*args))))

    @Test fun unopenedPackTellsTheModelToOpenItAndRetryInsteadOfGivingUp() {
        val run = PackRun(listOf(tool("doc_a")), emptyMap(),
            calls("early", "doc_a"), calls("open", "use_pack", "pack" to "office"), calls("again", "doc_a"), ModelReply.Text("done"))
        val early = run.feedback("early")
        assertTrue(early, early.startsWith("DENIED: PACK_NOT_MOUNTED: use_pack(office)\n"))
        assertTrue(early, early.contains("Nothing was executed") && early.contains("use_pack with pack=\"office\"") && early.contains("then retry"))
        assertFalse(early, early.contains("Do not repeat"))
        assertEquals("executed", run.feedback("again"))
        assertEquals(RunPhase.COMPLETED, run.result.phase)
    }
    @Test fun lockedPackStillTellsTheModelNotToRepeat() {
        val run = PackRun(listOf(tool("doc_a")), mapOf("office" to "off"), calls("locked", "doc_a"), ModelReply.Text("done"))
        val locked = run.feedback("locked")
        assertTrue(locked, locked.startsWith("DENIED: PACK_OFF: office\n") && locked.contains("Do not repeat the denied call"))
        assertFalse(locked, locked.contains("then retry"))
    }
    @Test fun callsMadeBeforeThePackWasOpenDoNotBlockItAfterwards() {
        val run = PackRun(listOf(tool("doc_a")), emptyMap(),
            calls("1", "doc_a"), calls("2", "doc_a"), calls("3", "doc_a"),
            calls("open", "use_pack", "pack" to "office"), calls("again", "doc_a"), ModelReply.Text("done"))
        assertEquals("executed", run.feedback("again"))
    }
    @Test fun openingThePackAgainDoesNotResetRealFailures() {
        var executed = 0
        val broken = object : AgentTool {
            override val spec = ToolSpec("doc_a", "doc_a", emptyMap())
            override val risk = ToolRisk.READ
            override fun execute(call: ToolCall): ToolOutput { executed++; return ToolOutput(ToolStatus.ERROR, "broken sheet") }
        }
        val run = PackRun(listOf(broken), emptyMap(), calls("early", "doc_a"), calls("open", "use_pack", "pack" to "office"),
            calls("1", "doc_a"), calls("2", "doc_a"), calls("3", "doc_a"),
            calls("reopen", "use_pack", "pack" to "office"), calls("4", "doc_a"), ModelReply.Text("stopped"))
        assertEquals(3, executed)
        assertTrue(run.feedback("4").contains("LOOP_GUARD"))
    }

    @Test fun originalConstraintSurvivesSeveralCompactions() {
        val quote = "必须保留  两个空格。"
        var summary = ContextCompactor.summarizeConversationTurns(listOf("user" to quote))
        repeat(4) { summary = ContextCompactor.summarizeConversationTurns(List(30) { "assistant" to "次要细节".repeat(40) }, summary, 540) }
        assertTrue(summary.contains("› $quote")); assertTrue(summary.length <= 540)
        assertTrue(ContextCompactor.withUserQuotes("模型摘要", summary, listOf("user" to "请使用旧档案。"), 800).contains(quote))
    }
    @Test fun indexSkipsCredentialsAndUsesUnicodeSubstringPhrases() {
        listOf("密码：abc", "token=[REDACTED]", "password is sample", "https://user:pw@example.invalid", "凭据 ••••••").forEach { assertFalse(ChatSearchText.safe(it)) }
        assertTrue(ChatSearchText.safe("预算 2026 年"))
        assertTrue(ChatSearchText.safe("budget2026.xlsx"))
        assertFalse(ChatSearchText.safe("请抄下 f3zR9w!"))
        for (bold in listOf("1. **搜索框**：已输入", "2. **Phone 框**：没有写入", "**Reed lamp** 79 yuan", "价格 **79** 元", "**价格：**79 元", "用 **5G** 网络", "在B站看了3个视频"))
            assertTrue(bold, ChatSearchText.safe(bold))
        for (hidden in listOf("尾号 **1234", "卡号 6222**1234**5678", "尾号 ••1234", "**密码**：看附件", "请抄下 **f3zR9w**", "暗号是f3zR9w，别外传"))
            assertFalse(hidden, ChatSearchText.safe(hidden))
        assertTrue(ChatSearchText.safeQuote("不要在日志中记录密码。"))
        assertTrue(ChatSearchText.tokens("年Report甲").contains(ChatSearchText.tokens("ePoR")))
        assertTrue(ChatSearchText.tokens("一号楼").contains(ChatSearchText.tokens("号")))
    }
    @Test fun tidyPreservesPinnedAndFlagsConflicts() {
        val first = ReviewNote("first", "蓝图", "甲", "fact", true, true, 10)
        val copies = listOf(first, first.copy(id = "copy", pinned = false), first.copy(id = "other", value = "乙", pinned = false))
        val changes = MemoryReview.plan(copies, 42)
        assertTrue(changes.single { it.id == "copy" }.remove); assertTrue(changes.single { it.id == "other" }.reason.contains("矛盾"))
        assertFalse(changes.any { it.id == "first" })
    }
    @get:org.junit.Rule val directory = org.junit.rules.TemporaryFolder()

    @Test fun parsesFinishedSlidesAndSparseSheetGeometry() {
        val workspace = Workspace(directory.newFolder().toPath())
        val ppt = DocCreatePptTool(workspace).execute(ToolCall("slides", "doc_create_ppt", mapOf(
            "path" to "walk.pptx", "slides" to listOf(mapOf("layout" to "cover", "title" to "春游")))))
        assertEquals(ToolStatus.OK, ppt.status)
        val pages = mutableListOf<OfficeLayout>()
        OfficeLayouts.pages(workspace.root.resolve("walk.pptx"), "pptx", pages::add)
        assertTrue(pages.single().boxes.any { it.text == "春游" && !it.decoration })
        assertTrue(pages.single().boxes.any { it.text == "1" && it.decoration })
        DocCreateExcelTool(workspace).execute(ToolCall("sheet", "doc_create_excel", mapOf("path" to "walk.xlsx",
            "sheets" to listOf(mapOf("name" to "路线", "rows" to listOf(listOf(null, "站点"), listOf("北门")))))))
        pages.clear()
        OfficeLayouts.pages(workspace.root.resolve("walk.xlsx"), "xlsx", pages::add)
        val boxes = pages.single().boxes.associateBy { it.text }
        assertTrue(boxes.getValue("北门").x < boxes.getValue("站点").x)
    }

    @Test fun aTablePreviewKeepsDecimalsAndWholeWords() {
        val workspace = Workspace(directory.newFolder().toPath())
        val long = "超市买的有机牛奶和两盒草莓，周末早餐用"
        DocCreateExcelTool(workspace).execute(ToolCall("sheet", "doc_create_excel", mapOf("path" to "shop.xlsx", "sheets" to listOf(mapOf("name" to "买菜",
            "rows" to listOf(listOf("项目", "金额", "备注"), listOf(long, mapOf("value" to 12, "format" to "decimal"), "鲜"), listOf("合计", mapOf("formula" to "SUM(B2:B2)", "format" to "decimal")), listOf(long)))))))
        val pages = mutableListOf<OfficeLayout>()
        OfficeLayouts.pages(workspace.root.resolve("shop.xlsx"), "xlsx", pages::add)
        val boxes = pages.single().boxes
        assertEquals(2, boxes.count { it.text == "12.00" })
        val (beside, alone) = boxes.filter { it.text == long }
        assertTrue("a neighbour is in the way: more lines", beside.h > alone.h || beside.w >= long.length * 10f)
        assertTrue("nothing to the right: it runs on", alone.w >= beside.w)
        assertEquals(boxes.first { it.text == "合计" }.y, beside.y + beside.h, 0.01f)
    }

    @Test fun aTableHeaderIsPaintedWithItsOwnColourAndNotWithTheBorders() {
        val workspace = Workspace(directory.newFolder().toPath())
        val made = DocCreatePptTool(workspace).execute(ToolCall("slides", "doc_create_ppt", mapOf("path" to "plan.pptx", "slides" to listOf(
            mapOf("layout" to "table", "title" to "预算", "headers" to listOf("项目", "金额"), "rows" to listOf(listOf("牛奶", "12")))))))
        assertEquals(made.content, ToolStatus.OK, made.status)
        fun fills(name: String) = mutableListOf<OfficeLayout>().also { OfficeLayouts.pages(workspace.root.resolve(name), "pptx", it::add) }
            .single().boxes.filter { it.cell }.map { it.fill }
        // The same slide with borders, as other programs write them: in front of the colour of the cell.
        val line = "<a:ln%s w=\"6350\"><a:solidFill><a:srgbClr val=\"ABCDEF\"/></a:solidFill></a:ln%s>"
        val borders = listOf("L", "R", "T", "B").joinToString("") { line.format(it, it) }
        java.util.zip.ZipFile(workspace.root.resolve("plan.pptx").toFile()).use { zip ->
            java.util.zip.ZipOutputStream(Files.newOutputStream(workspace.root.resolve("lined.pptx"))).use { out ->
                for (entry in zip.entries()) {
                    out.putNextEntry(java.util.zip.ZipEntry(entry.name)); val bytes = zip.getInputStream(entry).readBytes()
                    out.write(if (entry.name == "ppt/slides/slide1.xml") bytes.toString(Charsets.UTF_8).replace(Regex("<a:tcPr[^>]*[^/]>|<a:tcPr>")) { it.value + borders }.toByteArray() else bytes)
                }
            }
        }
        assertTrue(fills("plan.pptx").filterNotNull().isNotEmpty())
        assertEquals(fills("plan.pptx"), fills("lined.pptx"))
    }

    @Test fun invalidRenderPreventsDocumentPublication() {
        val workspace = Workspace(Files.createTempDirectory("office-check"), OfficeRenderer { _, _, _, _ -> error("空白页") })
        val output = runCatching { DocCreateExcelTool(workspace).execute(ToolCall("x", "doc_create_excel", mapOf(
            "path" to "budget.xlsx", "sheets" to listOf(mapOf("name" to "预算", "rows" to listOf(listOf("项目"))))))) }
        assertTrue(output.isFailure); assertFalse(Files.exists(workspace.root.resolve("budget.xlsx")))
        Files.list(workspace.root).use { assertEquals(0, it.count()) }; Files.delete(workspace.root)
    }
}
