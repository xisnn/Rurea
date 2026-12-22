package com.dshpocket.agent.core

/**
 * Waits after an action until the screen has stopped changing, instead of always waiting the same time.
 * A page that is only half loaded costs far more than the wait: the model has to look again.
 */
object ScreenSettle {
    /** [changes] counts everything that moved on screen, [pages] only windows that opened or closed. */
    data class Marks(val changes: Long, val pages: Long)

    /**
     * @param idleMs how long to wait when nothing at all happens
     * @param busyMs limit while the same page keeps moving, like a running clock or a video
     * @param pageMs limit while a new page is still loading
     * @param quietMs how long nothing may move before the page counts as finished
     */
    data class Limits(val leastMs: Long, val idleMs: Long, val busyMs: Long, val pageMs: Long, val quietMs: Long)

    val OPEN = Limits(leastMs = 0, idleMs = 300, busyMs = 900, pageMs = 2_000, quietMs = 250)
    val TAP = Limits(leastMs = 350, idleMs = 350, busyMs = 500, pageMs = 1_500, quietMs = 200)
    val KEY = Limits(leastMs = 0, idleMs = 500, busyMs = 500, pageMs = 1_500, quietMs = 200)
    val SCROLL = Limits(leastMs = 0, idleMs = 300, busyMs = 300, pageMs = 1_000, quietMs = 150)

    /**
     * [before] is read before the action, so a change that happens during it is not missed.
     * [loaded] is asked only about a new page that has gone quiet; [pause] returns false when the run was stopped.
     */
    fun await(limits: Limits, before: Marks, marks: () -> Marks, now: () -> Long, loaded: () -> Boolean,
        pause: (ms: Long) -> Boolean): Boolean {
        val start = now()
        var seen = before
        var quietSince = start
        var asked: Long? = null
        while (true) {
            val current = marks()
            val time = now()
            if (current.changes != seen.changes) { seen = current; quietSince = time }
            val changed = current.changes != before.changes
            val newPage = current.pages != before.pages
            val limit = when { newPage -> limits.pageMs; changed -> limits.busyMs; else -> limits.idleMs }
            val spent = time - start
            if (spent >= limit) return true
            val quietLeft = limits.quietMs - (time - quietSince)
            if (changed && quietLeft <= 0 && spent >= limits.leastMs) {
                if (!newPage) return true
                if (asked != current.changes) { asked = current.changes; if (loaded()) return true }
            }
            val next = if (changed && quietLeft > 0) quietLeft else if (changed && spent < limits.leastMs) limits.leastMs - spent else limit - spent
            if (!pause(minOf(next, limit - spent).coerceAtLeast(1))) return false
        }
    }
}
