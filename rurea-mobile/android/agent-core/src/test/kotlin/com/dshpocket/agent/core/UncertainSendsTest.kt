package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pressing "send" again without having seen the result can send twice. */
class UncertainSendsTest {
    private val send = UncertainSends.Target("com.example.chat", "发送")
    private val free = ActionSafetyPolicy.Verdict(ActionSafetyPolicy.Tier.AUTONOMOUS, "FULL_ACCESS_AUTONOMOUS", "")
    private fun receipt(changes: String) = """TAPPED n5 (OK)
        {"screenId":3,"elements":[],"treeChanges":$changes}"""

    @Test fun `a send without a visible result needs the user before it is pressed again`() {
        for ((status, content) in listOf(ToolStatus.OK to receipt("""{"updated":[],"removed":[]}"""), ToolStatus.ERROR to "TAPPED n5 (OK)\nACCESSIBILITY_NO_ACTIVE_WINDOW",
            ToolStatus.ERROR to "GESTURE_TIMEOUT", ToolStatus.ERROR to "CANCELLED")) {
            val sends = UncertainSends()
            sends.tapped(send, status, content)
            val verdict = sends.review(send, free)
            assertEquals(content, ActionSafetyPolicy.Tier.REQUIRE_APPROVAL, verdict.tier)
            assertEquals(UncertainSends.CODE, verdict.code)
            assertEquals("another app is another send", free, sends.review(send.copy(place = "com.example.mail"), free))
        }
    }

    @Test fun `a send that changed the screen or never reached it stays free`() {
        for ((status, content) in listOf(ToolStatus.OK to receipt("""{"updated":[],"removed":["w1/4"]}"""), ToolStatus.ERROR to "STALE_SCREEN",
            ToolStatus.DENIED to "approval rejected")) {
            val sends = UncertainSends()
            sends.tapped(send, status, content)
            assertEquals(content, free, sends.review(send, free))
        }
    }

    @Test fun `a later visible result settles it and a refusal is never softened`() {
        val sends = UncertainSends()
        sends.tapped(send, ToolStatus.ERROR, "CANCELLED")
        val denied = free.copy(tier = ActionSafetyPolicy.Tier.HARD_DENY, code = "PAYMENT_HARD_DENIED")
        assertEquals(denied, sends.review(send, denied))
        assertTrue(sends.any())
        sends.tapped(send, ToolStatus.OK, receipt("""{"updated":[{"path":"w1/2"}],"removed":[]}"""))
        assertFalse(sends.any())
        assertEquals(free, sends.review(null, free))
    }

    @Test fun `Enter that changed nothing may have sent, Enter that was never pressed has not`() {
        val sends = UncertainSends()
        sends.tapped(send, ToolStatus.ERROR, "ENTER_NOT_PRESSED: FIELD_CHANGED. The text is in the field")
        assertFalse(sends.any())
        sends.tapped(send, ToolStatus.ERROR, UncertainSends.ENTER_UNCONFIRMED + ": Enter was pressed, but the page looks as before.")
        assertEquals(UncertainSends.CODE, sends.review(send, free).code)
    }
}
