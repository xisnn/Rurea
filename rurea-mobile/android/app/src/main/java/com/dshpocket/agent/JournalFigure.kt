package com.dshpocket.agent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import com.dshpocket.agent.core.JournalExtra
import com.dshpocket.agent.core.JournalEyes
import com.dshpocket.agent.core.JournalLook
import com.dshpocket.agent.core.JournalMouth
import com.dshpocket.agent.core.JournalPose

/**
 * Puts a companion together from a pose, eyes and a mouth. The poses that take any face have the head in the same place:
 * eyes and mouths are pieces with a soft edge that lie where they are in the first pose, and three of Rurea's poses hold the
 * head a little differently, so the pieces turn along. The livelier poses were drawn whole, with their own face.
 */
internal class JournalFigure(private val context: Context, private val girl: Girl) {
    /** Two eyes, and the three places around the head where small signs go. Everything in pixels of the pose. */
    enum class Girl(val file: String, val colours: JournalColours, val layout: Layout, val eyesX: Float, val eyesY: Float, val mouthX: Float, val mouthY: Float,
        val left: Pair<Float, Float>, val right: Pair<Float, Float>, val far: Pair<Float, Float>, val near: Pair<Float, Float>, val side: Pair<Float, Float>) {
        RUREA("rurea", JournalColours.PURPLE, Layout.COLUMN, 295f, 343f, 372f, 485f, 361f to 478f, 497f to 454f, 738f to 212f, 778f to 330f, 132f to 232f),
        HOTARU("hotaru", JournalColours.PINK, Layout.NOTES, 273f, 277f, 364f, 412f, 349f to 393f, 486f to 378f, 150f to 170f, 112f to 292f, 738f to 246f);

        fun turn(pose: JournalPose): Turn? = if (this == HOTARU) null else when (pose) {
            JournalPose.HAMMER -> Turn(-0.0609f, 1f, -4.6f, 3.7f)
            JournalPose.CARDS -> Turn(-0.1089f, 1f, -8.9f, 3.6f)
            JournalPose.HIDE -> Turn(-0.0969f, 1.024f, -4.7f, 8.9f)
            else -> null
        }

        /** Where a tear starts, below the eyes, or out from under what covers them. */
        fun cheeks(pose: JournalPose): List<Pair<Float, Float>> = when {
            pose == JournalPose.HIDE -> listOf(left.first + 24f to left.second + 84f, right.first - 24f to right.second + 84f)
            pose == JournalPose.HUG && this == HOTARU -> listOf(left.first - 26f to left.second + 42f, right.first + 20f to right.second + 46f)
            else -> listOf(left.first to left.second + 44f, right.first to right.second + 44f)
        }

        /** The raised fist is where the smaller sign would be. */
        fun near(pose: JournalPose) = if (this == HOTARU && pose == JournalPose.JUMP) 64f to 232f else near

        /** Rurea gets tangled up, Hotaru stamps her foot: that is no sweat but steam. */
        fun sign(look: JournalLook) = if (this == HOTARU && look.pose == JournalPose.FUSS && look.extra == JournalExtra.SWEAT) JournalExtra.ANGER else look.extra

        /** What the pose leaves on the paper around it. */
        fun traces(ink: JournalInk, pose: JournalPose) = when (pose) {
            JournalPose.SQUAT -> if (this == RUREA) ink.loops(206f, 962f) else ink.loops(116f, 1066f)
            JournalPose.JUMP -> if (this == RUREA) {
                ink.swish(96f, 838f, 118f, 930f, 196f, 1004f, 300f, 1038f); ink.swish(60f, 900f, 84f, 970f, 140f, 1030f, 204f, 1062f)
                ink.swish(742f, 806f, 736f, 880f, 690f, 944f, 612f, 988f)
            } else {
                ink.ground(440f, 1112f, 210f)
                ink.swish(330f, 1016f, 326f, 1064f); ink.swish(430f, 1020f, 430f, 1080f); ink.swish(534f, 1014f, 540f, 1062f)
            }
            JournalPose.FUSS -> if (this == HOTARU) {
                ink.swish(404f, 1066f, 356f, 1086f); ink.swish(426f, 1100f, 392f, 1126f); ink.swish(562f, 1064f, 612f, 1082f); ink.swish(544f, 1100f, 580f, 1124f)
                ink.swish(218f, 906f, 196f, 954f, 220f, 996f)
            } else Unit
            else -> Unit
        }

        companion object { fun of(avatar: String) = entries.find { it.file == avatar } }
    }
    /** How a page is laid out: one quiet column, or notes stuck all over squared paper. */
    enum class Layout { COLUMN, NOTES }
    class Turn(val angle: Float, val size: Float, val x: Float, val y: Float)

    private fun load(name: String): Bitmap = context.assets.open("rurea-journal/${girl.file}_$name.webp").use { requireNotNull(BitmapFactory.decodeStream(it)) { name } }

    /** The whole pose with its face, and what of it is not empty. */
    private fun draw(look: JournalLook): Bitmap {
        val figure = load(look.pose.name.lowercase()).let { pose -> pose.copy(Bitmap.Config.ARGB_8888, true).also { pose.recycle() } }
        val canvas = Canvas(figure)
        girl.turn(look.pose)?.let { turn ->
            canvas.concat(Matrix().apply {
                setTranslate(-MIDDLE, -MIDDLE); postScale(turn.size, turn.size); postRotate(turn.angle * JournalInk.DEGREES); postTranslate(MIDDLE + turn.x, MIDDLE + turn.y)
            })
        }
        // Only on the figure itself: hair and hands keep their outline.
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP) }
        fun lay(name: String, x: Float, y: Float) = load(name).let { canvas.drawBitmap(it, x, y, paint); it.recycle() }
        if (look.pose.face != null) return figure
        if (look.pose != JournalPose.HIDE && look.eyes != OWN_EYES[look.pose]) lay("eyes_" + look.eyes.name.lowercase(), girl.eyesX, girl.eyesY)
        if (look.mouth != OWN_MOUTH[look.pose]) lay("mouth_" + look.mouth.name.lowercase(), girl.mouthX, girl.mouthY)
        return figure
    }

    /** Draws the figure around ([x], [y]), with the small signs it chose. Standing it is [height] high; who sits or squats is smaller and stays on the ground. */
    fun put(ink: JournalInk, look: JournalLook, x: Float, y: Float, height: Float) {
        val whole = draw(look)
        val (left, top, right, bottom) = bounds(whole)
        val figure = Bitmap.createBitmap(whole, left, top, right - left + 1, bottom - top + 1)
        val unit = height / maxOf(figure.height, STANDING)
        val high = figure.height * unit
        val low = if (look.pose == JournalPose.JUMP) 0f else (height - high) / 2
        fun Pair<Float, Float>.onPage() = x + (first - left - figure.width / 2f) * unit to y + low + (second - top - figure.height / 2f) * unit
        (0f to 0f).onPage().let { (startX, startY) -> ink.at(startX, startY, size = unit) { girl.traces(ink, look.pose) } }
        ink.sticker(figure, x, y + low, high)
        signs(ink, girl.sign(look), height / 420f, girl.far.onPage(), girl.near(look.pose).onPage(), girl.side.onPage(), girl.cheeks(look.pose).map { it.onPage() })
        if (figure !== whole) whole.recycle()
        figure.recycle()
    }

    /** Only the figure, small, with its feet at ([x], [ground]). [tall] is how high it is when it stands. */
    fun small(ink: JournalInk, look: JournalLook, x: Float, ground: Float, tall: Float, rim: Float = 3.4f) {
        val whole = draw(look)
        val (left, top, right, bottom) = bounds(whole)
        val high = (bottom - top + 1) * tall / maxOf(bottom - top + 1, STANDING)
        // Made small first: the paper rim is drawn from many copies.
        val figure = Bitmap.createBitmap(whole, left, top, right - left + 1, bottom - top + 1)
        val pixels = (high * 3f).toInt().coerceAtMost(figure.height)
        val copy = Bitmap.createScaledBitmap(figure, figure.width * pixels / figure.height, pixels, true)
        ink.sticker(copy, x, ground - high / 2, high, rim = rim)
        listOf(copy, figure, whole).distinct().forEach { it.recycle() }
    }

    private fun signs(ink: JournalInk, extra: JournalExtra, size: Float, far: Pair<Float, Float>, near: Pair<Float, Float>, side: Pair<Float, Float>, cheeks: List<Pair<Float, Float>>) {
        val c = ink.colours
        fun sign(text: String) = ink.at(far.first, far.second, 0.16f, size) { ink.say(text, -ink.width(text, 74f) / 2, 26f, 74f, c.brand, 3f) }
        when (extra) {
            JournalExtra.NONE -> Unit
            JournalExtra.FLOWER -> {
                ink.flower(far.first, far.second, 21f * size, c.petal, 0.3f); ink.flower(side.first, side.second, 15f * size, c.petal2, 0.8f)
                ink.petal(near.first, near.second, 9f * size, 0.5f, c.petal)
            }
            JournalExtra.STAR -> {
                ink.star(far.first, far.second, 18f * size, c.gold, 0.2f); ink.star(near.first, near.second, 11f * size, c.gold, -0.2f)
                ink.spark(side.first, side.second, 17f * size)
            }
            JournalExtra.SWEAT -> { ink.drop(far.first, far.second, 0.95f * size, 0.45f); ink.drop(near.first, near.second, 0.65f * size, 0.6f) }
            JournalExtra.TEARS -> { ink.drop(cheeks[0].first - 4f, cheeks[0].second, 0.5f * size, 0.12f); ink.drop(cheeks[1].first + 6f, cheeks[1].second, 0.5f * size, -0.12f) }
            JournalExtra.QUESTION -> sign("?")
            JournalExtra.SURPRISE -> { sign("!"); ink.spark(side.first, side.second, 17f * size) }
            JournalExtra.ANGER -> ink.cross(far.first, far.second, size)
            JournalExtra.SLEEP -> {
                ink.say("z", far.first - 14f * size, far.second + 18f * size, 60f * size, c.brand, 2.4f)
                ink.say("z", (far.first + near.first) / 2 + 4f, (far.second + near.second) / 2 + 12f * size, 46f * size, c.brand, 1.8f)
                ink.say("z", near.first - 10f * size, near.second + 4f * size, 32f * size, c.brand, 1.4f)
            }
        }
    }

    private fun bounds(bitmap: Bitmap): IntArray {
        val row = IntArray(bitmap.width)
        val box = intArrayOf(bitmap.width, bitmap.height, 0, 0)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            val first = row.indexOfFirst { it ushr 24 > SEEN }
            if (first < 0) continue
            box[0] = minOf(box[0], first); box[2] = maxOf(box[2], row.indexOfLast { it ushr 24 > SEEN })
            box[1] = minOf(box[1], y); box[3] = y
        }
        check(box[2] > box[0] && box[3] > box[1])
        return box
    }

    private companion object {
        /** The point the heads turn around. */
        const val MIDDLE = 430f
        const val SEEN = 40
        /** How high a standing figure is, in pixels of the pose. */
        const val STANDING = 980
        /** These poses were drawn with this face already. */
        val OWN_EYES = mapOf(JournalPose.OPEN to JournalEyes.OPEN, JournalPose.WRITE to JournalEyes.OPEN, JournalPose.HAMMER to JournalEyes.FOCUSED)
        val OWN_MOUTH = mapOf(JournalPose.OPEN to JournalMouth.LAUGH, JournalPose.HAMMER to JournalMouth.SMILE, JournalPose.HIDE to JournalMouth.WAVY)
    }
}
