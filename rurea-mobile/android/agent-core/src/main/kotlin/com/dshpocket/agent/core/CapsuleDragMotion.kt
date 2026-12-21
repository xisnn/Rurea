package com.dshpocket.agent.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Pure-JVM motion math for following the finger while the floating capsule is
 * dragged and for the spring glide back to a screen edge after release.
 *
 * Positions are pixels in one shared screen space and velocities are px/s, so
 * the same math drives both the drag stage overlay and the window fallback.
 * Every step is time based, so 60Hz and 120Hz displays feel the same.
 */
object CapsuleDragMotion {
    /** How long the lifted sprite takes to slide from where it was grabbed to under the finger. */
    const val GRAB_BLEND_MS = 110L

    /** The finger counts as resting once no move event arrived for this long. */
    const val IDLE_TILT_RELAX_AFTER_MS = 40L

    /** Exponential tilt relax rate; equals the former 0.8-per-frame decay at 60Hz. */
    const val TILT_RELAX_PER_SEC = 13.4f

    /** Release projection used to pick the docking edge and the resting height. */
    const val RELEASE_PROJECTION_X_SEC = 0.12f
    const val RELEASE_PROJECTION_Y_SEC = 0.08f
    const val MAX_RELEASE_SPEED_DP_SEC = 4200f

    const val GLIDE_STIFFNESS = 380f
    const val GLIDE_DAMPING_RATIO_X = 0.78f
    const val GLIDE_DAMPING_RATIO_Y = 1f
    const val GLIDE_MAX_MS = 700f
    const val LAND_DISTANCE_PX = 1.5f
    const val LAND_SPEED_PX_SEC = 60f

    /**
     * Remaining horizontal offset between the finger and the sprite centre.
     * Eases out (cubic) from [initialOffsetPx] to 0 over [durationMs] so the sprite
     * slides under the finger instead of jumping when it is lifted.
     */
    fun grabOffset(
        initialOffsetPx: Float,
        elapsedMs: Long,
        animationsEnabled: Boolean,
        durationMs: Long = GRAB_BLEND_MS,
    ): Float {
        if (!animationsEnabled || durationMs <= 0L || elapsedMs >= durationMs || !initialOffsetPx.isFinite()) return 0f
        if (elapsedMs <= 0L) return initialOffsetPx
        val remaining = 1f - elapsedMs.toFloat() / durationMs
        return initialOffsetPx * remaining * remaining * remaining
    }

    /** Multiplier applied to the target tilt each frame while the finger rests. */
    fun tiltRelaxFactor(dtSec: Float): Float {
        val dt = if (dtSec.isFinite()) dtSec.coerceIn(0f, 0.1f) else 0f
        return exp(-TILT_RELAX_PER_SEC * dt)
    }

    fun clampReleaseSpeed(pxPerSec: Float, density: Float): Float {
        if (!pxPerSec.isFinite()) return 0f
        val max = MAX_RELEASE_SPEED_DP_SEC * density.coerceAtLeast(1f)
        return pxPerSec.coerceIn(-max, max)
    }

    fun projected(positionPx: Float, velocityPxPerSec: Float, projectionSec: Float): Float =
        positionPx + velocityPxPerSec * projectionSec

    /** Release glide state; [x]/[y] are the sprite box top-left corner. */
    data class Glide(
        val x: Float,
        val y: Float,
        val vx: Float = 0f,
        val vy: Float = 0f,
        val elapsedMs: Float = 0f,
        val landed: Boolean = false,
    )

    /**
     * One semi-implicit Euler step of the release spring.
     *
     * Horizontal motion is slightly underdamped but stops on the docking wall
     * ([wallSign] -1 for the left edge, +1 for the right) instead of overshooting
     * it, so a fast fling visibly hits the edge. Vertical motion is critically
     * damped. The glide lands once the sprite rests on the wall at the target
     * height, or after [GLIDE_MAX_MS] at the latest.
     */
    fun stepGlide(state: Glide, targetX: Float, targetY: Float, wallSign: Int, dtSec: Float): Glide {
        if (state.landed) return state
        val dt = if (dtSec.isFinite()) dtSec.coerceIn(0.001f, 0.05f) else 1f / 60f
        val k = GLIDE_STIFFNESS
        val omega = sqrt(k)
        var vx = state.vx + (k * (targetX - state.x) - 2f * GLIDE_DAMPING_RATIO_X * omega * state.vx) * dt
        var x = state.x + vx * dt
        val vy = state.vy + (k * (targetY - state.y) - 2f * GLIDE_DAMPING_RATIO_Y * omega * state.vy) * dt
        val y = state.y + vy * dt
        val atWall = if (wallSign < 0) x <= targetX else x >= targetX
        if (atWall) {
            x = targetX
            vx = 0f
        }
        val elapsed = state.elapsedMs + dt * 1000f
        val restingY = abs(y - targetY) <= LAND_DISTANCE_PX && abs(vy) <= LAND_SPEED_PX_SEC
        return if ((atWall && restingY) || elapsed >= GLIDE_MAX_MS) {
            Glide(targetX, targetY, 0f, 0f, elapsed, landed = true)
        } else {
            Glide(x, y, vx, vy, elapsed, landed = false)
        }
    }
}
