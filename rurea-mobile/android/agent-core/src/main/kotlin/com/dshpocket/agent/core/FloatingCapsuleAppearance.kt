package com.dshpocket.agent.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.max

/**
 * Curated v2 sculptural visual styles for the global floating capsule.
 * Legacy v1 wire keys (`orb`, `edge_tab`, `glass_cloud`) transparently map to their v2 successors.
 */
enum class CapsuleStyle(val wire: String) {
    STAR_CORE("star_core"),
    LIQUID_DROP("liquid_drop"),
    ORIGAMI_FEATHER("origami_feather"),
    AVATAR("avatar"),
    ;

    val isEdgeDocked: Boolean get() = this == LIQUID_DROP

    companion object {
        private val LEGACY_ALIASES = mapOf(
            "orb" to STAR_CORE,
            "edge_tab" to LIQUID_DROP,
            "glass_cloud" to ORIGAMI_FEATHER,
        )

        fun fromWire(raw: String?): CapsuleStyle =
            fromWireStrict(raw) ?: STAR_CORE

        fun fromWireStrict(raw: String?): CapsuleStyle? {
            val key = raw?.trim()?.lowercase().orEmpty()
            if (key.isEmpty()) return null
            return entries.firstOrNull { it.wire == key } ?: LEGACY_ALIASES[key]
        }
    }
}

/**
 * Three-tier floating capsule size scale (40 / 48 / 56dp visual body).
 */
enum class CapsuleSize(val wire: String, val diameterDp: Int) {
    SMALL("small", 40),
    MEDIUM("medium", 48),
    LARGE("large", 56),
    ;

    companion object {
        fun fromWire(raw: String?): CapsuleSize =
            fromWireStrict(raw) ?: MEDIUM

        fun fromWireStrict(raw: String?): CapsuleSize? {
            val key = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.wire == key }
        }
    }
}

/**
 * Persisted floating capsule appearance settings with backward-compatible defaults.
 */
data class FloatingCapsuleAppearance(
    val style: CapsuleStyle = CapsuleStyle.STAR_CORE,
    val size: CapsuleSize = CapsuleSize.MEDIUM,
    val autoFade: Boolean = true,
) {
    fun encode(): String = buildJsonObject {
        put("style", style.wire)
        put("size", size.wire)
        put("autoFade", autoFade)
    }.toString()

    companion object {
        fun decode(raw: String?): FloatingCapsuleAppearance {
            if (raw.isNullOrBlank()) return FloatingCapsuleAppearance()
            return runCatching {
                val obj = Json.parseToJsonElement(raw).jsonObject
                val style = CapsuleStyle.fromWire(obj["style"]?.jsonPrimitive?.content)
                val size = CapsuleSize.fromWire(obj["size"]?.jsonPrimitive?.content)
                val autoFade = obj["autoFade"]?.jsonPrimitive?.booleanOrNull ?: true
                FloatingCapsuleAppearance(style = style, size = size, autoFade = autoFade)
            }.getOrDefault(FloatingCapsuleAppearance())
        }

        fun decodeStrict(raw: String): FloatingCapsuleAppearance {
            val obj = Json.parseToJsonElement(raw).jsonObject
            val styleRaw = obj["style"]?.jsonPrimitive?.content
            val sizeRaw = obj["size"]?.jsonPrimitive?.content
            val style = if (styleRaw == null) {
                CapsuleStyle.STAR_CORE
            } else {
                requireNotNull(CapsuleStyle.fromWireStrict(styleRaw)) { "unsupported capsule style: $styleRaw" }
            }
            val size = if (sizeRaw == null) {
                CapsuleSize.MEDIUM
            } else {
                requireNotNull(CapsuleSize.fromWireStrict(sizeRaw)) { "unsupported capsule size: $sizeRaw" }
            }
            val fadeEl = obj["autoFade"]
            val autoFade = if (fadeEl == null) {
                true
            } else {
                val prim = fadeEl.jsonPrimitive
                require(!prim.isString && prim.booleanOrNull != null) { "autoFade must be boolean" }
                prim.booleanOrNull!!
            }
            return FloatingCapsuleAppearance(style = style, size = size, autoFade = autoFade)
        }
    }
}

/**
 * Pure dp geometry derived from [CapsuleStyle] and [CapsuleSize].
 * Floating sculptural styles include a 6dp shadow/glow breathing margin on each side
 * so ambient shadows and attention halos never clip at the overlay window edge.
 */
data class CapsuleGeometry(
    val visualWidthDp: Int,
    val visualHeightDp: Int,
    val windowWidthDp: Int,
    val windowHeightDp: Int,
    val cornerRadiusDp: Float,
    val badgeSizeDp: Int,
    val badgeTextSp: Float,
    val edgeMarginDp: Int,
) {
    fun clampDragX(rawX: Int, screenWidthPx: Int, windowWidthPx: Int): Int =
        (rawX - windowWidthPx / 2).coerceIn(0, (screenWidthPx - windowWidthPx).coerceAtLeast(0))

    fun clampY(rawY: Int, screenHeightPx: Int, windowHeightPx: Int, bottomReservePx: Int): Int {
        val maxTop = (screenHeightPx - max(windowHeightPx, bottomReservePx)).coerceAtLeast(0)
        return rawY.coerceIn(0, maxTop)
    }
}

object CapsuleMetrics {
    const val MIN_FLOATING_TOUCH_DP = 44
    const val SHADOW_BLEED_MARGIN_DP = 6
    const val MAX_EDGE_EXCLUSION_HEIGHT_DP = 200

    fun compute(style: CapsuleStyle, size: CapsuleSize): CapsuleGeometry {
        val badgeSize = when (size) {
            CapsuleSize.SMALL -> 16
            CapsuleSize.MEDIUM -> 18
            CapsuleSize.LARGE -> 20
        }
        val badgeTextSp = when (size) {
            CapsuleSize.SMALL -> 10f
            CapsuleSize.MEDIUM -> 11f
            CapsuleSize.LARGE -> 12f
        }
        if (style == CapsuleStyle.LIQUID_DROP) {
            return when (size) {
                CapsuleSize.SMALL -> CapsuleGeometry(
                    visualWidthDp = 22,
                    visualHeightDp = 64,
                    windowWidthDp = 36,
                    windowHeightDp = 78,
                    cornerRadiusDp = 16f,
                    badgeSizeDp = badgeSize,
                    badgeTextSp = badgeTextSp,
                    edgeMarginDp = 0,
                )
                CapsuleSize.MEDIUM -> CapsuleGeometry(
                    visualWidthDp = 26,
                    visualHeightDp = 76,
                    windowWidthDp = 40,
                    windowHeightDp = 90,
                    cornerRadiusDp = 19f,
                    badgeSizeDp = badgeSize,
                    badgeTextSp = badgeTextSp,
                    edgeMarginDp = 0,
                )
                CapsuleSize.LARGE -> CapsuleGeometry(
                    visualWidthDp = 30,
                    visualHeightDp = 88,
                    windowWidthDp = 44,
                    windowHeightDp = 102,
                    cornerRadiusDp = 22f,
                    badgeSizeDp = badgeSize,
                    badgeTextSp = badgeTextSp,
                    edgeMarginDp = 0,
                )
            }
        }
        val d = size.diameterDp
        val padded = max(MIN_FLOATING_TOUCH_DP, d + SHADOW_BLEED_MARGIN_DP * 2)
        return CapsuleGeometry(
            visualWidthDp = d,
            visualHeightDp = d,
            windowWidthDp = padded,
            windowHeightDp = padded,
            cornerRadiusDp = d / 2f,
            badgeSizeDp = badgeSize,
            badgeTextSp = badgeTextSp,
            edgeMarginDp = 0,
        )
    }
}

/**
 * Pure state machine governing idle auto-dimming (3.8s idle -> 40% opacity, instant wake).
 */
object CapsuleIdleFadePolicy {
    const val IDLE_DELAY_MS = 3_800L
    const val ACTIVE_ALPHA = 0.96f
    const val IDLE_ALPHA = 0.40f
    const val FADE_OUT_MS = 420L
    const val FADE_IN_MS = 160L

    fun shouldStayAwake(
        autoFade: Boolean,
        signal: CapsuleSignal,
        expanded: Boolean,
        interacting: Boolean,
        arcOpen: Boolean,
    ): Boolean = !autoFade || signal == CapsuleSignal.ATTENTION || expanded || interacting || arcOpen

    fun shouldDimAt(
        autoFade: Boolean,
        signal: CapsuleSignal,
        expanded: Boolean,
        interacting: Boolean,
        arcOpen: Boolean,
        lastActivityMs: Long,
        nowMs: Long,
    ): Boolean {
        if (shouldStayAwake(autoFade, signal, expanded, interacting, arcOpen)) return false
        return nowMs - lastActivityMs >= IDLE_DELAY_MS
    }

    fun targetAlpha(
        autoFade: Boolean,
        dimmed: Boolean,
        signal: CapsuleSignal,
        expanded: Boolean,
        interacting: Boolean,
        arcOpen: Boolean,
    ): Float = if (shouldStayAwake(autoFade, signal, expanded, interacting, arcOpen) || !dimmed) {
        ACTIVE_ALPHA
    } else {
        IDLE_ALPHA
    }

    fun remainingDelayMs(lastActivityMs: Long, nowMs: Long): Long =
        (IDLE_DELAY_MS - (nowMs - lastActivityMs)).coerceAtLeast(0L)

    fun transitionDurationMs(toDimmed: Boolean, animationsEnabled: Boolean): Long {
        if (!animationsEnabled) return 0L
        return if (toDimmed) FADE_OUT_MS else FADE_IN_MS
    }
}
