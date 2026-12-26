package com.dshpocket.agent.core

import kotlin.math.abs

/**
 * The text reader misses white words on a coloured button. This finds the plain surface under the touch and
 * redraws only what is printed on it, dark on white.
 */
object ButtonInk {
    private const val SEED_RADIUS = 40
    private const val STEP = 14
    private const val DRIFT = 90
    private const val INK = 48
    private const val WHITE = -1

    /** [pixels] is ARGB, row by row. Null when there is no surface at the point or nothing is printed on it. */
    fun isolate(pixels: IntArray, width: Int, height: Int, x: Int, y: Int): IntArray? {
        require(pixels.size == width * height)
        if (x !in 0 until width || y !in 0 until height) return null
        val queue = IntArray(pixels.size)
        // The hollow of a letter has the colour of the button too, so the largest piece is the button.
        val seen = BooleanArray(pixels.size)
        var button = IntArray(0)
        for (seed in seeds(pixels, width, height, x, y)) {
            if (seen[seed]) continue
            val size = spread(queue, width, height, seen, intArrayOf(seed)) { from, to ->
                difference(pixels[from], pixels[to]) <= STEP && difference(pixels[seed], pixels[to]) <= DRIFT
            }
            if (size > button.size) button = queue.copyOf(size)
        }
        if (button.size < pixels.size / 50) return null
        val base = pixels[button[0]]
        val surface = BooleanArray(pixels.size)
        for (i in button) surface[i] = true
        // What touches the edge of the picture without being part of the surface lies around the button, not on it.
        val around = BooleanArray(pixels.size)
        val edge = pixels.indices.filter { i ->
            !surface[i] && (i < width || i >= pixels.size - width || i % width == 0 || i % width == width - 1)
        }.toIntArray()
        spread(queue, width, height, around, edge) { _, to -> !surface[to] }

        var strongest = 0
        var area = 0
        val ink = IntArray(pixels.size) { i ->
            if (surface[i] || around[i]) 0 else difference(base, pixels[i]).also { if (it > strongest) strongest = it; if (it >= INK) area++ }
        }
        if (strongest < INK || area < 20) return null
        return IntArray(pixels.size) { i ->
            if (ink[i] == 0) WHITE else (255 - ink[i] * 255 / strongest).let { (0xFF shl 24) or (it shl 16) or (it shl 8) or it }
        }
    }

    /** Places close to the point that have its most common colour: the point itself may be on a letter. */
    private fun seeds(pixels: IntArray, width: Int, height: Int, x: Int, y: Int): List<Int> {
        val groups = HashMap<Int, MutableList<Int>>()
        for (row in maxOf(0, y - SEED_RADIUS)..minOf(height - 1, y + SEED_RADIUS)) {
            for (column in maxOf(0, x - SEED_RADIUS)..minOf(width - 1, x + SEED_RADIUS)) {
                val i = row * width + column
                groups.getOrPut(pixels[i] shr 4 and 0x0F0F0F) { mutableListOf() } += i
            }
        }
        return groups.values.maxByOrNull { it.size }.orEmpty()
    }

    private inline fun spread(
        queue: IntArray, width: Int, height: Int, reached: BooleanArray, starts: IntArray, joins: (Int, Int) -> Boolean,
    ): Int {
        var end = 0
        for (start in starts) if (!reached[start]) { reached[start] = true; queue[end++] = start }
        var head = 0
        while (head < end) {
            val at = queue[head++]
            val column = at % width
            for (side in 0 until 4) {
                val next = when (side) {
                    0 -> if (column > 0) at - 1 else continue
                    1 -> if (column < width - 1) at + 1 else continue
                    2 -> if (at >= width) at - width else continue
                    else -> if (at < width * (height - 1)) at + width else continue
                }
                if (!reached[next] && joins(at, next)) { reached[next] = true; queue[end++] = next }
            }
        }
        return end
    }

    private fun difference(a: Int, b: Int): Int = maxOf(
        abs((a shr 16 and 0xFF) - (b shr 16 and 0xFF)), abs((a shr 8 and 0xFF) - (b shr 8 and 0xFF)), abs((a and 0xFF) - (b and 0xFF)))
}
