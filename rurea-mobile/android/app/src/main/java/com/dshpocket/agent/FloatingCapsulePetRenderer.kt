package com.dshpocket.agent

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import com.dshpocket.agent.core.CapsulePeekPose
import com.dshpocket.agent.core.CapsulePetMesh
import com.dshpocket.agent.core.CapsulePetMotion
import com.dshpocket.agent.core.CapsulePetRigs
import com.dshpocket.agent.core.CapsuleStyle
import com.dshpocket.agent.core.PetEyes
import com.dshpocket.agent.core.PetFrame
import com.dshpocket.agent.core.PetSpark
import java.util.EnumMap
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * Draws a moving peek character: the flat sprite bent on a grid, its closed or drawn eyes, and small
 * effects around it. What moves and when is decided by [CapsulePetMotion]; nothing here keeps time.
 */
internal class FloatingCapsulePetRenderer {
    /** The pictures of a stretching pet, from front to back. */
    class StretchArt(val front: Bitmap, val arm: Bitmap, val behind: Bitmap?) {
        val usable get() = !front.isRecycled && !arm.isRecycled && behind?.isRecycled != true
    }

    /** Pictures that only a moving pet needs. Whatever is missing is drawn with lines or left out. */
    class PetArt(private val closedEyes: Map<CapsulePeekPose, Bitmap>, val stretch: StretchArt?) {
        fun closedEyes(pose: CapsulePeekPose) = closedEyes[pose]?.takeIf { !it.isRecycled }
    }

    private var stretchMesh: CapsulePetMesh? = null
    private val armBox = RectF()
    private val meshes = EnumMap<CapsulePeekPose, CapsulePetMesh>(CapsulePeekPose::class.java)
    private var style: CapsuleStyle? = null
    private var ink = BrandLauncher.peekInk(CapsuleStyle.PEEK_CAT)
    private val sprite = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    fun supports(style: CapsuleStyle, pose: CapsulePeekPose) = CapsulePetRigs.of(style, pose) != null

    /** Draws the sprite into the box from (0, 0) to ([width], [height]) of [canvas]. */
    fun drawSprite(
        canvas: Canvas,
        bitmap: Bitmap,
        style: CapsuleStyle,
        pose: CapsulePeekPose,
        frame: PetFrame,
        width: Float,
        height: Float,
        unit: Float,
        petArt: PetArt? = null,
    ) {
        if (this.style != style) {
            this.style = style
            ink = BrandLauncher.peekInk(style)
            meshes.clear()
            stretchMesh = null
        }
        val rig = CapsulePetRigs.of(style, pose) ?: return
        val mesh = meshes.getOrPut(pose) { CapsulePetMesh(rig, lifted = pose == CapsulePeekPose.DRAG) }
        val cat = style == CapsuleStyle.PEEK_CAT
        // The girls' painted closed eyes smile already; the cat's are asleep, so its smile is drawn.
        val closedEyes = petArt?.closedEyes(pose)?.takeIf {
            frame.eyes == PetEyes.OPEN || (frame.eyes == PetEyes.HAPPY && !cat)
        }
        mesh.deform(frame, width, height, unit, squeezeEyes = closedEyes == null)
        val art = petArt?.stretch?.takeIf { pose == CapsulePeekPose.ACTIVE && frame.picture > 0f && it.usable }
        // The new picture comes in over the old one before that goes, so the pet never turns see-through.
        val shown = if (art == null) 0f else smooth(frame.picture / 0.6f)
        val awake = if (art == null) 1f else 1f - smooth((frame.picture - 0.4f) / 0.6f)
        drawMesh(canvas, bitmap, mesh, awake)
        // They change in one step: open and closed eyes showing through each other look dirty.
        if (closedEyes != null && (frame.eyes != PetEyes.OPEN || frame.blink >= 0.5f)) drawMesh(canvas, closedEyes, mesh, awake)
        if (art != null) drawStretch(canvas, art, style, frame, width, height, unit, shown)
        if (mesh.eyeCount == 0 || closedEyes != null) return
        line.color = ink.lines
        if (frame.eyes == PetEyes.OPEN) {
            drawLids(canvas, mesh, frame.blink, unit, cat, 1f - shown)
        } else {
            drawEyes(canvas, mesh, frame, width, unit, cat)
            if (frame.eyes == PetEyes.DIZZY) drawDizzyStars(canvas, mesh, frame.clock, unit)
        }
    }

    private fun drawMesh(canvas: Canvas, bitmap: Bitmap, mesh: CapsulePetMesh, alpha: Float) {
        if (alpha <= 0f) return
        sprite.alpha = (255 * alpha).toInt()
        canvas.drawBitmapMesh(bitmap, CapsulePetMesh.COLUMNS, CapsulePetMesh.ROWS, mesh.points, 0, null, 0, sprite)
        sprite.alpha = 255
    }

    private fun drawStretch(
        canvas: Canvas,
        art: StretchArt,
        style: CapsuleStyle,
        frame: PetFrame,
        width: Float,
        height: Float,
        unit: Float,
        alpha: Float,
    ) {
        val rig = CapsulePetRigs.stretch(style) ?: return
        val arm = rig.arm ?: return
        val mesh = stretchMesh ?: CapsulePetMesh(rig, lifted = false).also { stretchMesh = it }
        mesh.deform(frame, width, height, unit)
        art.behind?.let { drawMesh(canvas, it, mesh, alpha) }
        if (frame.arm > 0f) {
            val size = height * mesh.armSize(frame)
            armBox.set(0f, 0f, arm.width * size, arm.height * size)
            armBox.offset(-arm.pivotX * armBox.width(), -arm.pivotY * armBox.height())
            canvas.save()
            canvas.translate(mesh.shoulderX(), mesh.shoulderY())
            canvas.rotate(mesh.armDegrees(frame))
            sprite.alpha = (255 * alpha).toInt()
            canvas.drawBitmap(art.arm, null, armBox, sprite)
            sprite.alpha = 255
            canvas.restore()
        }
        drawMesh(canvas, art.front, mesh, alpha)
    }

    /**
     * A closed eye like the one in the sleeping picture: a thin arc, thicker in the middle, that bends
     * down as the eye shuts. The girls also get two lashes at the outer corner.
     */
    private fun drawLids(canvas: Canvas, mesh: CapsulePetMesh, blink: Float, unit: Float, cat: Boolean, opacity: Float) {
        val shown = smooth((blink - 0.45f) / 0.25f) * opacity
        if (shown <= 0f) return
        val shut = smooth((blink - 0.6f) / 0.4f)
        val alpha = (255 * shown).toInt()
        fill.color = ink.lids
        fill.alpha = alpha
        line.color = ink.lids
        line.alpha = alpha
        for (eye in 0 until mesh.eyeCount) {
            val x1 = mesh.lidStartX(eye); val y1 = mesh.lidStartY(eye)
            val x2 = mesh.lidEndX(eye); val y2 = mesh.lidEndY(eye)
            val length = hypot(x2 - x1, y2 - y1)
            val half = length / 2f
            val depth = length * (if (cat) 0.40f else 0.23f) * shut
            val thickness = unit * if (cat) 0.66f else 0.74f
            // A cubic with both handles at one height reaches three quarters of it.
            val inner = (depth - thickness * 0.35f) / 0.75f
            val outer = (depth + thickness * 0.5f) / 0.75f
            val handle = half * if (cat) 0.62f else 0.42f
            canvas.save()
            canvas.translate((x1 + x2) / 2f, (y1 + y2) / 2f)
            canvas.rotate(Math.toDegrees(atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())).toFloat())
            path.rewind()
            path.moveTo(-half, 0f)
            path.cubicTo(-handle, inner, handle, inner, half, 0f)
            path.cubicTo(handle * 1.15f, outer, -handle * 1.15f, outer, -half, 0f)
            path.close()
            canvas.drawPath(path, fill)
            line.strokeWidth = unit * 0.22f
            canvas.drawPath(path, line)
            if (!cat) {
                line.strokeWidth = unit * 0.34f
                val outward = if (eye == 0) -1f else 1f
                lash(canvas, outward, half, depth, length, at = 0.95f, reach = 0.18f, drop = 0.07f)
                lash(canvas, outward, half, depth, length, at = 0.74f, reach = 0.12f, drop = 0.17f)
            }
            canvas.restore()
        }
        fill.alpha = 255
        line.alpha = 255
    }

    private fun lash(canvas: Canvas, outward: Float, half: Float, depth: Float, length: Float, at: Float, reach: Float, drop: Float) {
        val x = outward * half * at
        val y = depth * (1f - at * at)
        canvas.drawLine(x, y, x + outward * length * reach, y + length * drop, line)
    }

    private fun smooth(value: Float): Float {
        val t = value.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun drawEyes(canvas: Canvas, mesh: CapsulePetMesh, frame: PetFrame, width: Float, unit: Float, cat: Boolean) {
        val last = mesh.eyeCount - 1
        val roll = Math.toDegrees(
            atan2((mesh.eyeY(last) - mesh.eyeY(0)).toDouble(), (mesh.eyeX(last) - mesh.eyeX(0)).toDouble()),
        ).toFloat()
        for (eye in 0..last) {
            val r = mesh.eyeRadiusX(eye) * width * if (cat) 0.95f else 0.72f
            val outward = if (eye == 0) -1f else 1f
            canvas.save()
            canvas.translate(mesh.eyeX(eye), mesh.eyeY(eye))
            canvas.rotate(roll)
            line.strokeWidth = unit * if (cat) 0.78f else 0.72f
            path.rewind()
            when (frame.eyes) {
                PetEyes.HAPPY -> {
                    path.addArc(-r, -r * 0.45f, r, r * 1.55f, 205f, 130f)
                    canvas.drawPath(path, line)
                    fill.color = Color.argb(76, 247, 140, 150)
                    val blushX = outward * r * 0.45f
                    canvas.drawOval(blushX - r * 0.8f, r * 1.1f, blushX + r * 0.8f, r * 2f, fill)
                }
                PetEyes.SQUEEZED -> {
                    path.moveTo(outward * r * 0.6f, -r * 0.6f)
                    path.lineTo(-outward * r * 0.6f, 0f)
                    path.lineTo(outward * r * 0.6f, r * 0.6f)
                    canvas.drawPath(path, line)
                }
                else -> {
                    line.strokeWidth = unit * 0.61f
                    for (step in 0..SPIRAL_STEPS) {
                        val angle = SPIRAL_TURNS * step / SPIRAL_STEPS
                        val radius = r * 0.95f * step / SPIRAL_STEPS
                        val x = cos(angle + frame.clock * 7f) * radius
                        val y = sin(angle + frame.clock * 7f) * radius
                        if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    canvas.drawPath(path, line)
                }
            }
            canvas.restore()
        }
    }

    private fun drawDizzyStars(canvas: Canvas, mesh: CapsulePetMesh, clock: Float, unit: Float) {
        fill.color = Color.rgb(255, 214, 92)
        for (i in 0..2) {
            val angle = clock * 4f + i * 2.1f
            star(canvas, mesh.crownX() + cos(angle) * 13f * unit, mesh.crownY() + sin(angle) * 2.8f * unit, 1.9f * unit, 0f)
        }
    }

    /**
     * Effects beside a docked pet. [edgeX] is the screen edge it holds on to, [inward] is -1 when the
     * screen lies to the left of that edge and 1 when it lies to the right.
     */
    fun drawEffects(canvas: Canvas, motion: CapsulePetMotion, frame: PetFrame, style: CapsuleStyle, edgeX: Float, inward: Float, centerY: Float, unit: Float) {
        if (frame.voice > 0.02f) drawVoice(canvas, motion.pose, style, frame.voice, edgeX, inward, centerY, unit)
        for (spark in motion.sparks) {
            val alpha = (255 * spark.alpha).toInt()
            if (alpha <= 0) continue
            val x = edgeX + inward * spark.out * unit
            val y = centerY + spark.y * unit
            when (spark.kind) {
                PetSpark.Kind.HEART -> {
                    fill.color = ink.hearts
                    fill.alpha = alpha
                    heart(canvas, x, y, spark.size * unit * min(1f, spark.progress / 0.2f))
                }
                PetSpark.Kind.STAR -> {
                    fill.color = Color.rgb(255, 233, 168)
                    fill.alpha = alpha
                    star(canvas, x, y, spark.size * unit, spark.turn)
                }
                PetSpark.Kind.FLOWER -> flower(canvas, x, y, spark.size * unit * spark.pop, unit, alpha)
                PetSpark.Kind.TICKS -> ticks(canvas, x, y, spark.size * unit * spark.pop, inward, unit, alpha)
                PetSpark.Kind.SNORE -> {
                    text.textSize = spark.size * unit * (0.75f + 0.45f * spark.progress)
                    val left = x - text.textSize * 0.28f
                    val baseline = y + text.textSize * 0.25f
                    // Dark letter with a light rim: readable on both light and dark apps.
                    text.style = Paint.Style.STROKE
                    text.strokeWidth = unit * 1.1f
                    text.color = Color.WHITE
                    text.alpha = alpha
                    canvas.drawText("z", left, baseline, text)
                    text.style = Paint.Style.FILL
                    text.color = Color.rgb(92, 84, 132)
                    text.alpha = alpha
                    canvas.drawText("z", left, baseline, text)
                }
            }
        }
        fill.alpha = 255
        line.alpha = 255
    }

    /** Five round petals with a light rim, readable on both light and dark apps. */
    private fun flower(canvas: Canvas, x: Float, y: Float, s: Float, unit: Float, alpha: Int) {
        path.rewind()
        for (i in 0..4) {
            val angle = i * 1.2566371f - 1.5707964f
            path.addCircle(x + cos(angle) * s * 0.52f, y + sin(angle) * s * 0.52f, s * 0.42f, Path.Direction.CW)
        }
        line.color = Color.WHITE
        line.alpha = alpha * 4 / 5
        line.strokeWidth = unit * 0.9f
        canvas.drawPath(path, line)
        fill.color = ink.hearts
        fill.alpha = alpha
        canvas.drawPath(path, fill)
        fill.color = Color.rgb(255, 243, 196)
        fill.alpha = alpha
        canvas.drawCircle(x, y, s * 0.24f, fill)
    }

    /** Three short strokes that point away from the head. */
    private fun ticks(canvas: Canvas, x: Float, y: Float, s: Float, inward: Float, unit: Float, alpha: Int) {
        path.rewind()
        for (i in 0..2) {
            val angle = 0.39f + i * 0.39f
            val dx = inward * cos(angle) * s
            val dy = -sin(angle) * s
            path.moveTo(x + dx * 0.45f, y + dy * 0.45f)
            path.lineTo(x + dx, y + dy)
        }
        line.color = Color.WHITE
        line.alpha = alpha * 4 / 5
        line.strokeWidth = unit * 1.2f
        canvas.drawPath(path, line)
        line.color = ink.hearts
        line.alpha = alpha
        line.strokeWidth = unit * 0.62f
        canvas.drawPath(path, line)
    }

    private fun drawVoice(canvas: Canvas, pose: CapsulePeekPose, style: CapsuleStyle, voice: Float, edgeX: Float, inward: Float, centerY: Float, unit: Float) {
        val aspect = CapsulePetRigs.of(style, pose)?.aspect ?: return
        val x = edgeX + inward * (54f * aspect * 0.62f + 14f) * unit
        val y = centerY - 3f * unit
        for (i in 0..2) {
            val alpha = (voice * 1.7f - i * 0.38f).coerceIn(0f, 0.95f)
            if (alpha <= 0f) continue
            val r = (3.6f + i * 2.8f) * unit
            val from = if (inward < 0f) 144f else -36f
            // Dark with a light rim, like the snoring: readable on both light and dark apps.
            line.strokeWidth = unit * 2f
            line.color = Color.argb((210 * alpha).toInt(), 255, 255, 255)
            canvas.drawArc(x - r, y - r, x + r, y + r, from, 72f, false, line)
            line.strokeWidth = unit * 1.1f
            line.color = Color.argb((255 * alpha).toInt(), 92, 84, 132)
            canvas.drawArc(x - r, y - r, x + r, y + r, from, 72f, false, line)
        }
    }

    private fun heart(canvas: Canvas, x: Float, y: Float, s: Float) {
        path.rewind()
        path.moveTo(x, y + s * 0.85f)
        path.cubicTo(x - s * 1.5f, y - s * 0.2f, x - s * 0.7f, y - s * 1.15f, x, y - s * 0.35f)
        path.cubicTo(x + s * 0.7f, y - s * 1.15f, x + s * 1.5f, y - s * 0.2f, x, y + s * 0.85f)
        canvas.drawPath(path, fill)
    }

    private fun star(canvas: Canvas, x: Float, y: Float, s: Float, turn: Float) {
        path.rewind()
        for (i in 0..7) {
            val r = if (i % 2 == 0) s else s * 0.32f
            val angle = turn + i * 0.7853982f
            if (i == 0) path.moveTo(x + cos(angle) * r, y + sin(angle) * r) else path.lineTo(x + cos(angle) * r, y + sin(angle) * r)
        }
        path.close()
        canvas.drawPath(path, fill)
    }

    private companion object {
        const val SPIRAL_STEPS = 40
        const val SPIRAL_TURNS = 14f
    }
}
