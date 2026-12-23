package com.dshpocket.agent.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

/** An eye in a sprite: centre and half size, as fractions of the picture's width and height. */
class PetEye(val x: Float, val y: Float, val rx: Float, val ry: Float)

/** A part that swings around its base (ear, hair ornament), as fractions of the picture. */
class PetBone(
    val baseX: Float,
    val baseY: Float,
    val tipX: Float,
    val tipY: Float,
    /** How far sideways the part reaches, in bone lengths. */
    val reach: Float,
    /** Whether the picture below the tip must stay still. */
    val endsAtTip: Boolean,
)

/**
 * The arm of a stretching pet: a picture of its own behind the head, turning around the shoulder.
 * [width] and [height] are fractions of the sprite's height, the pivot is a fraction of the arm's
 * picture, the shoulder a fraction of the sprite.
 */
class PetArm(
    val width: Float,
    val height: Float,
    val pivotX: Float,
    val pivotY: Float,
    val shoulderX: Float,
    val shoulderY: Float,
    /** Turn and size at which the arm is out of sight behind the head. */
    val hiddenTurn: Float,
    val hiddenSize: Float,
)

/** Which parts of one sprite can move. [aspect] is the picture's width divided by its height. */
class PetRig(
    val aspect: Float,
    val eyes: List<PetEye> = emptyList(),
    val nearEar: PetBone? = null,
    val farEar: PetBone? = null,
    val ornament: PetBone? = null,
    val looseHair: Boolean = false,
    /** How far down the picture the head ends. A stretch lengthens only what is below; 1 means it cannot stretch. */
    val neck: Float = 1f,
    /** An open mouth in the picture that can close. */
    val mouth: PetEye? = null,
    val arm: PetArm? = null,
)

/** Hand-measured rigs for the bundled `capsule/peek_*.png` pictures. A new picture needs a new rig. */
object CapsulePetRigs {
    private fun ear(baseX: Float, baseY: Float, tipX: Float, tipY: Float) =
        PetBone(baseX, baseY, tipX, tipY, reach = 1.25f, endsAtTip = false)

    private fun tassel(baseX: Float, baseY: Float, tipX: Float, tipY: Float) =
        PetBone(baseX, baseY, tipX, tipY, reach = 0.55f, endsAtTip = true)

    private val cat = mapOf(
        CapsulePeekPose.IDLE to PetRig(
            105f / 220f,
            nearEar = ear(0.42f, 0.42f, 0.07f, 0.38f),
            farEar = ear(0.80f, 0.25f, 0.80f, 0.04f),
        ),
        CapsulePeekPose.ACTIVE to PetRig(
            159f / 256f,
            eyes = listOf(PetEye(0.565f, 0.541f, 0.062f, 0.044f), PetEye(0.853f, 0.448f, 0.062f, 0.044f)),
            nearEar = ear(0.30f, 0.41f, 0.06f, 0.28f),
            farEar = ear(0.785f, 0.22f, 0.77f, 0.01f),
            neck = 0.55f,
        ),
        CapsulePeekPose.ALERT to PetRig(
            134f / 256f,
            eyes = listOf(PetEye(0.507f, 0.579f, 0.064f, 0.042f), PetEye(0.83f, 0.506f, 0.064f, 0.042f)),
            nearEar = ear(0.276f, 0.41f, 0.06f, 0.30f),
            farEar = ear(0.807f, 0.30f, 0.80f, 0.125f),
        ),
        CapsulePeekPose.DRAG to PetRig(
            224f / 320f,
            eyes = listOf(PetEye(0.319f, 0.351f, 0.042f, 0.034f), PetEye(0.532f, 0.351f, 0.042f, 0.034f)),
            nearEar = ear(0.22f, 0.20f, 0.20f, 0.05f),
            farEar = ear(0.70f, 0.20f, 0.70f, 0.045f),
        ),
    )

    private val hotaru = mapOf(
        CapsulePeekPose.IDLE to PetRig(79f / 220f, ornament = tassel(0.88f, 0.39f, 0.90f, 0.55f), looseHair = true),
        CapsulePeekPose.ACTIVE to PetRig(
            143f / 256f,
            eyes = listOf(PetEye(0.455f, 0.436f, 0.082f, 0.052f), PetEye(0.688f, 0.354f, 0.100f, 0.060f)),
            ornament = tassel(0.841f, 0.20f, 0.843f, 0.32f),
            looseHair = true,
            neck = 0.50f,
        ),
        CapsulePeekPose.ALERT to PetRig(
            135f / 256f,
            eyes = listOf(PetEye(0.41f, 0.437f, 0.082f, 0.052f), PetEye(0.659f, 0.369f, 0.100f, 0.060f)),
            ornament = tassel(0.838f, 0.21f, 0.845f, 0.335f),
            looseHair = true,
        ),
        CapsulePeekPose.DRAG to PetRig(
            229f / 320f,
            eyes = listOf(PetEye(0.354f, 0.340f, 0.056f, 0.044f), PetEye(0.526f, 0.313f, 0.068f, 0.050f)),
            ornament = tassel(0.652f, 0.21f, 0.652f, 0.30f),
            looseHair = true,
        ),
    )

    private val rurea = mapOf(
        CapsulePeekPose.IDLE to PetRig(105f / 220f, ornament = tassel(0.319f, 0.50f, 0.295f, 0.675f), looseHair = true),
        CapsulePeekPose.ACTIVE to PetRig(
            139f / 256f,
            eyes = listOf(PetEye(0.652f, 0.476f, 0.092f, 0.052f), PetEye(0.926f, 0.387f, 0.088f, 0.054f)),
            ornament = tassel(0.30f, 0.31f, 0.30f, 0.485f),
            looseHair = true,
            neck = 0.55f,
        ),
        CapsulePeekPose.ALERT to PetRig(
            122f / 256f,
            eyes = listOf(PetEye(0.613f, 0.437f, 0.092f, 0.052f), PetEye(0.89f, 0.364f, 0.092f, 0.052f)),
            ornament = tassel(0.298f, 0.29f, 0.303f, 0.44f),
            looseHair = true,
        ),
        CapsulePeekPose.DRAG to PetRig(
            226f / 320f,
            eyes = listOf(PetEye(0.3915f, 0.416f, 0.058f, 0.044f), PetEye(0.5786f, 0.378f, 0.068f, 0.048f)),
            ornament = tassel(0.233f, 0.26f, 0.205f, 0.385f),
            looseHair = true,
        ),
    )

    /**
     * The stretching pictures `capsule/peek_*_stretch.png` and `_arm.png` lie exactly over the awake
     * one, so the pet can change between them with closed eyes. The arm is measured in its own pixels.
     */
    private val stretching = mapOf(
        CapsuleStyle.PEEK_CAT to PetRig(
            159f / 256f,
            nearEar = ear(0.30f, 0.41f, 0.06f, 0.28f),
            farEar = ear(0.785f, 0.22f, 0.77f, 0.01f),
            neck = 0.55f,
            mouth = PetEye(0.778f, 0.567f, 0.075f, 0.043f),
            arm = PetArm(152f / 256f, 111f / 256f, 0.8622f, 0.8061f, 0.572f, 0.845f, hiddenTurn = 34f, hiddenSize = 0.4f),
        ),
        CapsuleStyle.PEEK_HOTARU to PetRig(
            143f / 256f,
            ornament = tassel(0.841f, 0.20f, 0.843f, 0.32f),
            looseHair = true,
            neck = 0.50f,
            mouth = PetEye(0.6466f, 0.4732f, 0.065f, 0.030f),
            arm = PetArm(191f / 256f, 155f / 256f, 0.9032f, 0.6086f, 0.7579f, 0.6526f, hiddenTurn = 66f, hiddenSize = 0.7f),
        ),
        CapsuleStyle.PEEK_RUREA to PetRig(
            139f / 256f,
            ornament = tassel(0.30f, 0.31f, 0.30f, 0.485f),
            looseHair = true,
            neck = 0.55f,
            mouth = PetEye(0.8641f, 0.511f, 0.062f, 0.031f),
            arm = PetArm(191f / 256f, 155f / 256f, 0.9006f, 0.6596f, 0.7474f, 0.6834f, hiddenTurn = 66f, hiddenSize = 0.7f),
        ),
    )

    fun stretch(style: CapsuleStyle): PetRig? = stretching[style]

    fun of(style: CapsuleStyle, pose: CapsulePeekPose): PetRig? = when (style) {
        CapsuleStyle.PEEK_CAT -> cat[pose]
        CapsuleStyle.PEEK_HOTARU -> hotaru[pose]
        CapsuleStyle.PEEK_RUREA -> rurea[pose]
        else -> null
    }
}

/**
 * Bends one sprite on a grid. The picture itself never changes, so every motion works with the
 * single flat PNG a pose has.
 *
 * Coordinates are pixels inside the sprite's own box, facing left with the screen edge at `width`.
 * [points] starts with the grid in `Canvas.drawBitmapMesh` order, followed by the eye points.
 */
class CapsulePetMesh(private val rig: PetRig, private val lifted: Boolean) {
    private val gridCount = (COLUMNS + 1) * (ROWS + 1)
    private val crown = gridCount + rig.eyes.size * POINTS_PER_EYE
    private val shoulder = crown + 1
    private val count = shoulder + 1
    private val us = FloatArray(count)
    private val vs = FloatArray(count)
    private val lid = FloatArray(count)
    private val lowered = FloatArray(count)
    private val lips = FloatArray(count)
    private val nearEar = FloatArray(count)
    private val farEar = FloatArray(count)
    private val ornament = FloatArray(count)
    private val hair = FloatArray(count)
    private val rise = FloatArray(count)
    private val pin = FloatArray(count)
    private val gaps = FloatArray(ROWS + 1)

    val points = FloatArray(count * 2)
    val eyeCount: Int get() = rig.eyes.size

    init {
        var i = 0
        for (row in 0..ROWS) for (column in 0..COLUMNS) place(i++, column / COLUMNS.toFloat(), row / ROWS.toFloat())
        for (eye in rig.eyes) {
            place(i++, eye.x, eye.y)
            place(i++, eye.x - eye.rx * LID_LINE, eye.y)
            place(i++, eye.x + eye.rx * LID_LINE, eye.y)
        }
        place(crown, 0.45f, if (lifted) 0.02f else 0.08f)
        place(shoulder, rig.arm?.shoulderX ?: 0f, rig.arm?.shoulderY ?: 0f)
    }

    private fun place(i: Int, u: Float, v: Float) {
        us[i] = u
        vs[i] = v
        var shift = 0f
        var low = 0f
        for (eye in rig.eyes) {
            val across = 1f - ramp(0.85f, 1.5f, abs(u - eye.x) / eye.rx)
            if (across <= 0f) continue
            val from = v - eye.y
            val distance = abs(from) / eye.ry
            val near = (1f - ramp(1f, 2.3f, distance)) * across
            shift -= if (distance <= 1f) from * across else sign(from) * eye.ry * near
            low += eye.ry * LID_DROP * near
        }
        lid[i] = shift
        lowered[i] = low
        lips[i] = rig.mouth?.let { mouth ->
            val across = 1f - ramp(0.85f, 1.5f, abs(u - mouth.x) / mouth.rx)
            val from = v - mouth.y
            val distance = abs(from) / mouth.ry
            // Chin and nose are close, so less around it moves than around an eye.
            -across * if (distance <= 1f) from else sign(from) * mouth.ry * (1f - ramp(1f, 1.55f, distance))
        } ?: 0f
        nearEar[i] = weight(rig.nearEar, u, v)
        farEar[i] = weight(rig.farEar, u, v)
        ornament[i] = weight(rig.ornament, u, v)
        hair[i] = when {
            !rig.looseHair -> 0f
            lifted -> ramp(0.35f, 0.85f, v) * ramp(0.16f, 0.42f, abs(u - 0.5f))
            // The sleeping face fills its picture, so only a little of the hair may move.
            rig.eyes.isEmpty() -> 0.5f * ramp(0.45f, 0.95f, v) * (1f - ramp(0.25f, 0.8f, u))
            else -> ramp(0.45f, 0.95f, v) * (1f - ramp(0.25f, 0.8f, u))
        }
        rise[i] = if (rig.neck < 1f) 1f - ramp(rig.neck, 1f, v) else 0f
        pin[i] = u.pow(1.6f)
    }

    private fun weight(bone: PetBone?, u: Float, v: Float): Float {
        if (bone == null) return 0f
        val tipX = (bone.tipX - bone.baseX) * rig.aspect
        val tipY = bone.tipY - bone.baseY
        val x = (u - bone.baseX) * rig.aspect
        val y = v - bone.baseY
        val length = hypot(tipX, tipY)
        val along = (x * tipX + y * tipY) / (length * length)
        val aside = abs(x * tipY - y * tipX) / (length * length)
        val end = if (bone.endsAtTip) 1f - ramp(1.05f, 1.35f, along) else 1f
        return ramp(-0.05f, 0.9f, along) * (1f - ramp(bone.reach * 0.6f, bone.reach, aside)) * end
    }

    /**
     * [unit] is the size of one design dp in pixels (see [CapsulePetMotion]). With [squeezeEyes] the
     * picture's own eyes are pressed shut; without it they stay, because closed ones are drawn over them.
     */
    fun deform(frame: PetFrame, width: Float, height: Float, unit: Float, squeezeEyes: Boolean = true) {
        // Drawn eyes replace the picture's. A blink shuts them completely before its line is all there,
        // so nothing of the squeezed eye shows around it.
        val drawn = frame.eyes != PetEyes.OPEN
        val lids = if (!squeezeEyes) 0f else if (drawn) 1f else (frame.blink / SHUT_AT).coerceAtMost(1f)
        val low = if (drawn) 0f else lids
        for (i in 0 until count) {
            points[i * 2] = us[i] * width
            points[i * 2 + 1] = (vs[i] + lid[i] * lids + lowered[i] * low + lips[i] * (1f - frame.yawn)) * height
        }
        swing(rig.nearEar, nearEar, frame.ear, width, height)
        swing(rig.farEar, farEar, frame.ear + frame.farEar, width, height)
        swing(rig.ornament, ornament, frame.ornament, width, height)
        if (rig.looseHair && frame.hair != 0f) {
            for (i in 0 until count) if (hair[i] > 0f) {
                points[i * 2] += hair[i] * frame.hair * unit * (0.91f * sin(frame.hairPhase - vs[i] * 3.5f + 1.2f) + 0.65f)
            }
        }
        if (lifted) hang(frame, width, height) else dock(frame, width, height, unit)
    }

    private fun swing(bone: PetBone?, weights: FloatArray, degrees: Float, width: Float, height: Float) {
        if (bone == null || abs(degrees) < 0.05f) return
        val cx = bone.baseX * width
        val cy = bone.baseY * height
        for (i in 0 until count) {
            val angle = degrees * weights[i] * DEG
            if (angle == 0f) continue
            rotate(i, cx, cy, cos(angle), sin(angle))
        }
    }

    private fun rotate(i: Int, cx: Float, cy: Float, c: Float, s: Float) {
        val x = points[i * 2] - cx
        val y = points[i * 2 + 1] - cy
        points[i * 2] = cx + x * c - y * s
        points[i * 2 + 1] = cy + x * s + y * c
    }

    private fun hang(frame: PetFrame, width: Float, height: Float) {
        var row = Float.NaN
        var bendC = 1f; var bendS = 0f; var tiltC = 1f; var tiltS = 0f
        for (i in 0 until count) {
            if (vs[i] != row) {
                row = vs[i]
                val bend = frame.bend * ramp(0.42f, 1f, row) * DEG
                val tilt = frame.tilt * (1f - ramp(0.35f, 0.6f, row)) * DEG
                bendC = cos(bend); bendS = sin(bend); tiltC = cos(tilt); tiltS = sin(tilt)
            }
            rotate(i, width / 2f, height * 0.42f, bendC, bendS)
            rotate(i, width / 2f, height * 0.5f, tiltC, tiltS)
        }
    }

    private fun dock(frame: PetFrame, width: Float, height: Float, unit: Float) {
        // The window has only a little room above the head: a stretch grows downwards beyond that.
        val reach = if (rig.neck < 1f) frame.reach * unit else 0f
        val push = (height * (frame.scaleY - 1f) + reach - HEADROOM * unit).coerceAtLeast(0f)
        val shiftX = frame.x * unit
        val shiftY = frame.y * unit + push
        val pivotY = height * 0.72f
        var row = Float.NaN
        var c = 1f; var s = 0f
        for (i in 0 until count) {
            if (vs[i] != row) {
                row = vs[i]
                val tilt = dockedTilt(frame, row) * DEG
                c = cos(tilt); s = sin(tilt)
            }
            points[i * 2 + 1] -= reach * rise[i]
            rotate(i, width, pivotY, c, s)
            points[i * 2] = width + (points[i * 2] - width) * frame.scaleX + shiftX
            points[i * 2 + 1] = height + (points[i * 2 + 1] - height) * frame.scaleY + shiftY
        }
        // The picture is cut off at the screen edge. A row that came loose is stretched back to it.
        for (line in 0..ROWS) gaps[line] = (points[(line * (COLUMNS + 1) + COLUMNS) * 2] - width).coerceAtMost(0f)
        for (i in 0 until count) {
            val line = vs[i] * ROWS
            val above = line.toInt().coerceAtMost(ROWS - 1)
            points[i * 2] -= (gaps[above] + (gaps[above + 1] - gaps[above]) * (line - above)) * pin[i] * OVERLAP
        }
    }

    /** The head leans further than the body. */
    private fun dockedTilt(frame: PetFrame, v: Float) = frame.tilt * (1f - ramp(0.45f, 0.95f, v) * 0.75f)

    fun shoulderX() = points[shoulder * 2]
    fun shoulderY() = points[shoulder * 2 + 1]
    fun armDegrees(frame: PetFrame): Float =
        rig.arm?.let { it.hiddenTurn * (1f - frame.arm) + frame.armTurn + dockedTilt(frame, it.shoulderY) } ?: 0f
    fun armSize(frame: PetFrame): Float = rig.arm?.let { it.hiddenSize + (1f - it.hiddenSize) * frame.arm } ?: 0f

    private fun eyeIndex(eye: Int, point: Int) = (gridCount + eye * POINTS_PER_EYE + point) * 2
    fun eyeX(eye: Int) = points[eyeIndex(eye, 0)]
    fun eyeY(eye: Int) = points[eyeIndex(eye, 0) + 1]
    fun lidStartX(eye: Int) = points[eyeIndex(eye, 1)]
    fun lidStartY(eye: Int) = points[eyeIndex(eye, 1) + 1]
    fun lidEndX(eye: Int) = points[eyeIndex(eye, 2)]
    fun lidEndY(eye: Int) = points[eyeIndex(eye, 2) + 1]
    fun eyeRadiusX(eye: Int) = rig.eyes[eye].rx
    fun eyeRadiusY(eye: Int) = rig.eyes[eye].ry
    fun crownX() = points[crown * 2]
    fun crownY() = points[crown * 2 + 1]

    companion object {
        const val COLUMNS = 40
        const val ROWS = 64
        const val HEADROOM = 2.5f
        /** The cut side is half transparent for a pixel or two, which shows once it is stretched: pull it slightly past the edge. */
        private const val OVERLAP = 1.15f
        private const val POINTS_PER_EYE = 3
        private const val LID_LINE = 0.78f
        /** A closed lid rests this far below the middle of the eye, in eye half heights. */
        const val LID_DROP = 0.3f
        private const val SHUT_AT = 0.7f
        private const val DEG = 0.017453292f
    }
}

/** Smooth 0..1 ramp between [from] and [to]. */
internal fun ramp(from: Float, to: Float, value: Float): Float {
    val t = ((value - from) / (to - from)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}
