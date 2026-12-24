package com.dshpocket.agent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.SystemClock
import com.dshpocket.agent.core.AvatarMark
import com.dshpocket.agent.core.AvatarMood
import com.dshpocket.agent.core.ChatAvatarMotion
import com.dshpocket.agent.core.SketchHeadMesh
import com.dshpocket.agent.core.SketchRig
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.ViewGroupManager
import com.facebook.react.uimanager.annotations.ReactProp
import com.facebook.react.views.view.ReactViewGroup
import java.lang.ref.SoftReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The avatar on the chat page with everything that moves around it: a ring that looks drawn by hand,
 * small flowers, stars and strokes, and signs for "thinking" and "waiting for you".
 *
 * Its one child is the round picture, centred here, which turns and hops along. With [setSketch] the
 * moving sketch is drawn in its place. [ChatAvatarMotion] decides what happens and when the next frame is due.
 */
class RureaAvatarStageView(context: Context) : ReactViewGroup(context) {
    private class Art(val open: Bitmap, val closedEyes: Bitmap, val closedMouth: Bitmap)

    private val motion = ChatAvatarMotion()
    private var rig: SketchRig? = null
    private var mesh: SketchHeadMesh? = null
    private var art: Art? = null
        set(value) { field = value; motion.face = value != null }
    private var animated = true
    private var shown = false
    private var paused = false
    private var lastAt = 0L
    private var taps = 0
    private var discPx = 0f
    private var ringColor = Color.GRAY
    private var accentColor = Color.GRAY
    private var washColor = Color.TRANSPARENT
    private var flowerColor = Color.MAGENTA
    private var paperTop = Color.WHITE
    private var paperLow = Color.WHITE

    private val sprite = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val paper = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val discClip = Path().apply { addCircle(0f, 0f, FACE, Path.Direction.CW) }

    private val tick = Runnable {
        val now = SystemClock.uptimeMillis()
        motion.step(((now - lastAt) / 1000f).coerceIn(0f, LONGEST_STEP))
        lastAt = now
        show()
        plan()
    }

    init { clipChildren = false }

    fun setSketch(brand: String?) {
        val next = SketchRig.of(brand)
        if (next === rig) return
        rig = next
        mesh = next?.let(::SketchHeadMesh)
        art = null
        next?.let { load(it.picture) }
        restart()
    }

    fun setMood(wire: String?) { motion.setMood(AvatarMood.fromWire(wire)); restart() }
    fun setResting(value: Boolean) { motion.resting = value; restart() }
    /** Something covers the page: draw nothing at all until it is seen again. */
    fun setPaused(value: Boolean) { paused = value; restart() }
    fun setAnimated(value: Boolean) { animated = value; restart() }
    fun setDisc(dp: Float) { discPx = dp * resources.displayMetrics.density; tintPaper(); invalidate() }
    fun setRing(color: Int?) { ringColor = color ?: Color.GRAY; invalidate() }
    fun setAccent(color: Int?) { accentColor = color ?: Color.GRAY; invalidate() }
    fun setWash(color: Int?) { washColor = color ?: Color.TRANSPARENT; invalidate() }
    fun setFlower(color: Int?) { flowerColor = color ?: Color.MAGENTA; invalidate() }
    fun setPaperTop(color: Int?) { paperTop = color ?: Color.WHITE; tintPaper(); invalidate() }
    fun setPaperLow(color: Int?) { paperLow = color ?: Color.WHITE; tintPaper(); invalidate() }

    /** Each tap raises the count by one. */
    fun setTaps(value: Int) {
        val tapped = value > taps
        taps = value
        if (tapped && animated) { motion.poke(); restart() }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        shown = isVisible
        restart()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        shown = false
        super.onDetachedFromWindow()
    }

    /** Something changed from outside: start over with the timing, or show the still pose. */
    private fun restart() {
        removeCallbacks(tick)
        if (!animated) motion.still()
        show()
        if (!animated || !shown || paused) return
        lastAt = SystemClock.uptimeMillis()
        postOnAnimation(tick)
    }

    private fun plan() {
        if (!animated || !shown || paused) return
        val delay = motion.delayMs()
        if (delay == ChatAvatarMotion.FOREVER) return
        if (delay <= ChatAvatarMotion.FAST_MS) postOnAnimation(tick) else postOnAnimationDelayed(tick, delay)
    }

    private fun show() {
        getChildAt(0)?.let { picture ->
            picture.rotation = motion.pose.tilt * PAINTED_TILT
            val flat = motion.pose.squash * FLAT
            picture.scaleX = 1f + flat * WIDER
            picture.scaleY = 1f - flat
            picture.translationY = (flat * RING - motion.pose.hop * HOP) * unit()
        }
        invalidate()
    }

    private fun unit() = discPx / 2f / ChatAvatarMotion.DISC

    private fun tintPaper() {
        paper.shader = LinearGradient(0f, -FACE, 0f, FACE, paperTop, paperLow, Shader.TileMode.CLAMP)
    }

    override fun dispatchDraw(canvas: Canvas) {
        val unit = unit()
        if (unit <= 0f) return super.dispatchDraw(canvas)
        val centred = canvas.save()
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(unit, unit)
        drawRing(canvas)
        canvas.restoreToCount(centred)
        super.dispatchDraw(canvas)
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(unit, unit)
        art?.let { drawFace(canvas, it) }
        canvas.save()
        jump(canvas)
        flower(canvas, SPRIG_X, SPRIG_Y, 5.6f, -0.3f - motion.pose.tilt * 0.03f, 255)
        canvas.restore()
        for (mark in motion.marks) draw(canvas, mark)
        canvas.restoreToCount(centred)
    }

    private fun drawRing(canvas: Canvas) {
        fill.color = washColor
        canvas.drawCircle(2.2f, 2f, RING + 1.6f, fill)
        canvas.save()
        jump(canvas)
        fill.color = ringColor
        canvas.drawPath(rings[motion.drawing], fill)
        fill.color = flowerColor
        canvas.rotate(motion.sweep)
        canvas.drawPath(dashes[motion.drawing], fill)
        canvas.restore()
    }

    /** Moves what follows along with the jump and presses it flat on the ground. */
    private fun jump(canvas: Canvas) {
        val flat = motion.pose.squash * FLAT
        canvas.translate(0f, -motion.pose.hop * HOP)
        canvas.scale(1f + flat * WIDER, 1f - flat, 0f, RING)
    }

    private fun drawFace(canvas: Canvas, art: Art) {
        val rig = rig ?: return
        val mesh = mesh ?: return
        val pose = motion.pose
        canvas.save()
        jump(canvas)
        canvas.drawCircle(0f, 0f, FACE, paper)
        canvas.save()
        canvas.clipPath(discClip)
        val zoom = FACE * 2f / rig.view
        canvas.scale(zoom, zoom)
        canvas.translate(-rig.viewX, -rig.viewY)
        mesh.bend(pose)
        layer(canvas, art.open, mesh)
        if (pose.quiet) layer(canvas, art.closedMouth, mesh)
        if (pose.shut) layer(canvas, art.closedEyes, mesh)
        canvas.restore()
        canvas.restore()
    }

    private fun layer(canvas: Canvas, picture: Bitmap, mesh: SketchHeadMesh) =
        canvas.drawBitmapMesh(picture, SketchHeadMesh.COLUMNS, SketchHeadMesh.ROWS, mesh.points, 0, null, 0, sprite)

    private fun draw(canvas: Canvas, mark: AvatarMark) {
        val alpha = (mark.alpha * 255).toInt()
        val scale = mark.scale
        if (alpha <= 0 || scale <= 0f) return
        when (mark.kind) {
            AvatarMark.Kind.FLOWER -> flower(canvas, mark.x, mark.y, mark.size * scale, mark.turn, alpha)
            AvatarMark.Kind.STAR -> star(canvas, mark.x, mark.y, mark.size * scale, mark.turn, alpha)
            AvatarMark.Kind.DOT -> {
                fill.color = ringColor
                fill.alpha = alpha
                canvas.drawCircle(mark.x, mark.y, mark.size * scale, fill)
            }
            AvatarMark.Kind.TICKS -> {
                path.rewind()
                for (i in -1..1) {
                    val angle = (-42f + i * 13f) * RADIANS
                    val from = 40f
                    val to = from + (if (i == 0) 8f else 6f) * scale
                    path.moveTo(mark.turn * cos(angle) * from, sin(angle) * from)
                    path.lineTo(mark.turn * cos(angle) * to, sin(angle) * to)
                }
                line.color = ringColor
                line.alpha = alpha
                line.strokeWidth = 1.6f
                canvas.drawPath(path, line)
            }
            AvatarMark.Kind.CALL -> {
                canvas.save()
                canvas.rotate(10f + motion.nudge, mark.x, mark.y + mark.size)
                line.color = ringColor
                line.alpha = alpha
                line.strokeWidth = 4f
                canvas.drawLine(mark.x, mark.y + mark.size * 0.2f - mark.size * 1.2f * scale, mark.x, mark.y + mark.size * 0.2f, line)
                fill.color = ringColor
                fill.alpha = alpha
                canvas.drawCircle(mark.x, mark.y + mark.size, 2.3f * min(1f, scale), fill)
                canvas.restore()
            }
        }
    }

    private fun flower(canvas: Canvas, x: Float, y: Float, size: Float, turn: Float, alpha: Int) {
        path.rewind()
        for (i in 0..4) {
            val angle = turn + i * 1.2566371f - 1.5707964f
            path.addCircle(x + cos(angle) * size * 0.54f, y + sin(angle) * size * 0.54f, size * 0.42f, Path.Direction.CW)
        }
        fill.color = flowerColor
        fill.alpha = alpha
        canvas.drawPath(path, fill)
        fill.color = POLLEN
        fill.alpha = alpha
        canvas.drawCircle(x, y, size * 0.24f, fill)
    }

    private fun star(canvas: Canvas, x: Float, y: Float, size: Float, turn: Float, alpha: Int) {
        path.rewind()
        for (i in 0..3) {
            val angle = turn * 0.5f + i * 1.5707964f - 1.5707964f
            val between = angle + 0.7853982f
            val tipX = x + cos(angle) * size
            val tipY = y + sin(angle) * size
            if (i == 0) path.moveTo(tipX, tipY) else path.lineTo(tipX, tipY)
            path.lineTo(x + cos(between) * size * 0.3f, y + sin(between) * size * 0.3f)
        }
        path.close()
        fill.color = accentColor
        fill.alpha = alpha
        canvas.drawPath(path, fill)
    }

    private fun load(picture: String) {
        pictures[picture]?.get()?.let { art = it; return }
        val assets = context.applicationContext.assets
        worker.execute {
            // The disc is a few hundred pixels wide at most: half the size is enough.
            val half = BitmapFactory.Options().apply { inSampleSize = 2 }
            val loaded = runCatching {
                val (open, closedEyes, closedMouth) = listOf("", "_closed", "_quiet").map { part ->
                    assets.open("rurea-sketch/$picture$part.webp").use { requireNotNull(BitmapFactory.decodeStream(it, null, half)) }
                }
                Art(open, closedEyes, closedMouth)
            }.getOrNull() ?: return@execute // The still picture stays.
            pictures[picture] = SoftReference(loaded)
            post { if (rig?.picture == picture) { art = loaded; restart() } }
        }
    }

    companion object {
        private const val RING = 33.6f
        /** The sketch fills the picture inside the pale edge of its child. */
        private const val FACE = 30f
        private const val HOP = 6.5f
        private const val FLAT = 0.1f
        private const val WIDER = 0.6f
        /** Seconds between two frames at most: a face at rest waits for its next blink. */
        private const val LONGEST_STEP = 8f
        /** A painted picture turns less than the sketched head: all of it turns, not only the head. */
        private const val PAINTED_TILT = 0.5f
        private const val SPRIG_X = -26f
        private const val SPRIG_Y = 22f
        private const val RADIANS = 0.017453292f
        private val POLLEN = Color.rgb(255, 243, 208)
        private val worker = Executors.newSingleThreadExecutor()
        private val pictures = ConcurrentHashMap<String, SoftReference<Art>>()

        /** The ring as drawn a few times by the same hand: not quite round, thick where the brush was pressed, and its ends miss each other. */
        private val rings = List(ChatAvatarMotion.DRAWINGS) { drawing ->
            Path().apply {
                brush(-128f + drawing * 5f, 384f, 1.15f) { part, angle ->
                    RING - 0.5f + part * 2f + 0.55f * sin(angle * 2f + drawing * 2.1f) + 0.3f * sin(angle * 5f + drawing * 4.4f)
                }
            }
        }

        /** Two short strokes outside the ring. */
        private val dashes = List(ChatAvatarMotion.DRAWINGS) { drawing ->
            Path().apply {
                brush(-22f, 34f + drawing * 2f, 0.95f) { part, _ -> RING + 4.4f + part * 0.5f }
                brush(22f + drawing, 9f, 0.8f) { _, _ -> RING + 4.7f }
            }
        }

        /** One stroke along a curve around the centre, thin at both ends and up to [press] to each side of its line. */
        private fun Path.brush(from: Float, degrees: Float, press: Float, radius: (part: Float, angle: Float) -> Float) {
            val points = 8 + (degrees / 4f).toInt()
            for (i in 0..points * 2 + 1) {
                val outer = i <= points
                val part = (if (outer) i else points * 2 + 1 - i) / points.toFloat()
                val angle = (from + part * degrees) * RADIANS
                val half = press * (0.3f + 0.7f * sin(part * Math.PI.toFloat()).coerceAtLeast(0f)) * (0.86f + 0.14f * sin(angle * 3f + 1f))
                val r = radius(part, angle) + if (outer) half else -half
                if (i == 0) moveTo(cos(angle) * r, sin(angle) * r) else lineTo(cos(angle) * r, sin(angle) * r)
            }
            close()
        }
    }
}

class RureaAvatarStageViewManager : ViewGroupManager<RureaAvatarStageView>() {
    override fun getName() = "RureaAvatarStage"
    override fun createViewInstance(context: ThemedReactContext) = RureaAvatarStageView(context)

    @ReactProp(name = "sketch") fun setSketch(view: RureaAvatarStageView, value: String?) = view.setSketch(value)
    @ReactProp(name = "mood") fun setMood(view: RureaAvatarStageView, value: String?) = view.setMood(value)
    @ReactProp(name = "resting") fun setResting(view: RureaAvatarStageView, value: Boolean) = view.setResting(value)
    @ReactProp(name = "paused") fun setPaused(view: RureaAvatarStageView, value: Boolean) = view.setPaused(value)
    @ReactProp(name = "animated", defaultBoolean = true) fun setAnimated(view: RureaAvatarStageView, value: Boolean) = view.setAnimated(value)
    @ReactProp(name = "taps") fun setTaps(view: RureaAvatarStageView, value: Int) = view.setTaps(value)
    @ReactProp(name = "disc") fun setDisc(view: RureaAvatarStageView, value: Float) = view.setDisc(value)
    @ReactProp(name = "ringColor", customType = "Color") fun setRing(view: RureaAvatarStageView, value: Int?) = view.setRing(value)
    @ReactProp(name = "accentColor", customType = "Color") fun setAccent(view: RureaAvatarStageView, value: Int?) = view.setAccent(value)
    @ReactProp(name = "washColor", customType = "Color") fun setWash(view: RureaAvatarStageView, value: Int?) = view.setWash(value)
    @ReactProp(name = "flowerColor", customType = "Color") fun setFlower(view: RureaAvatarStageView, value: Int?) = view.setFlower(value)
    @ReactProp(name = "paperTop", customType = "Color") fun setPaperTop(view: RureaAvatarStageView, value: Int?) = view.setPaperTop(value)
    @ReactProp(name = "paperLow", customType = "Color") fun setPaperLow(view: RureaAvatarStageView, value: Int?) = view.setPaperLow(value)
}
