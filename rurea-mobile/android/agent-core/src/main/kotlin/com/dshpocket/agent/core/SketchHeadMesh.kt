package com.dshpocket.agent.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sign
import kotlin.math.sin

/**
 * Hand-measured places in one sketch picture, in its own pixels. The call portrait bends the same
 * picture and has the same numbers in `assets/rurea-sketch/portrait.js`; a new picture changes both.
 */
class SketchRig(
    /** Name of the picture; `_closed` and `_quiet` hold its closed eyes and closed mouth. */
    val picture: String,
    val neckX: Float, val neckY: Float,
    val chin: Float,
    val faceX: Float, val faceY: Float,
    val mouthX: Float, val mouthY: Float, val mouthRx: Float, val mouthRy: Float,
    val roll: Float,
    val bunX: Float, val bunY: Float,
    val tassel: FloatArray,
    val ribbon: FloatArray,
    /** Raised hands (x, y, radius) sit beside the face and must not turn with it. */
    val still: List<FloatArray>,
    /** The part of the picture inside the round avatar: centre and side. */
    val viewX: Float, val viewY: Float, val view: Float,
) {
    companion object {
        const val WIDTH = 864f
        const val HEIGHT = 720f

        private val rigs = listOf(
            SketchRig(
                "hotaru", 426f, 535f, 505f, 389f, 400f, 399f, 462f, 34f, 23f, -13.6f, 590f, 170f,
                floatArrayOf(553f, 262f, 553f, 368f), floatArrayOf(592f, 255f, 672f, 352f), emptyList(),
                405f, 353f, 520f,
            ),
            SketchRig(
                "rurea", 438f, 590f, 562f, 428f, 482f, 434f, 529f, 37f, 25f, -10f, 395f, 205f,
                floatArrayOf(250f, 288f, 226f, 425f), floatArrayOf(214f, 330f, 117f, 440f),
                listOf(floatArrayOf(150f, 545f, 95f), floatArrayOf(705f, 490f, 105f)),
                426f, 390f, 550f,
            ),
        )

        /** The rig of a brand, or null for one without a sketch. */
        fun of(brand: String?): SketchRig? = rigs.firstOrNull { it.picture == brand }
    }
}

/** Bends a sketch picture on a grid. [points] is in the picture's pixels, in `Canvas.drawBitmapMesh` order. */
class SketchHeadMesh(private val rig: SketchRig) {
    private val restX = FloatArray(COUNT)
    private val restY = FloatArray(COUNT)
    private val head = FloatArray(COUNT)
    private val face = FloatArray(COUNT)
    private val loose = FloatArray(COUNT)
    private val bun = FloatArray(COUNT)
    private val tassel = FloatArray(COUNT)
    private val ribbon = FloatArray(COUNT)
    private val chest = FloatArray(COUNT)
    private val rollCos = cos(rig.roll * DEG)
    private val rollSin = sin(rig.roll * DEG)
    val points = FloatArray(COUNT * 2)
    private var x = 0f
    private var y = 0f

    init {
        for (i in 0 until COUNT) {
            val px = (i % (COLUMNS + 1)) * SketchRig.WIDTH / COLUMNS
            val py = (i / (COLUMNS + 1)) * SketchRig.HEIGHT / ROWS
            restX[i] = px
            restY[i] = py
            var calm = 1f
            for ((hx, hy, r) in rig.still) calm *= ramp(r * 0.55f, r * 1.25f, hypot(px - hx, py - hy))
            head[i] = (1f - ramp(rig.chin - 25f, rig.chin + 95f, py)) * calm
            val dx = (px - rig.faceX) / 210f
            val dy = (py - rig.faceY) / 230f
            face[i] = exp(-(dx * dx + dy * dy) * 1.5f) * head[i]
            loose[i] = ramp(110f, 250f, abs(px - rig.neckX)) * ramp(rig.faceY - 40f, 650f, py) * calm
            bun[i] = 1f - ramp(rig.bunY - 70f, rig.bunY + 40f, py)
            tassel[i] = hanging(rig.tassel, px, py, 0.32f, 1f, 0.12f)
            ribbon[i] = hanging(rig.ribbon, px, py, 0.75f, 1.1f, 0.3f)
            chest[i] = ramp(rig.chin, 660f, py)
        }
    }

    private fun hanging(line: FloatArray, px: Float, py: Float, wide: Float, end: Float, fade: Float): Float {
        val tx = line[2] - line[0]
        val ty = line[3] - line[1]
        val size = tx * tx + ty * ty
        val along = ((px - line[0]) * tx + (py - line[1]) * ty) / size
        val aside = abs((px - line[0]) * ty - (py - line[1]) * tx) / size
        return ramp(-0.05f, 0.8f, along) * (1f - ramp(wide * 0.6f, wide, aside)) * (1f - ramp(end, end + fade, along))
    }

    fun bend(pose: AvatarPose) {
        for (i in 0 until COUNT) {
            x = restX[i]
            y = restY[i]
            if (!pose.quiet) closeMouth(pose.mouth)
            if (tassel[i] > 0f) rotate(rig.tassel[0], rig.tassel[1], (pose.late * 2.4f - pose.tilt * 0.75f) * tassel[i])
            if (ribbon[i] > 0f) rotate(rig.ribbon[0], rig.ribbon[1], (pose.late * 1.5f + 3f * sin(pose.clock * 1.6f + y * 0.01f)) * ribbon[i])
            if (bun[i] > 0f) rotate(rig.bunX, rig.bunY + 40f, pose.late * 0.75f * bun[i])
            x += pose.turn * (13f * face[i] - 4f * head[i])
            if (loose[i] > 0f) {
                x += loose[i] * (pose.late * 4.2f + 5f * sin(pose.clock * 1.5f - y * 0.012f + if (x < rig.neckX) 0f else 2f))
                y -= loose[i] * abs(pose.late) * 0.8f
            }
            rotate(rig.neckX, rig.neckY, pose.tilt * head[i])
            y += pose.down * head[i] - (1f - head[i]) * 2.2f * pose.breath * (1f - chest[i])
            points[i * 2] = x
            points[i * 2 + 1] = y
        }
    }

    /** The drawn mouth is open; it may become smaller, but a closed one is a picture of its own. */
    private fun closeMouth(open: Float) {
        val dx = x - rig.mouthX
        val dy = y - rig.mouthY
        val a = dx * rollCos + dy * rollSin
        val b = dy * rollCos - dx * rollSin
        val across = 1f - ramp(0.95f, 1.7f, abs(a) / rig.mouthRx)
        val far = abs(b) / rig.mouthRy
        if (across <= 0f || far >= 1.75f) return
        val shut = b - (if (far <= 1f) b else sign(b) * rig.mouthRy * (1f - ramp(1f, 1.75f, far))) * (1f - open) * across
        x = rig.mouthX + a * rollCos - shut * rollSin
        y = rig.mouthY + a * rollSin + shut * rollCos
    }

    private fun rotate(cx: Float, cy: Float, degrees: Float) {
        if (degrees == 0f) return
        val c = cos(degrees * DEG)
        val s = sin(degrees * DEG)
        val dx = x - cx
        val dy = y - cy
        x = cx + dx * c - dy * s
        y = cy + dx * s + dy * c
    }

    companion object {
        const val COLUMNS = 36
        const val ROWS = 30
        private const val COUNT = (COLUMNS + 1) * (ROWS + 1)
        private const val DEG = 0.017453292f
    }
}
