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

    fun shouldFallback(result: String, sensitive: Boolean, password: Boolean, payment: Boolean): Boolean = result == "SCROLL_FAILED" && !sensitive && !password && !payment
    fun shouldFallbackAfterSemanticScroll(beforeFingerprint: String?, afterFingerprint: String?, sensitive: Boolean, password: Boolean, payment: Boolean): Boolean =
        (afterFingerprint == null || beforeFingerprint == afterFingerprint) && !sensitive && !password && !payment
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
