package com.dshpocket.agent.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Counts changes per display: what moves on the main screen must not spoil a picture of the second screen. */
class DisplayRevisions {
    private val unknown = AtomicLong()
    private val displays = ConcurrentHashMap<Int, AtomicLong>()

    /** [display] is null or negative when Android does not say where the change was. It then counts for every display. */
    fun changed(display: Int?) {
        if (display == null || display < 0) unknown.incrementAndGet()
        else displays.getOrPut(display) { AtomicLong() }.incrementAndGet()
    }

    fun of(display: Int): Long = unknown.get() + (displays[display]?.get() ?: 0L)

    fun total(): Long = unknown.get() + displays.values.sumOf { it.get() }
}

object ScreenCapture {
    const val CHANGED = "SCREEN_CHANGED_DURING_CAPTURE"
    const val RATE_LIMITED = "SCREENSHOT_RATE_LIMITED"

    /** Android allows a screenshot every 0.3 to 1 second. Uneven pauses also get out of step with a ticking clock. */
    private val pausesMs = longArrayOf(400, 700, 1_050)

    /** Pages that change by themselves, such as a clock, only need another try. [pause] is false when the task was stopped. */
    fun <T> retrying(errorOf: (T) -> String?, pause: (Long) -> Boolean, take: () -> T): T {
        var result = take()
        for (ms in pausesMs) {
            val error = errorOf(result) ?: return result
            if (!error.startsWith(CHANGED) && !error.startsWith(RATE_LIMITED)) return result
            if (!pause(ms)) return result
            result = take()
        }
        return result
    }

    /**
     * The second screen as it is [now]. [nextFrame] waits until something is drawn there, which never happens on a
     * page that stands still, so it is only for when Android refuses the direct way.
     */
    fun <T : Any> secondScreen(now: () -> Result<T>, nextFrame: () -> T?): Result<T> {
        val direct = now()
        val error = direct.exceptionOrNull() ?: return direct
        if (error.message?.startsWith(RATE_LIMITED) == true) return direct
        return nextFrame()?.let { Result.success(it) } ?: direct
    }
}
