package com.dshpocket.agent.core

import com.dshpocket.agent.core.VisibleArea.Box
import com.dshpocket.agent.core.VisibleArea.Cover
import org.junit.Assert.*
import org.junit.Test

class VisibleAreaTest {
    private val app = Box(0, 0, 1080, 2400)
    private val statusBar = Cover(Box(0, 0, 1080, 63), system = true)
    private val navigationBar = Cover(Box(0, 2337, 1080, 2400), system = true)

    @Test fun systemBarsAreCropped() {
        assertEquals(app, VisibleArea.of(app, emptyList()))
        assertEquals(Box(0, 63, 1080, 2337), VisibleArea.of(app, listOf(statusBar, navigationBar)))
    }

    /** The task bar shown while Rurea works sits above every app on the main screen. */
    @Test fun rureasOwnFloatingControlsDoNotPreventAScreenshot() {
        val taskBar = Cover(Box(194, 149, 885, 243), system = true, own = true)
        val bubble = Cover(Box(980, 1200, 1080, 1300), system = false, own = true)
        assertEquals(Box(0, 63, 1080, 2400), VisibleArea.of(app, listOf(statusBar, taskBar, bubble)))
    }

    @Test fun anythingElseOnTopStillDoes() {
        assertNull("another app's floating window", VisibleArea.of(app, listOf(Cover(Box(194, 149, 885, 243), system = true))))
        assertNull("the keyboard", VisibleArea.of(app, listOf(Cover(Box(0, 1500, 1080, 2400), system = false))))
        assertNull("the notification shade", VisibleArea.of(app, listOf(Cover(app, system = true))))
        assertNull(VisibleArea.of(app, listOf(statusBar, Cover(Box(0, 200, 1080, 400), system = true))))
        assertNull(VisibleArea.of(Box(0, 0, 0, 0), emptyList()))
    }

    /** Measured on a vivo V2049A, Android 12: these two are there above every app, the whole time. */
    @Test fun backSwipeStripsAlongTheSidesDoNotPreventAScreenshot() {
        val window = Box(0, 0, 1080, 2408)
        val vivo = listOf(Cover(Box(0, 2366, 1080, 2408), system = true), Cover(Box(1008, 108, 1080, 2366), system = true),
            Cover(Box(0, 108, 72, 2366), system = true), Cover(Box(0, 0, 1080, 108), system = true))
        assertEquals(Box(0, 108, 1080, 2366), VisibleArea.of(window, vivo))
        assertEquals(Box(0, 108, 1080, 2366), VisibleArea.of(window, vivo.reversed()))
        assertNull("wide enough to read", VisibleArea.of(window, listOf(Cover(Box(880, 108, 1080, 2366), system = true))))
        assertNull("a bubble at the edge", VisibleArea.of(window, listOf(Cover(Box(1008, 900, 1080, 1000), system = true))))
        assertNull("not at an edge", VisibleArea.of(window, listOf(Cover(Box(500, 108, 560, 2366), system = true))))
        assertNull("another app's window", VisibleArea.of(window, listOf(Cover(Box(0, 108, 72, 2366), system = false))))
    }

    @Test fun windowsBesideTheAppDoNotMatter() {
        val half = Box(0, 0, 1080, 1200)
        assertEquals(half, VisibleArea.of(half, listOf(Cover(Box(0, 1200, 1080, 2400), system = false))))
    }
}
