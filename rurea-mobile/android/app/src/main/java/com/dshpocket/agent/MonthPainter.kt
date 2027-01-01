package com.dshpocket.agent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.core.content.res.ResourcesCompat
import com.dshpocket.R
import com.dshpocket.agent.core.DayMoney
import com.dshpocket.agent.core.DayPlan
import com.dshpocket.agent.core.InkPen
import com.dshpocket.agent.core.JournalMood
import com.dshpocket.agent.core.JournalPage
import com.dshpocket.agent.core.KeptDay
import com.dshpocket.agent.core.MonthPlan
import com.dshpocket.agent.core.UiText
import java.io.File
import java.io.OutputStream
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** What is on one month: the pages of a companion, and the days to remember with everything that falls on them. */
internal class MonthContent(val month: YearMonth, val today: LocalDate, val pages: Map<LocalDate, JournalPage>, val days: Map<LocalDate, List<DayPlan.Due>>, val next: List<DayPlan.Due>) {
    val plan = MonthPlan(month)
    fun kind(on: LocalDate) = plan.kind(on, today, on in pages, on in days)
    val moods: Map<JournalMood, Int> = pages.values.groupingBy { it.mood }.eachCount()
}

/**
 * Draws a month: the journal behind today, the days to remember from today on. Tapping a day grows a note out of it, so the note and
 * the ring around the day are pictures of their own.
 */
internal class MonthPainter(private val app: Context, private val name: String, private val avatar: String, private val companion: (String) -> String) {
    private val girl = JournalFigure.Girl.of(avatar)
    private val figure = girl?.let { JournalFigure(app, it) }
    val colours = girl?.colours ?: JournalColours.GREEN
    private val notes = girl?.layout == JournalFigure.Layout.NOTES
    private val face by lazy { runCatching { ResourcesCompat.getFont(app, R.font.rurea_hand) }.getOrNull() }
    private val locale = Locale(UiText.language)
    private val han = UiText.language != "en"

    private fun paint(w: Float, h: Float, seed: Int, draw: (JournalInk, Bitmap) -> Unit): Bitmap {
        val bitmap = Bitmap.createBitmap((w * SCALE).toInt(), (h * SCALE).toInt(), Bitmap.Config.ARGB_8888)
        draw(JournalInk(Canvas(bitmap).apply { scale(SCALE, SCALE) }, colours, face, seed), bitmap)
        return bitmap
    }

    /** [own]: a picture to keep or show around. It ends with today and says nothing about the days to come. */
    fun month(content: MonthContent, own: Boolean, out: OutputStream) {
        val bitmap = paint(JournalInk.WIDTH, JournalInk.HEIGHT, content.month.monthValue * 31 + content.month.year) { ink, sheet -> ink.sheet(notes, sheet); Month(ink, content, own).draw() }
        try { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 93, out)) } finally { bitmap.recycle() }
    }

    private inner class Month(val ink: JournalInk, val content: MonthContent, val own: Boolean) {
        val c = ink.colours
        val plan = content.plan
        val number = content.month.monthValue

        fun draw() {
            if (notes) stamped() else branches()
            for (i in 0..6) {
                // "星期一" gives 一 and "月曜日" gives 月; the narrow names of the system are all 星.
                val day = java.time.DayOfWeek.of(i + 1).getDisplayName(TextStyle.FULL, locale).let { if (UiText.language == "zh") it.takeLast(1) else it.take(1) }
                ink.say(day, MonthPlan.LEFT + (i + 0.5f) * MonthPlan.WIDE, 242f, 32f, if (i > 4) c.brand else c.soft, align = Paint.Align.CENTER)
            }
            if (!notes) for (row in 0 until plan.rows) twig(row)
            for (day in 1..content.month.lengthOfMonth()) day(content.month.atDay(day))
            if (content.pages.isNotEmpty()) legend()
            if (own || content.next.isEmpty()) caption() else strip()
            ink.say(uiText(if (content.pages.isEmpty()) "日期由程序算" else "AI 写的手账，数字和日期由程序算"), 56f, 1424f, 21f, c.soft, 0f)
        }

        private fun branches() = ink.run {
            branch(13f, 1090f, 56f, 1010f, 78f, 930f, 64f, 850f, 88f, 772f, 82f)
            branch(6.5f, 960f, 68f, 916f, 110f, 862f, 130f, 826f, 164f); branch(6f, 1034f, 72f, 1010f, 124f, 1016f, 166f)
            flower(930f, 68f, 34f, c.petal, 0.3f); flower(866f, 131f, 27f, c.petal2, 1.1f, 0.9f); flower(1014f, 140f, 25f, c.petal, 0.7f, 0.9f)
            bud(774f, 82f, 10f, c.petal); bud(826f, 166f, 10f, c.petal2); bud(1016f, 174f, 9f, c.petal); petal(722f, 190f, 13f, 0.5f, c.petal)
            val title = if (han) "$number 月" else content.month.month.getDisplayName(TextStyle.FULL_STANDALONE, locale)
            val (size, line) = brief(title, 124f, if (han) 420f else 350f, 60f)
            val wide = width(line, size)
            mark(56f, 160f, wide + 14f, 34f); say(line, 66f, 164f, size, bold = size * 0.026f)
            val x = 66f + wide + 40f
            say(content.month.year.toString(), x, 108f, 44f, c.soft)
            val (small, who) = brief(when (UiText.language) { "en" -> "with $name"; "ja" -> "$name と"; else -> "和 $name" }, 40f, 716f - x, 24f)
            say(who, x, 162f, small, c.soft)
        }

        private fun stamped() = ink.run {
            val title = content.month.month.getDisplayName(TextStyle.FULL_STANDALONE, locale) + if (han) "！" else "!"
            val (size, line) = brief(title, 128f, 640f, 80f)
            at(56f, 0f, -0.03f) { mark(2f, 176f, width(line, size) * if (han) 0.94f else 1f, 42f); say(line, 6f, 182f, size, bold = size * 0.034f) }
            at(948f, 122f, 0.12f) {
                disc(4f, 6f, 88f, c.mark); ring(0f, 0f, 90f, 6f, c.brand); ring(0f, 0f, 77f, 2.6f, c.brand)
                val written = content.pages.size
                say(content.month.year.toString(), 0f, if (written > 0) 2f else 18f, 52f, c.brand, 2f, Paint.Align.CENTER)
                if (written > 0) brief(uiText("$written 张"), 34f, 116f, 18f).let { (small, text) -> say(text, 0f, 44f, small, c.brand, align = Paint.Align.CENTER) }
            }
            star(700f, 92f, 17f, c.gold, 0.2f); star(806f, 190f, 14f, c.petal, 0.4f); flower(770f, 128f, 22f, c.petal, 0.4f)
        }

        /** The branch below a week, only as long as there are days on it. */
        private fun twig(row: Int) {
            val y = MonthPlan.TOP + row * plan.high + 181f * plan.size
            val from = if (row == 0 && plan.lead > 0) MonthPlan.LEFT + MonthPlan.WIDE * plan.lead - 14f else 26f
            val last = plan.spot(content.month.lengthOfMonth())
            val to = if (row == plan.rows - 1 && last.column < 6) last.x + MonthPlan.WIDE / 2 + 6f else 1052f
            val knots = (0..6).map { (from + (to - from) * it / 6) to (y + if (it % 2 == 1) 3f else -3f) }.let { if (row % 2 == 1) it.reversed() else it }
            ink.branch(7f, *knots.flatMap { listOf(it.first, it.second) }.toFloatArray())
        }

        private fun day(on: LocalDate) {
            val spot = plan.spot(on.dayOfMonth)
            val size = plan.size
            val d = on.dayOfMonth
            val (x, top) = spot.x to spot.top
            val today = on == content.today
            val kind = content.kind(on).let { if (own && it == MonthPlan.Kind.DAYS) MonthPlan.Kind.NOTHING else it }
            val page = content.pages[on].takeIf { kind == MonthPlan.Kind.PAGE }
            val text = d.toString()
            if (!notes) {
                val ground = top + 181f * size
                if (page != null) {
                    ink.blot(x + 4f, top + 100f * size, 66f * size, 74f * size, page.mood.colour, 0.85f)
                    if (figure != null) figure.small(ink, page.look, x + 4f, ground + 3f, 162f * size) else ink.face(page.mood, x + 4f, top + 100f * size, size)
                } else if (on < content.today && kind == MonthPlan.Kind.NOTHING) {
                    val side = if (d % 2 == 1) 1f else -1f
                    ink.line(ink.bend(x - 8f * side, ground, x + 4f * side, ground - 22f, x + 2f * side, ground - 44f), 4.4f, c.bark, 0.8f, 26f)
                    ink.bud(x + 2f * side, ground - 52f, 10f, if (d % 2 == 1) c.petal else c.petal2)
                } else if (today && kind == MonthPlan.Kind.NOTHING) ink.flower(x + 2f, ground - 34f, 19f, c.petal, 0.4f)
            } else if (page != null) {
                val turn = TURNS[d % 5]
                ink.at(x, top + 101f * size, turn) {
                    ink.tag(0f, 1f * size, 128f, 174f * size, 0f, page.mood.colour)
                    if (d % 3 == 0) ink.at(34f, -87f * size, 0.1f, 0.6f) { ink.tape(0f, 0f, 88f, 0f, if (d % 2 == 1) c.petal else c.petal2) }
                }
                requireNotNull(figure).small(ink, page.look, x + 6f, top + 184f * size, 154f * size)
                ink.at(x, top + 101f * size, turn) { ink.halo(text, -56f, -56f * size, 31f, page.mood.colour) }
            } else if (on < content.today) ink.star(x + 4f, top + 108f * size, 13f, JournalInk.WHITE, d.toFloat())
            else if (today && kind == MonthPlan.Kind.NOTHING) ink.spark(x + 4f, top + 112f * size, 24f)

            if (kind == MonthPlan.Kind.DAYS) tag(content.days.getValue(on), x, top)
            if (today) {
                val (left, high) = if (notes) x - 40f to top + 34f else x - 46f to top + 20f
                ink.ring(left, high, 26f, 4.4f, c.brand)
                if (page == null) ink.brief(uiText("今天"), 30f, 74f, 20f).let { (small, line) -> ink.say(line, if (notes) x - 2f else x - 13f, high + 10f, small, c.brand, 1f) }
            }
            if (page != null && notes) return
            val at = if (notes) (if (kind == MonthPlan.Kind.DAYS && !today) x - 66f to top + 40f else x - 54f to top + 44f) else x - 66f to top + 30f
            if (page != null || kind == MonthPlan.Kind.DAYS || today) ink.halo(text, at.first, at.second, 31f, c.base) else ink.say(text, at.first, at.second, 31f, c.soft, 0f)
        }

        /** A paper tag on the twig above, or stuck to the page. */
        private fun tag(due: List<DayPlan.Due>, x: Float, top: Float) = ink.at(x, top + 112f * plan.size, 0f, plan.size) {
            if (!notes) ink.line(ink.bend(0f, -122f, 3f, -90f, -1f, -60f), 2.8f, c.bark, 0.8f, 20f)
            if (due.size > 2) ink.tag(7f, -5f, 100f, 98f, 0.12f)
            if (due.size > 1) ink.tag(-6f, -3f, 100f, 98f, -0.09f)
            ink.tag(0f, 0f, 102f, 100f, if (notes) 0.03f else 0f)
            ink.glyph(due[0].day.icon, 0f, -12f, 0.92f)
            val (size, line) = ink.brief(label(due), 24f, 94f, 18f)
            ink.say(line, 0f, 38f, size, c.ink, 0.7f, Paint.Align.CENTER)
            if (notes) ink.at(0f, -50f, size = 0.56f) { ink.tape(0f, 0f, 86f, -0.06f, c.petal) }
            if (due.size > 1) ink.badge(due.size, 49f, -46f, 17f)
        }

        private fun legend() {
            val place = plan.legend
            val small = if (place.columns == 1) 0.84f else 1f
            JournalMood.entries.forEachIndexed { i, mood ->
                val x = place.x + i % place.columns * 190f
                val y = place.y + i / place.columns * place.step
                ink.blot(x, y - 12f * small, 18f * small, 16f * small, mood.colour)
                ink.line(ink.oval(x, y - 12f * small, 19f * small, 17f * small, 0.3f, 6.2f), 2.4f, amp = 0.6f)
                val (size, word) = ink.brief(uiText(mood.word), 32f * small, 100f, 20f)
                ink.say(word, x + 30f * small, y, size)
                ink.say((content.moods[mood] ?: 0).toString(), x + 30f * small + ink.width(word, size) + 9f, y + 1f, 37f * small, c.brand, 1.3f)
            }
        }

        /** The three days that come next, whichever month they are in. */
        private fun strip() = ink.run {
            val (size, title) = brief(uiText("接下来"), 40f, 126f, 24f)
            say(title, 56f, 1336f, size, c.brand, 1.2f)
            content.next.groupBy { it.on }.entries.take(STRIP).forEachIndexed { i, (on, due) ->
                val x = stripLeft(i)
                box(x, 1284f, 268f, 88f)
                glyph(due[0].day.icon, x + 46f, 1327f, 0.86f)
                brief(label(due), 32f, 170f, 24f).let { (used, line) -> say(line, x + 86f, 1322f, used, bold = 0.8f) }
                brief(left(on, content.today), 27f, 170f, 20f).let { (used, line) -> say(line, x + 86f, 1358f, used, c.soft) }
            }
        }

        private fun caption() {
            if (content.pages.isEmpty()) {
                if (own || content.month < java.time.YearMonth.from(content.today)) return
                return ink.brief(uiText("想记住哪一天，跟我说一句就行"), 38f, 960f, 26f).let { (size, text) -> ink.say(text, 66f, 1340f, size, c.soft) }
            }
            val pages = uiText("这个月写了 ${content.pages.size} 页")
            val most = content.moods.maxByOrNull { it.value }?.takeIf { it.key == JournalMood.GOOD && content.moods.values.count { other -> other == it.value } == 1 }
            val line = if (most == null) pages else uiText("这个月写了 ${content.pages.size} 页，开心的日子最多")
            val (size, text) = ink.brief(line, 44f, 960f, 28f)
            if (notes) ink.at(60f, 1352f, -0.012f) { ink.mark(-4f, -4f, ink.width(text, size) + 10f, 28f); ink.say(text, 0f, 0f, size, bold = 1.4f) } else ink.say(text, 66f, 1346f, size)
        }
    }

    /** A day opened. [ring] stays where it is, [note] grows out of it. Both say where they lie on the page. */
    class Piece(val picture: Bitmap, val x: Float, val y: Float, val w: Float, val h: Float)
    /** A place on the note that can be tapped: [what] is the id of a day, or empty for the whole page. */
    class Touch(val what: String, val label: String, val x: Float, val y: Float, val w: Float, val h: Float)
    class Open(val ring: Piece, val note: Piece, val x: Float, val y: Float, val touches: List<Touch>, val words: String)

    fun open(content: MonthContent, on: LocalDate): Open? = when (content.kind(on)) {
        MonthPlan.Kind.PAGE -> Written(content, on, content.pages.getValue(on)).draw()
        MonthPlan.Kind.DAYS -> Kept(content, on, content.days.getValue(on)).draw()
        MonthPlan.Kind.NOTHING -> null
    }

    private abstract inner class Note(content: MonthContent, val on: LocalDate) {
        val c = colours
        val today = content.today
        private val spot = content.plan.spot(on.dayOfMonth)
        val x = spot.x
        val y = spot.top + 100f * content.plan.size
        /** At the edge of the page the side of the note runs straight into the ring. */
        private val edge = spot.column == 0 || spot.column == 6
        private val r = if (edge) 98f else 106f
        abstract val wide: Float
        abstract val high: Float
        abstract val wash: Int
        val words = mutableListOf<String>()
        val touches = mutableListOf<Touch>()

        abstract fun ring(ink: JournalInk)
        abstract fun write(ink: JournalInk, left: Float, right: Float, top: Float, bottom: Float)

        fun draw(): Open {
            val above = y - r - 24f - high >= 16f
            val left = when { spot.column == 0 -> x - r; spot.column == 6 -> x + r - wide; else -> (x - wide / 2).coerceIn(40f, 1040f - wide).coerceIn(x + 160f - wide, x - 160f) }
            val top = if (above) y - r - 24f - high else y + r + 24f
            val shape = outline(x - left, left + wide - x, spot.column == 0, above)
            val xs = shape.filterIndexed { i, _ -> i % 2 == 0 }; val ys = shape.filterIndexed { i, _ -> i % 2 == 1 }
            val seed = on.toEpochDay().toInt() * 7 + 3
            fun piece(x0: Float, y0: Float, x1: Float, y1: Float, draw: (JournalInk) -> Unit): Piece =
                Piece(paint(x1 - x0, y1 - y0, seed) { ink, _ -> ink.canvas.translate(-x0, -y0); draw(ink) }, x0, y0, x1 - x0, y1 - y0)
            val note = piece(x + xs.min() - 12f, y + ys.min() - 12f, x + xs.max() + 22f, y + ys.max() + 24f) { ink ->
                fun on(dx: Float, dy: Float) = FloatArray(shape.size) { shape[it] + if (it % 2 == 0) x + dx else y + dy }
                ink.area(on(9f, 11f), c.shade, 1.5f); ink.area(on(0f, 0f), JournalInk.WHITE, 0.8f); ink.line(on(0f, 0f), 5f, amp = 1.1f, lift = 20f)
                write(ink, left + 44f, left + wide - 44f, top, top + high)
            }
            val ring = piece(x - r, y - r, x + r, y + r) { ink -> ink.blot(x, y, r - 13f, r - 13f, wash); ring(ink) }
            return Open(ring, note, x, y, touches, words.joinToString("，"))
        }

        /**
         * The edge of the note around the ring in the middle, drawn for a note above it, with the ring at its right end when that is
         * where the page ends. For the other sides it is turned over.
         */
        private fun outline(leftwards: Float, rightwards: Float, first: Boolean, above: Boolean): FloatArray {
            val (l, w) = if (first) rightwards to leftwards else leftwards to rightwards
            val turn = PI.toFloat(); val s = 0.78f; val k = 30f
            val low = -(r + 24f); val top = low - high
            fun bow(ax: Float, ay: Float, bx: Float, by: Float, cx: Float, cy: Float, dx: Float, dy: Float) = FloatArray(34) { i ->
                val t = i / 2 / 16f; val u = 1 - t
                val (p, q, m, n) = if (i % 2 == 0) listOf(ax, bx, cx, dx) else listOf(ay, by, cy, dy)
                u * u * u * p + 3 * u * u * t * q + 3 * u * t * t * m + t * t * t * n
            }
            fun arc(x: Float, y: Float, r: Float, from: Float, to: Float) = InkPen.arc(x, y, r, r, from, to, 4f)
            val neck = r * sin(s); val rise = -r * cos(s); val tx = cos(s) * 40f; val ty = sin(s) * 40f
            val points = floatArrayOf(-l + k + 20f, top, w - k, top) + arc(w - k, top + k, k, -turn / 2, 0f) +
                (if (edge) floatArrayOf(w, top + k, r, 0f) + arc(0f, 0f, r, 0f, turn * 1.5f - s)
                else arc(w - k, low - k, k, 0f, turn / 2) + floatArrayOf(118f, low) + bow(118f, low, 64f, low, neck - tx, rise - ty, neck, rise) + arc(0f, 0f, r, -turn / 2 + s, turn * 1.5f - s)) +
                bow(-neck, rise, -neck + tx, rise - ty, -64f, low, -118f, low) + arc(-l + k, low - k, k, turn / 2, turn) + arc(-l + k, top + k, k, turn, turn * 1.5f) + floatArrayOf(-l + k + 24f, top - 3f)
            return InkPen.dense(FloatArray(points.size) { points[it] * if (it % 2 == 0) (if (first) -1f else 1f) else (if (above) 1f else -1f) }, 4f)
        }

        fun head(ink: JournalInk, left: Float, y: Float): Float {
            val date = if (notes) "${on.monthValue}/${on.dayOfMonth}" else "${on.monthValue}.${on.dayOfMonth}"
            val week = on.dayOfWeek.getDisplayName(TextStyle.FULL, locale)
            ink.say(date, left, y, 46f, c.brand, 1.6f)
            ink.say(week, left + ink.width(date, 46f) + 18f, y - 1f, 34f, c.soft)
            words += listOf(date, week)
            return y
        }

        fun tell(ink: JournalInk, text: String, x: Float, y: Float, size: Float, room: Float, least: Float, colour: Int = c.ink, bold: Float = size * 0.018f, align: Paint.Align = Paint.Align.LEFT): Float {
            words += text
            val (used, line) = ink.brief(text, size, room, least)
            ink.say(line, x, y, used, colour, bold, align)
            return ink.width(line, used)
        }
    }

    /** A day of the journal: the short of it, and the way to the whole page. */
    private inner class Written(content: MonthContent, on: LocalDate, val page: JournalPage) : Note(content, on) {
        private val rows = page.rows.filterIndexed { i, _ -> i.toString() !in page.hidden }
        private val step = if (rows.size < 3) 92f else 60f
        override val wide = 800f
        override val high = 236f + rows.size * step
        override val wash = page.mood.colour

        override fun ring(ink: JournalInk) = if (figure != null) figure.small(ink, page.look, x + 2f, y + 92f, 192f) else ink.face(page.mood, x, y, 1.5f)

        override fun write(ink: JournalInk, left: Float, right: Float, top: Float, bottom: Float) {
            var line = head(ink, left, top + 60f)
            val mood = uiText(page.mood.word)
            val half = ink.width(mood, 32f) / 2
            ink.blot(right - half, line - 11f, half + 22f, 24f, page.mood.colour); ink.say(mood, right - half, line, 32f, align = Paint.Align.CENTER); words += mood
            line += 74f
            if ("title" !in page.hidden) {
                val (size, title) = ink.brief(page.title, 56f, right - left, 34f)
                ink.mark(left - 6f, line - 6f, ink.width(title, size) + 12f, 24f); tell(ink, page.title, left, line, 56f, right - left, 34f, bold = 1.8f)
            }
            line += 60f
            for (row in rows) {
                val part = tell(ink, uiText(row.part), left, line, 31f, 130f, 22f, c.brand) + 18f
                if (rows.size < 3) {
                    tell(ink, row.title, left + part, line + 1f, 38f, right - left - part, 28f, bold = 1f)
                    if (row.note.isNotEmpty()) tell(ink, row.note, left + part, line + 44f, 32f, right - left - part, 26f, c.soft)
                } else {
                    val title = tell(ink, row.title, left + part, line + 1f, 38f, right - left - part, 28f, bold = 1f)
                    val room = right - left - part - title - 20f
                    if (row.note.isNotEmpty() && ink.width(row.note, 24f) <= room) tell(ink, row.note, left + part + title + 20f, line, 29f, room, 24f, c.soft)
                }
                line += step
            }
            val foot = bottom - 34f
            val label = uiText("看整页")
            ink.more(label, right - 4f, foot)
            val room = ink.width(label, 33f) + 60f
            var at = left
            for ((count, amount) in page.counts) {
                val word = uiText(count.label)
                val next = at + ink.width(amount.toString(), 46f) + 7f + ink.width(word, 28f)
                if (next > right - room) break
                ink.say(amount.toString(), at, foot, 46f, c.brand, 1.6f); ink.say(word, next - ink.width(word, 28f), foot - 2f, 28f); words += "$amount $word"
                at = next + 26f
            }
            touches += Touch("", label, left - 44f, top, right - left + 88f, high)
        }
    }

    /** What is to remember on a day, with everything the program knows about it. */
    private inner class Kept(content: MonthContent, on: LocalDate, val due: List<DayPlan.Due>) : Note(content, on) {
        private val shown = due.take(5)
        private val totals = DayMoney.total(due.mapNotNull { it.day.money })
        private val single = due.singleOrNull()?.day
        override val wide = if (single != null) 740f else 800f
        override val high = if (single != null) 372f else 176f + shown.size * 72f + if (due.any { it.day.money != null }) 72f else 0f
        override val wash = if (due.any { it.day.kind == com.dshpocket.agent.core.DayKind.PARTY }) 0xFFFBDDE6.toInt() else 0xFFFCEBC4.toInt()

        override fun ring(ink: JournalInk) {
            if (due.size == 1) return ink.glyph(due[0].day.icon, x, y + 2f, 1.9f)
            if (due.size > 2) ink.tag(x + 8f, y - 4f, 84f, 92f, 0.14f)
            ink.tag(x - 7f, y - 1f, 84f, 92f, -0.1f); ink.tag(x, y + 2f, 86f, 94f, 0f)
            ink.glyph(due[0].day.icon, x + 1f, y + 2f, 1.15f); ink.badge(due.size, x + 48f, y - 46f, 17f)
        }

        override fun write(ink: JournalInk, left: Float, right: Float, top: Float, bottom: Float) {
            var line = head(ink, left, top + 60f)
            tell(ink, left(on, today), right, line, 34f, 300f, 24f, c.brand, 1f, Paint.Align.RIGHT)
            if (single != null) {
                line += 84f
                val (size, name) = ink.brief(single.name, 60f, right - left, 36f)
                ink.mark(left - 6f, line - 6f, ink.width(name, size) + 12f, 24f); tell(ink, single.name, left, line, 60f, right - left, 36f, bold = 2f)
                line += 58f; tell(ink, DayWording.about(single, on), left, line, 34f, right - left, 24f, c.soft)
                for ((label, text) in listOf("提醒" to DayWording.telling(single), "谁来说" to companion(single.teller))) {
                    line += if (label == "提醒") 62f else 54f
                    val wide = tell(ink, uiText(label), left, line, 32f, 160f, 22f, c.brand) + 20f
                    tell(ink, text, left + wide, line + 1f, 34f, right - left - wide - if (label == "提醒") 0f else 170f, 24f, bold = 0.7f)
                }
                ink.more(uiText("改一改"), right, line)
                touches += Touch(single.id, uiText("改一改"), left - 44f, top, right - left + 88f, high)
                return
            }
            line += 76f
            for (item in shown) {
                ink.glyph(item.day.icon, left + 28f, line - 12f, 0.86f)
                val money = listOfNotNull(item.day.at?.let(KeptDay::clock), item.day.money?.let { DayWording.money(it) }).joinToString(" · ").ifEmpty { null }
                val room = right - left - 76f - (money?.let { ink.width(it, 38f) + 24f } ?: 40f)
                tell(ink, item.day.name, left + 76f, line, 40f, room, 28f, bold = 1f)
                if (money != null) tell(ink, money, right, line, 38f, 260f, 26f, bold = 0.7f, align = Paint.Align.RIGHT)
                touches += Touch(item.day.id, item.day.name, left - 20f, line - 50f, right - left + 40f, 70f)
                line += 72f
            }
            if (totals.isNotEmpty()) {
                ink.line(ink.way(left, line - 44f, right, line - 46f), 2.6f, c.soft, 0.8f, alpha = 0.6f)
                line += 10f
                tell(ink, uiText("一共"), left, line, 34f, 160f, 24f, c.soft)
                tell(ink, totals.joinToString(" + ") { DayWording.money(it) }, right, line, 48f, right - left - 160f, 28f, c.brand, 1.8f, Paint.Align.RIGHT)
                line += 62f
            }
            val rest = if (due.size > shown.size) uiText("还有 ${due.size - shown.size} 件") + " · " else ""
            tell(ink, rest + uiText("点一项可以改"), left, bottom - 30f, 28f, right - left, 20f, c.soft)
        }
    }

    companion object {
        const val SCALE = 1.5f
        /** Raise it when the drawing changes. */
        const val DRAWN = 1
        /** How many days "接下来" shows, and where each begins. */
        const val STRIP = 3
        fun stripLeft(i: Int) = 196f + i * 284f
        private val TURNS = floatArrayOf(-0.035f, 0.02f, 0.035f, -0.02f, 0.028f)

        fun label(due: List<DayPlan.Due>): String = due.singleOrNull()?.day?.name
            ?: uiText(if (due.all { it.day.kind == com.dshpocket.agent.core.DayKind.PAY }) "${due.size} 笔扣款" else "${due.size} 件事")

        fun left(on: LocalDate, today: LocalDate): String = ChronoUnit.DAYS.between(today, on).let { uiText(when (it) { 0L -> "就是今天"; 1L -> "明天"; else -> "还有 $it 天" }) }
    }
}
