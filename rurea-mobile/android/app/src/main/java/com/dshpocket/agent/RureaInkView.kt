package com.dshpocket.agent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import com.dshpocket.agent.core.InkBoxLook
import com.dshpocket.agent.core.InkScenes
import com.dshpocket.agent.core.InkShape
import com.dshpocket.agent.core.InkTone
import com.facebook.react.bridge.ReadableArray
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.uimanager.PointerEvents
import com.facebook.react.uimanager.ReactPointerEventsView
import com.facebook.react.uimanager.SimpleViewManager
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.annotations.ReactProp
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * One piece of the hand-drawn look: a box, a circle, a line, an icon, a twig, or the paper itself.
 *
 * [InkScenes] decides the shape from the size of the view and a seed. Nothing here moves, so it is drawn once and
 * only again when its size or its colours change. A box leaves [pad] around itself for the ends of its lines.
 */
class RureaInkView(context: Context) : View(context), ReactPointerEventsView {
    private class Part(val path: Path, val paint: Paint)

    /** Everything a shape depends on, except its colours. */
    private data class Pose(val kind: String, val seed: Int, val width: Int, val height: Int, val pad: Float, val look: InkBoxLook, val icon: List<Int>)

    var kind = ""
        set(value) { field = value; isSheet = value == "sheet"; stale = true }
    var seed = 1
        set(value) { field = value; stale = true }
    var pad = 0f
        set(value) { field = value; stale = true }
    var icon: List<FloatArray> = emptyList()
        set(value) { field = value; stale = true }
    var look = InkBoxLook(radius = 0f)
        set(value) { field = value; stale = true }
    var fade = false
        set(value) { field = value; stale = true }
    private val tones = IntArray(InkTone.entries.size) { Color.TRANSPARENT }
    private var paperColor = Color.TRANSPARENT
    private var isSheet = false
    private var stale = true
    private var parts: List<Part> = emptyList()
    private val density = resources.displayMetrics.density
    private val sheetPaint = Paint()
    private val fadePaint by lazy { Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) } }

    /** The drawing lies behind the content and reaches past it: touches go to what is really there. */
    override val pointerEvents = PointerEvents.NONE

    fun setTones(map: ReadableMap?) {
        map ?: return
        for (tone in InkTone.entries) tones[tone.ordinal] = map.color(tone.name)
        paperColor = map.color("PAPER")
        stale = true
    }

    private fun ReadableMap.color(name: String) =
        if (hasKey(name) && !isNull(name)) getDouble(name).toLong().toInt() else Color.TRANSPARENT

    override fun hasOverlappingRendering() = kind == "twig" || kind == "hills"

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        stale = true
        refresh()
    }

    /** All the properties of one change have arrived. */
    fun refresh() {
        if (!stale || width == 0 || height == 0) return
        stale = false
        val paper = kind == "sheet" || kind == "paper"
        parts = if (paper) emptyList() else drawnScene().map(::part)
        if (paper || kind == "panel") PaperSheet.prepare(density) { postInvalidate() }
        // These hold many small shapes or a mask and never change: keep them as one picture.
        // The side panel slides, and its edge is as long as the screen.
        setLayerType(if (kind == "twig" || kind == "hills" || kind == "panel" || paper && fade) LAYER_TYPE_HARDWARE else LAYER_TYPE_NONE, null)
        invalidate()
    }

    /** A row that scrolls back in is drawn from the same lines as before. */
    private fun drawnScene(): List<InkShape> {
        val pose = Pose(kind, seed, width, height, pad, look, icon.map { it.contentHashCode() })
        return drawn.get(pose) ?: scene().also { drawn.put(pose, it) }
    }

    private fun scene(): List<InkShape> {
        val w = width / density
        val h = height / density
        return when (kind) {
            "box" -> InkScenes.box(seed, pad, pad, w - pad * 2, h - pad * 2, look)
            "round" -> InkScenes.round(seed, min(w, h) / 2f, min(w, h) / 2f - pad, look)
            "mark" -> InkScenes.mark(seed, w, h)
            "line" -> InkScenes.line(seed, w, h, look.stroke)
            "panel" -> InkScenes.panel(seed, w - pad, h, look.radius, look.stroke)
            "icon" -> InkScenes.icon(seed, icon, min(w, h), look.stroke)
            "star" -> InkScenes.star(seed, min(w, h))
            "twig" -> InkScenes.twig(seed)
            "petals" -> InkScenes.petals(seed)
            "hills" -> InkScenes.hills(seed, w, h)
            else -> emptyList()
        }
    }

    private fun part(shape: InkShape): Part {
        val line = shape.outline
        val path = Path()
        for (i in line.indices step 2) {
            if (i == 0) path.moveTo(line[0] * density, line[1] * density) else path.lineTo(line[i] * density, line[i + 1] * density)
        }
        path.close()
        val tone = tones[shape.tone.ordinal]
        val color = Color.argb((Color.alpha(tone) * shape.alpha).roundToInt(), Color.red(tone), Color.green(tone), Color.blue(tone))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        if (shape.fades) paint.shader = LinearGradient(0f, 0f, 0f, height.toFloat(), color, color and 0xFFFFFF, Shader.TileMode.CLAMP)
        else paint.color = color
        return Part(path, paint)
    }

    override fun onDraw(canvas: Canvas) {
        if (kind != "sheet" && kind != "paper") {
            if (kind == "panel") parts.firstOrNull()?.let { paper ->
                sheetPaint.color = paperColor
                sheetPaint.isAntiAlias = true
                canvas.drawPath(paper.path, sheetPaint)
                PaperSheet.paint(tones[InkTone.INK.ordinal], density)?.let { canvas.drawPath(paper.path, it) }
            }
            for (part in parts) if (part.paint.alpha != 0) canvas.drawPath(part.path, part.paint)
            return
        }
        // Not drawColor: a view may draw past its own edges here, and that would paint over the whole page.
        sheetPaint.color = paperColor
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), sheetPaint)
        PaperSheet.paint(tones[InkTone.INK.ordinal], density)?.let { grain ->
            // Every piece of paper on a page is cut from the same sheet, so the fibres run on across the edges.
            val (x, y) = placeOnSheet()
            canvas.save()
            canvas.translate(-x.toFloat(), -y.toFloat())
            canvas.drawRect(x.toFloat(), y.toFloat(), (x + width).toFloat(), (y + height).toFloat(), grain)
            canvas.restore()
        }
        if (fade) {
            fadePaint.shader = LinearGradient(0f, 0f, 0f, height.toFloat(), FADE_COLORS, FADE_STOPS, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fadePaint)
        }
    }

    private fun placeOnSheet(): Pair<Int, Int> {
        if (isSheet) return 0 to 0
        var x = 0
        var y = 0
        var view: View = this
        while (true) {
            x += view.left
            y += view.top
            val around = view.parent as? ViewGroup ?: return 0 to 0
            for (i in 0 until around.childCount) if ((around.getChildAt(i) as? RureaInkView)?.isSheet == true) return x to y
            view = around
        }
    }

    /** The grain and the fibres of one sheet, made once in the background and shared by every page. */
    private object PaperSheet {
        private const val WIDTH = 360
        private const val HEIGHT = 480
        private val worker = Executors.newSingleThreadExecutor()
        @Volatile private var sheet: Bitmap? = null
        private var waiting: MutableList<() -> Unit>? = null

        fun paint(ink: Int, density: Float): Paint? {
            val sheet = sheet ?: return null
            return Paint(Paint.FILTER_BITMAP_FLAG).apply {
                // Only the darkness is stored; the ink of the page gives it a colour.
                color = ink
                shader = BitmapShader(sheet, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
                    val scale = WIDTH * density / sheet.width
                    setLocalMatrix(Matrix().apply { setScale(scale, scale) })
                }
            }
        }

        fun prepare(density: Float, ready: () -> Unit) {
            synchronized(this) {
                if (sheet != null) return
                waiting?.let { it += ready; return }
                waiting = mutableListOf(ready)
            }
            worker.execute {
                val made = runCatching { make(min(density, 3f)) }.getOrNull()
                val tell = synchronized(this) {
                    sheet = made
                    waiting.orEmpty().also { waiting = null }
                }
                if (made != null) tell.forEach { it() }
            }
        }

        private fun make(scale: Float): Bitmap {
            val width = (WIDTH * scale).roundToInt()
            val height = (HEIGHT * scale).roundToInt()
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ALPHA_8)
            val grain = InkScenes.grain(11, width, height)
            // A row of the picture may be longer in memory than it is wide.
            val rows = ByteArray(bitmap.rowBytes * height)
            for (y in 0 until height) System.arraycopy(grain, y * width, rows, y * bitmap.rowBytes, width)
            bitmap.copyPixelsFromBuffer(ByteBuffer.wrap(rows))
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
            val path = Path()
            InkScenes.fibres(12, width / scale, height / scale).forEachIndexed { i, fibre ->
                paint.strokeWidth = (0.25f + i % 5 * 0.08f) * scale
                paint.alpha = 7 + i % 7 * 2
                // A fibre over the edge comes in again on the other side.
                for (dx in -1..1) for (dy in -1..1) {
                    val f = FloatArray(6) { (fibre[it] * scale) + if (it % 2 == 0) dx * width else dy * height }
                    if ((0..4 step 2).none { f[it] >= -9f && f[it] <= width + 9f && f[it + 1] >= -9f && f[it + 1] <= height + 9f }) continue
                    path.rewind()
                    path.moveTo(f[0], f[1])
                    path.quadTo(f[2], f[3], f[4], f[5])
                    canvas.drawPath(path, paint)
                }
            }
            return bitmap
        }
    }

    private companion object {
        /** Only used on the main thread. */
        val drawn = LruCache<Pose, List<InkShape>>(240)

        /** What scrolls below the avatar disappears under the paper: opaque at the top, nothing at the bottom. */
        val FADE_STOPS = floatArrayOf(0f, 0.42f, 0.68f, 0.84f, 1f)
        val FADE_COLORS = intArrayOf(-0x1000000, 0xF5 shl 24, 0xD1 shl 24, 0x5C shl 24, 0)
    }
}

class RureaInkViewManager : SimpleViewManager<RureaInkView>() {
    override fun getName() = "RureaInk"
    override fun createViewInstance(context: ThemedReactContext) = RureaInkView(context)
    override fun onAfterUpdateTransaction(view: RureaInkView) { super.onAfterUpdateTransaction(view); view.refresh() }

    @ReactProp(name = "kind") fun setKind(view: RureaInkView, value: String?) { view.kind = value.orEmpty() }
    @ReactProp(name = "seed", defaultInt = 1) fun setSeed(view: RureaInkView, value: Int) { view.seed = value }
    @ReactProp(name = "pad") fun setPad(view: RureaInkView, value: Float) { view.pad = value }
    @ReactProp(name = "fade") fun setFade(view: RureaInkView, value: Boolean) { view.fade = value }
    @ReactProp(name = "tones") fun setTones(view: RureaInkView, value: ReadableMap?) = view.setTones(value)

    /** Radius, stroke, overrun, slip to the right, slip down, lifted, tail. */
    @ReactProp(name = "look")
    fun setLook(view: RureaInkView, value: ReadableArray?) {
        value ?: return
        fun at(i: Int) = value.getDouble(i).toFloat()
        view.look = InkBoxLook(at(0), at(1), at(2), at(3), at(4), at(5) > 0f, at(6) > 0f)
    }

    @ReactProp(name = "icon")
    fun setIcon(view: RureaInkView, value: ReadableArray?) {
        view.icon = List(value?.size() ?: 0) { i ->
            val line = value!!.getArray(i)
            FloatArray(line?.size() ?: 0) { line!!.getDouble(it).toFloat() }
        }
    }
}
