package com.dshpocket.agent.core

/**
 * Keeps the last visible line of the chat history right above the composer.
 *
 * The keyboard, a longer draft or the tools drawer all make the list shorter from below. Scrolling by
 * the same distance, in the same frame, leaves the reader at the same line and brings it back when the
 * room returns. This holds at the newest message and in the middle of the history alike.
 */
class ChatKeyboardLift {
    private var width = 0
    private var viewport: Int? = null
    private var offset = 0

    fun reset() {
        viewport = null
    }

    /**
     * Call once per frame, after layout and before drawing.
     *
     * @param scrollTo scrolls the history and returns the offset it really reached
     */
    fun onFrame(viewportWidth: Int, viewportHeight: Int, scrollY: Int, scrollTo: (Int) -> Int) {
        val previous = viewport?.takeIf { width == viewportWidth }
        // The layout has already clamped the offset to the new height: start from the one before it.
        offset = if (previous == null || previous == viewportHeight) scrollY
        else scrollTo((offset + previous - viewportHeight).coerceAtLeast(0))
        width = viewportWidth
        viewport = viewportHeight
    }

    companion object {
        /**
         * How much higher to draw the history while the composer is drawn [composerRaise] above its
         * laid-out place. Messages that do not fill the screen leave room below them; the composer uses
         * up that room first.
         */
        fun pendingShift(composerRaise: Int, viewportHeight: Int, contentHeight: Int): Int {
            val room = (viewportHeight - contentHeight).coerceAtLeast(0)
            return (composerRaise - room).coerceAtLeast(0)
        }
    }
}
