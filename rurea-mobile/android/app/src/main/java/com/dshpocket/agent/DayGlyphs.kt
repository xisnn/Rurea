package com.dshpocket.agent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import com.dshpocket.agent.core.DayIcon
import com.dshpocket.agent.core.JournalMood
import java.io.File
import kotlin.math.cos
import kotlin.math.sin

private const val PI = 3.1416f
private const val SKY = 0xFFCFE6F4.toInt()
private const val WALL = 0xFFFBE3B5.toInt()
private const val ROSE = 0xFFF7CBD0.toInt()
private const val CREAM = 0xFFFBD9E2.toInt()
private const val HEART = 0xFFF59AAE.toInt()
private const val FUR = 0xFFE9BE93.toInt()

/** The small drawing for a day to remember, about 60 × 60 around its middle. */
internal fun JournalInk.glyph(icon: DayIcon, x: Float, y: Float, size: Float = 1f, turn: Float = 0f) = at(x, y, turn, size) {
    val c = colours
    fun form(points: FloatArray, colour: Int, width: Float = 4f) { area(points, colour, 0.5f); line(points + points.copyOf(2), width, amp = 0.5f) }
    fun stick(width: Float, vararg points: Float, colour: Int = c.ink) = line(way(*points), width, colour, 0.3f, 5f, blunt = true)
    when (icon) {
        DayIcon.CLOUD -> form(oval(-14f, 4f, 14f, 13f, 1.6f, 4.4f) + oval(2f, -8f, 17f, 16f, 3.5f, 5.7f) + oval(18f, 5f, 12f, 12f, 4.7f, 7.8f) + way(18f, 17f, -14f, 17f), SKY)
        DayIcon.HOUSE -> {
            way(-20f, -2f, -20f, 24f, 20f, 24f, 20f, -2f).let { area(it, WALL, 0.5f); line(it, 4f, amp = 0.5f, lift = 8f) }
            stick(6f, -29f, 0f, 0f, -26f, 29f, 0f, colour = c.brand)
            area(slab(-6f, 6f, 12f, 18f, 2f), c.ink, 0.3f, alpha = 0.8f)
        }
        DayIcon.MUSIC -> {
            stick(4.6f, -10f, 14f, -10f, -20f, 18f, -26f, 18f, 8f); stick(4.6f, -10f, -12f, 18f, -18f)
            area(oval(-17f, 16f, 9f, 7.5f), c.brand, 0.4f); area(oval(11f, 10f, 9f, 7.5f), c.brand, 0.4f)
        }
        DayIcon.VIDEO -> { form(slab(-28f, -20f, 56f, 40f, 9f), ROSE); fill(floatArrayOf(-7f, -10f, 12f, 0f, -7f, 10f), c.ink, 1f) }
        DayIcon.PEN -> at(0f, 0f, 0.7f) {
            form(way(-8f, -28f, 8f, -28f, 8f, 12f, 0f, 28f, -8f, 12f, -8f, -28f), c.gold, 3.8f); stick(3f, -8f, 12f, 8f, 12f); stick(3f, -8f, -18f, 8f, -18f)
        }
        DayIcon.CAKE -> {
            val cake = slab(-26f, -2f, 52f, 27f, 7f)
            area(cake, CREAM, 0.5f)
            val icing = way(-26f, 8f, -26f, -1f, 26f, -1f, 26f, 8f) + oval(17f, 8f, 9f, 7f, 0f, PI) + oval(0f, 8f, 8f, 7f, 0f, PI) + oval(-17f, 8f, 9f, 7f, 0f, PI)
            area(icing, JournalInk.WHITE, 0.3f); line(icing, 3f, amp = 0.3f, lift = 8f); line(cake + cake.copyOf(2), 4f)
            stick(5f, 0f, -3f, 0f, -17f, colour = c.brand); fill(floatArrayOf(0f, -31f, 6f, -22f, 0f, -17f, -6f, -22f), c.gold, 1f)
        }
        DayIcon.HEART -> form(bend(0f, 24f, -22f, 4f, -25f, -12f, -13f, -22f, 0f, -11f, 13f, -22f, 25f, -12f, 22f, 4f, 0f, 24f), HEART)
        DayIcon.PAW -> {
            form(oval(0f, 10f, 15f, 12f), FUR, 3.8f)
            for ((toe, high) in listOf(-19f to -5f, -7f to -17f, 8f to -17f, 20f to -5f)) form(oval(toe, high, 6f, 7.4f), FUR, 3f)
        }
        DayIcon.BULB -> {
            for (i in 0..4) { val a = PI + i * PI / 4; stick(3.6f, cos(a) * 24f, -8f + sin(a) * 24f, cos(a) * 31f, -8f + sin(a) * 31f, colour = c.gold) }
            form(oval(0f, -8f, 16f, 16f, 2.2f, 7.2f) + way(7f, 14f, -7f, 14f), c.gold); form(slab(-8f, 13f, 16f, 11f, 3f), JournalInk.WHITE, 3.4f)
        }
        DayIcon.PHONE -> { form(slab(-15f, -28f, 30f, 56f, 7f), c.petal2); area(slab(-10f, -20f, 20f, 35f, 2f), JournalInk.WHITE, 0.3f); stick(3f, -4f, 21f, 4f, 21f) }
        DayIcon.PLANE -> { form(way(-28f, 0f, 28f, -22f, 9f, 24f, -3f, 8f, -28f, 0f), SKY); stick(3.4f, 28f, -22f, -3f, 8f); stick(3.4f, -3f, 8f, -4f, 23f, 4f, 16f) }
        DayIcon.PILL -> at(0f, 0f, -0.6f) {
            val capsule = slab(-28f, -12f, 56f, 24f, 12f)
            area(capsule, JournalInk.WHITE, 0.4f); area(way(0f, -12f, -16f, -12f) + oval(-16f, 0f, 12f, 12f, PI / 2, PI * 1.5f).reversedPairs() + way(-16f, 12f, 0f, 12f), HEART, 0.4f)
            line(capsule + capsule.copyOf(2), 4f); stick(3.4f, 0f, -12f, 0f, 12f)
        }
        DayIcon.BOOK -> { form(slab(-21f, -26f, 42f, 52f, 5f), c.petal2); stick(3.4f, -12f, -25f, -12f, 25f); stick(3.4f, -3f, -12f, 13f, -12f); stick(3.4f, -3f, -3f, 9f, -3f) }
        DayIcon.COIN -> { form(oval(0f, 0f, 24f), c.gold, 4.4f); form(slab(-8f, -8f, 16f, 16f, 2f), JournalInk.WHITE, 3.4f) }
        DayIcon.STAR -> star(0f, 1f, 27f, c.gold, 0.1f)
    }
}

private fun FloatArray.reversedPairs() = FloatArray(size) { this[size - 2 - it / 2 * 2 + it % 2] }

/** The colour a day has on the calendar. */
internal val JournalMood.colour: Int
    get() = when (this) {
        JournalMood.GOOD -> 0xFFF8DF9C; JournalMood.PLAIN -> 0xFFD5E8D2; JournalMood.TIRED -> 0xFFD6CDEE; JournalMood.SAD -> 0xFFBFDDF1; JournalMood.STUCK -> 0xFFF5C6C2
    }.toInt()

/** Companions with a picture of their own have no poses. A small face says how the day was. */
internal fun JournalInk.face(mood: JournalMood, x: Float, y: Float, size: Float) = at(x, y, size = size) {
    fun eye(at: Float) = when (mood) {
        JournalMood.GOOD -> line(oval(at, 0f, 8f, 8f, PI, PI * 2), 5f, amp = 0.3f, lift = 6f)
        JournalMood.TIRED -> line(oval(at, -4f, 8f, 7f, 0f, PI), 5f, amp = 0.3f, lift = 6f)
        JournalMood.STUCK -> line(way(at - 7f, if (at < 0) -7f else 3f, at + 7f, if (at < 0) 3f else -7f), 5f, amp = 0.3f, lift = 6f)
        else -> area(oval(at, -2f, 4.6f, 6f), colours.ink, 0.3f)
    }
    eye(-20f); eye(20f)
    when (mood) {
        JournalMood.GOOD -> line(oval(0f, 12f, 13f, 12f, 0.1f, PI - 0.1f), 5f, amp = 0.3f)
        JournalMood.PLAIN -> line(oval(0f, 12f, 11f, 6f, 0.2f, PI - 0.2f), 5f, amp = 0.3f)
        JournalMood.TIRED -> line(oval(0f, 20f, 6f, 7f), 4.4f, amp = 0.3f)
        JournalMood.SAD -> { line(oval(0f, 26f, 11f, 9f, PI + 0.2f, PI * 2 - 0.2f), 5f, amp = 0.3f); drop(30f, 16f, 0.42f, 0f) }
        JournalMood.STUCK -> line(bend(-14f, 20f, -7f, 14f, 0f, 20f, 7f, 14f, 14f, 20f), 5f, amp = 0.3f)
    }
    for (side in listOf(-34f, 34f)) area(oval(side, 13f, 8f, 5f), HEART, 0.4f, alpha = 0.6f)
}

/** The drawing as a small picture for the cards in the chat. */
internal fun glyphPicture(app: Context, icon: DayIcon, colours: JournalColours): String {
    val target = File(File(app.cacheDir, "day-glyphs"), "${icon.name.lowercase()}-${"%06x".format(colours.brand and 0xFFFFFF)}-1.png")
    if (!target.isFile) {
        val bitmap = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap).apply { translate(96f, 96f); scale(2.7f, 2.7f) }
        JournalInk(canvas, colours, null, icon.ordinal * 17 + 5).glyph(icon, 0f, 0f)
        check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
        val stage = File.createTempFile("glyph", ".tmp", target.parentFile)
        try { stage.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }; check(stage.renameTo(target) || target.isFile) } finally { stage.delete(); bitmap.recycle() }
    }
    return android.net.Uri.fromFile(target).toString()
}
