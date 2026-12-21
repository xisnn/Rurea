package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CapsuleDragPhysicsTest {

    @Test
    fun targetTiltClampsWithinSafePendulumRangeAndHonorsReducedMotion() {
        assertEquals(0f, CapsuleDragPhysics.targetTiltDeg(0f, animationsEnabled = true), 0.001f)
        assertTrue(CapsuleDragPhysics.targetTiltDeg(400f, animationsEnabled = true) > 0f)
        assertTrue(CapsuleDragPhysics.targetTiltDeg(-400f, animationsEnabled = true) < 0f)
        assertEquals(
            CapsuleDragPhysics.MAX_TILT_DEG,
            CapsuleDragPhysics.targetTiltDeg(5000f, animationsEnabled = true),
            0.001f,
        )
        assertEquals(
            -CapsuleDragPhysics.MAX_TILT_DEG,
            CapsuleDragPhysics.targetTiltDeg(-5000f, animationsEnabled = true),
            0.001f,
        )
        assertEquals(0f, CapsuleDragPhysics.targetTiltDeg(1200f, animationsEnabled = false), 0.001f)
        assertEquals(0f, CapsuleDragPhysics.targetTiltDeg(Float.NaN, animationsEnabled = true), 0.001f)
    }

    @Test
    fun pendulumSpringSwingsSmoothlyAndSettlesToZeroWithoutExceedingBounds() {
        var state = CapsuleDragPhysics.PendulumState()
        // Drive rightwards for 10 frames
        repeat(10) {
            state = CapsuleDragPhysics.stepPendulum(state, CapsuleDragPhysics.MAX_TILT_DEG, 1f / 60f, animationsEnabled = true)
            assertTrue(abs(state.angleDeg) <= CapsuleDragPhysics.MAX_TILT_DEG + 0.001f)
        }
        assertTrue("expected noticeable clockwise tilt when dragging right", state.angleDeg > 4f)

        // Release target back to 0 and verify it settles smoothly
        repeat(90) {
            state = CapsuleDragPhysics.stepPendulum(state, 0f, 1f / 60f, animationsEnabled = true)
            assertTrue(abs(state.angleDeg) <= CapsuleDragPhysics.MAX_TILT_DEG + 0.001f)
        }
        assertTrue("expected pendulum to settle near 0 deg, got $state", state.isSettled(0f))

        val reduced = CapsuleDragPhysics.stepPendulum(
            CapsuleDragPhysics.PendulumState(10f, 50f),
            targetDeg = 12f,
            dtSec = 1f / 60f,
            animationsEnabled = false,
        )
        assertEquals(0f, reduced.angleDeg, 0.001f)
        assertEquals(0f, reduced.angularVelocityDegPerSec, 0.001f)
    }

    @Test
    fun facingHysteresisIgnoresSmallJitterAndFlipsOnDeliberateSwipe() {
        assertTrue(CapsuleDragPhysics.resolveFacingLeft(true, 60f))
        assertFalse(CapsuleDragPhysics.resolveFacingLeft(false, -60f))
        assertFalse(CapsuleDragPhysics.resolveFacingLeft(true, 260f))
        assertTrue(CapsuleDragPhysics.resolveFacingLeft(false, -260f))
        assertTrue(CapsuleDragPhysics.resolveFacingLeft(true, Float.NaN))
    }

    @Test
    fun snapGlideAndLandingSquishHonorReducedMotionAndBounds() {
        assertEquals(0L, CapsuleDragPhysics.snapGlideDurationMs(180f, 400f, animationsEnabled = false))
        assertEquals(0L, CapsuleDragPhysics.landingBounceDurationMs(animationsEnabled = false))
        assertEquals(0L, CapsuleDragPhysics.pokePressDurationMs(animationsEnabled = false))
        assertEquals(0L, CapsuleDragPhysics.pokeReleaseDurationMs(animationsEnabled = false))

        val nearMs = CapsuleDragPhysics.snapGlideDurationMs(10f, 400f, animationsEnabled = true)
        val farMs = CapsuleDragPhysics.snapGlideDurationMs(220f, 400f, animationsEnabled = true)
        assertTrue(nearMs in CapsuleDragPhysics.SNAP_GLIDE_MIN_MS..CapsuleDragPhysics.SNAP_GLIDE_MAX_MS)
        assertTrue(farMs in nearMs..CapsuleDragPhysics.SNAP_GLIDE_MAX_MS)

        val neutralStart = CapsuleDragPhysics.landingSquishScale(0f, animationsEnabled = true)
        val peakSquish = CapsuleDragPhysics.landingSquishScale(0.22f, animationsEnabled = true)
        val neutralEnd = CapsuleDragPhysics.landingSquishScale(1f, animationsEnabled = true)
        assertEquals(1f, neutralStart.scaleX, 0.001f)
        assertEquals(1f, neutralEnd.scaleX, 0.001f)
        assertTrue("landing squish should compress horizontally", peakSquish.scaleX < 0.96f)
        assertTrue("landing squish should stretch slightly vertically", peakSquish.scaleY > 1.03f)

        val reducedSquish = CapsuleDragPhysics.landingSquishScale(0.22f, animationsEnabled = false)
        assertEquals(1f, reducedSquish.scaleX, 0.001f)
        assertEquals(1f, reducedSquish.scaleY, 0.001f)
    }

    @Test
    fun dragMetricsProvideRotationClearanceForEveryPeekCharacterAndSizeTier() {
        for (style in listOf(CapsuleStyle.PEEK_RUREA, CapsuleStyle.PEEK_HOTARU, CapsuleStyle.PEEK_CAT)) {
            for (size in CapsuleSize.entries) {
                val dragGeo = CapsuleMetrics.compute(style, size, peekPose = CapsulePeekPose.DRAG)
                val activeGeo = CapsuleMetrics.compute(style, size, peekPose = CapsulePeekPose.ACTIVE)
                assertTrue("DRAG visual width must exceed half-cropped ACTIVE width", dragGeo.visualWidthDp > activeGeo.visualWidthDp)
                assertTrue("DRAG visual height must accommodate full body", dragGeo.visualHeightDp > activeGeo.visualHeightDp)
                val maxRotatedHalfW = CapsuleDragPhysics.maxRotatedHalfWidthDp(dragGeo.visualWidthDp, dragGeo.visualHeightDp)
                assertTrue(
                    "windowHalfW=${dragGeo.windowWidthDp / 2f} must exceed maxRotatedHalfW=$maxRotatedHalfW for $style/$size",
                    dragGeo.windowWidthDp / 2f > maxRotatedHalfW,
                )
                assertTrue(dragGeo.windowHeightDp >= dragGeo.visualHeightDp + CapsuleMetrics.PEEK_DRAG_TILT_PAD_Y_DP * 2)
                assertTrue(dragGeo.windowHeightDp <= CapsuleMetrics.MAX_EDGE_EXCLUSION_HEIGHT_DP)
            }
        }
    }

    @Test
    fun pokePressScaleDistinguishesPeekCharactersAndHonorsReducedMotion() {
        val peekPress = CapsuleDragPhysics.pokePressScale(CapsuleStyle.PEEK_RUREA, animationsEnabled = true)
        assertTrue(peekPress.scaleX > 1f && peekPress.scaleY < 1f)
        val dotPress = CapsuleDragPhysics.pokePressScale(CapsuleStyle.DOT_MATRIX, animationsEnabled = true)
        assertTrue(dotPress.scaleX < 1f && dotPress.scaleY < 1f)
        val reduced = CapsuleDragPhysics.pokePressScale(CapsuleStyle.PEEK_CAT, animationsEnabled = false)
        assertEquals(1f, reduced.scaleX, 0.001f)
        assertEquals(1f, reduced.scaleY, 0.001f)
    }
}
