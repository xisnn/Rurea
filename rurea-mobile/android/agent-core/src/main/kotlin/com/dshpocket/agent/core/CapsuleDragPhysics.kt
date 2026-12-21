package com.dshpocket.agent.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * Pure-JVM physics & motion policy for the desktop pet drag pendulum tilt,
 * horizontal facing hysteresis, release snap-glide, landing edge squish, and
 * press/poke Q-bounce.
 *
 * All motion durations collapse to 0ms and angles/scales lock to neutral when
 * `animationsEnabled == false` (respecting Android's reduced-motion setting).
 */
object CapsuleDragPhysics {
    const val MAX_TILT_DEG = 13.5f
    const val VELOCITY_TO_TILT_DEG_PER_DP_SEC = 0.024f
    const val PENDULUM_PIVOT_Y_FRACTION = 0.16f
    const val SPRING_STIFFNESS = 190f
    const val SPRING_DAMPING = 18.5f
    const val SETTLE_ANGLE_EPS = 0.18f
    const val SETTLE_VEL_EPS = 1.2f
    const val FACING_SWITCH_VELOCITY_DP_SEC = 180f

    const val SNAP_GLIDE_MIN_MS = 160L
    const val SNAP_GLIDE_MAX_MS = 270L
    const val LANDING_SQUISH_MS = 210L
    const val POKE_PRESS_MS = 90L
    const val POKE_RELEASE_MS = 200L

    data class PendulumState(
        val angleDeg: Float = 0f,
        val angularVelocityDegPerSec: Float = 0f,
    ) {
        fun isSettled(targetDeg: Float = 0f): Boolean =
            abs(angleDeg - targetDeg) <= SETTLE_ANGLE_EPS &&
                abs(angularVelocityDegPerSec) <= SETTLE_VEL_EPS
    }

    data class Scale2D(
        val scaleX: Float = 1f,
        val scaleY: Float = 1f,
    )

    /**
     * Maps horizontal drag speed (dp/s) to target pendulum tilt angle in degrees.
     * Moving right (vx > 0) produces positive (clockwise) rotation around the top
     * collar pivot so the lower body and dangling feet naturally trail to the left.
     */
    fun targetTiltDeg(velocityXDpPerSec: Float, animationsEnabled: Boolean): Float {
        if (!animationsEnabled || !velocityXDpPerSec.isFinite()) return 0f
        return (velocityXDpPerSec * VELOCITY_TO_TILT_DEG_PER_DP_SEC)
            .coerceIn(-MAX_TILT_DEG, MAX_TILT_DEG)
    }

    /**
     * Semi-implicit Euler step for a softly underdamped pendulum spring.
     * Clamps dt to [0.001, 0.05]s for frame-drop stability and hard-clamps angle
     * to [-MAX_TILT_DEG, +MAX_TILT_DEG] so the sprite never clips its overlay window.
     */
    fun stepPendulum(
        state: PendulumState,
        targetDeg: Float,
        dtSec: Float,
        animationsEnabled: Boolean,
    ): PendulumState {
        if (!animationsEnabled) return PendulumState(0f, 0f)
        val dt = dtSec.coerceIn(0.001f, 0.05f)
        val clampedTarget = targetDeg.coerceIn(-MAX_TILT_DEG, MAX_TILT_DEG)
        val accel = SPRING_STIFFNESS * (clampedTarget - state.angleDeg) -
            SPRING_DAMPING * state.angularVelocityDegPerSec
        var nextVel = state.angularVelocityDegPerSec + accel * dt
        var nextAngle = state.angleDeg + nextVel * dt
        if (nextAngle > MAX_TILT_DEG) {
            nextAngle = MAX_TILT_DEG
            if (nextVel > 0f) nextVel = 0f
        } else if (nextAngle < -MAX_TILT_DEG) {
            nextAngle = -MAX_TILT_DEG
            if (nextVel < 0f) nextVel = 0f
        }
        val result = PendulumState(nextAngle, nextVel)
        return if (result.isSettled(clampedTarget)) PendulumState(clampedTarget, 0f) else result
    }

    /**
     * Prevents rapid left/right flipping from micro finger jitter by requiring a
     * deliberate horizontal velocity above [FACING_SWITCH_VELOCITY_DP_SEC].
     */
    fun resolveFacingLeft(currentFacingLeft: Boolean, velocityXDpPerSec: Float): Boolean {
        if (!velocityXDpPerSec.isFinite()) return currentFacingLeft
        return when {
            velocityXDpPerSec <= -FACING_SWITCH_VELOCITY_DP_SEC -> true
            velocityXDpPerSec >= FACING_SWITCH_VELOCITY_DP_SEC -> false
            else -> currentFacingLeft
        }
    }

    fun snapGlideDurationMs(distanceDp: Float, screenWidthDp: Float, animationsEnabled: Boolean): Long {
        if (!animationsEnabled) return 0L
        val span = max(1f, screenWidthDp * 0.5f)
        val ratio = (abs(distanceDp) / span).coerceIn(0f, 1f)
        return (SNAP_GLIDE_MIN_MS + (SNAP_GLIDE_MAX_MS - SNAP_GLIDE_MIN_MS) * ratio).roundToLong()
    }

    fun landingBounceDurationMs(animationsEnabled: Boolean): Long =
        if (animationsEnabled) LANDING_SQUISH_MS else 0L

    fun pokePressDurationMs(animationsEnabled: Boolean): Long =
        if (animationsEnabled) POKE_PRESS_MS else 0L

    fun pokeReleaseDurationMs(animationsEnabled: Boolean): Long =
        if (animationsEnabled) POKE_RELEASE_MS else 0L

    /**
     * Gentle edge-landing Q-squish curve (progress 0 -> 1):
     * brief horizontal compression against the docked edge with matching vertical
     * stretch, followed by a tiny elastic rebound and clean settle at (1, 1).
     */
    fun landingSquishScale(progress: Float, animationsEnabled: Boolean): Scale2D {
        if (!animationsEnabled) return Scale2D(1f, 1f)
        val t = progress.coerceIn(0f, 1f)
        if (t <= 0f || t >= 1f) return Scale2D(1f, 1f)
        // Damped sine wave: starts at 0, dips to -1 near t=0.22, tiny rebound +0.28 near t=0.68, settles at 0.
        val envelope = (1f - t) * (1f - t)
        val wave = -sin(t * 2f * PI.toFloat()) * envelope
        val sx = (1f + 0.12f * wave).coerceIn(0.88f, 1.06f)
        val sy = (1f - 0.10f * wave).coerceIn(0.94f, 1.10f)
        return Scale2D(sx, sy)
    }

    /**
     * Cute poke / press target scale while finger is resting on the capsule.
     * Peek characters lean/squish slightly softer; dot_matrix/avatar stay restrained.
     */
    fun pokePressScale(style: CapsuleStyle, animationsEnabled: Boolean): Scale2D {
        if (!animationsEnabled) return Scale2D(1f, 1f)
        return if (style.isPeekCharacter) {
            Scale2D(scaleX = 1.07f, scaleY = 0.93f)
        } else {
            Scale2D(scaleX = 0.94f, scaleY = 0.94f)
        }
    }

    /**
     * Verifies that rotating a [visualWidthDp] x [visualHeightDp] sprite around its
     * top-center collar pivot by [MAX_TILT_DEG] fits comfortably inside [windowWidthDp].
     */
    fun maxRotatedHalfWidthDp(visualWidthDp: Int, visualHeightDp: Int): Float {
        val rad = MAX_TILT_DEG * PI.toFloat() / 180f
        val halfW = visualWidthDp / 2f
        val bottomDist = visualHeightDp * (1f - PENDULUM_PIVOT_Y_FRACTION)
        return halfW * cos(rad) + bottomDist * sin(rad)
    }
}
