package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatKeyboardLiftTest {
    private val tall = 2413
    private val keyboard = 1173

    /** A scroll view that clamps like the real one, also when the layout changes its height. */
    private class History(var content: Int, var viewport: Int, var y: Int, var width: Int = 1440) {
        val end get() = (content - viewport).coerceAtLeast(0)
        /** Content line that sits right above the composer. */
        val bottomLine get() = y + viewport
        fun scrollTo(target: Int): Int { y = target.coerceIn(0, end); return y }
        fun layout(height: Int) { viewport = height; scrollTo(y) }
    }

    private fun ChatKeyboardLift.frame(history: History) =
        onFrame(history.width, history.viewport, history.y, history::scrollTo)

    private fun open(history: History) = ChatKeyboardLift().also {
        it.frame(history)
        history.layout(tall - keyboard)
        it.frame(history)
    }

    private fun ChatKeyboardLift.close(history: History) {
        history.layout(tall)
        frame(history)
    }

    @Test
    fun newestMessageStaysAboveTheComposerThroughOpenAndClose() {
        val history = History(content = 42597, viewport = tall, y = 42597 - tall)
        val lift = open(history)
        assertEquals(42597, history.bottomLine)
        lift.close(history)
        assertEquals(42597, history.bottomLine)
        assertEquals(42597 - tall, history.y)
    }

    @Test
    fun readingPositionIsLiftedAndRestoredExactly() {
        for (start in listOf(0, 75, 32100, 39984)) {
            val history = History(content = 42597, viewport = tall, y = start)
            val line = history.bottomLine
            val lift = open(history)
            assertEquals(line, history.bottomLine)
            lift.close(history)
            assertEquals(start, history.y)
        }
    }

    @Test
    fun scrollingWhileTheKeyboardIsOpenIsKeptWhenItCloses() {
        val history = History(content = 42597, viewport = tall, y = 32100)
        val lift = open(history)
        history.scrollTo(history.y - 5000)
        lift.frame(history)
        lift.close(history)
        assertEquals(27100, history.y)
    }

    @Test
    fun repliesArrivingWhileTypingLeaveTheNewestLineInViewAfterClosing() {
        val history = History(content = 1600, viewport = tall, y = 0)
        val lift = open(history)
        assertEquals(1600, history.bottomLine)
        history.content = 6000
        history.scrollTo(history.end)
        lift.frame(history)
        lift.close(history)
        assertEquals(6000, history.bottomLine)
    }

    @Test
    fun composerGrowingLineByLineCarriesTheHistoryAlong() {
        val history = History(content = 42597, viewport = tall, y = 32100)
        val line = history.bottomLine
        val lift = ChatKeyboardLift()
        lift.frame(history)
        for (height in listOf(tall - 60, tall - 120, tall - 180)) {
            history.layout(height)
            lift.frame(history)
            assertEquals(line, history.bottomLine)
        }
        lift.close(history)
        assertEquals(32100, history.y)
    }

    @Test
    fun turningThePhoneOrReopeningThePageStartsOver() {
        val history = History(content = 42597, viewport = tall, y = 32100)
        val lift = ChatKeyboardLift()
        lift.frame(history)
        history.width = 3200
        history.layout(900)
        lift.frame(history)
        assertEquals(32100, history.y)

        lift.reset()
        history.layout(tall)
        lift.frame(history)
        assertEquals(32100, history.y)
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
}
