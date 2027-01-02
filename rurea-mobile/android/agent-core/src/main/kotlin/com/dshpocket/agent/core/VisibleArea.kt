package com.dshpocket.agent.core

/** Which part of an app window a screenshot may show. Pixels of other windows must never reach the model. */
object VisibleArea {
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val isEmpty: Boolean get() = left >= right || top >= bottom

        fun intersect(other: Box): Box? =
            Box(maxOf(left, other.left), maxOf(top, other.top), minOf(right, other.right), minOf(bottom, other.bottom))
                .takeUnless { it.isEmpty }

        /** Whether a finger going straight from one point to the other touches this box. */
        fun isTouchedBy(x: Float, y: Float, toX: Float, toY: Float): Boolean {
            if (isEmpty) return false
            var enters = 0f
            var leaves = 1f
            for ((from, way, low, high) in listOf(
                listOf(x, toX - x, left.toFloat(), right - 1f), listOf(y, toY - y, top.toFloat(), bottom - 1f))) {
                if (way == 0f) { if (from < low || from > high) return false else continue }
                val a = (low - from) / way
                val b = (high - from) / way
                enters = maxOf(enters, minOf(a, b))
                leaves = minOf(leaves, maxOf(a, b))
            }
            return enters <= leaves
        }
    }

    /**
     * A window above the app. [own]: Rurea's floating controls, painted over in the picture instead. [keyboard]: what it
     * shows stays out of the picture, the app above it may be seen.
     */
    data class Cover(val box: Box, val system: Boolean, val own: Boolean = false, val keyboard: Boolean = false)

    /** Null when something else covers the app, unless it is a system bar along the top or bottom edge or a keyboard along the bottom. */
    fun of(window: Box, covers: List<Cover>): Box? {
        var visible = window.takeUnless { it.isEmpty } ?: return null
        for (cover in covers) {
            if (cover.own) continue
            val overlap = cover.box.intersect(visible) ?: continue
            if (cover.system && isGestureStrip(overlap, visible)) continue
            // System bars may cover app-edge pixels in edge-to-edge apps. Crop those strips.
            val across = overlap.left == visible.left && overlap.right == visible.right
            visible = when {
                cover.system && across && overlap.top == visible.top -> visible.copy(top = overlap.bottom)
                (cover.system || cover.keyboard) && across && overlap.bottom == visible.bottom -> visible.copy(bottom = overlap.top)
                else -> return null
            }
            if (visible.isEmpty) return null
        }
        return visible
    }

    /**
     * Some phones (vivo) keep an invisible strip along each side to catch the back swipe. It draws nothing of its own,
     * but it lies above every app all the time, so without this no picture of any app could ever be taken there.
     */
    private fun isGestureStrip(overlap: Box, visible: Box): Boolean =
        (overlap.left == visible.left || overlap.right == visible.right) &&
            (overlap.right - overlap.left) * STRIP_SHARE <= visible.right - visible.left &&
            (overlap.bottom - overlap.top) * 2 >= visible.bottom - visible.top

    /** The widest strip is a twelfth of the app: too narrow for a readable line of text. */
    private const val STRIP_SHARE = 12
}
