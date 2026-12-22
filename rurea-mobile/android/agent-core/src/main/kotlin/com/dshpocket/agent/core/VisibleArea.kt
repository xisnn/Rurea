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
}
