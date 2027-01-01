package com.dshpocket.agent.core

object ScrollFallbackPolicy {
    data class Swipe(val fromX: Float, val fromY: Float, val toX: Float, val toY: Float, val durationMs: Long = 350)
    data class Insets(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0)
    /** One scrollable part of the page. [sideways]: it only moves left and right, like a row of filters or tabs. */
    data class Area(val depth: Int, val width: Int, val height: Int, val sideways: Boolean = false)

    /**
     * The part an "up" or "down" is meant for: the list the page is about, not the row of filters above it. Parts of
     * about the same size are boxes around one list, so the innermost of them is the list itself.
     */
    fun target(areas: List<Area>): Int? {
        fun size(area: Area) = area.width.toLong() * area.height
        val usable = areas.indices.filter { !areas[it].sideways && size(areas[it]) > 0 }
        val largest = usable.maxOfOrNull { size(areas[it]) } ?: return null
        return usable.filter { size(areas[it]) * 2 >= largest }
            .maxWithOrNull(compareBy({ areas[it].depth }, { size(areas[it]) }))
    }

    /** Something on the page with words, and where it stands. */
    data class Mark(val label: String, val top: Int, val height: Int)

    /**
     * How far the page moved between two looks, below nought when it went back. The same words have to stand on both pictures, whole (a browser rounds
     * the height of a line, so it changes by a point), and nearly all of
     * them have to agree: on a page full of prices the same number turns up again in another row, and a distance taken from those once
     * sent a list past seventy rows unseen. Bars that stay where they are say nothing. Nought when nearly everything is where it was, null when it cannot be told: two bars that stay while all between them is new are no sign of rest.
     */
    fun moved(before: List<Mark>, after: List<Mark>): Int? {
        fun once(marks: List<Mark>) = marks.groupBy { it.label }.filterValues { it.size == 1 }.mapValues { it.value.single() }
        val now = once(after)
        val old = once(before)
        val ways = old.mapNotNull { (label, was) -> now[label]?.takeIf { kotlin.math.abs(it.height - was.height) <= 2 }?.let { was.top - it.top } }
        val steps = ways.filter { kotlin.math.abs(it) > 2 }
        if (steps.isEmpty()) return if (ways.size >= 2 && ways.size >= old.size * MOST_AGREE) 0 else null
        val step = steps.maxBy { one -> steps.count { kotlin.math.abs(it - one) <= 2 } }
        val agree = steps.count { kotlin.math.abs(it - step) <= 2 }
        return step.takeIf { agree >= 2 && agree >= steps.size * MOST_AGREE }
    }

    /**
     * Follows a page from look to look until it is at rest. While it builds new rows a look may say nothing, so the next one
     * is awaited. Only when it stays unclear the way is lost.
     */
    class Follow(start: List<Mark>) {
        enum class State { GOING, REST, LOST }
        var last = start; private set
        var way = 0; private set
        private var still = 0
        private var unclear = 0
        /** Whether the last look could be compared. */
        val clear get() = unclear == 0

        fun look(now: List<Mark>): State {
            val more = moved(last, now)
            if (more == null) { still = 0; return if (++unclear >= 5) State.LOST else State.GOING }
            unclear = 0
            if (more != 0) { way += more; last = now; still = 0 } else still++
            return if (still >= if (way != 0) 2 else 5) State.REST else State.GOING
        }
    }

    /** A browser moves a fifth of the page at a time. Whether one more [step] still leaves a part of the first picture on the screen, so that nothing is passed over. */
    fun goesOn(total: Int, step: Int, height: Int): Boolean = step > 0 && total + step <= height * MOST_OF_A_PAGE
    private const val MOST_AGREE = .7f
    const val MOST_OF_A_PAGE = .92f
    const val MOST_STEPS = 6
    const val MOST_LOOKS = 14

    fun shouldFallback(result: String, sensitive: Boolean, password: Boolean, payment: Boolean): Boolean = result == "SCROLL_FAILED" && !sensitive && !password && !payment
    fun shouldFallbackAfterSemanticScroll(beforeFingerprint: String?, afterFingerprint: String?, sensitive: Boolean, password: Boolean, payment: Boolean): Boolean =
        (afterFingerprint == null || beforeFingerprint == afterFingerprint) && !sensitive && !password && !payment
    /**
     * The margins of a swipe while a keyboard is up: a finger that passes over it types. Seen on a phone, where scrolling
     * a page put a "6" into the message field. Null when the keyboard leaves no room to swipe in.
     */
    fun besideKeyboard(height: Int, keyboard: VisibleArea.Box, insets: Insets): Insets? {
        val above = keyboard.top - insets.top
        val below = height - insets.bottom - keyboard.bottom
        if (maxOf(above, below) * 6 < height) return null
        return if (above >= below) insets.copy(bottom = maxOf(insets.bottom, height - keyboard.top))
        else insets.copy(top = maxOf(insets.top, keyboard.bottom))
    }

    fun swipe(direction: String, width: Int, height: Int, insets: Insets = Insets()): Swipe? {
        if (width < 3 || height < 3) return null
        val left = insets.left.coerceAtLeast(0)
        val right = width - insets.right.coerceAtLeast(0)
        val top = insets.top.coerceAtLeast(0)
        val bottom = height - insets.bottom.coerceAtLeast(0)
        if (right - left < 2 || bottom - top < 2) return null
        val x = left + (right - left) / 2f
        val y = top + (bottom - top) / 2f
        val dx = (right - left) * .22f
        val dy = (bottom - top) * .22f
        return when (direction.trim().lowercase()) {
            "down", "forward" -> Swipe(x, y + dy, x, y - dy)
            "up", "backward" -> Swipe(x, y - dy, x, y + dy)
            "left" -> Swipe(x - dx, y, x + dx, y)
            "right" -> Swipe(x + dx, y, x - dx, y)
            else -> null
        }
    }
}
