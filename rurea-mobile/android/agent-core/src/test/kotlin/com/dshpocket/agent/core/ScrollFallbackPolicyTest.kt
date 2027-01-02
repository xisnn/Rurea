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

    /** Lines of a page of 2580 points, 190 each, under a bar that stays; [from] is the first line shown. */
    private fun page(from: Int, first: Int = 0, lines: Int = 13) = listOf(ScrollFallbackPolicy.Mark("address", 0, 150), ScrollFallbackPolicy.Mark("menu", 2900, 120)) +
        (0 until lines).map { ScrollFallbackPolicy.Mark("line ${from + it}", 200 + first + it * 190, 60) }

    @Test fun aShortStepIsMeasuredOnTheWordsThatStay() {
        assertEquals(570, ScrollFallbackPolicy.moved(page(2), page(5)))
        assertEquals("backwards as well", -570, ScrollFallbackPolicy.moved(page(5), page(2)))
        assertEquals("one of them is cut off at the edge", 570, ScrollFallbackPolicy.moved(page(2), page(5).map { if (it.label == "line 5") it.copy(top = 200, height = 20) else it }))
        // As read on a phone: every line lost one point of its height, and for that no way was found at all.
        val edge = listOf(ScrollFallbackPolicy.Mark("line 11", 1904, 136), ScrollFallbackPolicy.Mark("line 12", 2107, 136), ScrollFallbackPolicy.Mark("line 13", 2310, 136), ScrollFallbackPolicy.Mark("line 14", 2513, 136), ScrollFallbackPolicy.Mark("line 15", 2716, 127))
        val later = listOf(ScrollFallbackPolicy.Mark("line 11", 1295, 137), ScrollFallbackPolicy.Mark("line 12", 1498, 137), ScrollFallbackPolicy.Mark("line 13", 1701, 137), ScrollFallbackPolicy.Mark("line 14", 1904, 137), ScrollFallbackPolicy.Mark("line 15", 2107, 137))
        assertEquals(609, ScrollFallbackPolicy.moved(edge, later))
        assertEquals("nothing moved", 0, ScrollFallbackPolicy.moved(page(2), page(2)))
        assertEquals("the last crawl of a glide", 0, ScrollFallbackPolicy.moved(page(2), page(2, first = 2)))
        assertNull("another page", ScrollFallbackPolicy.moved(page(2), listOf(ScrollFallbackPolicy.Mark("address", 0, 150))))
        assertNull("no line is on both", ScrollFallbackPolicy.moved(page(2), page(40)))
        assertNull("the same words everywhere", ScrollFallbackPolicy.moved(List(9) { ScrollFallbackPolicy.Mark("Add", it * 200, 60) }, List(9) { ScrollFallbackPolicy.Mark("Add", it * 200 + 90, 60) }))
        assertNull("one word alone may be a clock", ScrollFallbackPolicy.moved(page(2, lines = 1), page(2, first = 90, lines = 1)))
    }

    /** Goods with prices: after a whole page nothing is left of the first picture, but many numbers are there again in other rows. */
    @Test fun theSamePriceInAnotherRowIsNoMeasure() {
        fun goods(from: Int, rows: Int = 24) = (from until from + rows).flatMap { i -> (0..9).map { j -> ScrollFallbackPolicy.Mark(if (j == 0) "goods $i" else "${i * j}", 200 + (i - from) * 90, 90) } }
        for (next in 23..60) assertNull("$next", ScrollFallbackPolicy.moved(goods(0), goods(next)))
        for (next in 1..22) for (start in listOf(0, 7, 40)) ScrollFallbackPolicy.moved(goods(start), goods(start + next)).let { assertTrue("$start+$next: $it", it == null || it == next * 90) }
        fun named(from: Int) = (from until from + 24).map { ScrollFallbackPolicy.Mark("goods $it", 200 + (it - from) * 90, 90) }
        assertEquals(450, ScrollFallbackPolicy.moved(named(0), named(5)))
    }

    @Test fun shortStepsGoOnUntilMostOfThePageHasPassed() {
        fun whole(step: Int, height: Int): Int { var total = step; while (ScrollFallbackPolicy.goesOn(total, step, height)) total += step; return total }
        assertEquals("a browser: four fifths, and the last lines are still there", 2280, whole(570, 2580))
        assertEquals("a list that moves a page at once is left alone", 2300, whole(2300, 2580))
        assertEquals(1400, whole(1400, 2580))
        assertFalse(ScrollFallbackPolicy.goesOn(0, 0, 2580))
        assertFalse(ScrollFallbackPolicy.goesOn(10, 10, 0))
    }

    @Test fun aPageIsFollowedUntilItRests() {
        fun follow(vararg looks: List<ScrollFallbackPolicy.Mark>) = ScrollFallbackPolicy.Follow(page(2)).let { page -> looks.map { page.look(it).name.first() }.joinToString("") to page.way }
        assertEquals("a glide", "GGGR" to 570, follow(page(3, first = 60), page(5), page(5), page(5)))
        val torn = page(2).take(2) + page(30, lines = 11).takeLast(8)
        assertNull(ScrollFallbackPolicy.moved(page(2), torn))
        assertEquals("half old and half new for a moment", "GGGGR" to 570, follow(torn, torn, page(5), page(5), page(5)))
        assertEquals("an old picture comes once more", "GGGGR" to 570, follow(page(5), page(2), page(5), page(5), page(5)))
        assertEquals("the end of the list", "GGGGR" to 0, follow(page(2), page(2), page(2), page(2), page(2)))
        assertEquals("a whole new page", "GGGGL" to 0, follow(page(40), page(40), page(40), page(40), page(40)))
    }

    @Test fun `a swipe stays off the keyboard`() {
        val edges = ScrollFallbackPolicy.Insets(8, 32, 8, 32)
        val keyboard = VisibleArea.Box(0, 1800, 1440, 3200)
        for (way in listOf("down", "up", "left", "right")) {
            val free = ScrollFallbackPolicy.swipe(way, 1440, 3200, edges)!!
            val beside = ScrollFallbackPolicy.swipe(way, 1440, 3200, ScrollFallbackPolicy.besideKeyboard(3200, keyboard, edges)!!)!!
            assertFalse(way, keyboard.isTouchedBy(beside.fromX, beside.fromY, beside.toX, beside.toY))
            if (way == "down" || way == "up") assertTrue("without the keyboard it passes there", keyboard.isTouchedBy(free.fromX, free.fromY, free.toX, free.toY))
        }
        val floating = VisibleArea.Box(100, 200, 900, 1100)
        ScrollFallbackPolicy.swipe("down", 1440, 3200, ScrollFallbackPolicy.besideKeyboard(3200, floating, edges)!!)!!.let {
            assertFalse("below one that floats near the top", floating.isTouchedBy(it.fromX, it.fromY, it.toX, it.toY))
        }
        assertNull("no room left", ScrollFallbackPolicy.besideKeyboard(1440, VisibleArea.Box(0, 100, 3200, 1440), edges))
    }
}
