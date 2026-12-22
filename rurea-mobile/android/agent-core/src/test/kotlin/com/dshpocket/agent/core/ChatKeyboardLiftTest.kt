package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatKeyboardLiftTest {
    private val tall = 2413
    private val keyboard = 1173

    /** A scroll view that clamps like the real one, also when the layout changes its height. */
    private class History(var content: Int, var viewport: Int, var y: Int) {
        val end get() = (content - viewport).coerceAtLeast(0)
        /** Content line that sits right above the composer. */
        val bottomLine get() = y + viewport
        fun scrollTo(target: Int): Int { y = target.coerceIn(0, end); return y }
        fun layout(height: Int) { viewport = height; scrollTo(y) }
    }

    private fun ChatKeyboardLift.frame(lift: Int, history: History) = onFrame(lift, history.y, history::scrollTo)

    @Test
    fun newestMessageStaysAboveTheComposerThroughOpenAndClose() {
        val history = History(content = 42597, viewport = tall, y = 42597 - tall)
        val lift = ChatKeyboardLift()
        lift.frame(0, history)
        history.layout(tall - keyboard)
        lift.frame(keyboard, history)
        assertEquals(42597, history.bottomLine)
        history.layout(tall)
        lift.frame(0, history)
        assertEquals(42597, history.bottomLine)
        assertEquals(42597 - tall, history.y)
    }

    @Test
    fun readingPositionIsLiftedAndRestoredExactly() {
        val history = History(content = 42597, viewport = tall, y = 32100)
        val line = history.bottomLine
        val lift = ChatKeyboardLift()
        lift.frame(0, history)
        history.layout(tall - keyboard)
        lift.frame(keyboard, history)
        assertEquals(line, history.bottomLine)
        history.layout(tall)
        lift.frame(0, history)
        assertEquals(32100, history.y)
    }

    @Test
    fun scrollingWhileTheKeyboardIsOpenIsKeptWhenItCloses() {
        val history = History(content = 42597, viewport = tall, y = 32100)
        val lift = ChatKeyboardLift()
        lift.frame(0, history)
        history.layout(tall - keyboard)
        lift.frame(keyboard, history)
        history.scrollTo(history.y - 5000)
        lift.frame(keyboard, history)
        history.layout(tall)
        lift.frame(0, history)
        assertEquals(27100, history.y)
    }

    @Test
    fun repliesArrivingWhileTypingLeaveTheNewestLineInViewAfterClosing() {
        val history = History(content = 1600, viewport = tall, y = 0)
        val lift = ChatKeyboardLift()
        lift.frame(0, history)
        history.layout(tall - keyboard)
        lift.frame(keyboard, history)
        assertEquals(1600, history.bottomLine)
        history.content = 6000
        history.scrollTo(history.end)
        lift.frame(keyboard, history)
        history.layout(tall)
        lift.frame(0, history)
        assertEquals(6000, history.bottomLine)
    }

    @Test
    fun shortConversationsUseTheRoomBelowThemFirst() {
        assertEquals(keyboard, ChatKeyboardLift.pendingShift(keyboard, tall, 42597))
        assertEquals(keyboard, ChatKeyboardLift.pendingShift(keyboard, tall, tall))
        assertEquals(keyboard - (tall - 1600), ChatKeyboardLift.pendingShift(keyboard, tall, 1600))
        assertEquals(0, ChatKeyboardLift.pendingShift(keyboard, tall, 400))
        assertEquals(0, ChatKeyboardLift.pendingShift(-300, tall, 42597))
        assertEquals(0, ChatKeyboardLift.pendingShift(0, tall, 42597))
    }

    @Test
    fun reopeningThePageWithTheKeyboardUpStillReturnsToTheRestPosition() {
        val history = History(content = 42597, viewport = tall - keyboard, y = 33273)
        val lift = ChatKeyboardLift()
        lift.frame(keyboard, history)
        history.layout(tall)
        lift.frame(0, history)
        assertEquals(32100, history.y)

        lift.reset()
        history.scrollTo(100)
        lift.frame(0, history)
        assertEquals(100, history.y)
    }

    // Sizes from a phone with Android 14: status bar 120, navigation bar 56, keyboard 1229.
    @Test
    fun pageMadeShorterByTheSystemCountsAsLift() {
        assertEquals(0, ChatKeyboardLift.laidOutLift(3200, pageBottom = 3144, barsBottom = 56, composerMargin = 14, restMargin = 14))
        assertEquals(keyboard, ChatKeyboardLift.laidOutLift(3200, pageBottom = 1971, barsBottom = 56, composerMargin = 14, restMargin = 14))
    }

    @Test
    fun largerComposerMarginOnAnEdgeToEdgePageCountsAsLift() {
        assertEquals(0, ChatKeyboardLift.laidOutLift(3200, pageBottom = 3200, barsBottom = 56, composerMargin = 56, restMargin = 56))
        assertEquals(keyboard + 14, ChatKeyboardLift.laidOutLift(3200, pageBottom = 3200, barsBottom = 56, composerMargin = 1243, restMargin = 56))
    }
}
