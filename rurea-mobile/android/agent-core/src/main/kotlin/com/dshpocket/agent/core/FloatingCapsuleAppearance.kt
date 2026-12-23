package com.dshpocket.agent.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.math.max

/**
 * Curated v3 all-star visual styles for the global floating capsule.
 * Legacy v1/v2 wire keys transparently map to the new default (`dot_matrix`), while `avatar` is preserved.
 */
enum class CapsuleStyle(val wire: String) {
    DOT_MATRIX("dot_matrix"),
    PEEK_RUREA("peek_rurea"),
    PEEK_HOTARU("peek_hotaru"),
    PEEK_CAT("peek_cat"),
    AVATAR("avatar"),
    ;

    val isEdgeDocked: Boolean get() = this != AVATAR

    val isPeekCharacter: Boolean
        get() = this == PEEK_RUREA || this == PEEK_HOTARU || this == PEEK_CAT

    companion object {
        private val LEGACY_ALIASES = mapOf(
            "orb" to DOT_MATRIX,
            "star_core" to DOT_MATRIX,
            "edge_tab" to DOT_MATRIX,
            "liquid_drop" to DOT_MATRIX,
            "glass_cloud" to DOT_MATRIX,
            "origami_feather" to DOT_MATRIX,
        )

        fun fromWire(raw: String?): CapsuleStyle =
            fromWireStrict(raw) ?: DOT_MATRIX

        fun fromWireStrict(raw: String?): CapsuleStyle? {
            val key = raw?.trim()?.lowercase().orEmpty()
            if (key.isEmpty()) return null
            return entries.firstOrNull { it.wire == key } ?: LEGACY_ALIASES[key]
        }
    }
}

/**
 * Three-tier refined floating capsule size scale (compact / standard / prominent).
 * [diameterDp] reflects the airy circular avatar orb scale (36 / 44 / 52dp), while
 * dot-matrix and peek styles compute bespoke compact proportions per tier.
 */
enum class CapsuleSize(val wire: String, val diameterDp: Int) {
    SMALL("small", 36),
    MEDIUM("medium", 44),
    LARGE("large", 52),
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
 * Four elastic morph modes for the default `dot_matrix` (Jade Porcelain Dot-Matrix) capsule.
 */
enum class CapsuleMorphMode(val wire: String) {
    DORMANT("dormant"),
    RUNNING("running"),
    TRAY("tray"),
    VOICE("voice"),
    ;

    companion object {
        fun resolve(
            signal: CapsuleSignal,
            trayCount: Int,
            usingVoice: Boolean,
        ): CapsuleMorphMode = when {
            usingVoice -> VOICE
            signal == CapsuleSignal.ATTENTION || signal == CapsuleSignal.RUNNING -> RUNNING
            trayCount > 0 -> TRAY
            else -> DORMANT
        }

        fun fromWire(raw: String?): CapsuleMorphMode {
            val key = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.wire == key } ?: DORMANT
        }
    }
}

/**
 * Four sprite poses for edge-peeking character styles (`peek_rurea`, `peek_hotaru`, `peek_cat`).
 */
enum class CapsulePeekPose(val wire: String) {
    IDLE("idle"),
    ACTIVE("active"),
    ALERT("alert"),
    DRAG("drag"),
    ;

    companion object {
        fun resolve(
            signal: CapsuleSignal,
            idleDimmed: Boolean,
            interacting: Boolean,
            expanded: Boolean,
            dragging: Boolean = false,
        ): CapsulePeekPose = when {
            dragging -> DRAG
            signal == CapsuleSignal.ATTENTION || signal == CapsuleSignal.RUNNING -> ALERT
            idleDimmed && !interacting && !expanded -> IDLE
            else -> ACTIVE
        }

        fun fromWire(raw: String?): CapsulePeekPose {
            val key = raw?.trim()?.lowercase().orEmpty()
            return entries.firstOrNull { it.wire == key } ?: ACTIVE
        }
    }
}

/**
 * Persisted floating capsule appearance settings with backward-compatible defaults.
 */
data class FloatingCapsuleAppearance(
    val style: CapsuleStyle = CapsuleStyle.DOT_MATRIX,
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
                CapsuleStyle.DOT_MATRIX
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
 * Pure dp geometry derived from [CapsuleStyle], [CapsuleSize], and active state.
 * Overlay windows always keep at least [CapsuleMetrics.MIN_FLOATING_TOUCH_DP] (44dp)
 * in both dimensions while keeping the rendered visual footprint refined and compact.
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
    const val PEEK_DRAG_TILT_PAD_X_DP = 20
    const val PEEK_DRAG_TILT_PAD_Y_DP = 14
    const val PEEK_MARGIN_DP = 6

    fun compute(
        style: CapsuleStyle,
        size: CapsuleSize,
        morphMode: CapsuleMorphMode = CapsuleMorphMode.DORMANT,
        peekPose: CapsulePeekPose = CapsulePeekPose.ACTIVE,
    ): CapsuleGeometry {
        val badgeSize = when (size) {
            CapsuleSize.SMALL -> 16
            CapsuleSize.MEDIUM -> 17
            CapsuleSize.LARGE -> 19
        }
        val badgeTextSp = when (size) {
            CapsuleSize.SMALL -> 9.5f
            CapsuleSize.MEDIUM -> 10.5f
            CapsuleSize.LARGE -> 11.5f
        }

        if (style == CapsuleStyle.DOT_MATRIX) {
            val (vw, vh, r) = when (morphMode) {
                CapsuleMorphMode.DORMANT -> when (size) {
                    CapsuleSize.SMALL -> Triple(30, 24, 12f)
                    CapsuleSize.MEDIUM -> Triple(36, 28, 14f)
                    CapsuleSize.LARGE -> Triple(42, 34, 17f)
                }
                CapsuleMorphMode.RUNNING -> when (size) {
                    CapsuleSize.SMALL -> Triple(68, 26, 13f)
                    CapsuleSize.MEDIUM -> Triple(80, 30, 15f)
                    CapsuleSize.LARGE -> Triple(92, 34, 17f)
                }
                CapsuleMorphMode.TRAY -> when (size) {
                    CapsuleSize.SMALL -> Triple(66, 40, 14f)
                    CapsuleSize.MEDIUM -> Triple(76, 46, 16f)
                    CapsuleSize.LARGE -> Triple(86, 52, 18f)
                }
                CapsuleMorphMode.VOICE -> when (size) {
                    CapsuleSize.SMALL -> Triple(70, 28, 14f)
                    CapsuleSize.MEDIUM -> Triple(82, 32, 16f)
                    CapsuleSize.LARGE -> Triple(94, 36, 18f)
                }
            }
            val winW = max(MIN_FLOATING_TOUCH_DP, vw + 10)
            val winH = max(MIN_FLOATING_TOUCH_DP, vh + SHADOW_BLEED_MARGIN_DP * 2)
            return CapsuleGeometry(
                visualWidthDp = vw,
                visualHeightDp = vh,
                windowWidthDp = winW,
                windowHeightDp = winH,
                cornerRadiusDp = r,
                badgeSizeDp = badgeSize,
                badgeTextSp = badgeTextSp,
                edgeMarginDp = 0,
            )
        }

        if (style.isPeekCharacter) {
            if (peekPose == CapsulePeekPose.DRAG) {
                val (vw, vh) = when (size) {
                    CapsuleSize.SMALL -> 48 to 60
                    CapsuleSize.MEDIUM -> 56 to 70
                    CapsuleSize.LARGE -> 64 to 80
                }
                val winW = max(MIN_FLOATING_TOUCH_DP, vw + PEEK_DRAG_TILT_PAD_X_DP * 2)
                val winH = max(MIN_FLOATING_TOUCH_DP, vh + PEEK_DRAG_TILT_PAD_Y_DP * 2)
                return CapsuleGeometry(
                    visualWidthDp = vw,
                    visualHeightDp = vh,
                    windowWidthDp = winW,
                    windowHeightDp = winH,
                    cornerRadiusDp = vh / 2f,
                    badgeSizeDp = badgeSize,
                    badgeTextSp = badgeTextSp,
                    edgeMarginDp = 0,
                )
            }
            val (vw, vh) = if (peekPose == CapsulePeekPose.IDLE) {
                when (size) {
                    CapsuleSize.SMALL -> 20 to 40
                    CapsuleSize.MEDIUM -> 23 to 46
                    CapsuleSize.LARGE -> 26 to 54
                }
            } else {
                when (size) {
                    CapsuleSize.SMALL -> 36 to 46
                    CapsuleSize.MEDIUM -> 44 to 54
                    CapsuleSize.LARGE -> 52 to 64
                }
            }
            val winW = max(MIN_FLOATING_TOUCH_DP, vw + PEEK_MARGIN_DP)
            val winH = max(MIN_FLOATING_TOUCH_DP, vh + PEEK_MARGIN_DP)
            return CapsuleGeometry(
                visualWidthDp = vw,
                visualHeightDp = vh,
                windowWidthDp = winW,
                windowHeightDp = winH,
                cornerRadiusDp = vh / 2f,
                badgeSizeDp = badgeSize,
                badgeTextSp = badgeTextSp,
                edgeMarginDp = 0,
            )
        }

        // AVATAR: airy floating orb (36 / 44 / 52dp) with generous shadow bleed margin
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

/** Visible height of an awake docked pet. All pet motion is designed for [PET_DESIGN_HEIGHT_DP] and scaled by this. */
fun petHeightDp(style: CapsuleStyle, size: CapsuleSize): Int =
    CapsuleMetrics.compute(style, size, peekPose = CapsulePeekPose.ACTIVE).visualHeightDp

const val PET_DESIGN_HEIGHT_DP = 54f

/**
 * Pure state machine governing idle auto-dimming (3.8s idle -> 40% opacity, instant wake).
 * A pet stays up longer, because everything it does by itself happens before it falls asleep.
 */
object CapsuleIdleFadePolicy {
    const val IDLE_DELAY_MS = 3_800L
    const val PEEK_IDLE_DELAY_MS = 12_000L
    const val ACTIVE_ALPHA = 0.98f
    const val IDLE_ALPHA = 0.40f
    const val PEEK_IDLE_ALPHA = 0.60f
    const val FADE_OUT_MS = 420L
    const val FADE_IN_MS = 160L

    fun idleAlphaFor(style: CapsuleStyle): Float =
        if (style.isPeekCharacter) PEEK_IDLE_ALPHA else IDLE_ALPHA

    fun idleDelayMsFor(style: CapsuleStyle): Long =
        if (style.isPeekCharacter) PEEK_IDLE_DELAY_MS else IDLE_DELAY_MS

    fun shouldStayAwake(
        autoFade: Boolean,
        signal: CapsuleSignal,
        expanded: Boolean,
        interacting: Boolean,
    ): Boolean = !autoFade ||
        signal == CapsuleSignal.ATTENTION ||
        signal == CapsuleSignal.RUNNING ||
        expanded ||
        interacting

    fun shouldDimAt(
        autoFade: Boolean,
        signal: CapsuleSignal,
        expanded: Boolean,
        interacting: Boolean,
        lastActivityMs: Long,
        nowMs: Long,
        style: CapsuleStyle = CapsuleStyle.DOT_MATRIX,
    ): Boolean {
        if (shouldStayAwake(autoFade, signal, expanded, interacting)) return false
        return nowMs - lastActivityMs >= idleDelayMsFor(style)
    }

    fun targetAlpha(
        autoFade: Boolean,
        dimmed: Boolean,
        signal: CapsuleSignal,
        expanded: Boolean,
        interacting: Boolean,
        style: CapsuleStyle = CapsuleStyle.DOT_MATRIX,
    ): Float = if (shouldStayAwake(autoFade, signal, expanded, interacting) || !dimmed) {
        ACTIVE_ALPHA
    } else {
        idleAlphaFor(style)
    }

    fun remainingDelayMs(lastActivityMs: Long, nowMs: Long, style: CapsuleStyle = CapsuleStyle.DOT_MATRIX): Long =
        (idleDelayMsFor(style) - (nowMs - lastActivityMs)).coerceAtLeast(0L)

    fun transitionDurationMs(toDimmed: Boolean, animationsEnabled: Boolean): Long {
        if (!animationsEnabled) return 0L
        return if (toDimmed) FADE_OUT_MS else FADE_IN_MS
    }
}
