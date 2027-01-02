package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** On a phone the model turned a date wheel on after the user had said no, each time with slightly other numbers. */
class RefusedPointingTest {
    private fun tool(name: String) = object : AgentTool {
        override val risk = ToolRisk.PHONE
        override val spec = ToolSpec(name, name)
        override fun execute(call: ToolCall) = ToolOutput(ToolStatus.OK, "done")
    }

    private var asked = 0
    private var answer = ApprovalDecision.REJECT
    private val executor = ActionExecutor(ToolRegistry(listOf("phone_gesture", "phone_tap_xy", "phone_tap").map(::tool)),
        ApprovalGate { asked++; answer })
    private fun call(name: String, n: Int) = executor.execute("run", ToolCall("c$n", name, mapOf("fromY" to n)))

    @Test fun aRefusedDragIsNotAskedAgainWithOtherNumbers() {
        val first = call("phone_gesture", 1)
        assertEquals("approval rejected", first.content)
        assertTrue("Do not do the same by other means" in ToolRecoveryPolicy.formatToolFeedback(ToolCall("c", "phone_gesture", emptyMap()), null, first, emptyList(), 1))
        val again = call("phone_gesture", 2)
        assertTrue(again.content, again.status == ToolStatus.DENIED && again.content.startsWith("REFUSED_BY_USER"))
        assertEquals("the user was asked once", 1, asked)
        call("phone_tap_xy", 3); assertEquals("another kind of action is another question", 2, asked)
    }

    @Test fun aNewMessageOfTheUserAllowsAskingAgain() {
        call("phone_gesture", 1); answer = ApprovalDecision.ALLOW_ONCE
        assertEquals(ToolStatus.DENIED, call("phone_gesture", 2).status)
        executor.userSpoke()
        assertEquals(ToolStatus.OK, call("phone_gesture", 3).status)
    }

    @Test fun tapsOnNamedButtonsAreStillAskedOneByOne() {
        call("phone_tap", 1); answer = ApprovalDecision.ALLOW_ONCE
        assertEquals("another button may be fine", ToolStatus.OK, call("phone_tap", 2).status)
    }
}
