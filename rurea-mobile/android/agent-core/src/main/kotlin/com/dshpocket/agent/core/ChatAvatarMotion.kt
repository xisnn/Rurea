package com.dshpocket.agent.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** What the assistant is doing, as the avatar on the chat page shows it. */
enum class AvatarMood(val wire: String) {
    IDLE("idle"),
    THINKING("thinking"),
    REPLYING("replying"),
    /** Something waits for the user: an approval or a hand-over. */
    WAITING("waiting"),
    /** Like [IDLE], and coming here from any other mood means that an answer has just been finished. */
    DONE("done");

    internal val calm get() = this == IDLE || this == DONE

    companion object {
        fun fromWire(value: String?) = entries.firstOrNull { it.wire == value } ?: IDLE
    }
}

/** How the head sits in one frame. Degrees, and pixels of the sketch picture (see [SketchRig]). */
class AvatarPose {
    var tilt = 0f
    /** Looks to one side, about -1..1. */
    var turn = 0f
    /** Down is positive. */
    var down = 0f
    /** How far the hair is behind the head. */
    var late = 0f
    var mouth = 1f
    /** The closed mouth is a picture of its own. */
    var quiet = true
    var shut = false
    var breath = 0f
    /** A jump of the whole disc, 0..1. */
    var hop = 0f
    /** How much the disc is pressed flat before and after a jump, 0..1. */
    var squash = 0f
    var clock = 0f
}

/**
 * A small drawing beside the avatar that pops up, holds still and fades. Lengths are units of which
 * the disc's radius has [ChatAvatarMotion.DISC]; (0, 0) is the disc's centre.
 */
class AvatarMark internal constructor(
    val kind: Kind,
    val x: Float,
    val y: Float,
    val size: Float,
    val turn: Float = 0f,
    delay: Float = 0f,
    internal var life: Float = 1.7f,
) {
    enum class Kind { FLOWER, STAR, TICKS, DOT, CALL }

    internal var age = -delay
    /** Grows past its full size and springs back. */
    val scale get() = max(0f, flick(age))
    val alpha get() = if (age < 0f) 0f else 1f - ramp(life - FADE, life, age)
    internal val still get() = age > GROW && age < life - FADE
    /** Seconds until it changes again. */
    internal val rest get() = if (age < 0f) -age else life - FADE - age

    companion object {
        internal const val GROW = 0.55f
        internal const val FADE = 0.3f
    }
}

/**
 * Moves the avatar from pose to pose like a hand-drawn sticker: a flick, a little too far, then held.
 * Between two poses nothing has to be drawn except the ring, which is redrawn now and then as if by hand.
 *
 * With a [face] it keeps its joy for the finished answer: it only blinks while nothing happens, speaks calmly
 * and then jumps for joy. A painted picture cannot blink, so it goes on changing its pose.
 */
class ChatAvatarMotion(private val random: Random = Random.Default) {
    val pose = AvatarPose()
    private val shown = ArrayList<AvatarMark>()
    val marks: List<AvatarMark> get() = shown
    /** Which of the [DRAWINGS] versions of the ring is shown. */
    var drawing = 0
        private set
    /** Where the short stroke outside the ring sits, in degrees. */
    val sweep get() = sweeping.value
    /** Turn of the "!" while something waits, in degrees. */
    val nudge get() = if (nudged in 0f..0.9f) 15f * sin(nudged * 21f) * exp(-nudged * 4.5f) else 0f
    var mood = AvatarMood.IDLE
        private set
    /** Nobody has touched the page for a while: go back to the middle and stop. */
    var resting = false
        set(value) {
            if (value && !field) { queue.clear(); leaps.clear(); joy = 0f; next = 0f }
            field = value
        }
    /** Whether a face is drawn that breathes, blinks and talks, or a painted picture. */
    var face = false

    private val tilt = Flick()
    private val turn = Flick()
    private val lift = Flick()
    private val sweeping = Flick().apply { jump(-35f) }
    private val queue = ArrayDeque<FloatArray>()
    /** Heights of the jumps still to come. */
    private val leaps = ArrayDeque<Float>()
    private var clock = 0f
    /** Breath, loose hair and the ring follow a clock of their own, which runs down when resting. */
    private var airClock = 0f
    private var air = 1f
    private var next = 0.9f
    private var joy = 0f
    private var hopped = 9f
    private var high = LOW_HOP
    private var springy = false
    private var nudged = 9f
    private var blinked = 9f
    private var blinkAt = 1.6f
    private var closed = 0f
    private var mouth = 0f
    private var level = 0f
    private var trail = 0f
    private var trailSpeed = 0f

    fun setMood(value: AvatarMood) {
        if (value == mood) return
        val wasCalm = mood.calm
        mood = value
        if (wasCalm && value.calm) return
        queue.clear()
        leaps.clear()
        joy = 0f
        next = 0f
        // What belonged to the last mood makes room for the signs of this one.
        shown.removeAll { it.age <= 0f }
        for (mark in shown) mark.life = min(mark.life, mark.age + AvatarMark.FADE)
        if (value == AvatarMood.WAITING) call()
        if (value == AvatarMood.DONE) cheer()
    }

    /** The user tapped it. */
    fun poke() {
        joy = 1.5f
        leaps.clear()
        if (face) leap(0.85f) else strike(if (tilt.to < 0f) 8f else -8f, 0f, -8f)
        for (side in SIDES) ticks(side)
        pop(AvatarMark.Kind.FLOWER)
        next = 1.1f
        queue.clear()
        if (!face) queue.add(floatArrayOf(0f, 0f, 1.4f))
    }

    /** One still pose for this mood, for a phone with animations off. */
    fun still() {
        val angle = when (mood) { AvatarMood.THINKING -> 6f; AvatarMood.WAITING -> -5f; else -> 0f }
        tilt.jump(angle); turn.jump(0f); lift.jump(0f)
        trail = angle; trailSpeed = 0f; nudged = 9f; hopped = 9f; blinked = 9f; joy = 0f; closed = 0f; level = 0f
        mouth = if (mood == AvatarMood.REPLYING) 0.8f else 0f
        queue.clear()
        leaps.clear()
        next = 0f
        shown.clear()
        if (mood == AvatarMood.THINKING) dots()
        if (mood == AvatarMood.WAITING) call()
        nudged = 9f
        for (mark in shown) mark.age = 1f
        drawing = 0
        settle(0f)
        pose.breath = 0f
    }

    fun step(seconds: Float) {
        // The next pose starts on time even when frames are far apart.
        var left = seconds
        while (left > 0f) {
            val dt = min(left, 0.05f)
            advance(dt)
            left -= dt
        }
    }

    private fun advance(dt: Float) {
        clock += dt
        air += ((if (resting) 0f else 1f) - air) * min(1f, dt * 3f)
        if (resting && air < 0.02f) air = 0f
        airClock += dt * air
        next -= dt
        if (next <= 0f) {
            val queued = queue.removeFirstOrNull()
            if (queued != null) {
                strike(queued[0], queued[1])
                next = queued[2]
            } else decide()
        }
        if (clock > blinkAt) {
            blinked = 0f
            blinkAt = clock + if (random.nextFloat() < 0.2f) 0.32f else between(2.2f, 4.8f)
        }
        blinked += dt; joy -= dt; hopped += dt; nudged += dt
        if (hopped >= HOP) leaps.removeFirstOrNull()?.let(::leap)
        tilt.step(dt); turn.step(dt); lift.step(dt); sweeping.step(dt)
        var left = dt
        while (left > 0f) {
            val h = min(left, 0.008f)
            trailSpeed += (120f * (tilt.value - trail) - 5.2f * trailSpeed) * h
            trail += trailSpeed * h
            left -= h
        }
        drawing = (airClock * DRAWINGS_PER_SECOND).toInt() % DRAWINGS
        shown.forEach { it.age += dt }
        shown.removeAll { it.age > it.life }
        settle(dt)
    }

    private fun settle(dt: Float) {
        val replying = mood == AvatarMood.REPLYING
        val smiling = joy > 0f
        if (dt > 0f) {
            level += (mumble() - level) * min(1f, dt * 22f)
            mouth += ((if (replying) 0.1f + 1.05f * level else if (smiling) 1f else 0f) - mouth) * min(1f, dt * if (replying) 30f else 16f)
            closed += ((if (smiling) 1f else 0f) - closed) * min(1f, dt * 22f)
        }
        val blink = ramp(0f, 0.06f, blinked) * (1f - ramp(0.1f, 0.17f, blinked))
        pose.hop = high * arch(hopped / HOP)
        pose.squash = if (springy) high * max(arch(hopped / CROUCH + 1f), 0.8f * arch((hopped - HOP) / LAND)) else 0f
        pose.tilt = tilt.value
        pose.turn = turn.value
        pose.breath = sin(airClock * 1.9f)
        pose.down = lift.value + 1.6f * pose.breath - 7f * level
        pose.late = (trail - tilt.value).coerceIn(-14f, 14f)
        pose.quiet = mouth < 0.26f
        pose.mouth = mouth.coerceIn(0.42f, 1.14f)
        pose.shut = max(closed, blink) > 0.5f
        pose.clock = airClock
    }

    /** Up and down again while [part] goes from 0 to 1. */
    private fun arch(part: Float) = if (part > 0f && part < 1f) sin(part * PI.toFloat()) else 0f

    /** Text has no loudness, so the mouth says words of an even rhythm. */
    private fun mumble(): Float {
        if (mood != AvatarMood.REPLYING || resting) return 0f
        if (sin(clock * 2.1f) + sin(clock * 1.27f + 1f) <= -0.75f) return 0f
        return (0.28f + 0.5f * abs(sin(clock * 9.3f)) * (0.6f + 0.4f * sin(clock * 3.7f)) + 0.25f * sin(clock * 15.1f)).coerceIn(0f, 1f)
    }

    /**
     * How long the picture stays as it is. Around a painted one only the marks and the ring move.
     * At rest a [face] waits for its next blink; [FOREVER] means that nothing will change any more.
     */
    fun delayMs(): Long {
        val swinging = !(tilt.settled && turn.settled && lift.settled && sweeping.settled)
        val hairSwings = face && (abs(trail - tilt.value) > 0.3f || abs(trailSpeed) > 3f)
        val drawn = shown.any { it.age >= 0f && !it.still }
        if (swinging || leaps.isNotEmpty() || hopped < HOP + (if (springy) LAND else 0f) || nudged < 0.9f) return FAST_MS
        if (drawn || hairSwings) return TALK_MS
        if (face && (blinked < 0.2f || abs(closed - (if (joy > 0f) 1f else 0f)) > 0.02f || (mood == AvatarMood.REPLYING && !resting))) return TALK_MS
        val centred = tilt.to == 0f && turn.to == 0f && lift.to == 0f
        if (resting && centred && shown.all { it.life == Float.MAX_VALUE }) return when {
            !face -> FOREVER
            air > 0f -> BREATH_MS
            else -> max(FAST_MS, ((blinkAt - clock) * 1000f).toLong() + 1)
        }
        if (face) return BREATH_MS
        var wait = min(next, (1f - (airClock * DRAWINGS_PER_SECOND) % 1f) / DRAWINGS_PER_SECOND)
        for (mark in shown) wait = min(wait, mark.rest)
        return max(FAST_MS, (wait * 1000f).toLong() + 1)
    }

    /** Picks the next pose of this mood and how long it is held. */
    private fun decide() {
        if (resting || face && mood.calm) {
            tilt.to = 0f; turn.to = 0f; lift.to = 0f
            next = 1f
            return
        }
        when (mood) {
            AvatarMood.IDLE, AvatarMood.DONE -> if (random.nextFloat() < 0.4f) {
                val first = if (tilt.to < 0f) 7f else -7f
                joy = between(1.7f, 2.3f)
                strike(first, 0f)
                pop(if (random.nextFloat() < 0.6f) AvatarMark.Kind.FLOWER else AvatarMark.Kind.STAR)
                next = 0.62f
                queue.add(floatArrayOf(-first, 0f, 0.62f))
                queue.add(floatArrayOf(first, 0f, 0.8f))
                queue.add(floatArrayOf(0f, 0f, between(1.8f, 3f)))
            } else {
                strike(between(-6f, 6f), between(-1f, 1f))
                next = between(1.8f, 3.2f)
            }
            AvatarMood.THINKING -> {
                strike(if (tilt.to > 6f) 4f else 9f, 1.2f, -5f, calm = true)
                sweeping.to += 80f
                dots()
                next = between(1.75f, 2f)
            }
            AvatarMood.REPLYING -> {
                val side = if (tilt.to <= 0f) 1f else -1f
                sweeping.to += 45f
                if (face) {
                    strike(side * between(2.5f, 5f), side * between(0.2f, 0.8f), calm = true)
                    ticks(side)
                    next = between(1f, 1.8f)
                    return
                }
                strike(side * between(3f, 8f), side * between(0.2f, 1f))
                next = between(0.75f, 1.45f)
                if (random.nextFloat() < 0.3f) {
                    joy = between(0.8f, 1.3f)
                    pop(if (random.nextFloat() < 0.5f) AvatarMark.Kind.FLOWER else AvatarMark.Kind.STAR)
                }
            }
            AvatarMood.WAITING -> {
                strike(if (tilt.to < -5f) -4f else -8f, 0.5f, -4f, calm = true)
                nudged = 0f
                next = between(2.4f, 3.2f)
            }
        }
    }

    private fun strike(angle: Float, side: Float, down: Float = 0f, calm: Boolean = false) {
        val from = tilt.to
        tilt.to = angle
        turn.to = side
        lift.to = down
        if (calm || abs(angle - from) <= 5f) return
        hopped = 0f
        high = LOW_HOP
        springy = false
        ticks(if (angle < from) -1f else 1f)
    }

    /** Crouches, jumps and leans over to the other side on the way. */
    private fun leap(height: Float) {
        val side = if (tilt.to < 0f) 1f else -1f
        hopped = -CROUCH
        high = height
        springy = true
        tilt.to = side * (3f + 5f * height)
        turn.to = side * 0.4f
        lift.to = -4f * height
        if (height > 0.5f) ticks(side)
    }

    /** The answer is there: a smile and flowers on both sides, and a few jumps from a [face]. */
    private fun cheer() {
        sweeping.to += 90f
        val apart = if (face) 0.24f else 0.11f
        SPOTS.forEachIndexed { i, spot ->
            shown.add(AvatarMark(if (i == 1) AvatarMark.Kind.STAR else AvatarMark.Kind.FLOWER, spot[0], spot[1], if (i == 1) 6f else 7.4f - i, between(-0.4f, 0.4f), i * apart, 2f))
        }
        if (face) {
            leap(1f)
            leaps.addAll(LEAPS)
            next = (LEAPS.size + 1) * (CROUCH + HOP) + LAND
            joy = next + 0.4f
            return
        }
        joy = 1.9f
        strike(if (tilt.to < 0f) 8f else -8f, 0f, -6f)
        next = 0.62f
        queue.add(floatArrayOf(-tilt.to, 0f, 0.7f))
        queue.add(floatArrayOf(0f, 0f, 2.2f))
    }

    private fun pop(kind: AvatarMark.Kind) {
        val free = SPOTS.filter { spot -> shown.none { it.kind != AvatarMark.Kind.TICKS && it.x == spot[0] && it.y == spot[1] } }
        val (x, y) = free.randomOrNull(random) ?: return
        shown.add(AvatarMark(kind, x, y, between(6f, 7.4f), between(-0.4f, 0.4f), 0.05f, between(1.9f, 2.6f)))
    }

    /** Three strokes that point away from the head. [turn] is the side, -1 or 1. */
    private fun ticks(side: Float) {
        if (shown.any { it.kind == AvatarMark.Kind.TICKS && it.turn == side && it.age < 0.4f }) return
        shown.add(AvatarMark(AvatarMark.Kind.TICKS, 0f, 0f, 1f, side, 0f, 0.85f))
    }

    private fun dots() {
        for (i in 0..2) shown.add(AvatarMark(AvatarMark.Kind.DOT, 38f + i * 7.6f, -24f - i * 3.6f, 2.1f + i * 0.5f, 0f, i * 0.2f, 1.6f))
    }

    private fun call() {
        shown.add(AvatarMark(AvatarMark.Kind.CALL, 47f, -17f, 9f, 0f, 0.05f, Float.MAX_VALUE))
        nudged = -0.35f
    }

    private fun between(from: Float, to: Float) = from + random.nextFloat() * (to - from)

    /** A value that flicks to each new target and holds it. */
    private class Flick {
        var value = 0f
        var to = 0f
        private var speed = 0f
        val settled get() = abs(value - to) < 0.12f && abs(speed) < 2.5f

        fun step(dt: Float) {
            var left = dt
            while (left > 0f) {
                val h = min(left, 0.008f)
                speed += ((FLICK_DAMPING * FLICK_DAMPING + FLICK_SPEED * FLICK_SPEED) * (to - value) - 2f * FLICK_DAMPING * speed) * h
                value += speed * h
                left -= h
            }
        }

        fun jump(target: Float) { value = target; to = target; speed = 0f }
    }

    companion object {
        /** Radius of the disc in units. */
        const val DISC = 32f
        /** Everything drawn stays within this many units of the centre, sideways and up or down. */
        const val REACH_X = 59f
        const val REACH_Y = 40f
        const val DRAWINGS = 3
        const val FAST_MS = 16L
        const val TALK_MS = 32L
        const val BREATH_MS = 48L
        const val FOREVER = Long.MAX_VALUE
        private const val DRAWINGS_PER_SECOND = 2.4f
        private const val HOP = 0.3f
        private const val CROUCH = 0.1f
        private const val LAND = 0.14f
        /** A hop from pose to pose, next to a jump for joy of 1. */
        private const val LOW_HOP = 0.37f
        /** The jumps after the first one, lower and lower. */
        private val LEAPS = listOf(0.9f, 0.75f, 0.45f)
        private val SIDES = floatArrayOf(-1f, 1f)
        /** Free places for flowers and stars, beside the ring. */
        private val SPOTS = listOf(floatArrayOf(-48f, -15f), floatArrayOf(47f, 13f), floatArrayOf(-47f, 13f), floatArrayOf(48f, -15f))
    }
}

private const val DAMP = 8.5f
private const val SPEED = 14f
