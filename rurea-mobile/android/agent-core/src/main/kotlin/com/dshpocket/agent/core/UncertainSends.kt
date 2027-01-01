package com.dshpocket.agent.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Sends of the running task whose result nobody saw. An unchanged screen does not prove that nothing was sent, so
 * pressing the same button again is the user's decision, whatever the approval mode.
 */
class UncertainSends {
    /** [place] is the app or website, [label] the word on the button. */
    data class Target(val place: String, val label: String)

    private enum class Outcome { SEEN, UNCLEAR, NOT_PRESSED }

    private val open = linkedSetOf<Target>()

    @Synchronized fun any(): Boolean = open.isNotEmpty()
    @Synchronized fun labels(): List<String> = open.map { it.label }.distinct()
    @Synchronized fun isUnclear(target: Target?): Boolean = target != null && target in open
    @Synchronized fun unclear(target: Target?) { target?.let(open::add) }
    @Synchronized fun settled(target: Target?) { target?.let(open::remove) }

    /** Takes the receipt of a phone tap on a send button, or of Enter in a field that is no search box. */
    fun tapped(target: Target?, status: ToolStatus, content: String) = when (outcome(status, content)) {
        Outcome.SEEN -> settled(target)
        Outcome.UNCLEAR -> unclear(target)
        Outcome.NOT_PRESSED -> Unit
    }

    fun review(target: Target?, verdict: ActionSafetyPolicy.Verdict): ActionSafetyPolicy.Verdict =
        if (verdict.tier == ActionSafetyPolicy.Tier.HARD_DENY || !isUnclear(target)) verdict
        else ActionSafetyPolicy.Verdict(ActionSafetyPolicy.Tier.REQUIRE_APPROVAL, CODE, REASON)

    private fun outcome(status: ToolStatus, content: String): Outcome = when (status) {
        ToolStatus.DENIED -> Outcome.NOT_PRESSED
        ToolStatus.ERROR -> if (mayHaveWorked(status, content)) Outcome.UNCLEAR else Outcome.NOT_PRESSED
        ToolStatus.OK -> if (unchanged(content)) Outcome.UNCLEAR else Outcome.SEEN
    }

    private fun unchanged(content: String): Boolean {
        val start = content.indexOf('{')
        val end = content.lastIndexOf('}')
        if (start !in 0 until end) return false
        val changes = runCatching { Json.parseToJsonElement(content.substring(start, end + 1)).jsonObject["treeChanges"] as? JsonObject }
            .getOrNull() ?: return false
        return changes.values.all { it is JsonArray && it.isEmpty() }
    }

    companion object {
        const val CODE = "REPEAT_SEND_APPROVAL"
        const val REASON = "刚才点过这个按钮，没看到结果；再点一次可能会发两遍"
        /** The page got the action and then gave no answer. */
        const val BROWSER_UNCONFIRMED = "BROWSER_ACTION_UNCONFIRMED"
        /** Enter was pressed and the page looks as before. */
        const val ENTER_UNCONFIRMED = "ENTER_UNCONFIRMED"
        private val DONE_WITHOUT_RESULT = setOf("CANCELLED", "GESTURE_TIMEOUT", "GESTURE_CANCELLED", BROWSER_UNCONFIRMED)

        /** An error that came after the action went out. "It failed" would be a guess. */
        fun mayHaveWorked(status: ToolStatus, content: String): Boolean =
            status == ToolStatus.ERROR && (content.startsWith("TAPPED") || content.startsWith(ENTER_UNCONFIRMED) || content in DONE_WITHOUT_RESULT)
    }
}
