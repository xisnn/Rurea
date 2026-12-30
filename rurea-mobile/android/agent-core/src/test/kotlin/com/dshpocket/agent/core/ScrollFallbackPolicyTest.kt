package com.dshpocket.agent.core

import org.junit.Assert.*
import org.junit.Test

class ScrollFallbackPolicyTest {
    @Test fun sensitiveScreensNeverFallback() {
        assertFalse(ScrollFallbackPolicy.shouldFallback("SCROLL_FAILED", true, false, false))
        assertFalse(ScrollFallbackPolicy.shouldFallback("SCROLL_FAILED", false, true, false))
        assertFalse(ScrollFallbackPolicy.shouldFallback("SCROLL_FAILED", false, false, true))
        assertFalse(ScrollFallbackPolicy.shouldFallback("OK", false, false, false))
        assertTrue(ScrollFallbackPolicy.shouldFallback("SCROLL_FAILED", false, false, false))
    }
    @Test fun semanticScrollFallsBackOnlyWhenTheScreenDidNotChange() {
        assertTrue(ScrollFallbackPolicy.shouldFallbackAfterSemanticScroll("before", "before", false, false, false))
        assertTrue(ScrollFallbackPolicy.shouldFallbackAfterSemanticScroll("before", null, false, false, false))
        assertFalse(ScrollFallbackPolicy.shouldFallbackAfterSemanticScroll("before", "after", false, false, false))
        assertFalse(ScrollFallbackPolicy.shouldFallbackAfterSemanticScroll(null, "after", false, false, false))
    }
    @Test fun semanticScrollFallbackFailsClosedOnSensitiveScreens() {
        for (after in listOf("before", null)) {
            assertFalse(ScrollFallbackPolicy.shouldFallbackAfterSemanticScroll("before", after, true, false, false))
            assertFalse(ScrollFallbackPolicy.shouldFallbackAfterSemanticScroll("before", after, false, true, false))
            assertFalse(ScrollFallbackPolicy.shouldFallbackAfterSemanticScroll("before", after, false, false, true))
        }
    }
    @Test fun swipeStaysInSafeAreaAndReversesDirection() {
        val down = ScrollFallbackPolicy.swipe("down", 1000, 2000, ScrollFallbackPolicy.Insets(0, 100, 0, 200))!!
        val up = ScrollFallbackPolicy.swipe("up", 1000, 2000)!!
        val left = ScrollFallbackPolicy.swipe("left", 500, 400)!!
        assertTrue(left.fromX < left.toX && left.fromY == left.toY)
        assertNull(ScrollFallbackPolicy.swipe("bad", 500, 400))
        assertEquals(500f, down.fromX)
        assertTrue(down.fromY >= 100 && down.toY <= 1800 && down.fromY > down.toY)
        assertTrue(up.fromY < up.toY)
        assertNull(ScrollFallbackPolicy.swipe("down", 0, 100))
    }

    @Test fun `down moves the list and not the row of filters above it`() {
        fun area(depth: Int, width: Int, height: Int, sideways: Boolean = false) = ScrollFallbackPolicy.Area(depth, width, height, sideways)
        val filters = area(9, 1440, 90, sideways = true)
        val plainRow = area(9, 1440, 90)
        val list = area(12, 1440, 2500)
        assertEquals(1, ScrollFallbackPolicy.target(listOf(filters, list)))
        assertEquals("a row that does not say it moves sideways is still the smaller part", 1, ScrollFallbackPolicy.target(listOf(plainRow, list)))
        // A pager with tabs is as large as the list in it. Moving the pager would open another tab.
        assertEquals(1, ScrollFallbackPolicy.target(listOf(area(6, 1440, 2600, sideways = true), list)))
        assertEquals(1, ScrollFallbackPolicy.target(listOf(area(6, 1440, 2600), list)))
        assertEquals("goods, not the narrow categories beside them", 1, ScrollFallbackPolicy.target(listOf(area(8, 340, 2500), area(8, 1100, 2500))))
        assertEquals("a small box inside the list", 0, ScrollFallbackPolicy.target(listOf(list, area(15, 1400, 300))))
        assertEquals("only rows: a swipe is left", null, ScrollFallbackPolicy.target(listOf(filters)))
        assertEquals(null, ScrollFallbackPolicy.target(emptyList()))
        assertEquals(null, ScrollFallbackPolicy.target(listOf(area(3, 0, 500))))
    }
}
