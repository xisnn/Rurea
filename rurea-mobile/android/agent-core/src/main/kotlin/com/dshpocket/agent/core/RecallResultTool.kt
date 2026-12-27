package com.dshpocket.agent.core

/**
 * Lets the model look at an earlier tool result of the running task again after it was cleared or folded away.
 * [AgentLoop] still holds every result, so nothing is stored: it hands them over and numbers those that may come back.
 *
 * [onOldScreen] runs when an old phone screen is shown. Its element ids can name other controls by now, so the caller
 * makes the model read the screen again before the next tap.
 */
class RecallResultTool(private val onOldScreen: () -> Unit = {}) : AgentTool {
    internal var results: () -> List<AgentMessage.Tool> = { emptyList() }

    override val risk = ToolRisk.READ
    override val spec = ToolSpec(
        name = NAME,
        description = "Show an earlier tool result of this task again, exactly as it was, with its picture. Use it when a result you need was omitted or shortened to fit the context window. To see how a page or screen is now, call its own tool instead.",
        parameters = mapOf(
            "type" to "object",
            "properties" to mapOf(
                "number" to mapOf("type" to "integer", "description" to "The number given where the result was omitted, or after # in the summary. Leave it out to list all results."),
                "offset" to mapOf("type" to "integer", "description" to "Optional number of characters to skip in a long result."),
            ),
            "additionalProperties" to false,
        ),
    )

    override fun execute(call: ToolCall): ToolOutput {
        // A recalled copy carries the same number, so the first one is the original.
        val known = results().filter { it.number > 0 }.distinctBy { it.number }
        if (call.arguments["number"] == null) {
            return ToolOutput(ToolStatus.OK, known.joinToString("\n") { "#${it.number} ${it.name}: ${it.content.replace(whitespace, " ").take(LIST_CHARS)}" }
                .ifEmpty { "No earlier results can be shown." })
        }
        val number = whole(call, "number")
        val result = known.firstOrNull { it.number == number }
            ?: return ToolOutput(ToolStatus.ERROR, "There is no result #${call.arguments["number"]}. Call $NAME without a number to list them.")
        if (result.name.startsWith("phone_")) onOldScreen()
        val offset = (whole(call, "offset") ?: 0).coerceIn(0, result.content.length)
        val part = if (offset == 0) "" else ", from character $offset of ${result.content.length}"
        return ToolOutput(
            ToolStatus.OK,
            "[Earlier result #$number of ${result.name}$part. The page or screen may have changed since; read it again before acting on it.]\n" +
                result.content.drop(offset),
            if (offset == 0) result.images else emptyList(),
        )
    }

    companion object {
        const val NAME = "recall_result"
        private const val LIST_CHARS = 60
        private val whitespace = Regex("\\s+")

        internal fun numberOf(call: ToolCall): Int = whole(call, "number") ?: 0

        private fun whole(call: ToolCall, name: String): Int? =
            when (val value = call.arguments[name]) {
                is Number -> value.toInt()
                is String -> value.trim().toIntOrNull()
                else -> null
            }
    }
}
