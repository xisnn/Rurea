package com.dshpocket.agent.core

/**
 * Pure policy for selecting the highest supported display refresh rate at the active
 * physical resolution so Android high-refresh (90Hz / 120Hz / 144Hz / LTPO) devices do
 * not pin the app window to 60Hz.
 */
object DisplayRefreshPolicy {

    data class DisplayModeSpec(
        val modeId: Int,
        val physicalWidth: Int,
        val physicalHeight: Int,
        val refreshRateHz: Float,
    )

    /**
     * Returns the preferred `modeId` to request on `WindowManager.LayoutParams.preferredDisplayModeId`,
     * or `null` if the current display mode already runs at the highest refresh rate for its
     * resolution (or if mode metadata is invalid).
     */
    fun pickPreferredHighRefreshModeId(
        currentMode: DisplayModeSpec?,
        supportedModes: List<DisplayModeSpec>,
        minImprovementHz: Float = 1f,
    ): Int? {
        if (currentMode == null) return null
        if (currentMode.physicalWidth <= 0 || currentMode.physicalHeight <= 0) return null
        val currentHz = currentMode.refreshRateHz
        if (!currentHz.isFinite() || currentHz <= 0f) return null

        var best: DisplayModeSpec = currentMode
        for (candidate in supportedModes) {
            if (candidate.physicalWidth != currentMode.physicalWidth) continue
            if (candidate.physicalHeight != currentMode.physicalHeight) continue
            if (!candidate.refreshRateHz.isFinite() || candidate.refreshRateHz <= 0f) continue
            if (candidate.refreshRateHz > best.refreshRateHz + 0.01f) {
                best = candidate
            }
        }
        if (best.modeId == currentMode.modeId) return null
        if (best.refreshRateHz - currentHz < minImprovementHz) return null
        return best.modeId
    }
}
