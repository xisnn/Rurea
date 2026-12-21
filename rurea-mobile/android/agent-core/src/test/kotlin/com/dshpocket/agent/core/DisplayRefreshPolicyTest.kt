package com.dshpocket.agent.core

import com.dshpocket.agent.core.DisplayRefreshPolicy.DisplayModeSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DisplayRefreshPolicyTest {

    @Test
    fun selectsHighestRefreshRateMatchingCurrentResolution() {
        val current = DisplayModeSpec(modeId = 1, physicalWidth = 1440, physicalHeight = 3200, refreshRateHz = 60f)
        val modes = listOf(
            current,
            DisplayModeSpec(modeId = 2, physicalWidth = 1440, physicalHeight = 3200, refreshRateHz = 90f),
            DisplayModeSpec(modeId = 3, physicalWidth = 1440, physicalHeight = 3200, refreshRateHz = 120f),
        )
        assertEquals(3, DisplayRefreshPolicy.pickPreferredHighRefreshModeId(current, modes))
    }

    @Test
    fun ignoresHigherRefreshModeWithDifferentPhysicalResolution() {
        val current = DisplayModeSpec(modeId = 1, physicalWidth = 1440, physicalHeight = 3200, refreshRateHz = 60f)
        val modes = listOf(
            current,
            DisplayModeSpec(modeId = 2, physicalWidth = 1080, physicalHeight = 2400, refreshRateHz = 120f),
            DisplayModeSpec(modeId = 3, physicalWidth = 1440, physicalHeight = 3200, refreshRateHz = 90f),
        )
        assertEquals(3, DisplayRefreshPolicy.pickPreferredHighRefreshModeId(current, modes))
    }

    @Test
    fun returnsNullWhenAlreadyAtMaxRefreshRate() {
        val current = DisplayModeSpec(modeId = 4, physicalWidth = 1080, physicalHeight = 2400, refreshRateHz = 120f)
        val modes = listOf(
            DisplayModeSpec(modeId = 1, physicalWidth = 1080, physicalHeight = 2400, refreshRateHz = 60f),
            current,
        )
        assertNull(DisplayRefreshPolicy.pickPreferredHighRefreshModeId(current, modes))
    }

    @Test
    fun ignoresSubThresholdFloatingPointJitter() {
        val current = DisplayModeSpec(modeId = 1, physicalWidth = 1080, physicalHeight = 2400, refreshRateHz = 119.8f)
        val modes = listOf(
            current,
            DisplayModeSpec(modeId = 2, physicalWidth = 1080, physicalHeight = 2400, refreshRateHz = 120.0f),
        )
        assertNull(DisplayRefreshPolicy.pickPreferredHighRefreshModeId(current, modes))
    }

    @Test
    fun handlesNullEmptyAndMalformedModesSafely() {
        assertNull(DisplayRefreshPolicy.pickPreferredHighRefreshModeId(null, emptyList()))
        val malformedCurrent = DisplayModeSpec(modeId = 1, physicalWidth = 0, physicalHeight = 2400, refreshRateHz = 60f)
        assertNull(DisplayRefreshPolicy.pickPreferredHighRefreshModeId(malformedCurrent, listOf(malformedCurrent)))
        val current = DisplayModeSpec(modeId = 1, physicalWidth = 1080, physicalHeight = 2400, refreshRateHz = 60f)
        val badCandidates = listOf(
            DisplayModeSpec(modeId = 2, physicalWidth = 1080, physicalHeight = 2400, refreshRateHz = Float.NaN),
            DisplayModeSpec(modeId = 3, physicalWidth = 1080, physicalHeight = 2400, refreshRateHz = Float.POSITIVE_INFINITY),
            DisplayModeSpec(modeId = 4, physicalWidth = 1080, physicalHeight = 2400, refreshRateHz = -120f),
        )
        assertNull(DisplayRefreshPolicy.pickPreferredHighRefreshModeId(current, badCandidates))
    }
}
