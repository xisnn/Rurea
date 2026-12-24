package com.dshpocket.agent.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * A pen held by a hand: its lines drift a little, get thicker and thinner on the way and lift at both ends.
 *
 * Points are flat arrays (x, y, x, y …). The same [seed] always draws the same line, and a line that grows
 * longer keeps the part it already had, so a box does not start to wriggle while its text is being typed.
 */
class InkPen(seed: Int) {
    private var state = seed * 747796405 + 1640531527

    /** 0 up to, not including, 1. */
    fun next(): Float {
        state = state xor (state shl 13)
        state = state xor (state ushr 17)
        state = state xor (state shl 5)
        if (state == 0) state = 1640531527
        return (state ushr 8) / 16777216f
    }

    fun between(low: Float, high: Float) = low + (high - low) * next()

    /** The slow, uneven drift of a hand along a line: up to about [reach] to each side, one sway every [length]. */
    private inner class Drift(private val reach: Float, private val length: Float) {
        private val a = next() * TURN
        private val b = next() * TURN
        private val c = next() * TURN
        operator fun invoke(at: Float) = reach * (
            sin(TURN / length * at + a) + 0.45f * sin(TURN / (length * 0.47f) * at + b) + 0.16f * sin(TURN / (length * 0.17f) * at + c)
        )
    }

    /** The same line as an unsteady hand would follow it. */
    fun shake(line: FloatArray, reach: Float, length: Float = 87f): FloatArray {
        val across = Drift(reach, length)
        val down = Drift(reach, length * 1.2f)
        val shaken = FloatArray(line.size)
        var at = 0f
        for (i in line.indices step 2) {
            if (i > 0) at += hypot(line[i] - line[i - 2], line[i + 1] - line[i - 1])
            shaken[i] = line[i] + across(at)
            shaken[i + 1] = line[i + 1] + down(at)
        }
        return shaken
    }

    /**
     * The outline of one stroke along [line].
     *
     * @param lift the length over which the pen comes down and leaves the paper
     * @param blunt ends that stay nearly as thick as the line, for small icons
     * @param rooted full width at the start: a branch that grows out of something
     */
    fun stroke(
        line: FloatArray, width: Float, reach: Float = 0.5f, length: Float = 73f,
        lift: Float = 11f, blunt: Boolean = false, rooted: Boolean = false,
    ): FloatArray {
        val path = if (reach > 0f) shake(line, reach, length) else line
        val count = path.size / 2
        require(count >= 2) { "a stroke needs two points" }
        val along = FloatArray(count)
        for (i in 1 until count) along[i] = along[i - 1] + hypot(path[i * 2] - path[i * 2 - 2], path[i * 2 + 1] - path[i * 2 - 1])
        val total = along[count - 1]
        val pressure = Drift(PRESSURE, between(50f, 107f))
        val rise = min(lift, total * 0.45f).coerceAtLeast(0.01f)
        val tip = if (blunt) 0.72f else 0.28f

        val outline = FloatArray((count + CAP - 1) * 4)
        var end = 0
        fun add(x: Float, y: Float) { outline[end++] = x; outline[end++] = y }
        val half = FloatArray(count)
        val turn = FloatArray(count)
        for (i in 0 until count) {
            val before = max(i - 1, 0) * 2
            val after = min(i + 1, count - 1) * 2
            turn[i] = atan2(path[after + 1] - path[before + 1], path[after] - path[before])
            val fromEnd = min(if (rooted) Float.MAX_VALUE else along[i], total - along[i])
            half[i] = width / 2f * (1f + pressure(along[i])) * min(1f, tip + (1f - tip) * fromEnd / rise)
        }
        fun side(i: Int, sign: Int) = add(path[i * 2] - sin(turn[i]) * half[i] * sign, path[i * 2 + 1] + cos(turn[i]) * half[i] * sign)
        /** Half a circle around the end of the line. */
        fun cap(i: Int, from: Float) {
            for (step in 1 until CAP) {
                val angle = from - PI.toFloat() * step / CAP
                add(path[i * 2] + cos(angle) * half[i], path[i * 2 + 1] + sin(angle) * half[i])
            }
        }
        for (i in 0 until count) side(i, 1)
        cap(count - 1, turn[count - 1] + QUARTER)
        for (i in count - 1 downTo 0) side(i, -1)
        cap(0, turn[0] - QUARTER)
        return outline
    }

    companion object {
        private const val TURN = (PI * 2).toFloat()
        private const val QUARTER = (PI / 2).toFloat()
        private const val PRESSURE = 0.17f
        private const val CAP = 5

        /** Points along straight lines through [corners], no more than about [step] apart. */
        fun dense(corners: FloatArray, step: Float = 1.6f): FloatArray {
            val points = ArrayList<Float>(corners.size * 4)
            for (i in 0 until corners.size - 2 step 2) {
                val dx = corners[i + 2] - corners[i]
                val dy = corners[i + 3] - corners[i + 1]
                val pieces = max(1, (hypot(dx, dy) / step).roundToInt())
                for (k in 0 until pieces) { points += corners[i] + dx * k / pieces; points += corners[i + 1] + dy * k / pieces }
            }
            points += corners[corners.size - 2]
            points += corners[corners.size - 1]
            return points.toFloatArray()
        }

        /** A smooth line through [knots]. */
        fun curve(knots: FloatArray, step: Float = 1.6f): FloatArray {
            val points = ArrayList<Float>(knots.size * 6)
            val last = knots.size / 2 - 1
            for (i in 0 until last) {
                val pieces = max(4, (hypot(knots[i * 2 + 2] - knots[i * 2], knots[i * 2 + 3] - knots[i * 2 + 1]) / step).toInt())
                for (k in 0 until pieces) {
                    val t = k / pieces.toFloat()
                    for (axis in 0..1) {
                        val a = knots[max(i - 1, 0) * 2 + axis]
                        val b = knots[i * 2 + axis]
                        val c = knots[i * 2 + 2 + axis]
                        val d = knots[min(i + 2, last) * 2 + axis]
                        points += 0.5f * (2 * b + (c - a) * t + (2 * a - 5 * b + 4 * c - d) * t * t + (3 * b - a - 3 * c + d) * t * t * t)
                    }
                }
            }
            points += knots[last * 2]
            points += knots[last * 2 + 1]
            return points.toFloatArray()
        }

        /** Part of an oval around ([x], [y]), from one angle to the other in radians. */
        fun arc(x: Float, y: Float, rx: Float, ry: Float, from: Float, to: Float, step: Float = 1.6f): FloatArray {
            val pieces = max(8, (abs(to - from) * max(rx, ry) / step).toInt())
            return FloatArray((pieces + 1) * 2) { i ->
                val angle = from + (to - from) * (i / 2) / pieces
                if (i % 2 == 0) x + rx * cos(angle) else y + ry * sin(angle)
            }
        }

        fun circle(x: Float, y: Float, rx: Float, ry: Float = rx) = arc(x, y, rx, ry, 0f, TURN)
    }
}
