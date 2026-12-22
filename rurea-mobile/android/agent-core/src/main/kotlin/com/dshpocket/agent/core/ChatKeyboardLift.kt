package com.dshpocket.agent.core

/**
 * Keeps the chat history together with the composer while the keyboard opens and closes.
 *
 * The composer is raised natively in the frame the keyboard moves; React lays the page out again a
 * little later. Until then the history has to be drawn higher ([pendingShift]). Once the layout has
 * made the viewport shorter, the same distance becomes real scrolling ([onFrame]), so the last line
 * the user was looking at stays right above the composer, and comes back down when the keyboard
 * closes. This holds at the newest message and in the middle of the history alike.
 */
class ChatKeyboardLift {
    private var laidOut: Int? = null
    private var scrolledBy = 0
    private var restOffset = 0

    fun reset() {
        laidOut = null
        scrolledBy = 0
        restOffset = 0
    }

    /**
     * Call once per frame before drawing.
     *
     * @param laidOutLift how far the current layout has raised the composer
     * @param scrollTo scrolls the history and returns the offset it really reached
     */
    fun onFrame(laidOutLift: Int, scrollY: Int, scrollTo: (Int) -> Int) {
        val previous = laidOut
        laidOut = laidOutLift
        if (previous == null) scrolledBy = laidOutLift
        if (previous == null || previous == laidOutLift) {
            restOffset = scrollY - scrolledBy
            return
        }
        scrolledBy = scrollTo((restOffset + laidOutLift).coerceAtLeast(0)) - restOffset
    }

    companion object {
        /**
         * How far the current layout has raised the composer above its place without a keyboard.
         * Up to Android 14 the system makes the whole page shorter; on edge-to-edge windows the page
         * keeps its height and React gives the composer a larger bottom margin. Both count.
         */
        fun laidOutLift(windowHeight: Int, pageBottom: Int, barsBottom: Int, composerMargin: Int, restMargin: Int): Int =
            (windowHeight - pageBottom - barsBottom).coerceAtLeast(0) + composerMargin - restMargin

        /**
         * How much higher to draw the history until the layout catches up. Messages that do not
         * fill the screen leave room below them; the composer uses up that room first.
         */
        fun pendingShift(composerRaise: Int, viewportHeight: Int, contentHeight: Int): Int {
            val room = (viewportHeight - contentHeight).coerceAtLeast(0)
            return (composerRaise - room).coerceAtLeast(0)
        }
    }
}
