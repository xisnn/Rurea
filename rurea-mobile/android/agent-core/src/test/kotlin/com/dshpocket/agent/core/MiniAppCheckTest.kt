package com.dshpocket.agent.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MiniAppCheckTest {
    @get:Rule val tmp = TemporaryFolder()
    private val host = "https://0f8fad5b-d9cb-469f-a165-70867728950e.invalid"
    private val html = "<button onclick=\"save()\">保存</button>\n<script>\nfunction save(){ addItem('水'); }\n</script>"
    private fun report(kind: String, message: String, line: Int = 0, col: Int = 0, stack: String = "", after: String = "", code: String = "") = buildJsonObject {
        put("kind", kind); put("message", message); put("line", line); put("col", col); put("stack", stack); put("after", after); put("code", code)
    }.toString()
    private fun problem(raw: String) = MiniAppProblem.fromPage(raw, html, firstLine = 11)
    private fun def(html: String = this.html, id: String = "water") = buildJsonObject {
        put("id", id); put("name", "喝水"); put("icon", "杯"); put("description", "本地记录"); put("html", html)
    }
    private val broken = MiniAppProblem("ReferenceError: addItem is not defined", 3, "function save(){ addItem('水'); }", "保存")
    private fun call(name: String, vararg more: Pair<String, Any>) = ToolCall("c", name, mapOf<String, Any>("miniappId" to "water") + more)
    private fun createCall() = ToolCall("c", "miniapp_create", mapOf("miniappId" to "water", "name" to "喝水", "icon" to "杯", "description" to "本地记录", "html" to html))
    private fun List<AgentTool>.run(call: ToolCall) = single { it.spec.name == call.name }.execute(call)
    private fun ToolOutput.check() = Json.parseToJsonElement(content).jsonObject["check"]!!.jsonObject

    @Test fun anErrorPointsToTheLineTheModelWrote() {
        val seen = problem(report("error", "Uncaught ReferenceError: addItem is not defined", line = 13, col = 18, after = "保存"))!!
        assertEquals(broken, seen)
        // The app's own script threw it, so the place is the page's line that called it.
        val stack = "Error: 数据过大\n    at call ($host/index.html:4:9)\n    at save ($host/index.html:13:18)\n    at HTMLButtonElement.onclick ($host/index.html:11:1)"
        assertEquals(3, problem(report("error", "Error: 数据过大", line = 4, col = 9, stack = stack))!!.line)
        val nowhere = problem(report("error", "Script error."))!!
        assertNull(nowhere.line); assertNull(nowhere.code); assertNull(nowhere.after)
    }

    @Test fun onlyWhatBreaksTheAppIsLoud() {
        assertFalse(problem(report("rejection", "TypeError: x is null"))!!.quiet)
        // The user refused the permission or is offline: that is no fault of the page as far as the user is concerned.
        assertTrue(problem(report("rejection", "用户取消了公开联网授权", code = "PERMISSION_DENIED"))!!.quiet)
        assertTrue(problem(report("blocked", "https://cdn.example.com/chart.js"))!!.quiet)
        val dialog = problem(report("dialog", "confirm", after = "清空"))!!
        assertFalse(dialog.quiet); assertTrue(dialog.message.startsWith("confirm() shows nothing"))
        // Without an answer the page goes on as if the user had cancelled; a sentence that is not shown stops nothing.
        val said = problem(report("dialog", "alert"))!!
        assertTrue(said.quiet); assertTrue(said.message.startsWith("alert() shows nothing"))
    }

    @Test fun reportsAreCleanedAndNonsenseIsIgnored() {
        for (raw in listOf(null, "", "[]", "{", "7", report("other", "x"), report("error", "  "), "x".repeat(MiniAppProblem.RAW_CHARS + 1))) assertNull(problem(raw ?: ""))
        assertNull(MiniAppProblem.fromPage(null, html, 11))
        assertNull(problem("""{"kind":"error","message":{"a":1},"line":"x"}"""))
        val long = problem(report("error", "坏\n\u0000了 $host/index.html " + "长".repeat(900), after = "很长的按钮".repeat(20)))!!
        assertTrue(long.message.startsWith("坏  了 page 长") && long.message.length <= 201)
        assertTrue(long.after!!.length <= 25)
        // A line past the end of the page, and a page written on a single line.
        assertNull(problem(report("error", "x", line = 9_999))!!.code)
        val oneLine = "<script>" + "a();".repeat(5_000) + "boom();" + "b();".repeat(5_000) + "</script>"
        val code = MiniAppProblem.fromPage(report("error", "x", line = 11, col = oneLine.indexOf("boom") + 1), oneLine, 11)!!.code!!
        assertTrue(code, code.contains("boom();") && code.length <= 121)
    }

    @Test fun repeatsAreCountedAndTheListStaysShort() {
        var list = emptyList<MiniAppProblem>()
        repeat(50) { list = MiniAppProblem.merge(list, broken) }
        assertEquals(1, list.size); assertEquals(MiniAppProblem.MAX_TIMES, list[0].times)
        repeat(20) { list = MiniAppProblem.merge(list, broken.copy(message = "错误 $it")) }
        assertEquals(MiniAppProblem.MAX_KEPT, list.size)
        // The same words at another line are another problem.
        assertEquals(2, MiniAppProblem.merge(listOf(broken), broken.copy(line = 9)).size)
    }

    @Test fun everyChangeOfThePageIsOpenedOnceAndSaysWhatWentWrong() {
        val store = MiniAppStore(tmp.newFolder().toPath())
        val opened = mutableListOf<Long>(); val cards = mutableListOf<JsonObject>()
        var found = listOf(broken)
        val tools = miniAppTools(store, trial = { id ->
            opened += store.export(id).getValue("version").jsonPrimitive.long
            MiniAppCheck.of(found, listOf("保存"), "喝水 0 杯")
        }) { cards += it }
        val created = tools.run(createCall())
        assertEquals(ToolStatus.OK, created.status)
        val check = created.check()
        assertEquals("ReferenceError: addItem is not defined", check["problems"]!!.jsonArray[0].jsonObject["what"]!!.jsonPrimitive.content)
        assertEquals("保存", check["pressed"]!!.jsonArray[0].jsonPrimitive.content)
        assertTrue(check["next"]!!.jsonPrimitive.content.contains("miniapp_patch"))
        assertEquals(1, cards.last()["checkProblems"]!!.jsonPrimitive.int)

        found = emptyList()
        val patched = tools.run(call("miniapp_patch", "note" to "修好保存", "edits" to listOf(mapOf("find" to "addItem('水')", "replace" to "0"))))
        assertTrue(patched.check()["problems"]!!.jsonArray.isEmpty()); assertNull(patched.check()["next"])
        assertNull(cards.last()["checkProblems"])
        tools.run(call("miniapp_undo"))
        tools.run(createCall().copy(name = "miniapp_update"))
        assertEquals(listOf(1L, 2L, 3L, 4L), opened)
        // Reading and writing data open nothing.
        tools.run(call("miniapp_read_source")); tools.run(call("miniapp_read_data")); tools.run(call("miniapp_write_data", "op" to "append", "valueJson" to "1"))
        assertEquals(4, opened.size)
    }

    @Test fun theTrialGetsACopyThatChangesNothing() {
        val store = MiniAppStore(tmp.newFolder("apps").toPath())
        store.define(def(), false); store.define(def(id = "money"), false)
        store.append("water", buildJsonObject { put("ml", 300) })
        store.setGrant("water", MiniAppPermissionGrant(networkAllowed = true))
        val before = store.snapshot()
        val copy = store.copyTo("water", tmp.newFolder("trial").toPath())
        assertEquals(listOf("water"), copy.list().map { it.jsonObject.getValue("id").jsonPrimitive.content })
        assertEquals(store.data("water"), copy.data("water"))
        assertFalse(copy.getGrant("water").networkAllowed)
        copy.append("water", buildJsonObject { put("ml", 1) }); copy.delete("water")
        assertEquals(before, store.snapshot())
        assertThrows(IllegalStateException::class.java) { store.copyTo("nothing", tmp.newFolder("none").toPath()) }
    }

    @Test fun aCheckThatCannotRunNeverUndoesTheSaving() {
        val store = MiniAppStore(tmp.newFolder().toPath())
        val failing = miniAppTools(store, trial = { error("WebView missing") }).run(createCall())
        assertEquals(ToolStatus.OK, failing.status)
        assertFalse(failing.check()["opened"]!!.jsonPrimitive.boolean)
        assertTrue(failing.check()["next"]!!.jsonPrimitive.content.contains("Do not say that it was tested"))
        assertEquals(1, store.list().size)
        assertNull(MiniAppCheck.unsolved("miniapp_create", failing.content))
        // The user pressed stop: the thread has to stay interrupted for the loop to see it.
        val stopped = miniAppTools(MiniAppStore(tmp.newFolder().toPath()), trial = { throw InterruptedException() }).run(createCall())
        assertTrue(Thread.interrupted()); assertEquals(ToolStatus.OK, stopped.status)
        // Without a trial the result stays as it was.
        assertFalse(miniAppTools(MiniAppStore(tmp.newFolder().toPath())).run(createCall()).content.contains("\"check\""))
    }

    @Test fun errorsSeenWhileUsingItAreShownWithTheSourceUntilThePageChanges() {
        val dir = tmp.newFolder().toPath(); val store = MiniAppStore(dir); store.define(def(), false)
        val log = MiniAppProblemLog(dir.resolve("problems.json"), store)
        log.add("water", 1, broken); log.add("water", 1, broken); log.add("water", 1, broken.copy(message = "第二个", quiet = true))
        log.add("gone", 1, broken)
        val reopened = MiniAppProblemLog(dir.resolve("problems.json"), store)
        assertEquals(listOf(2, 1), reopened.of("water").map { it.times })
        val tools = miniAppTools(store, problems = reopened)
        val read = tools.run(call("miniapp_read_source")).content
        assertTrue(read, read.contains("errors_while_used=[{\"what\":\"ReferenceError: addItem is not defined\",\"line\":3"))
        assertTrue(tools.run(call("miniapp_read_source", "find" to "save")).content.contains("errors_while_used="))
        assertFalse(tools.run(call("miniapp_read_source", "offset" to 0)).content.contains("errors_while_used="))
        // Using the app does not count as a change of the page, a new version does.
        store.append("water", JsonPrimitive(1)); assertEquals(2, reopened.of("water").size)
        store.define(def(html + "<p>新</p>"), true)
        assertTrue(reopened.of("water").isEmpty())
        reopened.add("water", 1, broken) // still the old page, open on the screen
        assertTrue(reopened.of("water").isEmpty())
        reopened.add("water", 2, broken); assertEquals(1, reopened.of("water").size)
    }

    @Test fun anotherAppUnderTheSameIdStartsClean() {
        val dir = tmp.newFolder().toPath(); var now = 1_000L
        val store = MiniAppStore(dir) { now++ }; store.define(def(), false)
        val log = MiniAppProblemLog(dir.resolve("problems.json"), store); log.add("water", 1, broken)
        store.delete("water"); assertTrue(log.of("water").isEmpty())
        store.define(def(), false); assertTrue(log.of("water").isEmpty())
        java.nio.file.Files.write(dir.resolve("problems.json"), "not json".toByteArray())
        assertTrue(MiniAppProblemLog(dir.resolve("problems.json"), store).of("water").isEmpty())
    }

    @Test fun theLongestErrorsStillLeaveTheSourceWhole() {
        val dir = tmp.newFolder().toPath(); val store = MiniAppStore(dir)
        val long = (1..3000).joinToString("\n") { "<p>第 $it 行 😀 ${"\"'\\"}</p>" }
        store.define(def(long), false)
        val log = MiniAppProblemLog(dir.resolve("problems.json"), store)
        repeat(9) { log.add("water", 1, MiniAppProblem.fromPage(report("error", "$it" + "\"\\".repeat(400), line = 20 + it, after = "\"".repeat(99)), long, 11)!!) }
        val content = miniAppTools(store, problems = log).run(call("miniapp_read_source")).content
        assertTrue("${content.length}", content.length <= AgentLoop.MAX_TOOL_RESULT_CHARS)
        assertTrue(content.contains("errors_while_used=[{\"what\":\"0"))
        // Even the longest single error fits, or there would be nothing to show.
        val longest = MiniAppProblem("\"".repeat(201), 9_999, "\"".repeat(121), "\"".repeat(25), 20)
        assertEquals(1, MiniAppProblem.fitting(listOf(longest), 1_600).size)
    }

    @Test fun theSameProblemAfterThreeChangesIsSeenAsStuck() {
        fun result(problems: List<MiniAppProblem>) = ToolResult("c", "miniapp_patch", ToolStatus.OK,
            buildJsonObject { put("id", "water"); put("check", MiniAppCheck.of(problems).toJson()) }.toString(), "")
        val errors = RepeatedErrors()
        assertEquals(1, errors.note("miniapp_create", "a", result(listOf(broken)), 1))
        assertEquals(2, errors.note("miniapp_patch", "b", result(listOf(broken.copy(line = 8))), 2))
        assertEquals(3, errors.note("miniapp_patch", "d", result(listOf(broken)), 3))
        assertEquals(1, errors.note("miniapp_patch", "e", result(listOf(broken.copy(message = "TypeError: list is null"))), 4))
        assertEquals(0, errors.note("miniapp_patch", "f", result(emptyList()), 5))
        assertEquals(1, errors.note("miniapp_patch", "g", result(listOf(broken)), 6))
    }

    @Test fun readyIsNotAcceptedWhileTheLastCheckFoundErrors() {
        fun check() = FinalAnswerCheck { what, _ -> "$what" }
        fun ToolOutput.asResult(name: String) = ToolResult("c", name, status, content, "")
        val store = MiniAppStore(tmp.newFolder().toPath()); var found = listOf(broken)
        val tools = miniAppTools(store, trial = { MiniAppCheck.of(found) })
        val created = tools.run(createCall()).asResult("miniapp_create")
        val first = check().apply { record(createCall(), ToolRisk.WRITE, created) }
        val asked = first.notice("做好了，打开就能用！")
        assertTrue("$asked", asked!!.contains("still found errors"))
        assertFalse(asked.contains("addItem"))
        assertNull(first.notice("做好了，打开就能用！"))

        found = emptyList()
        val patch = call("miniapp_patch", "note" to "修", "edits" to listOf(mapOf("find" to "addItem('水')", "replace" to "0")))
        val fixed = check().apply { record(createCall(), ToolRisk.WRITE, created); record(patch, ToolRisk.WRITE, tools.run(patch).asResult("miniapp_patch")) }
        assertNull(fixed.notice("做好了。"))
        val deleted = check().apply { record(createCall(), ToolRisk.WRITE, created); record(call("miniapp_delete"), ToolRisk.WRITE, ToolResult("c", "miniapp_delete", ToolStatus.OK, "true", "")) }
        assertNull(deleted.notice("已经删掉。"))
    }

    @Test fun theModelIsToldWhatDoesNotWorkInAMiniApp() {
        for (part in listOf("confirm()", "localStorage", "`check`", "errors recorded")) assertTrue(part, MiniAppPromptGuide.PACK_GUIDE.contains(part))
    }
}
