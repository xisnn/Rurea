package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingCapsuleAppearanceTest {

    @Test
    fun defaultsAndRoundTripPersistCleanly() {
        val defaults = FloatingCapsuleAppearance()
        assertEquals(CapsuleStyle.DOT_MATRIX, defaults.style)
        assertEquals(CapsuleSize.MEDIUM, defaults.size)
        assertTrue(defaults.autoFade)

        val encoded = defaults.encode()
        assertEquals(defaults, FloatingCapsuleAppearance.decode(encoded))
        assertEquals(defaults, FloatingCapsuleAppearance.decodeStrict(encoded))

        val custom = FloatingCapsuleAppearance(
            style = CapsuleStyle.PEEK_RUREA,
            size = CapsuleSize.LARGE,
            autoFade = false,
        )
        assertEquals(custom, FloatingCapsuleAppearance.decode(custom.encode()))
        assertEquals(custom, FloatingCapsuleAppearance.decodeStrict(custom.encode()))
    }

    @Test
    fun legacyAndCorruptPayloadsMigrateGracefullyToV3Defaults() {
        assertEquals(FloatingCapsuleAppearance(), FloatingCapsuleAppearance.decode(null))
        assertEquals(FloatingCapsuleAppearance(), FloatingCapsuleAppearance.decode(""))
        assertEquals(FloatingCapsuleAppearance(), FloatingCapsuleAppearance.decode("not-json"))
        assertEquals(
            FloatingCapsuleAppearance(CapsuleStyle.DOT_MATRIX, CapsuleSize.MEDIUM, true),
            FloatingCapsuleAppearance.decode("""{"style":"unknown","size":"huge","autoFade":"yes"}"""),
        )
        assertEquals(
            FloatingCapsuleAppearance(CapsuleStyle.AVATAR, CapsuleSize.SMALL, true),
            FloatingCapsuleAppearance.decode("""{"style":"AVATAR","size":"SMALL"}"""),
        )
        // All legacy v1/v2 keys seamlessly migrate to v3 default `dot_matrix`
        for (legacy in listOf("orb", "star_core", "edge_tab", "liquid_drop", "glass_cloud", "origami_feather")) {
            val decoded = FloatingCapsuleAppearance.decode("""{"style":"$legacy","size":"medium","autoFade":true}""")
            assertEquals("legacy '$legacy' must map to DOT_MATRIX", CapsuleStyle.DOT_MATRIX, decoded.style)
            assertEquals(
                CapsuleStyle.DOT_MATRIX,
                FloatingCapsuleAppearance.decodeStrict("""{"style":"$legacy","size":"medium","autoFade":true}""").style,
            )
        }
    }

    @Test
    fun strictDecodeAcceptsAllFiveV3StylesAndRejectsUnknownFields() {
        for (style in CapsuleStyle.entries) {
            val decoded = FloatingCapsuleAppearance.decodeStrict(
                """{"style":"${style.wire}","size":"small","autoFade":false}""",
            )
            assertEquals(style, decoded.style)
            assertEquals(CapsuleSize.SMALL, decoded.size)
            assertFalse(decoded.autoFade)
        }
        assertNull(CapsuleStyle.fromWireStrict("neon_cube"))
        assertNull(CapsuleSize.fromWireStrict("xxl"))
        assertTrue(runCatching {
            FloatingCapsuleAppearance.decodeStrict("""{"style":"neon_cube","size":"medium","autoFade":true}""")
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            FloatingCapsuleAppearance.decodeStrict("""{"style":"dot_matrix","size":"xxl","autoFade":true}""")
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            FloatingCapsuleAppearance.decodeStrict("""{"style":"dot_matrix","size":"medium","autoFade":"true"}""")
        }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun dotMatrixMorphModeResolvesPriorityAccurately() {
        assertEquals(CapsuleMorphMode.DORMANT, CapsuleMorphMode.resolve(CapsuleSignal.IDLE, trayCount = 0, usingVoice = false))
        assertEquals(CapsuleMorphMode.TRAY, CapsuleMorphMode.resolve(CapsuleSignal.IDLE, trayCount = 2, usingVoice = false))
        assertEquals(CapsuleMorphMode.RUNNING, CapsuleMorphMode.resolve(CapsuleSignal.RUNNING, trayCount = 2, usingVoice = false))
        assertEquals(CapsuleMorphMode.RUNNING, CapsuleMorphMode.resolve(CapsuleSignal.ATTENTION, trayCount = 0, usingVoice = false))
        // Voice takes top priority even when running or tray non-empty
        assertEquals(CapsuleMorphMode.VOICE, CapsuleMorphMode.resolve(CapsuleSignal.RUNNING, trayCount = 3, usingVoice = true))
        assertEquals(CapsuleMorphMode.VOICE, CapsuleMorphMode.resolve(CapsuleSignal.IDLE, trayCount = 0, usingVoice = true))
    }

    @Test
    fun peekPoseResolvesSleepingAwakeAndAlertStates() {
        assertEquals(
            CapsulePeekPose.IDLE,
            CapsulePeekPose.resolve(CapsuleSignal.IDLE, idleDimmed = true, interacting = false, expanded = false),
        )
        assertEquals(
            CapsulePeekPose.ACTIVE,
            CapsulePeekPose.resolve(CapsuleSignal.IDLE, idleDimmed = false, interacting = false, expanded = false),
        )
        assertEquals(
            CapsulePeekPose.ACTIVE,
            CapsulePeekPose.resolve(CapsuleSignal.IDLE, idleDimmed = true, interacting = true, expanded = false),
        )
        assertEquals(
            CapsulePeekPose.ACTIVE,
            CapsulePeekPose.resolve(CapsuleSignal.IDLE, idleDimmed = true, interacting = false, expanded = true),
        )
        assertEquals(
            CapsulePeekPose.ALERT,
            CapsulePeekPose.resolve(CapsuleSignal.RUNNING, idleDimmed = true, interacting = false, expanded = false),
        )
        assertEquals(
            CapsulePeekPose.ALERT,
            CapsulePeekPose.resolve(CapsuleSignal.ATTENTION, idleDimmed = true, interacting = false, expanded = false),
        )
        assertEquals(
            CapsulePeekPose.DRAG,
            CapsulePeekPose.resolve(CapsuleSignal.ATTENTION, idleDimmed = true, interacting = true, expanded = false, dragging = true),
        )
        assertEquals(CapsulePeekPose.DRAG, CapsulePeekPose.fromWire("drag"))
        assertEquals(CapsulePeekPose.DRAG, CapsulePeekPose.fromWire("DRAG"))
    }

    @Test
    fun dotMatrixMetricsStayCompactWhileKeepingAccessibleTouchArea() {
        val dormantS = CapsuleMetrics.compute(CapsuleStyle.DOT_MATRIX, CapsuleSize.SMALL, CapsuleMorphMode.DORMANT)
        val dormantM = CapsuleMetrics.compute(CapsuleStyle.DOT_MATRIX, CapsuleSize.MEDIUM, CapsuleMorphMode.DORMANT)
        val dormantL = CapsuleMetrics.compute(CapsuleStyle.DOT_MATRIX, CapsuleSize.LARGE, CapsuleMorphMode.DORMANT)
        assertEquals(30 to 24, dormantS.visualWidthDp to dormantS.visualHeightDp)
        assertEquals(36 to 28, dormantM.visualWidthDp to dormantM.visualHeightDp)
        assertEquals(42 to 34, dormantL.visualWidthDp to dormantL.visualHeightDp)

        val runningM = CapsuleMetrics.compute(CapsuleStyle.DOT_MATRIX, CapsuleSize.MEDIUM, CapsuleMorphMode.RUNNING)
        val trayM = CapsuleMetrics.compute(CapsuleStyle.DOT_MATRIX, CapsuleSize.MEDIUM, CapsuleMorphMode.TRAY)
        val voiceM = CapsuleMetrics.compute(CapsuleStyle.DOT_MATRIX, CapsuleSize.MEDIUM, CapsuleMorphMode.VOICE)
        assertEquals(80 to 30, runningM.visualWidthDp to runningM.visualHeightDp)
        assertEquals(76 to 46, trayM.visualWidthDp to trayM.visualHeightDp)
        assertEquals(82 to 32, voiceM.visualWidthDp to voiceM.visualHeightDp)

        // Every mode & tier keeps flush edge docking and >= 44dp touchable overlay area
        for (size in CapsuleSize.entries) {
            for (mode in CapsuleMorphMode.entries) {
                val g = CapsuleMetrics.compute(CapsuleStyle.DOT_MATRIX, size, mode)
                assertEquals(0, g.edgeMarginDp)
                assertTrue(g.windowWidthDp >= CapsuleMetrics.MIN_FLOATING_TOUCH_DP)
                assertTrue(g.windowHeightDp >= CapsuleMetrics.MIN_FLOATING_TOUCH_DP)
                assertTrue(g.windowWidthDp > g.visualWidthDp)
                assertTrue(g.windowHeightDp > g.visualHeightDp)
            }
        }
    }

    @Test
    fun peekCharacterMetricsStayRestrainedAndTuckInWhileIdle() {
        for (style in listOf(CapsuleStyle.PEEK_RUREA, CapsuleStyle.PEEK_HOTARU, CapsuleStyle.PEEK_CAT)) {
            assertTrue(style.isEdgeDocked)
            assertTrue(style.isPeekCharacter)
            val activeS = CapsuleMetrics.compute(style, CapsuleSize.SMALL, peekPose = CapsulePeekPose.ACTIVE)
            val activeM = CapsuleMetrics.compute(style, CapsuleSize.MEDIUM, peekPose = CapsulePeekPose.ACTIVE)
            val activeL = CapsuleMetrics.compute(style, CapsuleSize.LARGE, peekPose = CapsulePeekPose.ACTIVE)
            val idleM = CapsuleMetrics.compute(style, CapsuleSize.MEDIUM, peekPose = CapsulePeekPose.IDLE)

            assertEquals(36 to 46, activeS.visualWidthDp to activeS.visualHeightDp)
            assertEquals(44 to 54, activeM.visualWidthDp to activeM.visualHeightDp)
            assertEquals(52 to 64, activeL.visualWidthDp to activeL.visualHeightDp)
            assertEquals(23 to 46, idleM.visualWidthDp to idleM.visualHeightDp)
            assertTrue(idleM.visualWidthDp < activeM.visualWidthDp)
            assertEquals(0, activeM.edgeMarginDp)
            assertTrue(idleM.windowWidthDp >= CapsuleMetrics.MIN_FLOATING_TOUCH_DP)
            assertTrue(activeS.windowHeightDp <= CapsuleMetrics.MAX_EDGE_EXCLUSION_HEIGHT_DP)
        }
    }

    @Test
    fun avatarOrbMetricsUseRefinedCompactScaleAndShadowBleed() {
        assertFalse(CapsuleStyle.AVATAR.isEdgeDocked)
        assertFalse(CapsuleStyle.AVATAR.isPeekCharacter)
        val small = CapsuleMetrics.compute(CapsuleStyle.AVATAR, CapsuleSize.SMALL)
        val medium = CapsuleMetrics.compute(CapsuleStyle.AVATAR, CapsuleSize.MEDIUM)
        val large = CapsuleMetrics.compute(CapsuleStyle.AVATAR, CapsuleSize.LARGE)

        assertEquals(36, small.visualWidthDp)
        assertEquals(48, small.windowWidthDp)
        assertEquals(44, medium.visualWidthDp)
        assertEquals(56, medium.windowWidthDp)
        assertEquals(52, large.visualWidthDp)
        assertEquals(64, large.windowWidthDp)
        assertTrue(small.windowWidthDp >= CapsuleMetrics.MIN_FLOATING_TOUCH_DP)
    }

    @Test
    fun dragAndVerticalClampingStayWithinScreenBounds() {
        val g = CapsuleMetrics.compute(CapsuleStyle.DOT_MATRIX, CapsuleSize.LARGE, CapsuleMorphMode.RUNNING)
        assertEquals(0, g.clampDragX(-100, screenWidthPx = 1080, windowWidthPx = 280))
        assertEquals(800, g.clampDragX(2000, screenWidthPx = 1080, windowWidthPx = 280))
        assertEquals(400, g.clampDragX(540, screenWidthPx = 1080, windowWidthPx = 280))

        assertEquals(0, g.clampY(-50, screenHeightPx = 2400, windowHeightPx = 160, bottomReservePx = 300))
        assertEquals(2100, g.clampY(2350, screenHeightPx = 2400, windowHeightPx = 160, bottomReservePx = 300))
    }

    @Test
    fun idleAutoFadeDimsAfterDelayAndWakesImmediatelyForActiveEvents() {
        assertFalse(
            CapsuleIdleFadePolicy.shouldDimAt(
                autoFade = true,
                signal = CapsuleSignal.IDLE,
                expanded = false,
                interacting = false,
                lastActivityMs = 1_000L,
                nowMs = 4_799L,
            ),
        )
        assertTrue(
            CapsuleIdleFadePolicy.shouldDimAt(
                autoFade = true,
                signal = CapsuleSignal.IDLE,
                expanded = false,
                interacting = false,
                lastActivityMs = 1_000L,
                nowMs = 4_800L,
            ),
        )
        // Disabled autoFade never dims
        assertFalse(
            CapsuleIdleFadePolicy.shouldDimAt(
                autoFade = false,
                signal = CapsuleSignal.IDLE,
                expanded = false,
                interacting = false,
                lastActivityMs = 0L,
                nowMs = 60_000L,
            ),
        )
        // Running, Attention, Expanded or Interacting keep capsule awake
        assertFalse(CapsuleIdleFadePolicy.shouldDimAt(true, CapsuleSignal.RUNNING, false, false, 0L, 60_000L))
        assertFalse(CapsuleIdleFadePolicy.shouldDimAt(true, CapsuleSignal.ATTENTION, false, false, 0L, 60_000L))
        assertFalse(CapsuleIdleFadePolicy.shouldDimAt(true, CapsuleSignal.IDLE, true, false, 0L, 60_000L))
        assertFalse(CapsuleIdleFadePolicy.shouldDimAt(true, CapsuleSignal.IDLE, false, true, 0L, 60_000L))

        assertEquals(
            CapsuleIdleFadePolicy.IDLE_ALPHA,
            CapsuleIdleFadePolicy.targetAlpha(true, true, CapsuleSignal.IDLE, false, false, CapsuleStyle.DOT_MATRIX),
            0.001f,
        )
        assertEquals(
            CapsuleIdleFadePolicy.PEEK_IDLE_ALPHA,
            CapsuleIdleFadePolicy.targetAlpha(true, true, CapsuleSignal.IDLE, false, false, CapsuleStyle.PEEK_CAT),
            0.001f,
        )
        assertEquals(
            CapsuleIdleFadePolicy.ACTIVE_ALPHA,
            CapsuleIdleFadePolicy.targetAlpha(true, true, CapsuleSignal.ATTENTION, false, false, CapsuleStyle.PEEK_CAT),
            0.001f,
        )
    }

    @Test
    fun idleFadeRespectsReducedMotionSetting() {
        assertEquals(0L, CapsuleIdleFadePolicy.transitionDurationMs(toDimmed = true, animationsEnabled = false))
        assertEquals(0L, CapsuleIdleFadePolicy.transitionDurationMs(toDimmed = false, animationsEnabled = false))
        assertEquals(CapsuleIdleFadePolicy.FADE_OUT_MS, CapsuleIdleFadePolicy.transitionDurationMs(true, true))
        assertEquals(CapsuleIdleFadePolicy.FADE_IN_MS, CapsuleIdleFadePolicy.transitionDurationMs(false, true))
        assertEquals(800L, CapsuleIdleFadePolicy.remainingDelayMs(lastActivityMs = 1_000L, nowMs = 4_000L))
        assertEquals(0L, CapsuleIdleFadePolicy.remainingDelayMs(lastActivityMs = 1_000L, nowMs = 9_000L))
        // A pet stays up for 12 seconds.
        assertEquals(4_000L, CapsuleIdleFadePolicy.remainingDelayMs(1_000L, 9_000L, CapsuleStyle.PEEK_CAT))
        assertFalse(CapsuleIdleFadePolicy.shouldDimAt(true, CapsuleSignal.IDLE, false, false, 1_000L, 12_999L, CapsuleStyle.PEEK_CAT))
        assertTrue(CapsuleIdleFadePolicy.shouldDimAt(true, CapsuleSignal.IDLE, false, false, 1_000L, 13_000L, CapsuleStyle.PEEK_CAT))
    }
}
