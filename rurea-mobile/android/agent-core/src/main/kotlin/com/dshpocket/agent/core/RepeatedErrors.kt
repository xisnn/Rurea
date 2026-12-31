package com.dshpocket.agent.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Sees that a task keeps getting one error, however the model words its calls.
 *
 * [AgentLoop] stops a call that fails three times unchanged. A model that rewrites its script each time gets past
 * that, so this compares what came back, without the parts that differ by themselves: line numbers, times, ids.
 * It never stops a new call, because only running it shows whether the new idea works; it tells the model.
 */
internal class RepeatedErrors {
    private class Seen(var step: Int) {
        var times = 1
        val tools = mutableSetOf<String>()
        /** How often each exact call gave this error. */
        val calls = mutableMapOf<String, Int>()
    }

    private val errors = mutableMapOf<String, Seen>()

    /** Commands that ran and failed. A refused one is not here: the user already gave an answer to it. */
    private val failedCommands = mutableSetOf<String>()

    /** Takes the result of one call, [callKey] being its tool and arguments. Returns how often its error came, 0 for none. */
    fun note(tool: String, callKey: String, result: ToolResult, step: Int): Int {
        errors.values.removeAll { step - it.step > FORGET_AFTER_STEPS }
        if (tool == SANDBOX && result.status == ToolStatus.ERROR) failedCommands += callKey else failedCommands -= callKey
        // A saved mini app whose check still fails is the same error again, whatever the change was.
        val broken = if (result.status == ToolStatus.OK) MiniAppCheck.unsolved(tool, result.content)?.ifEmpty { null } else null
        if (result.status == ToolStatus.OK && broken == null) {
            // Commands of the sandbox have little in common: a listing that worked does not mean the script works now.
            errors.values.removeAll { if (tool == SANDBOX) callKey in it.calls else tool in it.tools }
            return 0
        }
        val kind = broken?.let { "mini app\n" + steady(it) } ?: kindOf(tool, result.status, result.content) ?: return 0
        val seen = errors.getOrPut(kind) { Seen(step) }
        // Calls of one reply were all written before the first of these errors was read.
        if (seen.step != step) seen.times++
        seen.step = step
        seen.tools += tool
        seen.calls[callKey] = (seen.calls[callKey] ?: 0) + 1
        return seen.times
    }

    /** The commands that are a new attempt after this result, because the files they use were changed. */
    fun worthRunningAgain(tool: String, result: ToolResult): Set<String> {
        val changed = result.status == ToolStatus.OK && when (tool) {
            "workspace_write", "workspace_append" -> true
            SANDBOX -> "\"producedFiles\":[\"" in result.content
            else -> false
        }
        return if (changed) failedCommands.toSet().also { failedCommands.clear() } else emptySet()
    }

    /** What the user adds during the task can be just what was missing. */
    fun userWrote() = errors.clear()

    /** True when this exact call keeps giving one error, whatever was changed before it. */
    fun hopeless(callKey: String): Boolean = errors.values.any { (it.calls[callKey] ?: 0) >= SAME_CALL_LIMIT }

    companion object {
        private const val SANDBOX = "sandbox_exec"
        private const val TELL_AT = 3
        private const val TELL_TO_STOP_AT = 5
        private const val SAME_CALL_LIMIT = 6
        private const val FORGET_AFTER_STEPS = 12
        private const val MAX_CHARS = 2_000
        private const val MAX_LINES = 20

        /** The error itself is not quoted: its text can come from a web page or a service. */
        fun notice(times: Int): String = when {
            times < TELL_AT -> ""
            times < TELL_TO_STOP_AT ->
                "\n[Harness Notice: The same error has come back $times times. What you changed in between did not reach its cause, so do not send " +
                    "another variation of the same idea. Find the cause first: read the whole error and check the input, file, screen or setting " +
                    "it is about. Then take a different approach, or stop and tell the user what you tried and what is in the way.]"
            else ->
                "\n[Harness Notice: The same error has come back $times times. Stop trying this. Tell the user what you tried, what the error says " +
                    "and what you need from them.]"
        }

        /** What two results must share to be the same error; null when there is no error to compare. */
        fun kindOf(tool: String, status: ToolStatus, content: String): String? {
            if (status != ToolStatus.ERROR || UncertainSends.mayHaveWorked(status, content)) return null
            val json = if (content.startsWith("{")) runCatching { Json.parseToJsonElement(content) as? JsonObject }.getOrNull() else null
            val text = when {
                json == null -> content
                tool == SANDBOX -> commandError(json) ?: return null
                else -> listOf("code", "error", "message", "detail").mapNotNull { json.text(it) }.joinToString("\n").ifEmpty { content }
            }
            return steady(text.take(MAX_CHARS)).ifEmpty { null }
        }

        /** The lines that name the error. A command such as grep fails without a word when it finds nothing: no error. */
        private fun commandError(receipt: JsonObject): String? {
            val code = receipt.text("code").orEmpty()
            if (!code.startsWith("SANDBOX_EXIT_")) return code
            val stderr = receipt.text("stderr").orEmpty().lines().filter(String::isNotBlank)
            val stdout = receipt.text("stdout").orEmpty().lines().filter(String::isNotBlank)
            return errorLines(stderr) ?: errorLines(stdout) ?: stderr.lastOrNull()
        }

        /** Indented lines are the places a stack trace went through. */
        private fun errorLines(lines: List<String>): String? =
            lines.filter { !it[0].isWhitespace() && ERROR_WORD.containsMatchIn(it) }.distinct().takeLast(MAX_LINES)
                .joinToString("\n").ifEmpty { null }

        private fun steady(text: String): String =
            CHANGING.fold(text.lowercase()) { rest, (part, instead) -> part.replace(rest, instead) }.replace(SPACES, " ").trim()

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        private val ERROR_WORD = Regex(
            "error|exception|fail|fatal|denied|not found|no such|cannot|can't|unable|invalid|unexpected|refused|错误|失败|异常|找不到",
            RegexOption.IGNORE_CASE,
        )
        private val SPACES = Regex("\\s+")

        /** Applied in this order to lower-case text. Other numbers stay: "404" and "403", "3 failed" and "1 failed" are not the same. */
        private val CHANGING = listOf(
            Regex("\\d{4}-\\d{2}-\\d{2}[t ]\\d{2}:\\d{2}(:\\d{2})?([.,]\\d+)?(z|[+-]\\d{2}:?\\d{2})?") to "#",
            Regex("\\b\\d{1,2}:\\d{2}:\\d{2}([.,]\\d+)?") to "#",
            Regex("\\b(request|trace|session|run)[-_ ]?id\"?\\s*[:=]?\\s*\"?[a-z0-9_-]+") to "$1 id",
            Regex("\\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\\b") to "#",
            Regex("\\b0x[0-9a-f]+") to "#",
            Regex("/tmp/[^\\s'\":]+") to "/tmp/#",
            Regex("\\b(lines?|columns?|col|char|position|offset)\\s*[:#]?\\s*\\d+") to "$1 #",
            Regex("(\\.[a-z]{1,5}):\\d+(:\\d+)?") to "$1",
            Regex(": ?\\d+: ") to ": ",
            Regex("\\b\\d+([.]\\d+)? ?(ms|s|sec|seconds|milliseconds|毫秒|秒)\\b") to "#",
        )
    }
}
