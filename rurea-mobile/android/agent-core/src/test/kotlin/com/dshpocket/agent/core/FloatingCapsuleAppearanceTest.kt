package com.dshpocket.agent.core

import org.junit.Assert.*
import org.junit.Test

class FloatingCapsuleAppearanceTest {

    @Test
    fun defaultsAndRoundTripSerializationPreserveAllFields() {
        val defaults = FloatingCapsuleAppearance()
        assertEquals(CapsuleStyle.STAR_CORE, defaults.style)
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
    fun legacyStyleKeysMapSmoothlyToV2StylesInDecodeAndStrictDecode() {
        assertEquals(
            FloatingCapsuleAppearance(CapsuleStyle.STAR_CORE, CapsuleSize.MEDIUM, true),
            FloatingCapsuleAppearance.decode("""{"style":"orb","size":"medium","autoFade":true}"""),
        )
        assertEquals(
            FloatingCapsuleAppearance(CapsuleStyle.LIQUID_DROP, CapsuleSize.SMALL, false),
            FloatingCapsuleAppearance.decodeStrict("""{"style":"edge_tab","size":"small","autoFade":false}"""),
        )
        assertEquals(
            FloatingCapsuleAppearance(CapsuleStyle.ORIGAMI_FEATHER, CapsuleSize.LARGE, true),
            FloatingCapsuleAppearance.decodeStrict("""{"style":"GLASS_CLOUD","size":" large ","autoFade":true}"""),
        )
        assertEquals(
            FloatingCapsuleAppearance(CapsuleStyle.AVATAR, CapsuleSize.MEDIUM, true),
            FloatingCapsuleAppearance.decodeStrict("""{"style":"avatar"}"""),
        )
    }

    @Test
    fun decodeFallsBackGracefullyOnLegacyEmptyOrMalformedInput() {
        val expectedDefault = FloatingCapsuleAppearance()
        assertEquals(expectedDefault, FloatingCapsuleAppearance.decode(null))
        assertEquals(expectedDefault, FloatingCapsuleAppearance.decode(""))
        assertEquals(expectedDefault, FloatingCapsuleAppearance.decode("not-json"))
        assertEquals(expectedDefault, FloatingCapsuleAppearance.decode("{}"))
        assertEquals(
            FloatingCapsuleAppearance(CapsuleStyle.STAR_CORE, CapsuleSize.MEDIUM, true),
            FloatingCapsuleAppearance.decode("""{"style":"unknown_future","size":"xl","autoFade":"yes"}"""),
        )
        assertEquals(
            FloatingCapsuleAppearance(CapsuleStyle.ORIGAMI_FEATHER, CapsuleSize.LARGE, false),
            FloatingCapsuleAppearance.decode("""{"style":"ORIGAMI_FEATHER","size":" large ","autoFade":false}"""),
        )
    }

    @Test
    fun decodeStrictRejectsInvalidStyleSizeOrNonBooleanFade() {
        assertThrows(IllegalArgumentException::class.java) {
            FloatingCapsuleAppearance.decodeStrict("""{"style":"hologram","size":"medium","autoFade":true}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            FloatingCapsuleAppearance.decodeStrict("""{"style":"star_core","size":"giant","autoFade":true}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            FloatingCapsuleAppearance.decodeStrict("""{"style":"star_core","size":"medium","autoFade":"true"}""")
        }
    }

    @Test
    fun sculpturalStylesScaleMonotonicallyWithShadowBreathingRoom() {
        for (style in listOf(CapsuleStyle.STAR_CORE, CapsuleStyle.ORIGAMI_FEATHER, CapsuleStyle.AVATAR)) {
            val small = CapsuleMetrics.compute(style, CapsuleSize.SMALL)
            val medium = CapsuleMetrics.compute(style, CapsuleSize.MEDIUM)
            val large = CapsuleMetrics.compute(style, CapsuleSize.LARGE)

            assertEquals(40, small.visualWidthDp)
            assertEquals(48, medium.visualWidthDp)
            assertEquals(56, large.visualWidthDp)
            assertEquals(small.visualWidthDp, small.visualHeightDp)
            assertEquals(medium.visualWidthDp, medium.visualHeightDp)
            assertEquals(large.visualWidthDp, large.visualHeightDp)

            // Every floating sculptural window includes shadow bleed margin and >= 44dp touch target
            assertTrue(small.windowWidthDp >= small.visualWidthDp + CapsuleMetrics.SHADOW_BLEED_MARGIN_DP * 2)
            assertTrue(small.windowWidthDp >= CapsuleMetrics.MIN_FLOATING_TOUCH_DP)
            assertTrue(medium.windowWidthDp > small.windowWidthDp && large.windowWidthDp > medium.windowWidthDp)
            assertTrue(small.badgeSizeDp < medium.badgeSizeDp && medium.badgeSizeDp < large.badgeSizeDp)
        }
    }

    @Test
    fun liquidDropStaysSlimFlushToEdgeAndWithinGestureExclusionLimit() {
        val small = CapsuleMetrics.compute(CapsuleStyle.LIQUID_DROP, CapsuleSize.SMALL)
        val medium = CapsuleMetrics.compute(CapsuleStyle.LIQUID_DROP, CapsuleSize.MEDIUM)
        val large = CapsuleMetrics.compute(CapsuleStyle.LIQUID_DROP, CapsuleSize.LARGE)

        for (g in listOf(small, medium, large)) {
            assertEquals(0, g.edgeMarginDp)
            assertTrue("liquid drop visual width stays unobtrusive", g.visualWidthDp in 20..32)
            assertTrue("liquid drop visual is gracefully elongated along screen edge", g.visualHeightDp > g.visualWidthDp * 2)
            assertTrue("touch target exceeds visual width for easy grabs", g.windowWidthDp > g.visualWidthDp)
            assertTrue("height stays well under Android 200dp edge gesture exclusion cap", g.windowHeightDp <= CapsuleMetrics.MAX_EDGE_EXCLUSION_HEIGHT_DP)
        }
        assertTrue(small.visualHeightDp < medium.visualHeightDp && medium.visualHeightDp < large.visualHeightDp)
        assertTrue(small.visualWidthDp < medium.visualWidthDp && medium.visualWidthDp < large.visualWidthDp)
    }

    @Test
    fun dragAndDockCoordinatesClampSafelyInsideScreenBounds() {
        val geom = CapsuleMetrics.compute(CapsuleStyle.LIQUID_DROP, CapsuleSize.LARGE)
        assertEquals(0, geom.clampDragX(-100, screenWidthPx = 1080, windowWidthPx = 116))
        assertEquals(1080 - 116, geom.clampDragX(2000, screenWidthPx = 1080, windowWidthPx = 116))
        assertEquals(500 - 58, geom.clampDragX(500, screenWidthPx = 1080, windowWidthPx = 116))

        assertEquals(0, geom.clampY(-20, screenHeightPx = 2400, windowHeightPx = 268, bottomReservePx = 260))
        assertEquals(2400 - 268, geom.clampY(2350, screenHeightPx = 2400, windowHeightPx = 268, bottomReservePx = 260))
        assertEquals(900, geom.clampY(900, screenHeightPx = 2400, windowHeightPx = 268, bottomReservePx = 260))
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

        assertEquals(
            CapsuleIdleFadePolicy.ACTIVE_ALPHA,
            CapsuleIdleFadePolicy.targetAlpha(false, true, CapsuleSignal.IDLE, false, false, false),
            0.001f,
        )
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
