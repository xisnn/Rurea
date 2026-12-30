package com.dshpocket.agent

import android.graphics.Color
import android.os.SystemClock
import android.view.Surface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.dshpocket.agent.background.BackgroundDisplayController
import com.dshpocket.agent.background.IBackgroundDisplayService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.concurrent.thread

/** Emulator only: the background screen is closed while something on it keeps moving. A crash here ends the whole app. */
@RunWith(AndroidJUnit4::class)
class BackgroundFramesAcceptance {
    /** Stands in for the helper process and draws until the screen is gone. */
    private class Moving : IBackgroundDisplayService.Default() {
        @Volatile var drawn = 0
        @Volatile var ended: Throwable? = null

        override fun createDisplay(surface: Surface, width: Int, height: Int, densityDpi: Int): Int {
            thread(isDaemon = true) {
                runCatching {
                    while (surface.isValid) {
                        surface.lockCanvas(null).let { it.drawColor(if (drawn % 2 == 0) Color.RED else Color.BLUE); surface.unlockCanvasAndPost(it) }
                        drawn++
                        SystemClock.sleep(4) // Without a pause the reader never gets to copy: it keeps looking for the latest picture.
                    }
                }.onFailure { ended = it }
            }
            return 77
        }
    }

    @Test fun closingTheScreenWhileItDrawsDoesNotEndTheApp() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.dshoutpost.p1.linkscreen", app.packageName)
        val controller = BackgroundDisplayController.get(app)
        repeat(200) { round ->
            val screen = Moving()
            synchronized(controller.lock) { controller.service = screen; controller.startRequested = true }
            controller.createDisplay(screen)
            val end = SystemClock.elapsedRealtime() + 5_000
            while (!controller.status().optBoolean("frameAvailable")) { assertTrue("a picture in round $round, ${screen.drawn} drawn, ${screen.ended}", SystemClock.elapsedRealtime() < end); SystemClock.sleep(5) }
            SystemClock.sleep(10L + round % 23)
            controller.stop()
            assertTrue("no picture is left", !controller.status().optBoolean("frameAvailable"))
        }
    }
}
