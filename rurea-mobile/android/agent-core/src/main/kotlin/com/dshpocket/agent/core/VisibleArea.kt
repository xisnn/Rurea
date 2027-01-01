package com.dshpocket.agent.core

/** Which part of an app window a screenshot may show. Pixels of other windows must never reach the model. */
object VisibleArea {
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val isEmpty: Boolean get() = left >= right || top >= bottom

        fun intersect(other: Box): Box? =
            Box(maxOf(left, other.left), maxOf(top, other.top), minOf(right, other.right), minOf(bottom, other.bottom))
                .takeUnless { it.isEmpty }
    }

    /** A window above the app. [own]: Rurea's floating controls, painted over in the picture instead. */
    data class Cover(val box: Box, val system: Boolean, val own: Boolean = false)

    /** Null when something else covers the app, unless it is a system bar along the top or bottom edge. */
    fun of(window: Box, covers: List<Cover>): Box? {
        var visible = window.takeUnless { it.isEmpty } ?: return null
        for (cover in covers) {
            if (cover.own) continue
            val overlap = cover.box.intersect(visible) ?: continue
            if (cover.system && isGestureStrip(overlap, visible)) continue
            // System bars may cover app-edge pixels in edge-to-edge apps. Crop those strips.
            val strip = cover.system && overlap.left == visible.left && overlap.right == visible.right
            visible = when {
                strip && overlap.top == visible.top -> visible.copy(top = overlap.bottom)
                strip && overlap.bottom == visible.bottom -> visible.copy(bottom = overlap.top)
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
