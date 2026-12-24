package com.dshpocket.agent.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** What a shape is drawn with. The page decides the colours. */
enum class InkTone { INK, SOFT, FILL, SHADE, ACCENT, PETAL, PETAL_ALT, BARK, HEART, HILL }

/** One filled outline (x, y, x, y …). [fades] lets its colour run out towards the bottom. */
class InkShape(val tone: InkTone, val outline: FloatArray, val alpha: Float = 1f, val fades: Boolean = false)

/** How a box is drawn; all sizes in dp. */
data class InkBoxLook(
    val radius: Float,
    /** Thickness of the line; 0 leaves only the colour. */
    val stroke: Float = 1.5f,
    /** How far the end of the line runs past its start. */
    val over: Float = 15f,
    /** How far the colour has slipped away from the line. */
    val shadeX: Float = 3f,
    val shadeY: Float = 3.3f,
    /** A second layer in the shade colour under the box, in place of a slipped fill. */
    val lifted: Boolean = true,
    /** The small point of a speech bubble at the lower right. */
    val tail: Boolean = false,
)

/** Everything the hand-drawn look puts on the page, as outlines in dp. Lines stand still: they are drawn once. */
object InkScenes {
    /** The twig with its loose petals: [TWIG_WIDTH] × [TWIG_HEIGHT], the last [TWIG_ROOT] behind whatever it grows from. */
    const val TWIG_WIDTH = 220f
    const val TWIG_HEIGHT = 140f
    const val TWIG_ROOT = 22f

    /** Three loose petals: [PETALS_WIDTH] × [PETALS_HEIGHT]. */
    const val PETALS_WIDTH = 78f
    const val PETALS_HEIGHT = 80f

    fun box(seed: Int, left: Float, top: Float, width: Float, height: Float, look: InkBoxLook): List<InkShape> {
        if (width < 4f || height < 4f) return emptyList()
        val pen = InkPen(seed)
        val radius = min(look.radius, min(width, height) / 2f)
        val around = outlineOf(pen, left, top, width, height, radius)
        val shapes = ArrayList<InkShape>()
        if (look.lifted) {
            shapes += InkShape(InkTone.SHADE, pen.shake(moved(around, look.shadeX, look.shadeY), 0.8f, 100f))
            shapes += InkShape(InkTone.FILL, pen.shake(around, 0.4f, 100f))
        } else {
            shapes += InkShape(InkTone.FILL, pen.shake(moved(around, look.shadeX, look.shadeY), 0.8f, 100f))
        }
        if (look.stroke <= 0f) return shapes
        val straight = width - radius * 2f
        val over = min(look.over, straight * 0.4f)
        val start = left + radius + min(6f, straight * 0.12f)
        val line = if (over > 2f) around + InkPen.dense(floatArrayOf(left + radius, top - 0.3f, start + over, top - 1.6f)) else around + around.copyOf(8)
        shapes += InkShape(InkTone.INK, pen.stroke(line, look.stroke, 0.5f, 170f))
        if (look.tail && width >= TAIL_FROM) shapes += tail(pen, left + width, top + height, look)
        return shapes
    }

    /** A box in one go, starting on the top edge just after the first corner; its sides bow a little. */
    private fun outlineOf(pen: InkPen, x: Float, y: Float, w: Float, h: Float, r: Float): FloatArray {
        fun side(x1: Float, y1: Float, x2: Float, y2: Float): FloatArray {
            val length = hypot(x2 - x1, y2 - y1)
            val bow = pen.between(-1.1f, 1.1f) * min(1f, length / 73f)
            val pieces = max(1, (length / 2f).toInt())
            val upright = x1 == x2
            return FloatArray(pieces * 2) { i ->
                val part = (i / 2) / pieces.toFloat()
                val out = sin(PI.toFloat() * part) * bow
                if (i % 2 == 0) x1 + (x2 - x1) * part + (if (upright) out else 0f) else y1 + (y2 - y1) * part + (if (upright) 0f else out)
            }
        }
        val q = (PI / 2).toFloat()
        val start = min(6f, (w - 2 * r) * 0.12f)
        return side(x + r + start, y, x + w - r, y) + InkPen.arc(x + w - r, y + r, r, r, -q, 0f) +
            side(x + w, y + r, x + w, y + h - r) + InkPen.arc(x + w - r, y + h - r, r, r, 0f, q) +
            side(x + w - r, y + h, x + r, y + h) + InkPen.arc(x + r, y + h - r, r, r, q, 2 * q) +
            side(x, y + h - r, x, y + r) + InkPen.arc(x + r, y + r, r, r, 2 * q, 3 * q)
    }

    private fun tail(pen: InkPen, right: Float, bottom: Float, look: InkBoxLook): List<InkShape> {
        fun at(vararg points: Float) = FloatArray(points.size) { points[it] + if (it % 2 == 0) right else bottom }
        return listOf(
            InkShape(InkTone.FILL, at(-25f, -4f, -21f, 0.4f, -13.6f, 6f, -4f, 9f, -5.6f, 1.4f, -6f, -6f, -15f, -8f)),
            InkShape(InkTone.INK, pen.stroke(InkPen.curve(at(-26f, 0.2f, -20f, 2f, -12.6f, 6.6f, -3f, 9.6f)), look.stroke, 0.2f, lift = 4f)),
            InkShape(InkTone.INK, pen.stroke(InkPen.curve(at(-3f, 9.6f, -5.6f, 3.4f, -4.6f, -4f, -1.6f, -11.4f)), look.stroke, 0.2f, lift = 4f)),
        )
    }

    /** A circle drawn a little more than once around, its colour slipped to the lower right. */
    fun round(seed: Int, centre: Float, radius: Float, look: InkBoxLook): List<InkShape> {
        val pen = InkPen(seed)
        val start = -2.1f + pen.between(-0.3f, 0.5f)
        val shapes = ArrayList<InkShape>()
        val slipped = InkPen.circle(centre + look.shadeX, centre + look.shadeY, radius * 0.97f)
        if (look.lifted) {
            shapes += InkShape(InkTone.SHADE, pen.shake(slipped, radius * 0.045f, radius * 5f))
            shapes += InkShape(InkTone.FILL, pen.shake(InkPen.circle(centre, centre, radius * 0.97f), radius * 0.03f, radius * 5f))
        } else shapes += InkShape(InkTone.FILL, pen.shake(slipped, radius * 0.045f, radius * 5f))
        if (look.stroke > 0f) {
            val line = InkPen.arc(centre, centre, radius, radius * 0.985f, start, start + 6.55f)
            shapes += InkShape(InkTone.INK, pen.stroke(line, look.stroke, radius * 0.027f, radius * 4.6f))
        }
        return shapes
    }

    /** One broad stroke of a marker, laid under a title. */
    fun mark(seed: Int, width: Float, height: Float): List<InkShape> {
        val pen = InkPen(seed)
        val brush = height * 0.62f
        val middle = height / 2f
        val edge = brush * 0.4f
        val line = InkPen.curve(floatArrayOf(
            edge, middle + height * 0.1f, width * 0.35f, middle - height * 0.1f,
            width * 0.7f, middle + height * 0.08f, width - edge, middle - height * 0.18f,
        ))
        return listOf(InkShape(InkTone.HILL, pen.stroke(line, brush, 0.45f, lift = 20f), 0.95f))
    }

    /** One line along the longer side of its room, a little bent and thin at both ends. */
    fun line(seed: Int, width: Float, height: Float, stroke: Float): List<InkShape> {
        val pen = InkPen(seed)
        val lying = width >= height
        val length = max(width, height)
        val middle = min(width, height) / 2f
        if (length < 4f) return emptyList()
        val sway = max(0f, middle - stroke * 0.6f - 0.5f)
        val knots = floatArrayOf(
            0.5f, middle + pen.between(-0.5f, 0.5f) * sway, length / 2f, middle + pen.between(-0.8f, 0.8f) * sway,
            length - 0.5f, middle + pen.between(-0.5f, 0.5f) * sway,
        )
        val bent = InkPen.curve(knots, 3f)
        val turned = if (lying) bent else FloatArray(bent.size) { bent[it xor 1] }
        return listOf(InkShape(InkTone.INK, pen.stroke(turned, stroke, min(0.3f, sway), 160f, lift = min(40f, length / 3f))))
    }

    /**
     * A sheet of paper that comes in from the left: [width] × [height], its right side cut by hand.
     * The first shape is the paper itself, the second the line along its edge.
     */
    fun panel(seed: Int, width: Float, height: Float, radius: Float, stroke: Float): List<InkShape> {
        if (width < radius * 2f || height < radius * 2f) return emptyList()
        val pen = InkPen(seed)
        val q = (PI / 2).toFloat()
        // The line starts and ends off the screen, so the paper never shows a gap at the top or the bottom.
        val edge = pen.shake(
            InkPen.dense(floatArrayOf(width - radius - 3f, -PANEL_OUTSIDE, width - radius, 0f)) + InkPen.arc(width - radius, radius, radius, radius, -q, 0f) +
                InkPen.dense(floatArrayOf(width, radius, width, height - radius), 3f) + InkPen.arc(width - radius, height - radius, radius, radius, 0f, q) +
                InkPen.dense(floatArrayOf(width - radius, height, width - radius - 3f, height + PANEL_OUTSIDE)),
            0.8f, 140f,
        )
        val paper = floatArrayOf(-PANEL_OUTSIDE, -PANEL_OUTSIDE) + edge + floatArrayOf(-PANEL_OUTSIDE, height + PANEL_OUTSIDE)
        return listOf(InkShape(InkTone.FILL, paper), InkShape(InkTone.INK, pen.stroke(edge, stroke, 0f)))
    }

    /**
     * An icon from lines on a 24 × 24 grid. The first number of each line tells how it is used:
     * [ICON_LINE] a stroke of the pen, [ICON_FILLED] an area.
     */
    fun icon(seed: Int, lines: List<FloatArray>, size: Float, stroke: Float): List<InkShape> {
        val pen = InkPen(seed)
        val unit = size / 24f
        return lines.mapNotNull { line ->
            if (line.size < 5) return@mapNotNull null
            val points = FloatArray(line.size - 1 - (line.size - 1) % 2) { line[it + 1] * unit }
            val wobble = size * 0.0085f
            if (line[0] == ICON_FILLED) InkShape(InkTone.INK, pen.shake(points, wobble, size))
            else InkShape(InkTone.INK, pen.stroke(InkPen.dense(points, 0.7f), stroke, wobble, size * 1.3f, lift = 3f, blunt = true))
        }
    }

    /** A four-pointed star that fills its square. */
    fun star(seed: Int, size: Float): List<InkShape> {
        val pen = InkPen(seed)
        val points = FloatArray(18) { i ->
            val step = i / 2
            val reach = size / 2f * if (step % 2 == 0) 0.94f else 0.28f
            val angle = step * PI.toFloat() / 4f
            size / 2f + if (i % 2 == 0) sin(angle) * reach else -cos(angle) * reach
        }
        return listOf(InkShape(InkTone.ACCENT, pen.shake(InkPen.dense(points, 1f), size * 0.012f, size * 3f)))
    }

    /** Two rows of far hills whose colour runs out towards the bottom. */
    fun hills(seed: Int, width: Float, height: Float): List<InkShape> {
        val pen = InkPen(seed)
        fun row(alpha: Float, vararg knots: Float): InkShape {
            val ridge = InkPen.curve(FloatArray(knots.size) { knots[it] * if (it % 2 == 0) width else height }, 3f)
            val closed = ridge + floatArrayOf(ridge[ridge.size - 2], height, ridge[0], height)
            return InkShape(InkTone.HILL, pen.shake(closed, 0.5f), alpha, fades = true)
        }
        return listOf(
            row(0.62f, 0.08f, 1f, 0.18f, 0.66f, 0.25f, 0.47f, 0.31f, 0.56f, 0.4f, 0.14f, 0.46f, 0.02f, 0.52f, 0.29f, 0.59f, 0.47f, 0.67f, 0.36f, 0.74f, 0.66f, 0.82f, 1f),
            row(0.8f, 0.2f, 1f, 0.31f, 0.8f, 0.39f, 0.66f, 0.48f, 0.83f, 0.59f, 0.63f, 0.69f, 0.78f, 0.76f, 1f),
        )
    }

    /** Petals that came down on an empty piece of paper. */
    fun petals(seed: Int): List<InkShape> = Twig(InkPen(seed)).petals()

    /** A plum twig growing up from the lower right, with a few petals that came down further left. */
    fun twig(seed: Int): List<InkShape> = Twig(InkPen(seed)).draw()

    private class Twig(private val pen: InkPen) {
        private val shapes = ArrayList<InkShape>()

        fun draw(): List<InkShape> {
            branch(5.6f, 0.8f, 120f, true, 176.7f, 140f, 182.7f, 116.7f, 182f, 96f, 174.7f, 76.7f, 168.3f, 54f, 150.7f, 34f, 142f, 14f)
            stroke(InkTone.INK, InkPen.curve(floatArrayOf(180f, 120f, 180.3f, 96.7f, 173.3f, 78f)), 1.1f, 0.45f, 0.5f)
            branch(2.5f, 0.8f, 43f, false, 176.7f, 77.3f, 157.7f, 69.3f, 139.3f, 67.3f, 123f, 58f)
            branch(2.3f, 0.8f, 43f, false, 169.3f, 55.3f, 180.7f, 40.7f, 184.7f, 24f, 194f, 12.7f)
            branch(2f, 0.65f, 30f, false, 182f, 92f, 196.7f, 79.3f, 204.7f, 64f)
            branch(1.7f, 0.5f, 23f, false, 150.7f, 34f, 135.3f, 32f, 126.7f, 25.3f)
            flower(171.7f, 54f, 12.3f, InkTone.PETAL, 0.3f, 1f)
            flower(144f, 67.3f, 10f, InkTone.PETAL_ALT, 1.1f, 0.85f)
            flower(185.3f, 26f, 10.3f, InkTone.PETAL, 0.9f, 0.9f)
            flower(149.3f, 31.3f, 8.7f, InkTone.PETAL, 0.1f, 0.8f)
            bud(122.7f, 57.3f, 3.7f, InkTone.PETAL)
            bud(194.7f, 11.3f, 3.7f, InkTone.PETAL_ALT)
            bud(142f, 12.7f, 3.3f, InkTone.PETAL)
            bud(205.3f, 62.7f, 4f, InkTone.PETAL)
            bud(126.3f, 24.7f, 2.7f, InkTone.PETAL_ALT)
            petal(98.7f, 89.3f, 5f, 0.5f, InkTone.PETAL)
            petal(64f, 104.7f, 4f, -0.5f, InkTone.PETAL_ALT)
            petal(16.7f, 79.3f, 3.7f, 1.1f, InkTone.PETAL)
            return shapes
        }

        fun petals(): List<InkShape> {
            petal(47f, 9f, 5f, 0.6f, InkTone.PETAL)
            petal(8f, 42f, 4f, -0.4f, InkTone.PETAL_ALT)
            petal(67f, 71f, 3.7f, 1.2f, InkTone.PETAL)
            return shapes
        }

        private fun stroke(tone: InkTone, line: FloatArray, width: Float, reach: Float, alpha: Float = 1f, lift: Float = 11f, rooted: Boolean = false) {
            shapes += InkShape(tone, pen.stroke(line, width, reach, lift = lift, rooted = rooted), alpha)
        }

        private fun branch(width: Float, reach: Float, lift: Float, rooted: Boolean, vararg knots: Float) =
            stroke(InkTone.BARK, InkPen.curve(knots), width, reach, lift = lift, rooted = rooted)

        private fun area(tone: InkTone, line: FloatArray, alpha: Float) { shapes += InkShape(tone, pen.shake(line, 0.3f), alpha) }

        private fun flower(x: Float, y: Float, size: Float, tone: InkTone, turn: Float, open: Float) {
            val tall = 0.55f + 0.45f * open
            for (i in 0..4) {
                val angle = turn + i * 1.2566f
                val px = x + cos(angle) * size * 0.62f
                val py = y + sin(angle) * size * 0.62f * open
                area(tone, InkPen.circle(px + 0.7f, py + 1f, size * 0.5f, size * 0.5f * tall), 0.92f)
                stroke(InkTone.INK, InkPen.arc(px, py, size * 0.52f, size * 0.52f * tall, angle - 2.2f, angle + 2.25f), 0.93f, 0.25f, lift = 4.7f)
            }
            for (i in 0..4) {
                val angle = turn + 0.63f + i * 1.2566f
                stroke(InkTone.INK, InkPen.dense(floatArrayOf(x, y, x + cos(angle) * size * 0.36f, y + sin(angle) * size * 0.36f * open)), 0.67f, 0.1f, lift = 2f)
            }
            shapes += InkShape(InkTone.HEART, InkPen.circle(x, y, size * 0.11f))
        }

        private fun bud(x: Float, y: Float, size: Float, tone: InkTone) {
            area(tone, InkPen.circle(x + 0.5f, y + 0.7f, size), 0.95f)
            stroke(InkTone.INK, InkPen.arc(x, y, size, size, 0.4f, 6.1f), 0.87f, 0.2f, lift = 3.3f)
        }

        private fun petal(x: Float, y: Float, size: Float, turn: Float, tone: InkTone) {
            fun turned(line: FloatArray) = FloatArray(line.size) { i ->
                val at = i - i % 2
                if (i % 2 == 0) x + line[at] * cos(turn) - line[at + 1] * sin(turn) else y + line[at] * sin(turn) + line[at + 1] * cos(turn)
            }
            area(tone, turned(InkPen.circle(0.3f, 0.7f, size, size * 0.55f)), 0.9f)
            stroke(InkTone.INK, turned(InkPen.arc(0f, 0f, size, size * 0.55f, 0.3f, 5.6f)), 0.73f, 0.17f, lift = 4f)
        }
    }

    /**
     * The grain of a sheet of paper, one byte of darkness for each pixel. It is so fine that the sheet
     * can be repeated without a visible seam.
     */
    fun grain(seed: Int, width: Int, height: Int): ByteArray {
        val pen = InkPen(seed)
        var last = 0.5f
        return ByteArray(width * height) {
            last = last * 0.55f + pen.next() * 0.45f
            (last * GRAIN).toInt().toByte()
        }
    }

    /** Thin fibres on the sheet: six numbers for each, a bent line as start, bend and end. */
    fun fibres(seed: Int, width: Float, height: Float): List<FloatArray> {
        val pen = InkPen(seed)
        return List((width * height / 2700f).toInt()) {
            val x = pen.between(0f, width)
            val y = pen.between(0f, height)
            val angle = pen.between(0f, 6.283f)
            val length = pen.between(4.7f, 20f)
            floatArrayOf(
                x, y, x + cos(angle) * length / 2f + pen.between(-3f, 3f), y + sin(angle) * length / 2f + pen.between(-3f, 3f),
                x + cos(angle) * length, y + sin(angle) * length,
            )
        }
    }

    private fun moved(line: FloatArray, dx: Float, dy: Float) = FloatArray(line.size) { line[it] + if (it % 2 == 0) dx else dy }

    const val ICON_LINE = 0f
    const val ICON_FILLED = 1f
    /** How far a sheet from the side goes on past the screen. */
    private const val PANEL_OUTSIDE = 6f
    /** Narrower bubbles have no room for the point. */
    private const val TAIL_FROM = 44f
    /** The darkest grain, out of 255. */
    private const val GRAIN = 7f
}
