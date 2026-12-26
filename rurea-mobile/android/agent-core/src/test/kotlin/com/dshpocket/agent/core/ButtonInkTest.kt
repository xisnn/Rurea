package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ButtonInkTest {
    private val width = 200
    private val height = 120
    private val white = 0xFFFFFFFF.toInt()
    private val orange = 0xFFFF5000.toInt()

    /** A white page with a button at 20..180 x 30..90 and a hollow letter at 80..110 x 45..75. */
    private fun page(surface: (Int, Int) -> Int) = IntArray(width * height) { i ->
        val x = i % width; val y = i / width
        val letter = x in 80..110 && y in 45..75 && !(x in 88..102 && y in 53..67)
        if (x !in 20..180 || y !in 30..90) white else if (letter) white else surface(x, y)
    }

    private fun dark(image: IntArray, x: Int, y: Int) = image[y * width + x] and 0xFF < 100

    private fun assertLetterOnly(image: IntArray?) {
        assertNotNull(image)
        assertEquals("letter", true, dark(image!!, 83, 60))
        assertEquals("inside the letter", false, dark(image, 95, 60))
        assertEquals("button", false, dark(image, 40, 60))
        assertEquals("page around the button", false, dark(image, 5, 5))
    }

    @Test
    fun whiteWordsOnAColouredButtonBecomeDarkOnWhite() {
        val page = page { _, _ -> orange }
        assertLetterOnly(ButtonInk.isolate(page, width, height, 40, 60))
        assertLetterOnly(ButtonInk.isolate(page, width, height, 83, 60))
        assertLetterOnly(ButtonInk.isolate(page, width, height, 95, 60))
    }

    @Test
    fun aGradientIsStillOneButton() {
        assertLetterOnly(ButtonInk.isolate(page { x, _ -> 0xFFFF3000.toInt() + ((x - 20) / 4 shl 8) }, width, height, 40, 60))
    }

    @Test
    fun nothingPrintedOrNoPointGivesNothing() {
        assertNull(ButtonInk.isolate(IntArray(width * height) { white }, width, height, 50, 50))
        assertNull(ButtonInk.isolate(page { _, _ -> orange }, width, height, 200, 60))
    }
}
