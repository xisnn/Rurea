package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CapsuleDragMotionTest {

    @Test
    fun grabOffsetEasesFromGrabPointToFingerAndHonorsReducedMotion() {
        assertEquals(40f, CapsuleDragMotion.grabOffset(40f, 0L, animationsEnabled = true), 0.001f)
        assertEquals(0f, CapsuleDragMotion.grabOffset(40f, CapsuleDragMotion.GRAB_BLEND_MS, animationsEnabled = true), 0.001f)
        var previous = 40f
        for (ms in 10L..CapsuleDragMotion.GRAB_BLEND_MS step 10L) {
            val offset = CapsuleDragMotion.grabOffset(40f, ms, animationsEnabled = true)
            assertTrue("offset must shrink monotonically", offset <= previous)
            assertTrue(offset >= 0f)
            previous = offset
        }
        assertEquals(-40f, CapsuleDragMotion.grabOffset(-40f, 0L, animationsEnabled = true), 0.001f)
        assertEquals(0f, CapsuleDragMotion.grabOffset(40f, 0L, animationsEnabled = false), 0.001f)
        assertEquals(0f, CapsuleDragMotion.grabOffset(Float.NaN, 20L, animationsEnabled = true), 0.001f)
    }

    @Test
    fun tiltRelaxIsFrameRateIndependent() {
        assertEquals(0.8f, CapsuleDragMotion.tiltRelaxFactor(1f / 60f), 0.01f)
        val twoFastFrames = CapsuleDragMotion.tiltRelaxFactor(1f / 120f) * CapsuleDragMotion.tiltRelaxFactor(1f / 120f)
        assertEquals(CapsuleDragMotion.tiltRelaxFactor(1f / 60f), twoFastFrames, 0.0001f)
        assertEquals(1f, CapsuleDragMotion.tiltRelaxFactor(Float.NaN), 0.0001f)
    }

    @Test
    fun releaseSpeedIsClampedAndSanitized() {
        assertEquals(0f, CapsuleDragMotion.clampReleaseSpeed(Float.NaN, 3f), 0.001f)
        assertEquals(CapsuleDragMotion.MAX_RELEASE_SPEED_DP_SEC * 3f, CapsuleDragMotion.clampReleaseSpeed(1e9f, 3f), 0.001f)
        assertEquals(-CapsuleDragMotion.MAX_RELEASE_SPEED_DP_SEC * 3f, CapsuleDragMotion.clampReleaseSpeed(-1e9f, 3f), 0.001f)
        assertEquals(500f, CapsuleDragMotion.clampReleaseSpeed(500f, 3f), 0.001f)
    }

    private fun runGlide(start: CapsuleDragMotion.Glide, targetX: Float, targetY: Float, wallSign: Int, dt: Float): List<CapsuleDragMotion.Glide> {
        val frames = mutableListOf(start)
        var state = start
        repeat(1000) {
            if (state.landed) return frames
            state = CapsuleDragMotion.stepGlide(state, targetX, targetY, wallSign, dt)
            frames += state
        }
        return frames
    }

    @Test
    fun glideToLeftWallNeverPassesTheWallAndLandsExactlyOnTarget() {
        val frames = runGlide(CapsuleDragMotion.Glide(x = 600f, y = 900f), targetX = 0f, targetY = 880f, wallSign = -1, dt = 1f / 120f)
        val last = frames.last()
        assertTrue(last.landed)
        assertEquals(0f, last.x, 0.001f)
        assertEquals(880f, last.y, 0.001f)
        assertTrue(last.elapsedMs <= CapsuleDragMotion.GLIDE_MAX_MS + 50f)
        frames.forEach { assertTrue("x=${it.x} passed the left wall", it.x >= 0f) }
    }

    @Test
    fun glideToRightWallNeverPassesTheWall() {
        val frames = runGlide(CapsuleDragMotion.Glide(x = 200f, y = 400f, vx = 3000f), targetX = 900f, targetY = 400f, wallSign = 1, dt = 1f / 60f)
        assertTrue(frames.last().landed)
        frames.forEach { assertTrue("x=${it.x} passed the right wall", it.x <= 900f) }
    }

    @Test
    fun flingTowardTheWallArrivesSoonerThanAGlideFromRest() {
        val fromRest = runGlide(CapsuleDragMotion.Glide(x = 500f, y = 300f), 0f, 300f, -1, 1f / 120f).last()
        val flung = runGlide(CapsuleDragMotion.Glide(x = 500f, y = 300f, vx = -4000f), 0f, 300f, -1, 1f / 120f).last()
        assertTrue(flung.landed && fromRest.landed)
        assertTrue("fling ${flung.elapsedMs}ms should beat rest ${fromRest.elapsedMs}ms", flung.elapsedMs < fromRest.elapsedMs)
    }

    @Test
    fun flingAwayFromTheWallIsPulledBackAndStillLands() {
        val frames = runGlide(CapsuleDragMotion.Glide(x = 300f, y = 300f, vx = 1500f), 0f, 300f, -1, 1f / 120f)
        assertTrue(frames.any { it.x > 300f })
        assertTrue(frames.last().landed)
        assertEquals(0f, frames.last().x, 0.001f)
    }

    @Test
    fun verticalGlideSettlesWithoutVisibleOvershoot() {
        val frames = runGlide(CapsuleDragMotion.Glide(x = 0f, y = 200f), 0f, 500f, -1, 1f / 120f)
        assertTrue(frames.last().landed)
        frames.forEach { assertTrue("y=${it.y} overshot", it.y <= 500f + CapsuleDragMotion.LAND_DISTANCE_PX) }
    }

    @Test
    fun glideAlwaysLandsByTheTimeLimitEvenWithLargeFrameGaps() {
        val last = runGlide(CapsuleDragMotion.Glide(x = 0f, y = 0f, vy = 4000f), 0f, 2000f, -1, 0.2f).last()
        assertTrue(last.landed)
        assertTrue(abs(last.y - 2000f) < 0.001f)
        val landed = CapsuleDragMotion.Glide(1f, 2f, landed = true)
        assertEquals(landed, CapsuleDragMotion.stepGlide(landed, 0f, 0f, -1, 1f / 60f))
    }
}
