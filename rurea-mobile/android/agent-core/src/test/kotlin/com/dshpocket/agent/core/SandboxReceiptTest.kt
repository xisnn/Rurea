package com.dshpocket.agent.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** However much a command prints, the error it ended with is still there to read. */
class SandboxReceiptTest {
    private val rows = (1..4_000).joinToString("\n") { "row $it done" }
    private val traceback = "Traceback (most recent call last):\n  File \"/workspace/make.py\", line 12, in <module>\nKeyError: 'price'\n"

    private fun receipt(stdout: String = "", stderr: String = "", exit: Int = 1, files: List<String> = emptyList()): ToolOutput {
        val status = if (exit == 0) ToolStatus.OK else ToolStatus.ERROR
        return ToolOutput(status, sandboxExecJson(
            SandboxExecResult(status, if (exit == 0) "SANDBOX_OK" else "SANDBOX_EXIT_$exit", exit, stdout, stderr, 40, producedFiles = files)))
    }

    /** What the model reads of a command with this result. */
    private fun read(output: ToolOutput): String {
        val tool = object : AgentTool {
            override val spec = ToolSpec("sandbox_exec", "run")
            override val risk = ToolRisk.WRITE
            override fun execute(call: ToolCall) = output
        }
        val replies = ArrayDeque(listOf(ModelReply.Calls(listOf(ToolCall("c", "sandbox_exec", mapOf("command" to "python make.py")))), ModelReply.Text("done")))
        val model = object : ModelClient { override fun complete(request: ModelRequest): ModelReply = replies.removeFirst() }
        val run = AgentLoop(model, ActionExecutor(ToolRegistry(listOf(tool)), ApprovalGate { ApprovalDecision.ALLOW_ONCE }), MemoryRunStore())
            .run(RunSpec("run", "make the table", maxSteps = 3))
        return run.messages.filterIsInstance<AgentMessage.Tool>().single().content
    }

    private fun fields(read: String) = Json.parseToJsonElement(read.substringAfter("ERROR: ").substringBefore("\n[")).jsonObject

    @Test fun theErrorStaysWhenTheOutputBeforeItIsLong() {
        val read = read(receipt(rows, traceback))
        assertTrue(read.takeLast(300), read.contains("KeyError: 'price'"))
        assertTrue(read.length <= AgentLoop.MAX_TOOL_RESULT_CHARS)
        val stdout = fields(read).getValue("stdout").jsonPrimitive.content
        assertTrue(stdout.startsWith("row 1 done\n") && stdout.endsWith("row 4000 done") && stdout.contains("characters left out"))
    }

    @Test fun theLastLineStaysWhenTheErrorOutputItselfIsLong() {
        val warnings = (1..2_000).joinToString("\n") { "make.py:$it: FutureWarning: this will change" }
        assertTrue(read(receipt(rows, warnings + "\n" + traceback)).contains("KeyError: 'price'"))
        // Node names the error first and then lists where it was.
        val places = (1..2_000).joinToString("\n") { "    at step$it (/workspace/a.js:$it:9)" }
        assertTrue(read(receipt(rows, "TypeError: foo.bar is not a function\n$places")).contains("TypeError: foo.bar is not a function"))
    }

    @Test fun theFilesItMadeStayWhenACommandWorked() {
        val read = read(receipt(rows, exit = 0, files = listOf("report.csv")))
        assertTrue(read.takeLast(200), read.contains("\"producedFiles\":[\"report.csv\"]") && read.contains("row 4000 done"))
        val many = read(receipt(rows, exit = 0, files = (1..3_000).map { "charts/picture-$it.png" }))
        assertTrue(many.length <= AgentLoop.MAX_TOOL_RESULT_CHARS)
        assertTrue(many.contains("charts/picture-1.png") && many.contains("\"producedFilesTotal\":3000") && many.contains("row 4000 done"))
    }

    @Test fun textThatGrowsInJsonStillFits() {
        val odd = "\"\\\u001b[31m😀\n".repeat(6_000)
        val read = read(receipt(odd, odd + traceback))
        assertTrue(read.length <= AgentLoop.MAX_TOOL_RESULT_CHARS)
        val stderr = fields(read).getValue("stderr").jsonPrimitive.content
        assertTrue(stderr.contains("KeyError: 'price'"))
        assertFalse(stderr.indices.any { stderr[it].isHighSurrogate() && stderr.getOrNull(it + 1)?.isLowSurrogate() != true })
        assertFalse(stderr.indices.any { stderr[it].isLowSurrogate() && stderr.getOrNull(it - 1)?.isHighSurrogate() != true })
    }

    @Test fun aShortResultIsLeftAsItIs() {
        val output = receipt("saved", exit = 0, files = listOf("report.csv"))
        assertEquals(output.content, read(output))
    }

    @Test fun theErrorComesBeforeTheOutput() {
        // The step list of the chat shows the beginning of the receipt.
        assertTrue(receipt(rows, traceback).content.take(2_400).contains("KeyError: 'price'"))
    }

    @Test fun theErrorStaysWhenOlderResultsAreShortened() {
        val warnings = (1..150).joinToString("\n") { "make.py:$it: FutureWarning: this will change" }
        val shown = AgentMessage.Tool("c", "sandbox_exec", "ERROR: " + receipt(rows.take(4_000), "$warnings\n$traceback").content + RepeatedErrors.notice(3), number = 7)
        val messages = listOf(
            AgentMessage.System("s"), AgentMessage.User("make the table", task = true),
            AgentMessage.Assistant("", listOf(ToolCall("c", "sandbox_exec", mapOf("command" to "python make.py")))), shown,
        )
        val (projection, report) = ContextCompactor.compactForRequest(messages, ContextBudget(contextWindowTokens = 4_096))
        assertTrue(report.applied)
        val kept = projection.filterIsInstance<AgentMessage.Tool>().single().content
        assertTrue(kept.length.toString(), kept.length < 2_000)
        assertTrue(kept, kept.contains("KeyError: 'price'") && kept.contains("recall_result(number=7)") && kept.contains(RepeatedErrors.notice(3)))
    }
}
