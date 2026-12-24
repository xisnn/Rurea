package com.dshpocket.agent.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class InkScenesTest {
    private val look = InkBoxLook(radius = 17f)
    private fun xs(line: FloatArray) = line.filterIndexed { i, _ -> i % 2 == 0 }
    private fun ys(line: FloatArray) = line.filterIndexed { i, _ -> i % 2 == 1 }
    private fun List<InkShape>.tones() = map { it.tone }
    private fun InkShape.thickest(from: Int, to: Int): Float {
        val count = outline.size / 2
        return (from until to).maxOf { i ->
            val back = count - CAP - i
            hypot(outline[i * 2] - outline[back * 2], outline[i * 2 + 1] - outline[back * 2 + 1])
        }
    }

    @Test fun `the same seed draws the same line and another seed does not`() {
        val line = InkPen.dense(floatArrayOf(0f, 0f, 120f, 0f))
        assertArrayEquals(InkPen(4).stroke(line, 2f), InkPen(4).stroke(line, 2f), 0f)
        assertFalse(InkPen(4).stroke(line, 2f).contentEquals(InkPen(5).stroke(line, 2f)))
    }

    @Test fun `a hand stays close to the line it follows`() {
        for (seed in 1..60) {
            val line = InkPen.dense(floatArrayOf(0f, 0f, 300f, 0f))
            val shaken = InkPen(seed).shake(line, 0.5f)
            assertTrue("seed $seed", ys(shaken).all { abs(it) <= 0.5f * 1.61f })
        }
    }

    @Test fun `a line that grows keeps the part it had`() {
        val short = InkPen(9).shake(InkPen.dense(floatArrayOf(0f, 0f, 160f, 0f)), 0.5f)
        val long = InkPen(9).shake(InkPen.dense(floatArrayOf(0f, 0f, 320f, 0f)), 0.5f)
        for (i in 0 until short.size - 2) assertEquals("point $i", short[i], long[i], 0.001f)
    }

    @Test fun `a stroke is thin at both ends and full in the middle`() {
        for (seed in 1..40) {
            val shape = InkShape(InkTone.INK, InkPen(seed).stroke(InkPen.dense(floatArrayOf(0f, 0f, 100f, 0f)), 2f))
            val points = (shape.outline.size / 2 - (CAP - 1) * 2) / 2
            val middle = shape.thickest(points / 3, points * 2 / 3)
            assertTrue("seed $seed: $middle", middle in 1.3f..2.6f)
            assertTrue("seed $seed", shape.thickest(0, 1) < middle * 0.55f)
            assertTrue("seed $seed", shape.thickest(points - 1, points) < middle * 0.55f)
        }
    }

    @Test fun `a branch is as thick at its root as further up`() {
        val line = InkPen.dense(floatArrayOf(0f, 100f, 0f, 0f))
        val shape = InkShape(InkTone.BARK, InkPen(3).stroke(line, 5f, rooted = true, lift = 40f))
        assertTrue(shape.thickest(0, 1) > 3.8f)
    }

    @Test fun `a smooth line passes through its knots`() {
        val knots = floatArrayOf(0f, 0f, 20f, 14f, 44f, 3f, 60f, 30f)
        val line = InkPen.curve(knots)
        for (k in knots.indices step 2) {
            val nearest = (line.indices step 2).minOf { hypot(line[it] - knots[k], line[it + 1] - knots[k + 1]) }
            assertEquals(0f, nearest, 0.01f)
        }
    }

    @Test fun `a box stays inside the room its page leaves around it`() {
        for (seed in 1..80) for ((w, h) in listOf(320f to 90f, 48f to 42f, 100f to 30f, 260f to 380f)) {
            for (shape in InkScenes.box(seed, PAD, PAD, w, h, look.copy(stroke = 1.8f, over = 23f, shadeX = 3.7f, shadeY = 4f))) {
                assertTrue("seed $seed $w×$h ${shape.tone}", xs(shape.outline).all { it >= 0f && it <= w + PAD * 2 })
                assertTrue("seed $seed $w×$h ${shape.tone}", ys(shape.outline).all { it >= 0f && it <= h + PAD * 2 })
            }
        }
    }

    @Test fun `the outline of a box covers all four sides`() {
        val line = InkScenes.box(2, 0f, 0f, 200f, 80f, look).last().outline
        assertTrue(xs(line).min() < 1.5f && xs(line).max() > 198.5f)
        assertTrue(ys(line).min() < 1.5f && ys(line).max() > 78.5f)
    }

    @Test fun `the shade lies under the box and the line on top`() {
        assertEquals(listOf(InkTone.SHADE, InkTone.FILL, InkTone.INK), InkScenes.box(1, 0f, 0f, 200f, 80f, look).tones())
        assertEquals(listOf(InkTone.FILL, InkTone.INK), InkScenes.box(1, 0f, 0f, 200f, 80f, look.copy(lifted = false)).tones())
        assertEquals(listOf(InkTone.SHADE, InkTone.FILL), InkScenes.box(1, 0f, 0f, 200f, 80f, look.copy(stroke = 0f)).tones())
        assertEquals(listOf(InkTone.SHADE, InkTone.FILL, InkTone.INK), InkScenes.round(1, 25f, 20f, look).tones())
    }

    @Test fun `only a bubble that is wide enough gets a point`() {
        assertEquals(5, InkScenes.box(1, 0f, 0f, 60f, 42f, look.copy(lifted = false, tail = true)).size)
        assertEquals(2, InkScenes.box(1, 0f, 0f, 40f, 42f, look.copy(lifted = false, tail = true)).size)
    }

    @Test fun `a box without room draws nothing and a small one survives any radius`() {
        assertTrue(InkScenes.box(1, 0f, 0f, 0f, 40f, look).isEmpty())
        assertTrue(InkScenes.box(1, 0f, 0f, 12f, 12f, look.copy(radius = 99f)).all { shape -> shape.outline.all { it.isFinite() } })
    }

    @Test fun `an icon keeps its lines and areas apart and stays in its square`() {
        val lines = listOf(floatArrayOf(0f, 4.6f, 7f, 19.4f, 7f), floatArrayOf(1f, 10f, 10f, 14f, 10f, 14f, 14f, 10f, 14f), floatArrayOf(0f, 3f))
        for (seed in 1..40) {
            val shapes = InkScenes.icon(seed, lines, 20f, 1.6f)
            assertEquals(2, shapes.size)
            assertTrue(shapes.all { shape -> shape.outline.all { it in 0f..20f } })
        }
    }

    @Test fun `a single line stays in its room lying or standing`() {
        for (seed in 1..60) for ((w, h) in listOf(300f to 4f, 4f to 40f, 60f to 5f)) {
            val line = InkScenes.line(seed, w, h, 1f).single().outline
            assertTrue("seed $seed $w×$h", xs(line).all { it in -0.5f..w + 0.5f } && ys(line).all { it in -0.5f..h + 0.5f })
            assertTrue("seed $seed $w×$h", if (w > h) xs(line).max() > w - 2f else ys(line).max() > h - 2f)
        }
        assertTrue(InkScenes.line(1, 0f, 0f, 1f).isEmpty())
    }

    @Test fun `the side panel leaves no gap on the screen and its line follows the cut`() {
        for (seed in 1..40) {
            val (paper, line) = InkScenes.panel(seed, 304f, 800f, 22f, 1.6f)
            assertTrue("seed $seed", xs(paper.outline).min() <= -4f && ys(paper.outline).min() <= -4f && ys(paper.outline).max() >= 804f)
            assertTrue("seed $seed", xs(line.outline).all { it <= 304f + PAD })
            // The edge of the paper always lies under the line.
            val edge = paper.outline.drop(2).dropLast(2)
            for (i in edge.indices step 60) assertTrue("seed $seed", (line.outline.indices step 2).minOf { hypot(line.outline[it] - edge[i], line.outline[it + 1] - edge[i + 1]) } < 1.3f)
        }
        assertTrue(InkScenes.panel(1, 30f, 30f, 22f, 1.6f).isEmpty())
    }

    @Test fun `loose petals stay on their piece of paper`() {
        for (seed in 1..40) {
            val shapes = InkScenes.petals(seed)
            assertEquals(6, shapes.size)
            assertTrue("seed $seed", shapes.all { shape -> xs(shape.outline).all { it in 0f..InkScenes.PETALS_WIDTH } && ys(shape.outline).all { it in 0f..InkScenes.PETALS_HEIGHT } })
        }
    }

    @Test fun `the twig stays on its sheet and grows from the bottom`() {
        for (seed in 1..40) {
            val shapes = InkScenes.twig(seed)
            assertTrue(shapes.all { shape -> xs(shape.outline).all { it in 0f..InkScenes.TWIG_WIDTH } })
            // The end of the branch itself lies behind the box it grows from.
            assertTrue(shapes.all { shape -> ys(shape.outline).all { it in 0f..InkScenes.TWIG_HEIGHT + 6f } })
            assertTrue(ys(shapes.first().outline).max() > InkScenes.TWIG_HEIGHT - InkScenes.TWIG_ROOT)
        }
    }

    @Test fun `hills fill the width they are given and fade out`() {
        val hills = InkScenes.hills(3, 360f, 65f)
        assertEquals(2, hills.size)
        assertTrue(hills.all { it.fades && xs(it.outline).max() <= 360f && ys(it.outline).min() >= 0f })
    }

    @Test fun `a mark under a title reaches from one end to the other`() {
        val mark = InkScenes.mark(5, 120f, 12f).single().outline
        assertTrue(xs(mark).min() >= 0f && xs(mark).max() <= 120f)
        assertTrue(xs(mark).max() - xs(mark).min() > 112f)
        assertTrue(ys(mark).min() >= -0.5f && ys(mark).max() <= 12.5f)
    }

    @Test fun `the grain is faint and even`() {
        val grain = InkScenes.grain(11, 200, 100)
        assertEquals(20_000, grain.size)
        assertTrue(grain.all { it in 0..7 })
        val top = grain.take(10_000).average()
        assertEquals(top, grain.drop(10_000).average(), 0.15)
        assertTrue(grain.distinct().size > 3)
    }

    private companion object {
        const val CAP = 5
        const val PAD = 8f
    }
}
