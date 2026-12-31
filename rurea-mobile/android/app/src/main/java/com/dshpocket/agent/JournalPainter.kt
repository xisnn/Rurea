package com.dshpocket.agent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import androidx.core.content.res.ResourcesCompat
import com.dshpocket.R
import com.dshpocket.agent.core.JournalCount
import com.dshpocket.agent.core.JournalPage
import com.dshpocket.agent.core.JournalPose
import com.dshpocket.agent.core.JournalRow
import com.dshpocket.agent.core.UiText
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** What became private after the page was written is not drawn any more. */
internal fun JournalPage.shown(safe: (String) -> Boolean) = copy(hidden = hidden + lines.filterNot { (_, text) -> safe(text) }.map { it.first })

/**
 * Draws a finished page as a picture of 1620 × 2160. Rurea writes in one quiet column, Hotaru sticks notes all over the paper;
 * a companion with a picture of its own uses the column and gets that picture in a ring.
 */
internal class JournalPainter(private val app: Context, private val name: String, private val avatar: String, private val safe: (String) -> Boolean) {
    private val girl = JournalFigure.Girl.of(avatar)

    /** Names this state of the page: another line crossed out or another name gives another picture. */
    fun key(page: JournalPage): String {
        val own = Uri.parse(avatar).path?.takeIf { avatar.startsWith("file:") }?.let { File(it).lastModified() }
        val state = listOf(DRAWN, shown(page).toJson(), name, avatar, own, UiText.language).joinToString("\n")
        return MessageDigest.getInstance("SHA-256").digest(state.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    }

    private fun shown(page: JournalPage) = page.shown(safe)

    fun write(page: JournalPage, out: OutputStream) {
        val bitmap = Bitmap.createBitmap((JournalInk.WIDTH * SCALE).toInt(), (JournalInk.HEIGHT * SCALE).toInt(), Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap).apply { scale(SCALE, SCALE) }
            val notes = girl?.layout == JournalFigure.Layout.NOTES
            val ink = JournalInk(canvas, girl?.colours ?: JournalColours.GREEN, runCatching { ResourcesCompat.getFont(app, R.font.rurea_hand) }.getOrNull(), page.day.toEpochDay().toInt() * 31 + 7)
            ink.sheet(squared = notes, bitmap)
            shown(page).let { if (notes) Notes(ink, it).draw() else Column(ink, it).draw() }
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 94, out))
        } finally { bitmap.recycle() }
    }

    private abstract inner class Sheet(val ink: JournalInk, val page: JournalPage) {
        val c = ink.colours
        val rows = page.rows.filterIndexed { i, _ -> i.toString() !in page.hidden }
        val title = page.title.takeUnless { "title" in page.hidden }
        val end = page.end.takeUnless { "end" in page.hidden }
        /** Four numbers at most: the last ones are the least telling. */
        val counts = page.counts.entries.sortedBy { ORDER.indexOf(it.key) }.take(4)
        val weekday: String = page.day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale(UiText.language))
        val clock: String = Instant.ofEpochMilli(page.until).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))

        /** Nobody but the girls takes a pose. */
        val pose = page.look.pose.takeIf { girl != null }

        fun figure(x: Float, y: Float, height: Float) {
            if (girl != null) return JournalFigure(app, girl).put(ink, page.look, x, y, height)
            val picture = Uri.parse(avatar).path?.takeIf { avatar.startsWith("file:") }?.let { BitmapFactory.decodeFile(it) }
            ink.portrait(picture, LETTERS[avatar] ?: LETTERS.getValue("leaf"), x + height * 0.02f, y, height * 0.375f)
            picture?.recycle()
        }

        fun count(count: Map.Entry<JournalCount, Int>, x: Float, y: Float, size: Float, colour: Int = c.brand): Float {
            val number = count.value.toString()
            ink.say(number, x, y, size, colour, size * 0.032f)
            val label = x + ink.width(number, size) + size * 0.13f
            ink.say(uiText(count.key.label), label, y - size * 0.04f, size * 0.47f)
            return label + ink.width(uiText(count.key.label), size * 0.47f)
        }

        fun sign(x: Float, y: Float, size: Float, room: Float) = ink.fit("—— $name", size, room, 1).let { (used, line) -> ink.say(line[0], x, y, used, c.soft, align = Paint.Align.RIGHT) }

        fun foot() = ink.say(uiText("AI 写的手账，数字由程序数"), 56f, 1430f, 21f, c.soft, 0f)
    }

    /** One column along a plum branch. */
    private inner class Column(ink: JournalInk, page: JournalPage) : Sheet(ink, page) {
        fun draw() = ink.run {
            branch(13f, 1090f, 60f, 1010f, 84f, 930f, 70f, 850f, 96f, 772f, 90f)
            branch(6.5f, 960f, 74f, 916f, 118f, 862f, 140f, 826f, 176f); branch(6f, 1034f, 78f, 1010f, 132f, 1016f, 176f)
            flower(930f, 74f, 34f, c.petal, 0.3f); flower(866f, 140f, 27f, c.petal2, 1.1f, 0.9f); flower(1014f, 150f, 25f, c.petal, 0.7f, 0.9f)
            bud(774f, 90f, 10f, c.petal); bud(826f, 178f, 10f, c.petal2); bud(1016f, 184f, 9f, c.petal); petal(742f, 214f, 13f, 0.5f, c.petal); petal(958f, 246f, 12f, -0.5f, c.petal2)
            val date = "${page.day.monthValue}.${page.day.dayOfMonth}"
            val wide = width(date, 132f)
            mark(58f, 168f, wide + 24f, 34f); say(date, 66f, 172f, 132f, bold = 3.4f)
            say(weekday, 66f + wide + 34f, 122f, 46f, c.soft); say(clock, 66f + wide + 34f, 174f, 38f, c.soft)
            val roomy = rows.size <= 2
            title?.let { if (roomy) lines(it, 66f, 292f, 84f, 900f, 1) else lines(it, 66f, 272f, 64f, 900f, 1) }

            val first = if (roomy) 408f else 348f
            val step = if (rows.size == 4) 174f else 212f
            if (rows.isNotEmpty()) branch(6f, *List(rows.size * 2 + 1) { i -> listOf(if (i % 2 == 0) 102f else 96f, first - 36f + i * (step * rows.size - 40f) / (rows.size * 2)) }.flatten().toFloatArray())
            rows.forEachIndexed { i, row -> row(i, row, first + i * step) }

            petal(712f, 1022f, 13f, 0.8f, c.petal); petal(1040f, 1046f, 11f, -0.4f, c.petal2)
            val base = if (rows.isEmpty()) 1070f else 1086f
            when {
                rows.isEmpty() -> figure(560f, 690f, 700f)
                roomy && pose == JournalPose.SQUAT -> figure(846f, 1080f, 620f)
                roomy && pose == JournalPose.JUMP -> figure(820f, 1080f, 620f)
                roomy && pose == JournalPose.SEARCH -> figure(826f, 1086f, 590f) // with piles of books
                rows.size == 1 -> figure(782f, 1050f, 680f)
                roomy -> figure(800f, 1086f, 610f)
                pose == JournalPose.SQUAT || pose == JournalPose.JUMP -> figure(886f, 1180f, 446f)
                else -> figure(868f, 1196f, 446f)
            }
            if (roomy && rows.isNotEmpty()) counts.forEachIndexed { i, count -> count(count, 70f, base - (counts.size - 1 - i) * 88f, 76f) }
            else counts.forEachIndexed { i, count -> count(count, if (i % 2 == 0) 70f else 370f, base + (if (counts.size > 2) i / 2 * 84f else 84f), 76f) }
            end?.let {
                val room = if (rows.isEmpty()) 968f else if (roomy) 520f else 636f
                box(56f, 1212f, room, 190f); lines(it, 92f, 1280f, 40f, room - 72f, 2, gap = 1.46f)
                sign(56f + room - 30f, 1384f, 31f, room - 120f)
            }
            foot()
        }

        private fun row(i: Int, row: JournalRow, y: Float) = ink.run {
            flower(102f, y - 10f, 19f, if (i % 2 == 1) c.petal2 else c.petal, 0.4f * i)
            say(uiText(row.part), 146f, y + 4f, 36f, c.brand)
            val x = 146f + width(uiText(row.part), 36f) + 18f
            val stamp = if (row.failed) width(uiText("没办成"), 28f) + 40f else 0f
            val (size, line) = fit(row.title, 48f, 880f - x - stamp, 1)
            say(line[0], x, y + 6f, size, bold = size * 0.027f)
            if (row.failed) stamp(uiText("没办成"), x + width(line[0], size) + 12f, y - 8f)
            if (row.note.isNotEmpty()) lines(row.note, 146f, y + 60f, 39f, 730f, 2, c.soft, 1.28f)
            doodle(row.kind, 956f, y + 38f, 0.92f, if (i % 2 == 0) 0.05f else -0.05f)
        }
    }

    /** Notes stuck on squared paper. */
    private inner class Notes(ink: JournalInk, page: JournalPage) : Sheet(ink, page) {
        /** Middle, size, turn, colours, and how far the figure reaches over the inner side of the note. */
        private inner class Slot(val x: Float, val y: Float, val w: Float, val h: Float, val turn: Float, val paper: Int, val tape: Int, val left: Float = 0f, val right: Float = 0f)

        fun draw() = ink.run {
            title?.let {
                val (size, line) = fit(it, 124f, 740f, 1)
                at(56f, 0f, -0.035f) { mark(6f, 182f, minOf(width(line[0], size), 740f), 42f); say(line[0], 8f, 190f, size, bold = size * 0.035f) }
            }
            at(936f, 134f, 0.12f) {
                disc(4f, 6f, 98f, c.mark); ring(0f, 0f, 100f, 6f, c.brand); ring(0f, 0f, 86f, 2.6f, c.brand)
                say("${page.day.monthValue}/${page.day.dayOfMonth}", 0f, 6f, 62f, c.brand, 2f, Paint.Align.CENTER)
                val (size, line) = fit(weekday, 36f, 140f, 1); say(line[0], 0f, 52f, size, c.brand, align = Paint.Align.CENTER)
            }
            star(792f, 236f, 17f, c.gold, 0.2f); star(480f, 262f, 13f, c.petal, 0.4f)
            val cream = 0xFFFFF6D8.toInt(); val blush = 0xFFFFE9EF.toInt(); val white = JournalInk.WHITE
            val slots = when (rows.size) {
                0 -> emptyList()
                1 -> listOf(Slot(310f, 430f, 520f, 310f, -0.04f, cream, c.petal))
                2 -> listOf(Slot(272f, 454f, 470f, 324f, -0.045f, cream, c.petal), Slot(806f, 474f, 470f, 324f, 0.035f, white, c.petal2))
                3 -> listOf(Slot(272f, 446f, 470f, 316f, -0.045f, cream, c.petal), Slot(806f, 466f, 470f, 316f, 0.035f, white, c.petal2), Slot(262f, 890f, 450f, 316f, 0.03f, blush, c.gold))
                else -> listOf(Slot(218f, 442f, 392f, 326f, -0.045f, cream, c.petal, right = 58f), Slot(862f, 456f, 392f, 326f, 0.04f, white, c.petal2, left = 58f),
                    Slot(218f, 900f, 392f, 326f, 0.035f, white, c.gold, right = 66f), Slot(862f, 914f, 392f, 326f, -0.04f, blush, c.petal, left = 66f))
            }
            rows.zip(slots).forEach { (row, slot) -> note(row, slot) }
            // Circles, dust and the ground below a jump would lie under the chips.
            if (pose == JournalPose.SQUAT || pose == JournalPose.JUMP || pose == JournalPose.FUSS) when (rows.size) {
                0 -> figure(540f, 680f, 720f)
                1 -> figure(750f, 790f, 560f)
                2 -> figure(540f, 850f, 440f)
                3 -> figure(790f, 850f, 440f)
                else -> figure(540f, 742f, 440f)
            } else when (rows.size) {
                0 -> figure(540f, 700f, 780f)
                1 -> figure(740f, 848f, 580f)
                2 -> figure(540f, 882f, 480f)
                3 -> figure(772f, 868f, 500f)
                else -> figure(540f, 742f, 440f)
            }
            if (rows.size > 1) spark(318f, 664f, 24f)

            chips()
            end?.let {
                at(60f, 1310f, -0.018f) {
                    val (size, lines) = fit(it, 58f, 670f, 2)
                    lines.forEachIndexed { i, line -> val y = i * size * 1.3f; mark(-4f, y - 6f, width(line, size), size * 0.5f); say(line, 0f, y, size, bold = size * 0.03f) }
                }
            }
            sign(1030f, 1408f, 34f, 520f)
            flower(790f, 1290f, 24f, c.petal, 0.4f); flower(856f, 1326f, 19f, c.petal2, 1f); flower(932f, 1288f, 28f, c.petal, 0.8f); flower(1010f, 1328f, 17f, c.petal2, 0.2f)
            petal(760f, 1356f, 12f, 0.7f, c.petal); petal(1046f, 1262f, 11f, -0.4f, c.petal)
            foot()
        }

        private fun note(row: JournalRow, slot: Slot) = ink.at(slot.x, slot.y, slot.turn) {
            ink.run {
                val (w, h) = slot.w to slot.h
                box(-w / 2, -h / 2, w, h, slot.paper)
                val x = -w / 2 + 28f + slot.left
                val room = w - 56f - slot.left - slot.right
                doodle(row.kind, x + 34f, -h / 2 + 62f, 0.6f, -0.06f)
                val part = uiText(row.part)
                val failed = uiText("没办成")
                // In English both do not fit next to each other.
                val under = row.failed && 88f + width(part, 32f) + width(failed, 28f) + 34f > room
                say(part, x + 82f, -h / 2 + if (under) 58f else 76f, if (under) 28f else 32f, c.brand)
                if (row.failed) if (under) stamp(failed, x + 80f, -h / 2 + 90f) else stamp(failed, x + 88f + width(part, 32f), -h / 2 + 64f)
                val top = -h / 2 + if (under) 162f else 148f
                val (size, title) = fit(row.title, 44f, room, 2)
                title.forEachIndexed { i, line -> say(line, x, top + i * size * 1.2f, size, bold = size * 0.027f) }
                if (row.note.isNotEmpty()) lines(row.note, x, top + title.size * size * 1.2f + 4f, 35f, room, if (title.size == 1) 3 else 2, c.soft, 1.28f)
                tape(0f, -h / 2, 120f, -0.05f, slot.tape)
            }
        }

        /** The numbers on small paper chips, spread over the width. */
        private fun chips() = ink.run {
            val size = 58f
            val widths = counts.map { width(it.value.toString(), size) + width(uiText(it.key.label), size * 0.47f) + 52f }
            val shrink = minOf(1f, 984f / (widths.sum() + 18f * (counts.size - 1)))
            val gap = if (counts.size < 2) 0f else minOf(40f, (984f - widths.sum() * shrink) / (counts.size - 1))
            var x = 48f + (984f - widths.sum() * shrink - gap * (counts.size - 1)) / 2
            counts.forEachIndexed { i, count ->
                at(x + widths[i] * shrink / 2, 1172f, if (i % 2 == 0) -0.03f else 0.03f, shrink) {
                    box(-widths[i] / 2, -42f, widths[i], 84f, if (i % 2 == 1) 0xFFFFF6D8.toInt() else JournalInk.WHITE)
                    count(count, -widths[i] / 2 + 22f, 20f, size)
                }
                x += widths[i] * shrink + gap
            }
        }
    }

    private companion object {
        const val SCALE = 1.5f
        /** Raise it when the drawing changes, so that pages drawn before are drawn again. */
        const val DRAWN = 3
        val ORDER = listOf(JournalCount.CHATS, JournalCount.DONE, JournalCount.MINI_APPS, JournalCount.HELD, JournalCount.FILES)
        val LETTERS = mapOf("leaf" to "🌿", "moon" to "🌙", "sun" to "☀️", "flower" to "🌼")
    }
}
