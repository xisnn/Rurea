package com.dshpocket.agent.core

/**
 * What the previous turn really did, told to the model with the next message.
 *
 * Earlier turns come back as text only. Seen on a phone: from a chat full of answers without a single tool the model
 * learned to answer without one, and it called a turn that really ran made up. The line stands with the user's message
 * and not in the model's own answer, where it would learn to write such records itself. It is stored with that message,
 * so later turns repeat the same bytes and the prompt cache stays valid.
 */
object EarlierTools {
    private const val MAX_GROUPS = 12
    private val PLAIN_NAME = Regex("[A-Za-z0-9_]{1,29}")

    fun note(run: RunSnapshot?): String {
        if (run == null || run.goal == FileRunStore.PRIVATE_TURN) return ""
        val done = run.events.filter { it.type == "tool_finished" && it.toolName != null }
        if (done.isEmpty()) {
            if (run.lastToolName != null || !FinalAnswerCheck.asksForAction(run.goal.orEmpty())) return ""
            return "\n[App record, not written by the user: no tool ran in the previous turn, so nothing was opened, typed, pressed or sent " +
                "then. If the user wants an action now, call the tools in this turn instead of offering to.]"
        }
        val groups = mutableListOf<Pair<String, Int>>()
        for (event in done) {
            val label = "${name(event.toolName!!)} ${outcome(event)}"
            if (groups.lastOrNull()?.first == label) groups[groups.lastIndex] = label to groups.last().second + 1 else groups += label to 1
        }
        // The run keeps only its latest events, so a long list may have lost its beginning.
        val cut = groups.size > MAX_GROUPS || run.events.size >= FileRunStore.MAX_EVENTS
        return "\n[App record, not written by the user: tools that ran in the previous turn" + (if (cut) ", latest ones" else "") + ": " +
            groups.takeLast(MAX_GROUPS).joinToString("; ") { (label, times) -> if (times == 1) label else "$label x$times" } +
            ". These results are from then. A new request needs new tool calls, even when it repeats an earlier one.]"
    }

    /** A connector may use any name. One that looks like a key would mark the whole message as private. */
    private fun name(tool: String) = tool.takeIf { PLAIN_NAME.matches(it) && ChatSearchText.safe(it) } ?: "another tool"

    private fun outcome(event: RunEventRecord): String {
        val status = ToolStatus.entries.firstOrNull { it.name == event.status }
        return when {
            status == ToolStatus.OK -> "OK"
            status == ToolStatus.DENIED -> "not allowed"
            status != null && UncertainSends.mayHaveWorked(status, event.detail) -> "done, no result seen"
            else -> "failed"
        }
    }
}
