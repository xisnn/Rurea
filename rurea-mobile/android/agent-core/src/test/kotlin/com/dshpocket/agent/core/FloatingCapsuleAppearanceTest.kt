package com.dshpocket.agent.core

import org.junit.Assert.*
import org.junit.Test

class FloatingCapsuleAppearanceTest {

    @Test
    fun defaultsAndRoundTripSerializationPreserveAllFields() {
        val defaults = FloatingCapsuleAppearance()
        assertEquals(CapsuleStyle.ORB, defaults.style)
        assertEquals(CapsuleSize.MEDIUM, defaults.size)
        assertTrue(defaults.autoFade)

        for (style in CapsuleStyle.entries) {
            for (size in CapsuleSize.entries) {
                for (fade in listOf(true, false)) {
                    val original = FloatingCapsuleAppearance(style = style, size = size, autoFade = fade)
                    val decoded = FloatingCapsuleAppearance.decode(original.encode())
                    assertEquals(original, decoded)
                    val strict = FloatingCapsuleAppearance.decodeStrict(original.encode())
                    assertEquals(original, strict)
                }
            }
        }
    }

    @Test
    fun decodeFallsBackGracefullyOnLegacyEmptyOrMalformedInput() {
        val expectedDefault = FloatingCapsuleAppearance()
        assertEquals(expectedDefault, FloatingCapsuleAppearance.decode(null))
        assertEquals(expectedDefault, FloatingCapsuleAppearance.decode(""))
        assertEquals(expectedDefault, FloatingCapsuleAppearance.decode("not-json"))
        assertEquals(expectedDefault, FloatingCapsuleAppearance.decode("{}"))
        assertEquals(
            FloatingCapsuleAppearance(CapsuleStyle.ORB, CapsuleSize.MEDIUM, true),
            FloatingCapsuleAppearance.decode("""{"style":"unknown_future","size":"xl","autoFade":"yes"}"""),
        )
        assertEquals(
            FloatingCapsuleAppearance(CapsuleStyle.GLASS_CLOUD, CapsuleSize.LARGE, false),
            FloatingCapsuleAppearance.decode("""{"style":"GLASS_CLOUD","size":" large ","autoFade":false}"""),
        )
    }

    @Test
    fun decodeStrictRejectsInvalidStyleSizeOrNonBooleanFade() {
        assertThrows(IllegalArgumentException::class.java) {
            FloatingCapsuleAppearance.decodeStrict("""{"style":"hologram","size":"medium","autoFade":true}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            FloatingCapsuleAppearance.decodeStrict("""{"style":"orb","size":"giant","autoFade":true}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            FloatingCapsuleAppearance.decodeStrict("""{"style":"orb","size":"medium","autoFade":"true"}""")
        }
        assertEquals(
            FloatingCapsuleAppearance(CapsuleStyle.AVATAR, CapsuleSize.MEDIUM, true),
            FloatingCapsuleAppearance.decodeStrict("""{"style":"avatar"}"""),
        )
    }

    @Test
    fun circularStylesScaleMonotonicallyAndRespectMinimumTouchTarget() {
        for (style in listOf(CapsuleStyle.ORB, CapsuleStyle.AVATAR, CapsuleStyle.GLASS_CLOUD)) {
            val small = CapsuleMetrics.compute(style, CapsuleSize.SMALL)
            val medium = CapsuleMetrics.compute(style, CapsuleSize.MEDIUM)
            val large = CapsuleMetrics.compute(style, CapsuleSize.LARGE)

            assertEquals(40, small.visualWidthDp)
            assertEquals(48, medium.visualWidthDp)
            assertEquals(56, large.visualWidthDp)
            assertEquals(small.visualWidthDp, small.visualHeightDp)
            assertEquals(medium.visualWidthDp, medium.visualHeightDp)
            assertEquals(large.visualWidthDp, large.visualHeightDp)

            // Small visual (40dp) still preserves >= 44dp touch window
            assertTrue(small.windowWidthDp >= CapsuleMetrics.MIN_CIRCULAR_TOUCH_DP)
            assertTrue(small.windowHeightDp >= CapsuleMetrics.MIN_CIRCULAR_TOUCH_DP)
            assertTrue(small.badgeSizeDp < medium.badgeSizeDp && medium.badgeSizeDp < large.badgeSizeDp)
            assertTrue(small.edgeMarginDp > 0)
        }
    }

    @Test
    fun edgeTabStaysSlimFlushToEdgeAndWithinGestureExclusionLimit() {
        val small = CapsuleMetrics.compute(CapsuleStyle.EDGE_TAB, CapsuleSize.SMALL)
        val medium = CapsuleMetrics.compute(CapsuleStyle.EDGE_TAB, CapsuleSize.MEDIUM)
        val large = CapsuleMetrics.compute(CapsuleStyle.EDGE_TAB, CapsuleSize.LARGE)

        for (g in listOf(small, medium, large)) {
            assertEquals(0, g.edgeMarginDp)
            assertTrue("edge tab visual width should stay slim", g.visualWidthDp in 12..20)
            assertTrue("edge tab visual should be taller than wide", g.visualHeightDp > g.visualWidthDp * 2)
            assertTrue("touch target must be wider than visual tab for reliable grabs", g.windowWidthDp > g.visualWidthDp)
            assertTrue("height must stay well under Android 200dp edge gesture exclusion cap", g.windowHeightDp <= CapsuleMetrics.MAX_EDGE_EXCLUSION_HEIGHT_DP)
        }
        assertTrue(small.visualHeightDp < medium.visualHeightDp && medium.visualHeightDp < large.visualHeightDp)
        assertTrue(small.visualWidthDp < medium.visualWidthDp && medium.visualWidthDp < large.visualWidthDp)
    }

    @Test
    fun dragAndDockCoordinatesClampSafelyInsideScreenBounds() {
        val geom = CapsuleMetrics.compute(CapsuleStyle.EDGE_TAB, CapsuleSize.LARGE)
        assertEquals(0, geom.clampDragX(-100, screenWidthPx = 1080, windowWidthPx = 96))
        assertEquals(1080 - 96, geom.clampDragX(2000, screenWidthPx = 1080, windowWidthPx = 96))
        assertEquals(500 - 48, geom.clampDragX(500, screenWidthPx = 1080, windowWidthPx = 96))

        assertEquals(0, geom.clampY(-20, screenHeightPx = 2400, windowHeightPx = 220, bottomReservePx = 260))
        assertEquals(2400 - 260, geom.clampY(2350, screenHeightPx = 2400, windowHeightPx = 220, bottomReservePx = 260))
        assertEquals(900, geom.clampY(900, screenHeightPx = 2400, windowHeightPx = 220, bottomReservePx = 260))
    }

    @Test
    fun idleFadePolicyDimsAfterDelayAndWakesOnInteractionAttentionOrDisabledSwitch() {
        val t0 = 10_000L
        assertFalse(
            CapsuleIdleFadePolicy.shouldDimAt(
                autoFade = true,
                signal = CapsuleSignal.IDLE,
                expanded = false,
                interacting = false,
                arcOpen = false,
                lastActivityMs = t0,
                nowMs = t0 + CapsuleIdleFadePolicy.IDLE_DELAY_MS - 1,
            ),
        )
        assertTrue(
            CapsuleIdleFadePolicy.shouldDimAt(
                autoFade = true,
                signal = CapsuleSignal.IDLE,
                expanded = false,
                interacting = false,
                arcOpen = false,
                lastActivityMs = t0,
                nowMs = t0 + CapsuleIdleFadePolicy.IDLE_DELAY_MS,
            ),
        )
        assertEquals(3_800L, CapsuleIdleFadePolicy.remainingDelayMs(t0, t0))
        assertEquals(1_000L, CapsuleIdleFadePolicy.remainingDelayMs(t0, t0 + 2_800L))
        assertEquals(0L, CapsuleIdleFadePolicy.remainingDelayMs(t0, t0 + 9_000L))

        // Disabled autoFade never dims
        assertEquals(
            CapsuleIdleFadePolicy.ACTIVE_ALPHA,
            CapsuleIdleFadePolicy.targetAlpha(false, true, CapsuleSignal.IDLE, false, false, false),
            0.001f,
        )
        // Attention (pending approval / takeover), expanded panel, active touch, or open arc always stay clear
        assertEquals(
            CapsuleIdleFadePolicy.ACTIVE_ALPHA,
            CapsuleIdleFadePolicy.targetAlpha(true, true, CapsuleSignal.ATTENTION, false, false, false),
            0.001f,
        )
        assertEquals(
            CapsuleIdleFadePolicy.ACTIVE_ALPHA,
            CapsuleIdleFadePolicy.targetAlpha(true, true, CapsuleSignal.IDLE, true, false, false),
            0.001f,
        )
        assertEquals(
            CapsuleIdleFadePolicy.ACTIVE_ALPHA,
            CapsuleIdleFadePolicy.targetAlpha(true, true, CapsuleSignal.IDLE, false, true, false),
            0.001f,
        )
        assertEquals(
            CapsuleIdleFadePolicy.ACTIVE_ALPHA,
            CapsuleIdleFadePolicy.targetAlpha(true, true, CapsuleSignal.IDLE, false, false, true),
            0.001f,
        )
        // Normal idle / running dimmed state fades to ~40%
        assertEquals(
            CapsuleIdleFadePolicy.IDLE_ALPHA,
            CapsuleIdleFadePolicy.targetAlpha(true, true, CapsuleSignal.IDLE, false, false, false),
            0.001f,
        )
        assertEquals(
            CapsuleIdleFadePolicy.IDLE_ALPHA,
            CapsuleIdleFadePolicy.targetAlpha(true, true, CapsuleSignal.RUNNING, false, false, false),
            0.001f,
        )
    }

    @Test
    fun idleFadeTransitionRespectsSystemAnimationsEnabledFlag() {
        assertEquals(0L, CapsuleIdleFadePolicy.transitionDurationMs(toDimmed = true, animationsEnabled = false))
        assertEquals(0L, CapsuleIdleFadePolicy.transitionDurationMs(toDimmed = false, animationsEnabled = false))
        assertTrue(CapsuleIdleFadePolicy.transitionDurationMs(toDimmed = true, animationsEnabled = true) > 0L)
        assertTrue(
            CapsuleIdleFadePolicy.transitionDurationMs(toDimmed = false, animationsEnabled = true) <
                CapsuleIdleFadePolicy.transitionDurationMs(toDimmed = true, animationsEnabled = true),
        )
    }
}
