package com.dshpocket.agent.core

import org.junit.Assert.*
import org.junit.Test

class ScreenCaptureTest {
    /** The status bar and the task bar of the main screen change all the time while Rurea works on the second one. */
    @Test fun aChangeOnTheMainScreenDoesNotSpoilTheSecondScreen() {
        val revisions = DisplayRevisions()
        val before = revisions.of(27)
        repeat(5) { revisions.changed(0) }
        assertEquals(before, revisions.of(27))
        assertEquals(5, revisions.of(0))
        assertEquals(5, revisions.total())
        revisions.changed(27)
        assertNotEquals(before, revisions.of(27))
    }

    @Test fun aChangeAtAnUnknownPlaceCountsEverywhere() {
        val revisions = DisplayRevisions()
        revisions.changed(null); revisions.changed(-1)
        assertEquals(2, revisions.of(0)); assertEquals(2, revisions.of(27)); assertEquals(2, revisions.total())
    }

    @Test fun aPageThatJustChangedIsCapturedAgain() {
        val results = ArrayDeque(listOf("SCREEN_CHANGED_DURING_CAPTURE: again", "SCREENSHOT_RATE_LIMITED: wait", "ok"))
        val pauses = mutableListOf<Long>()
        val got = ScreenCapture.retrying({ it.takeIf { r -> r != "ok" } }, { pauses += it; true }) { results.removeFirst() }
        assertEquals("ok", got)
        assertEquals(2, pauses.size)
        assertTrue("Android's shortest interval", pauses.all { it > 333 })
    }

    @Test fun otherRefusalsAndAStoppedTaskAreFinal() {
        var taken = 0
        fun run(error: String, goOn: Boolean) = ScreenCapture.retrying({ it }, { goOn }) { taken++; error }
        assertEquals("SENSITIVE_SCREEN", run("SENSITIVE_SCREEN", true)); assertEquals(1, taken)
        taken = 0; run(ScreenCapture.CHANGED, false); assertEquals(1, taken)
        taken = 0; assertEquals(ScreenCapture.CHANGED, run(ScreenCapture.CHANGED, true)); assertEquals("gives up", 4, taken)
    }

    @Test fun aStillSecondScreenIsNotWaitedFor() {
        fun waited(): String? = throw AssertionError("a page that stands still draws no new frame")
        assertEquals("now", ScreenCapture.secondScreen({ Result.success("now") }, ::waited).getOrThrow())
        val limited = Result.failure<String>(IllegalStateException("SCREENSHOT_RATE_LIMITED: wait 1s before retrying"))
        assertTrue(ScreenCapture.secondScreen({ limited }, ::waited).isFailure)
        val refused = Result.failure<String>(IllegalStateException("SCREENSHOT_UNSUPPORTED"))
        assertEquals("frame", ScreenCapture.secondScreen({ refused }) { "frame" }.getOrThrow())
        assertEquals("SCREENSHOT_UNSUPPORTED", ScreenCapture.secondScreen({ refused }) { null }.exceptionOrNull()?.message)
    }
}
