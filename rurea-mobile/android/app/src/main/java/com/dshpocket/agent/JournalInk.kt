package com.dshpocket.agent

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import com.dshpocket.agent.core.InkBoxLook
import com.dshpocket.agent.core.InkPen
import com.dshpocket.agent.core.InkScenes
import com.dshpocket.agent.core.InkTone
import com.dshpocket.agent.core.JournalKind
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** The colours of one companion's pages. */
internal class JournalColours(
    val base: Int, val ink: Int, val soft: Int, val brand: Int, val shade: Int, val petal: Int, val petal2: Int, val bark: Int, val mark: Int, val gold: Int,
) {
    companion object {
        val PURPLE = JournalColours(0xFFFAF7FA.toInt(), 0xFF3A3150.toInt(), 0xFF6B6080.toInt(), 0xFF756497.toInt(), 0xFFDDD0EE.toInt(),
            0xFFE7B3CB.toInt(), 0xFFB9A2E0.toInt(), 0xFF5A4C6E.toInt(), 0xFFDCCDEF.toInt(), 0xFFE9B65A.toInt())
        val PINK = JournalColours(0xFFFFF7F9.toInt(), 0xFF59303F.toInt(), 0xFF8A5C6D.toInt(), 0xFFC4557F.toInt(), 0xFFF3CBD8.toInt(),
            0xFFF4AFC4.toInt(), 0xFFF6C9A8.toInt(), 0xFF8A5C6D.toInt(), 0xFFF8C6D6.toInt(), 0xFFF0B04C.toInt())
        val GREEN = JournalColours(0xFFF9FBF6.toInt(), 0xFF2F4038.toInt(), 0xFF5F746A.toInt(), 0xFF4E8C74.toInt(), 0xFFCFE4D8.toInt(),
            0xFFF0C7A0.toInt(), 0xFFA9CFBC.toInt(), 0xFF6B6255.toInt(), 0xFFCDE6D8.toInt(), 0xFFE9B65A.toInt())
    }
}

/**
 * Draws on a journal page the way a hand would, with the pen of the hand-drawn look. All sizes are in page units: a page is
 * [WIDTH] × [HEIGHT]. The same seed draws the same page again.
 */
internal class JournalInk(val canvas: Canvas, val colours: JournalColours, private val face: Typeface?, seed: Int) {
    val pen = InkPen(seed)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val picture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val letters = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { typeface = face; strokeJoin = Paint.Join.ROUND }
    private val path = Path()

    inline fun at(x: Float, y: Float, turn: Float = 0f, size: Float = 1f, draw: () -> Unit) {
        canvas.save()
        canvas.translate(x, y)
        canvas.rotate(turn * DEGREES)
        canvas.scale(size, size)
        draw()
        canvas.restore()
    }

    fun fill(outline: FloatArray, colour: Int, alpha: Float) {
        path.rewind()
        for (i in outline.indices step 2) if (i == 0) path.moveTo(outline[0], outline[1]) else path.lineTo(outline[i], outline[i + 1])
        path.close()
        paint.color = colour
        paint.alpha = (alpha * 255).roundToInt()
        canvas.drawPath(path, paint)
    }

    fun line(points: FloatArray, width: Float, colour: Int = colours.ink, amp: Float = 0.5f, lift: Float = 10f, blunt: Boolean = false, rooted: Boolean = false, alpha: Float = 1f) =
        fill(pen.stroke(points, width, amp, 220f, lift, blunt, rooted), colour, alpha)

    /** A patch of colour, slipped a little to the lower right when it belongs to a line. */
    fun area(points: FloatArray, colour: Int, amp: Float = 0.8f, slip: Float = 0f, alpha: Float = 1f) =
        fill(pen.shake(FloatArray(points.size) { points[it] + slip }, amp, 300f), colour, alpha)

    /** A closed shape: colour first, then the line around it. */
    fun shape(points: FloatArray, colour: Int, width: Float = 4.6f, slip: Float = 3f) {
        area(points, colour, slip = slip)
        line(points + points.copyOf(2), width, amp = 0.6f, lift = 14f)
    }

    fun way(vararg corners: Float) = InkPen.dense(corners, 4f)
    fun bend(vararg knots: Float) = InkPen.curve(knots, 4f)
    fun oval(x: Float, y: Float, rx: Float, ry: Float = rx, from: Float = 0f, to: Float = TURN) = InkPen.arc(x, y, rx, ry, from, to, 4f)
    fun slab(x: Float, y: Float, w: Float, h: Float, r: Float) = InkPen.dense(
        oval(x + w - r, y + r, r, from = -QUARTER, to = 0f) + oval(x + w - r, y + h - r, r, from = 0f, to = QUARTER) +
            oval(x + r, y + h - r, r, from = QUARTER, to = 2 * QUARTER) + oval(x + r, y + r, r, from = 2 * QUARTER, to = 3 * QUARTER), 4f)

    // Text

    fun width(text: String, size: Float): Float { letters.textSize = size; return letters.measureText(text) }

    fun say(text: String, x: Float, y: Float, size: Float, colour: Int = colours.ink, bold: Float = size * 0.018f, align: Paint.Align = Paint.Align.LEFT) {
        letters.textSize = size
        letters.color = colour
        letters.textAlign = align
        letters.style = if (bold > 0f) Paint.Style.FILL_AND_STROKE else Paint.Style.FILL
        letters.strokeWidth = bold
        canvas.drawText(text, x, y, letters)
        letters.textAlign = Paint.Align.LEFT
    }

    /** [text] in at most [rows] lines of [room], smaller when it has to be. */
    fun fit(text: String, size: Float, room: Float, rows: Int): Pair<Float, List<String>> {
        var now = size
        while (true) {
            val lines = wrap(text, now, room)
            if (lines.size <= rows) return tidy(text, now, room, lines)
            if (now < size * 0.5f) return now to lines.take(rows - 1) + (cut(lines[rows - 1], now, room) + "…")
            now *= 0.95f
        }
    }

    private fun cut(line: String, size: Float, room: Float): String {
        var kept = line
        while (kept.length > 1 && width("$kept…", size) > room) kept = kept.dropLast(1)
        return kept.trimEnd()
    }

    /** One or two letters alone on the last line: a bit smaller they fit above, or the line above gives some away. */
    private fun tidy(text: String, size: Float, room: Float, lines: List<String>): Pair<Float, List<String>> {
        if (lines.size < 2 || lines.last().length > 3) return size to lines
        for (step in listOf(0.95f, 0.9f, 0.86f)) wrap(text, size * step, room).let { if (it.size < lines.size) return size * step to it }
        for (step in 95 downTo 70 step 5) wrap(text, size, room * step / 100).let { if (it.size == lines.size && it.last().length > 3) return size to it }
        return size to lines
    }

    private fun wrap(text: String, size: Float, room: Float): List<String> {
        val lines = mutableListOf<String>()
        var rest = text.trim()
        letters.textSize = size
        while (rest.isNotEmpty()) {
            var end = letters.breakText(rest, true, room, null).coerceAtLeast(1)
            if (end < rest.length) {
                // A word stays whole, and no line begins with a mark that closes a sentence.
                val space = rest.lastIndexOf(' ', end)
                if (rest[end - 1].code < 0x2E80 && rest[end].code < 0x2E80 && rest[end] != ' ' && space > 0) end = space
                while (end > 1 && rest[end] in CLOSING) end--
            }
            lines += rest.take(end).trim()
            rest = rest.drop(end).trim()
        }
        return lines
    }

    fun lines(text: String, x: Float, y: Float, size: Float, room: Float, rows: Int, colour: Int = colours.ink, gap: Float = 1.32f): Int {
        val (used, lines) = fit(text, size, room, rows)
        lines.forEachIndexed { i, line -> say(line, x, y + i * used * gap, used, colour) }
        return lines.size
    }

    // Paper

    fun sheet(squared: Boolean, bitmap: Bitmap) {
        val row = IntArray(bitmap.width)
        var grain = 0f
        val (r, g, b) = listOf(colours.base shr 16 and 255, colours.base shr 8 and 255, colours.base and 255)
        for (y in 0 until bitmap.height) {
            for (x in row.indices) {
                grain = grain * 0.55f + (pen.next() - 0.5f) * 4f
                val d = grain.roundToInt()
                row[x] = -0x1000000 or ((r + d).coerceIn(0, 255) shl 16) or ((g + d).coerceIn(0, 255) shl 8) or (b + d).coerceIn(0, 255)
            }
            bitmap.setPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
        }
        paint.style = Paint.Style.FILL
        if (squared) {
            paint.color = colours.petal; paint.alpha = 87; paint.strokeWidth = 1.3f
            var y = 44f; while (y < HEIGHT) { canvas.drawLine(0f, y, WIDTH, y, paint); y += 44f }
            var x = 34f; while (x < WIDTH) { canvas.drawLine(x, 0f, x, HEIGHT, paint); x += 44f }
        } else {
            paint.color = colours.petal2; paint.alpha = 87
            for (y in 1 until 40) for (x in 1 until 30) canvas.drawCircle(x * 36f + pen.between(-0.6f, 0.6f), y * 36f + pen.between(-0.6f, 0.6f), 1.9f, paint)
        }
        repeat(110) {
            val x = pen.between(0f, WIDTH); val y = pen.between(0f, HEIGHT); val angle = pen.between(0f, TURN); val length = pen.between(14f, 46f)
            paint.color = colours.soft; paint.alpha = pen.between(10f, 23f).toInt(); paint.strokeWidth = pen.between(0.7f, 1.5f)
            canvas.drawLine(x, y, x + cos(angle) * length, y + sin(angle) * length, paint)
        }
    }

    fun box(x: Float, y: Float, w: Float, h: Float, colour: Int = WHITE) = canvas.run {
        save()
        scale(3f, 3f)
        for (shape in InkScenes.box((pen.next() * 9999).toInt(), x / 3f, y / 3f, w / 3f, h / 3f, InkBoxLook(radius = 8f, stroke = 1.6f))) {
            fill(shape.outline, when (shape.tone) { InkTone.SHADE -> colours.shade; InkTone.FILL -> colour; else -> colours.ink }, shape.alpha)
        }
        restore()
    }

    fun mark(x: Float, y: Float, w: Float, h: Float) =
        line(bend(x, y + 5f, x + w * 0.35f, y - 3f, x + w * 0.65f, y + 4f, x + w, y - 6f), h, colours.mark, amp = 2f, lift = 70f, alpha = 0.95f)

    fun tape(x: Float, y: Float, w: Float, turn: Float, colour: Int) = at(x, y, turn) {
        val h = 40f
        val torn = buildList {
            add(-w / 2); add(-h / 2); add(w / 2); add(-h / 2)
            for (i in 1..5) { add(w / 2 + if (i % 2 == 1) -5f else 0f); add(-h / 2 + h * i / 6) }
            add(w / 2); add(h / 2); add(-w / 2); add(h / 2)
            for (i in 5 downTo 1) { add(-w / 2 + if (i % 2 == 1) 5f else 0f); add(-h / 2 + h * i / 6) }
        }.toFloatArray()
        fill(torn, colour, 0.78f)
        canvas.clipPath(path)
        paint.color = WHITE; paint.alpha = 110; paint.strokeWidth = 6f
        var u = -w; while (u < w) { canvas.drawLine(u, h / 2, u + h, -h / 2, paint); u += 22f }
    }

    /** A small stamp: what the program knows about a thing that did not work out. */
    fun stamp(text: String, x: Float, y: Float): Float {
        val wide = width(text, 28f)
        at(x + wide / 2 + 14f, y, -0.05f) {
            line(slab(-wide / 2 - 12f, -22f, wide + 24f, 42f, 12f).let { it + it.copyOf(2) }, 3f, colours.soft, amp = 0.8f)
            say(text, -wide / 2, 10f, 28f, colours.soft)
        }
        return wide + 28f
    }

    /** A small piece of paper around ([x], [y]), for a day of the calendar. */
    fun tag(x: Float, y: Float, w: Float, h: Float, turn: Float, colour: Int = WHITE) = at(x, y, turn) {
        val edge = slab(-w / 2, -h / 2, w, h, 11f)
        area(FloatArray(edge.size) { edge[it] + if (it % 2 == 0) 4f else 5f }, colours.shade, 1f)
        area(edge, colour, 0.7f)
        line(edge + edge.copyOf(10), 3.2f, amp = 0.7f, lift = 14f)
    }

    /** How many things lie on top of each other. */
    fun badge(number: Int, x: Float, y: Float, r: Float) { disc(x, y, r, colours.brand); say(number.toString(), x, y + r * 0.52f, r * 1.5f, WHITE, 1f, Paint.Align.CENTER) }

    /** [text] in one line of [room]: smaller down to [least], then cut. */
    fun brief(text: String, size: Float, room: Float, least: Float): Pair<Float, String> {
        val wide = width(text, size)
        if (wide <= room) return size to text
        // The width does not follow the size exactly, so go on until the text really fits.
        var used = maxOf(least, size * room / wide)
        while (used > least && width(text, used) > room) used = maxOf(least, used - 0.5f)
        return used to if (width(text, used) <= room) text else cut(text, used, room) + "…"
    }

    /** [text] with a rim of paper, so that it can be read in front of something. */
    fun halo(text: String, x: Float, y: Float, size: Float, rim: Int) {
        letters.textSize = size; letters.color = rim; letters.style = Paint.Style.STROKE; letters.strokeWidth = size * 0.26f
        canvas.drawText(text, x, y, letters)
        say(text, x, y, size, bold = 1f)
    }

    /** “More about it” at the right end of a line. */
    fun more(text: String, x: Float, y: Float) {
        say(text, x - 24f, y, 33f, colours.brand, 1f, Paint.Align.RIGHT)
        line(bend(x - 12f, y - 22f, x, y - 11f, x - 12f, y), 4f, colours.brand, 0.3f, 8f, blunt = true)
    }

    // Decoration

    fun flower(x: Float, y: Float, r: Float, colour: Int, turn: Float = 0f, open: Float = 1f) {
        val tall = 0.55f + 0.45f * open
        for (i in 0..4) {
            val angle = turn + i * 1.2566f
            val px = x + cos(angle) * r * 0.62f
            val py = y + sin(angle) * r * 0.62f * open
            area(oval(px + 2f, py + 3f, r * 0.5f, r * 0.5f * tall), colour, 1.2f, alpha = 0.92f)
            line(oval(px, py, r * 0.52f, r * 0.52f * tall, angle - 2.2f, angle + 2.25f), 2.8f, amp = 0.8f, lift = 14f)
        }
        for (i in 0..4) {
            val angle = turn + 0.63f + i * 1.2566f
            line(way(x, y, x + cos(angle) * r * 0.36f, y + sin(angle) * r * 0.36f * open), 2f, amp = 0.3f, lift = 6f)
        }
        area(oval(x, y, r * 0.11f), HEART, 0f)
    }

    fun bud(x: Float, y: Float, r: Float, colour: Int) {
        area(oval(x + 1.5f, y + 2f, r), colour, alpha = 0.95f)
        line(oval(x, y, r, from = 0.4f, to = 6.1f), 2.6f, amp = 0.6f)
    }

    fun petal(x: Float, y: Float, r: Float, turn: Float, colour: Int) = at(x, y, turn) {
        area(oval(1f, 2f, r, r * 0.55f), colour, alpha = 0.9f)
        line(oval(0f, 0f, r, r * 0.55f, 0.3f, 5.6f), 2.2f, lift = 12f)
    }

    fun star(x: Float, y: Float, r: Float, colour: Int, turn: Float = 0f) {
        val tips = FloatArray(20) { i ->
            val reach = if (i / 2 % 2 == 1) r * 0.48f else r
            val angle = turn - QUARTER + (i / 2) * 0.6283f
            if (i % 2 == 0) x + cos(angle) * reach else y + sin(angle) * reach
        }
        shape(way(*tips, tips[0], tips[1]), colour, 3f)
    }

    fun spark(x: Float, y: Float, r: Float) {
        for (i in 0..6) {
            val angle = i / 7f * TURN
            line(way(x + cos(angle) * r * 0.6f, y + sin(angle) * r * 0.6f, x + cos(angle) * r, y + sin(angle) * r), 4f, colours.brand, 0.2f, 7f, blunt = true)
        }
    }

    fun branch(width: Float, vararg knots: Float) = line(bend(*knots), width, colours.bark, amp = 2f, lift = 200f, rooted = true)

    fun ring(x: Float, y: Float, r: Float, width: Float, colour: Int) = line(oval(x, y, r, from = -1.9f, to = 4.6f), width, colour, amp = 1.6f, lift = 20f)

    fun disc(x: Float, y: Float, r: Float, colour: Int) = area(oval(x, y, r), colour, 2f)

    fun blot(x: Float, y: Float, rx: Float, ry: Float, colour: Int, alpha: Float = 1f) = area(oval(x, y, rx, ry), colour, 3f, alpha = alpha)

    fun drop(x: Float, y: Float, size: Float, turn: Float) = at(x, y, turn, size) {
        shape(bend(0f, -22f, 9f, -4f, 12f, 8f, 0f, 19f, -12f, 8f, -9f, -4f, 0f, -22f), WATER, 3.4f, 0f)
    }

    fun cross(x: Float, y: Float, size: Float) = at(x, y, 0.1f, size) {
        repeat(4) { canvas.rotate(90f); line(bend(5f, -24f, 7f, -8f, 24f, -6f), 7f, colours.brand, 0.3f, 8f, blunt = true) }
    }

    /** A cut-out picture: a flat tint pushed to one side, a thin rim of paper, then the picture. */
    fun sticker(bitmap: Bitmap, x: Float, y: Float, height: Float, turn: Float = 0f, rim: Float = RIM) = at(x, y, turn, height / bitmap.height) {
        val unit = bitmap.height / height
        val outline = bitmap.extractAlpha()
        fun edge(colour: Int, dx: Float, dy: Float) {
            picture.color = colour
            for (i in 0 until 36) {
                val angle = i / 36f * TURN
                canvas.drawBitmap(outline, -bitmap.width / 2f + (cos(angle) * rim + dx) * unit, -bitmap.height / 2f + (sin(angle) * rim + dy) * unit, picture)
            }
        }
        edge(colours.shade, rim * 1.5f, rim * 1.8f)
        edge(PAPER, 0f, 0f)
        picture.color = -0x1000000
        canvas.drawBitmap(bitmap, -bitmap.width / 2f, -bitmap.height / 2f, picture)
        outline.recycle()
    }

    /** The companion's own picture inside a ring drawn by hand. */
    fun portrait(bitmap: Bitmap?, letter: String, x: Float, y: Float, r: Float) {
        disc(x + 9f, y + 11f, r + 6f, colours.shade)
        disc(x, y, r + 4f, PAPER)
        canvas.save()
        path.rewind(); path.addCircle(x, y, r - 10f, Path.Direction.CW)
        canvas.clipPath(path)
        if (bitmap != null) {
            val side = minOf(bitmap.width, bitmap.height)
            val from = android.graphics.Rect((bitmap.width - side) / 2, (bitmap.height - side) / 2, (bitmap.width + side) / 2, (bitmap.height + side) / 2)
            picture.color = -0x1000000
            canvas.drawBitmap(bitmap, from, android.graphics.RectF(x - r, y - r, x + r, y + r), picture)
        } else {
            canvas.drawColor(colours.mark)
            say(letter, x, y + r * 0.36f, r, bold = 0f, align = Paint.Align.CENTER)
        }
        canvas.restore()
        ring(x, y, r, 6f, colours.ink)
        flower(x - r * 0.8f, y + r * 0.66f, r * 0.2f, colours.petal, 0.4f)
        bud(x - r * 0.55f, y + r * 0.92f, r * 0.06f, colours.petal2)
    }

    // What a pose leaves on the paper around it, in pixels of the pose

    /** Circles drawn on the ground, the last one still under the finger at ([x], [y]). */
    fun loops(x: Float, y: Float) {
        val spiral = InkPen.dense(FloatArray(2 * 80) { i ->
            val turn = i / 2 / 79f
            val r = 9f + turn * 61f
            if (i % 2 == 0) x - 62f + cos(turn * 2.15f * TURN - 0.9f) * r else y + 12f + sin(turn * 2.15f * TURN - 0.9f) * r * 0.52f
        }, 4f)
        line(spiral, 7f, colours.brand, amp = 1f, lift = 40f)
        line(oval(x - 160f, y - 14f, 22f, 11f, 0.4f, 6.4f), 6f, colours.brand, amp = 1f, lift = 26f, alpha = 0.7f)
    }

    /** A line that shows where something has just moved. */
    fun swish(vararg knots: Float) = line(bend(*knots), 9f, colours.brand, amp = 1.2f, lift = 46f, alpha = 0.75f)

    /** The ground far below somebody who jumps. */
    fun ground(x: Float, y: Float, r: Float) = area(oval(x, y, r, r * 0.12f), colours.shade, 2f)

    // One small drawing for each kind of thing, about 100 × 130 around its middle

    fun doodle(kind: JournalKind, x: Float, y: Float, size: Float, turn: Float) = at(x, y, turn, size) {
        val c = colours
        when (kind) {
            JournalKind.PAYMENT -> {
                val shackle = way(-27f, 2f, -27f, -28f) + oval(0f, -28f, 27f, 30f, 2 * QUARTER, TURN) + way(27f, -28f, 27f, 2f)
                line(shackle, 19f, amp = 0.2f, lift = 2f, blunt = true); line(shackle, 10.5f, WHITE, 0.2f, 2f, blunt = true)
                shape(slab(-43f, -4f, 86f, 66f, 13f), c.gold)
                area(oval(0f, 22f, 8.5f), c.ink); line(way(0f, 24f, 0f, 43f), 8f, lift = 3f, blunt = true)
                shape(oval(42f, 54f, 21f), WHITE, 4f, 0f); say("¥", 42f, 66f, 34f, c.brand, 1.6f, Paint.Align.CENTER)
            }
            JournalKind.MINI_APP -> { // a capsule machine
                area(oval(0f, -20f, 44f, 42f), WHITE)
                for ((i, ball) in listOf(-22f to -2f, 2f to 2f, 24f to -4f, -12f to -22f, 13f to -20f).withIndex()) {
                    val (bx, by) = ball
                    shape(oval(bx, by, 12f), listOf(c.petal, c.petal2, c.gold)[i % 3], 2.4f, 0f); line(way(bx - 11f, by, bx + 11f, by - 1f), 2f, amp = 0.2f, lift = 6f)
                }
                ring(0f, -20f, 45f, 4.6f, c.ink)
                shape(way(-40f, 20f, 40f, 20f, 48f, 72f, -48f, 72f, -40f, 20f), c.petal)
                shape(oval(-16f, 44f, 11f), WHITE, 3f, 0f); line(way(-22f, 44f, -10f, 43f), 3f, amp = 0.2f, lift = 5f); area(slab(10f, 36f, 24f, 20f, 6f), c.ink, alpha = 0.85f)
            }
            JournalKind.DOCUMENT -> { // a sheet and a pencil
                shape(way(-38f, -56f, 18f, -56f, 38f, -34f, 38f, 60f, -38f, 60f, -38f, -56f), WHITE)
                line(way(18f, -56f, 18f, -34f, 38f, -34f), 3.4f)
                for (i in 0..3) line(way(-24f, -22f + i * 19f, (if (i == 3) -2f else 22f), -23f + i * 19f), 3.4f, c.soft)
                at(34f, 34f, 0.72f) { shape(way(-9f, -46f, 9f, -46f, 9f, 22f, 0f, 42f, -9f, 22f, -9f, -46f), c.gold, 4f); line(way(-9f, 22f, 9f, 22f), 3f); line(way(-9f, -34f, 9f, -34f), 3f) }
            }
            JournalKind.REMINDER -> { // an alarm clock
                for (side in listOf(-1f, 1f)) { shape(oval(side * 27f, -44f, 15f, 12f), c.petal2, 4f, 0f); line(way(side * 24f, 46f, side * 34f, 62f), 7f, lift = 4f, blunt = true) }
                shape(oval(0f, 6f, 46f), WHITE, 5f, 4f); area(oval(0f, 6f, 36f), c.petal, alpha = 0.55f)
                line(way(0f, 6f, 0f, -20f), 5f, lift = 4f, blunt = true); line(way(0f, 6f, 18f, 14f), 5f, lift = 4f, blunt = true); area(oval(0f, 6f, 5f), c.ink)
            }
            JournalKind.WEATHER -> { // the sun behind a cloud
                for (i in 0..7) { val a = i * 0.785f + 0.2f; line(way(20f + cos(a) * 38f, -26f + sin(a) * 38f, 20f + cos(a) * 52f, -26f + sin(a) * 52f), 4.4f, c.gold, 0.3f, 7f, blunt = true) }
                shape(oval(20f, -26f, 28f), c.gold)
                val cloud = oval(-26f, 26f, 24f, from = 1.7f, to = 4.5f) + oval(-4f, 4f, 27f, from = 3.5f, to = 5.6f) + oval(28f, 20f, 23f, from = 4.6f, to = 7.6f) + way(30f, 50f, -28f, 50f)
                shape(cloud, WHITE)
                for (i in 0..2) line(way(-20f + i * 20f, 60f, -25f + i * 20f, 72f), 4f, c.petal2, 0.2f, 5f, blunt = true)
            }
            JournalKind.SHOPPING -> { // a shopping bag with a price tag
                line(oval(0f, -30f, 19f, 24f, 2 * QUARTER, TURN), 5f, lift = 5f)
                shape(way(-36f, -30f, 36f, -30f, 43f, 62f, -43f, 62f, -36f, -30f), c.petal2)
                flower(-8f, 22f, 17f, WHITE, 0.3f)
                at(34f, 16f, 0.32f) { shape(way(-14f, -10f, 0f, -26f, 14f, -10f, 14f, 30f, -14f, 30f, -14f, -10f), c.gold, 3.8f); area(oval(0f, -12f, 3.6f), c.ink); say("¥", 0f, 22f, 26f, c.ink, 1.2f, Paint.Align.CENTER) }
            }
            JournalKind.PHOTO -> { // two prints
                at(8f, -4f, 0.16f) { shape(slab(-42f, -50f, 84f, 96f, 6f), c.petal2, 4f) }
                at(-4f, 4f, -0.07f) {
                    shape(slab(-44f, -48f, 88f, 104f, 6f), WHITE); area(slab(-34f, -38f, 68f, 66f, 3f), WATER)
                    area(oval(16f, -20f, 8f), c.gold); shape(way(-34f, 28f, -14f, -6f, 0f, 12f, 12f, 0f, 34f, 28f, -34f, 28f), c.petal, 3.4f, 0f)
                }
            }
            JournalKind.WEB -> { // an open book under a magnifying glass
                shape(bend(-50f, -18f, -26f, -28f, 0f, -16f) + bend(0f, -16f, 26f, -28f, 50f, -18f) + way(50f, 42f) + bend(50f, 42f, 26f, 34f, 0f, 46f) + bend(0f, 46f, -26f, 34f, -50f, 42f), WHITE)
                line(way(0f, -16f, 0f, 46f), 3.4f); for (i in 0..2) { line(way(-38f, -4f + i * 14f, -13f, -2f + i * 14f), 3f, c.soft); line(way(13f, -2f + i * 14f, 30f, -4f + i * 14f), 3f, c.soft) }
                line(way(38f, 36f, 58f, 62f), 11f, lift = 4f, blunt = true); area(oval(22f, 14f, 24f), WATER, alpha = 0.8f); ring(22f, 14f, 25f, 6f, c.ink)
            }
            JournalKind.PHONE -> {
                at(0f, 2f, -0.08f) {
                    shape(slab(-34f, -58f, 68f, 118f, 13f), c.petal); area(slab(-26f, -44f, 52f, 84f, 5f), WHITE); line(way(-7f, 50f, 7f, 50f), 4f, lift = 3f, blunt = true)
                    for (i in 0..5) area(slab(-19f + i % 3 * 14f, -34f + i / 3 * 18f, 10f, 10f, 3f), if (i % 2 == 0) c.petal2 else c.gold)
                    line(bend(-12f, 18f, -3f, 27f, 14f, 8f), 6f, c.brand, 0.3f, 5f, blunt = true)
                }
            }
            JournalKind.CODE -> { // an abacus
                shape(slab(-50f, -44f, 100f, 96f, 9f), c.gold); area(slab(-40f, -34f, 80f, 76f, 4f), WHITE)
                for (i in 0..3) {
                    val at = -30f + i * 20f
                    line(way(at, -34f, at, 42f), 2.6f, c.soft)
                    for (bead in listOf(-22f, 4f + i % 2 * 6f, 20f + i % 2 * 4f, 34f)) shape(oval(at, bead, 9f, 6.4f), if (bead < -10f) c.petal2 else c.petal, 2.6f, 0f)
                }
                line(way(-40f, -10f, 40f, -10f), 4.6f)
            }
            JournalKind.TALK -> { // a cup of tea
                for (side in listOf(-12f, 10f)) line(bend(side, -34f, side + 7f, -44f, side - 4f, -53f, side + 4f, -64f), 3.4f, c.soft, 0.3f, 8f)
                line(oval(40f, 4f, 17f, 16f, -1.4f, 1.8f), 9f, amp = 0.3f, lift = 3f, blunt = true)
                shape(way(-42f, -20f, 42f, -20f) + oval(0f, -20f, 42f, 58f, 0f, 2 * QUARTER), c.petal)
                area(oval(0f, -20f, 40f, 8f), WHITE); line(oval(0f, -20f, 42f, 9f, 0f, 6.2f), 3.6f); flower(-2f, 10f, 12f, WHITE, 0.3f)
                line(bend(-52f, 46f, 0f, 54f, 54f, 45f), 6f, lift = 16f)
            }
        }
    }

    companion object {
        const val WIDTH = 1080f
        const val HEIGHT = 1440f
        const val WHITE = -1
        const val DEGREES = 57.29578f
        private const val TURN = (PI * 2).toFloat()
        private const val QUARTER = (PI / 2).toFloat()
        const val RIM = 6f
        private const val PAPER = 0xFFFFFDFB.toInt()
        private const val HEART = 0xFFC98B3C.toInt()
        const val WATER = 0xFFBFE0F2.toInt()
        private const val CLOSING = "，。！？、；：”’」』）》…～,.!?;:)"
    }
}
