package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandoffCardTest {
    private val screen = 2408

    @Test fun cardLeavesTheKeyboardFree() {
        val usual = HandoffCardPlace.of(keyboardUp = false, topGap = 260, bottomGap = 60)
        assertEquals(HandoffCardPlace.Place(top = false, offset = 60, compact = false), usual)
        val typing = HandoffCardPlace.of(keyboardUp = true, topGap = 260, bottomGap = 60)
        assertEquals(HandoffCardPlace.Place(top = true, offset = 260, compact = true), typing)
        // The vivo's keyboard starts at 1556: a short card under the capsule ends far above it.
        assertTrue(typing.offset + 320 < 1556)
    }

    @Test fun onlyARealKeyboardCounts() {
        assertTrue(HandoffCardPlace.isKeyboard(2408 - 1556, screen))
        assertFalse("a strip with suggestions", HandoffCardPlace.isKeyboard(120, screen))
        assertFalse(HandoffCardPlace.isKeyboard(0, screen))
        assertFalse(HandoffCardPlace.isKeyboard(500, 0))
    }

    @Test fun cardFollowsTheFingerAndStaysOnTheScreen() {
        val bottom = HandoffCardPlace.of(false, 260, 60); val top = HandoffCardPlace.of(true, 260, 60)
        assertEquals("up from the bottom edge", 560, HandoffCardPlace.dragged(bottom, 60, -500, 400, screen))
        assertEquals("down from the top edge", 760, HandoffCardPlace.dragged(top, 260, 500, 400, screen))
        assertEquals(0, HandoffCardPlace.dragged(bottom, 60, 900, 400, screen))
        assertEquals(screen - 400, HandoffCardPlace.dragged(bottom, 60, -9000, 400, screen))
        assertEquals("a card taller than the screen", 0, HandoffCardPlace.dragged(bottom, 60, -50, 3000, screen))
    }

    @Test fun modelSeesThePageWhenTheUserGivesThePhoneBack() {
        val page = HandoffReply.of(null, HandoffReply.Now.Page("{\"elements\":[\"预约成功\"]}"))
        assertTrue(page.startsWith(HandoffReply.DONE))
        assertTrue("预约成功" in page && "already done" in page)
        val moved = HandoffReply.of("the app was moved back", HandoffReply.Now.Page("{}"))
        assertTrue("the app was moved back" in moved)
    }

    @Test fun nothingIsClaimedAboutAPageThatWasNotRead() {
        for (now in listOf(HandoffReply.Now.Rurea, HandoffReply.Now.Protected("password field"), HandoffReply.Now.Unreadable)) {
            val reply = HandoffReply.of(null, now)
            assertTrue(reply, reply.startsWith(HandoffReply.DONE) && "missing" in reply && "as it is now" !in reply)
        }
        assertTrue("phone_open" in HandoffReply.of(null, HandoffReply.Now.Rurea))
    }
}
