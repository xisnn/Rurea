package com.dshpocket.agent.core

/** Where the floating hand-over card sits. The user is working in another app then, so it must not lie on their keyboard. */
object HandoffCardPlace {
    /** [offset]: pixels from the top edge when [top], otherwise from the bottom edge. [compact]: title and buttons only. */
    data class Place(val top: Boolean, val offset: Int, val compact: Boolean)

    /** [topGap]: below the status bar and the running capsule. [bottomGap]: the usual distance from the bottom edge. */
    fun of(keyboardUp: Boolean, topGap: Int, bottomGap: Int): Place =
        if (keyboardUp) Place(top = true, offset = topGap, compact = true) else Place(top = false, offset = bottomGap, compact = false)

    /** Moved by hand: [down] is how far the finger went down. The card always stays on the screen. */
    fun dragged(place: Place, startOffset: Int, down: Int, cardHeight: Int, screenHeight: Int): Int =
        (if (place.top) startOffset + down else startOffset - down).coerceIn(0, (screenHeight - cardHeight).coerceAtLeast(0))

    /** A bar with a few word suggestions is not a keyboard; a real one takes at least a seventh of the screen. */
    fun isKeyboard(height: Int, screenHeight: Int): Boolean = screenHeight > 0 && height * 7 >= screenHeight
}

/**
 * What the model is told when the user gives the phone back. Without a look at the page it only knew that somebody
 * had pressed a button, and asked for a form to be filled in that was already done.
 */
object HandoffReply {
    sealed interface Now {
        data class Page(val screen: String) : Now
        data object Rurea : Now
        data class Protected(val reason: String) : Now
        data object Unreadable : Now
    }

    const val DONE = "HANDOFF_COMPLETE"

    fun of(note: String?, now: Now): String = buildString {
        append(DONE).append(if (note.isNullOrBlank()) ": the user did their part and tapped continue." else ": $note")
        append(' ')
        append(when (now) {
            is Now.Page -> "This is the page as it is now. Say what it shows, go on from it, and do not ask for anything it shows as already done:\n${now.screen}"
            Now.Rurea -> "Rurea itself is in front, so the page is not read. Open the app again with phone_open and look at it before you say what is done or still missing."
            is Now.Protected -> "The page is protected (${now.reason}) and is not read. Do not say that anything is done or missing; ask the user how it went or leave the page."
            Now.Unreadable -> "The page could not be read. Look with phone_screen before you say what is done or still missing."
        })
    }
}
