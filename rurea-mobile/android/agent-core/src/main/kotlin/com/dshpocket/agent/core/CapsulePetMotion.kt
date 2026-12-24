package com.dshpocket.agent.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.random.Random

enum class PetEyes { OPEN, HAPPY, SQUEEZED, DIZZY }

/** Shape of the pet in one frame. Lengths are design dp (medium size), angles are degrees. */
class PetFrame {
    /** Towards the screen edge when positive, out into the screen when negative. */
    var x = 0f
    var y = 0f
    var scaleX = 1f
    var scaleY = 1f
    /** Lengthens the body below the head, which keeps its shape. Negative curls up. */
    var reach = 0f
    var tilt = 0f
    /** 0 is open, 1 is closed. */
    var blink = 0f
    var eyes = PetEyes.OPEN
    var ear = 0f
    /** Added to [ear] for the ear next to the screen edge. */
    var farEar = 0f
    var ornament = 0f
    var hair = 0f
    var hairPhase = 0f
    /** Extra swing of the legs while the pet is carried. */
    var bend = 0f
    /** How far the stretching picture has replaced the awake one. Styles without that picture ignore it, and the next three. */
    var picture = 0f
    /** 0 is a closed mouth, 1 a full yawn. */
    var yawn = 0f
    /** 0 is an arm hidden behind the head, 1 an arm stretched out. */
    var arm = 0f
    /** Small extra turn of that arm, in degrees. */
    var armTurn = 0f
    /** Loudness shown while listening. */
    var voice = 0f
    /** Seconds of motion, for effects that keep turning. */
    var clock = 0f

    internal fun reset() {
        x = 0f; y = 0f; scaleX = 1f; scaleY = 1f; reach = 0f; tilt = 0f; blink = 0f; eyes = PetEyes.OPEN
        ear = 0f; farEar = 0f; ornament = 0f; hair = 0f; hairPhase = 0f; bend = 0f; voice = 0f
        picture = 0f; yawn = 0f; arm = 0f; armTurn = 0f
    }
}

/** A small drawn effect. [out] is the distance from the screen edge, [y] is measured from the window's middle. */
class PetSpark internal constructor(
    val kind: Kind,
    var out: Float,
    var y: Float,
    private val outSpeed: Float,
    private var ySpeed: Float,
    private val gravity: Float,
    val size: Float,
    private val life: Float,
    private var age: Float = 0f,
    private val spin: Float = 0f,
) {
    enum class Kind { HEART, STAR, SNORE, FLOWER, TICKS }

    var turn = 0f
        private set

    /** 0..1 over its life; negative before it appears. */
    val progress: Float get() = age / life
    /** Size of a drawing that pops up where it stays: a little too big for a moment, then 1. */
    val pop: Float get() = flick(age)
    val alpha: Float get() = if (age < 0f) 0f else ramp(0f, 0.12f, progress) * (1f - ramp(0.62f, 1f, progress))

    internal fun step(dt: Float): Boolean {
        age += dt
        if (age < 0f) return true
        ySpeed += gravity * dt
        out += outSpeed * dt
        y += ySpeed * dt
        turn += spin * dt
        return age < life
    }
}

/**
 * Everything the desktop pet does by itself or when touched, as pure timing and numbers.
 *
 * It moves on its own for a while after it was touched, then holds still and only blinks or
 * fidgets now and then, so a pet left alone does not redraw the screen all day. [frameDelayMs]
 * tells the view when the next frame is worth drawing. Not thread-safe: main thread only.
 */
class CapsulePetMotion(private val random: Random = Random.Default) {
    private enum class Act(val seconds: Float) { LOOK(2.9f), SWAY(3f), POKE(1.5f), STRETCH(3.5f), SULK(3.9f) }

    val frame = PetFrame()
    private val activeSparks = ArrayList<PetSpark>()
    val sparks: List<PetSpark> get() = activeSparks

    /** The sprite to draw now. During a change it stays the old one until the pet is out of sight. */
    var pose = CapsulePeekPose.ACTIVE
        private set
    var lifted = false
        private set
    private var style = CapsuleStyle.PEEK_CAT
    private var nextPose: CapsulePeekPose? = null
    private var leaving = 0f
    private var emerging = SETTLED
    private var emergeFrom = 0f

    private var lastMs = Long.MIN_VALUE / 2
    private var clock = 0f
    private var calmAt = 0L
    private var ambient = 0f
    private var blinkAt = 0L
    private var twitchAt = 0L
    private var lookAt = 0L
    private var dreamAt = 0L
    private var dreamGap = DREAM_GAP_MS
    private var snoreAt = 0L
    private var blinking = SETTLED
    private var twitching = SETTLED
    private var landing = SETTLED

    private var act: Act? = null
    private var acting = 0f
    private var swayed = false
    /** Where the loose parts still hang while the head has already moved, in degrees. */
    private var trail = 0f
    private var trailSpeed = 0f
    private var trailing = false
    private var listening = false
    private var listen = 0f
    private var heard = 0f
    private var level = 0f

    private val turns = ArrayDeque<Long>()
    private var heading = 0f
    private var dizzy = 0f
    private var dizzyAt = 0L
    private var upset = false
    private var bend = 0f
    private var bendSpeed = 0f

    private val asleep get() = pose == CapsulePeekPose.IDLE

    /**
     * A pet that has just appeared: it peeks out from behind the edge. Its window also goes away
     * for a moment when an app changes page, and then it carries on with what it was doing.
     */
    fun reset(style: CapsuleStyle, pose: CapsulePeekPose, nowMs: Long) {
        val briefly = style == this.style && pose == this.pose && nextPose == null && !lifted && nowMs - lastMs < BRIEF_MS
        if (briefly) {
            lastMs = nowMs
            activeSparks.clear()
            emerge(from = HIDDEN)
            return
        }
        this.style = style
        this.pose = pose
        nextPose = null
        lifted = false
        listening = false
        listen = 0f; heard = 0f; level = 0f
        act = null
        landing = SETTLED; blinking = SETTLED; twitching = SETTLED
        emerge(from = HIDDEN)
        ambient = 0f
        calmDown()
        activeSparks.clear()
        lastMs = nowMs
        if (asleep) sleepFrom(nowMs) else stir(nowMs)
    }

    /** Changes the docked pose. A carried pet keeps its own pose until [land]. */
    fun setPose(target: CapsulePeekPose, nowMs: Long) {
        if (lifted || target == CapsulePeekPose.DRAG || target == (nextPose ?: pose)) return
        resume(nowMs)
        if (target == pose) {
            // Turned round before it was out of sight: come back from where it is.
            emerge(from = slide())
            nextPose = null
            stir(nowMs)
            return
        }
        if (target != CapsulePeekPose.IDLE) stir(nowMs)
        act = null
        if (asleep && target == CapsulePeekPose.ACTIVE) {
            // Woken by a finger: no time to hide first.
            nextPose = null
            pose = target
            activeSparks.clear()
            emerge(from = WAKE_SLIDE)
            return
        }
        nextPose = target
        leaving = 0f
    }

    /** Returns whether anything changed. */
    fun setListening(on: Boolean, nowMs: Long): Boolean {
        if (on == listening) return false
        resume(nowMs)
        listening = on
        heard = 0f
        if (on) act = null
        stir(nowMs)
        return true
    }

    fun voiceLevel(value: Float) {
        if (listening && value.isFinite()) heard = value.coerceIn(0f, 1f)
    }

    fun poke(nowMs: Long) {
        if (lifted) return
        start(Act.POKE, nowMs)
        calmDown()
        val face = spriteWidth() * 0.62f
        repeat(3) { i ->
            activeSparks += PetSpark(
                PetSpark.Kind.HEART, face + between(2f, 13f), between(-12f, -5f), between(1f, 5f), -between(9f, 14f), 0f,
                between(2f, 3.2f), between(1f, 1.4f), age = -0.12f * i,
            )
        }
    }

    fun stretch(nowMs: Long) {
        if (lifted || pose != CapsulePeekPose.ACTIVE) return
        // Half asleep again: the hearts of the poke that woke it would not fit.
        activeSparks.clear()
        start(Act.STRETCH, nowMs)
    }

    /**
     * The girls rock from side to side with smiling eyes. The cat lets its ears droop, dozes off and
     * pricks them up again. Each pose is reached in a flick and then held.
     */
    internal fun sway(nowMs: Long) {
        if (lifted || pose != CapsulePeekPose.ACTIVE) return
        // Unlike a touch this does not keep it lively for longer.
        resume(nowMs)
        act = Act.SWAY
        acting = 0f
        swayed = true
        if (style == CapsuleStyle.PEEK_CAT) {
            doodle(PetSpark.Kind.TICKS, beside = 4f, y = -19f, delay = 1.3f)
            doodle(PetSpark.Kind.STAR, beside = 8f, y = 4f, delay = 1.36f)
        } else {
            doodle(PetSpark.Kind.TICKS, beside = 3f, y = -20f, delay = 0.04f)
            doodle(PetSpark.Kind.FLOWER, beside = 3f, y = -8f, delay = 0.7f)
            doodle(PetSpark.Kind.FLOWER, beside = 6f, y = 7f, delay = 1.32f)
        }
    }

    /** A small drawing next to the head that stays where it pops up, like the ones around a sketch. */
    private fun doodle(kind: PetSpark.Kind, beside: Float, y: Float, delay: Float) {
        val size = when (kind) {
            PetSpark.Kind.TICKS -> 4.2f
            PetSpark.Kind.STAR -> 3.2f
            else -> between(2.8f, 3.4f)
        }
        // The window ends 6dp beside the widest pet.
        val out = min(spriteWidth() + beside + between(-1f, 1f), DOODLE_REACH - size)
        activeSparks += PetSpark(kind, out, y + between(-1.5f, 1.5f), 0f, 0f, 0f, size, 1.3f, age = -delay)
    }

    fun lift(nowMs: Long) {
        resume(nowMs)
        lifted = true
        pose = CapsulePeekPose.DRAG
        nextPose = null
        act = null
        emerging = SETTLED
        listening = false
        activeSparks.clear()
        turns.clear()
        heading = 0f
        bend = 0f; bendSpeed = 0f
        trail = 0f; trailSpeed = 0f; trailing = false
        stir(nowMs)
    }

    /** Counts quick changes of direction while carried: too many make it dizzy, a second time soon after makes it sulk. */
    fun swing(velocityXDpPerSec: Float, nowMs: Long) {
        // Already dizzy: only going on after that makes it angry.
        if (!lifted || dizzy > 0f || !velocityXDpPerSec.isFinite() || abs(velocityXDpPerSec) < SWING_SPEED) return
        val direction = sign(velocityXDpPerSec)
        if (direction == heading) return
        heading = direction
        turns.addLast(nowMs)
        while (nowMs - turns.first() > SWING_WINDOW_MS) turns.removeFirst()
        if (turns.size < SWING_TURNS) return
        turns.clear()
        if (dizzyAt != 0L && nowMs - dizzyAt < SULK_WINDOW_MS) upset = true
        dizzyAt = nowMs
        dizzy = DIZZY_SECONDS
    }

    fun land(target: CapsulePeekPose, bounce: Boolean, nowMs: Long) {
        if (!lifted) return
        resume(nowMs)
        lifted = false
        pose = target
        bend = 0f; bendSpeed = 0f
        stir(nowMs)
        if (!bounce) return
        landing = 0f
        if (upset) {
            calmDown()
            dizzyAt = 0L
            start(Act.SULK, nowMs)
        } else if (dizzy <= 0f) {
            repeat(5) {
                activeSparks += PetSpark(
                    PetSpark.Kind.STAR, 5f, between(-11f, 13f), between(9f, 28f), -between(2f, 20f), 35f,
                    between(0.9f, 1.8f), 0.7f, spin = 3f,
                )
            }
        }
    }

    private fun start(next: Act, nowMs: Long) {
        resume(nowMs)
        act = next
        acting = 0f
        stir(nowMs)
    }

    private fun calmDown() {
        dizzy = 0f
        upset = false
    }

    /** After a pause the first frame must not skip ahead. */
    private fun resume(nowMs: Long) {
        if (nowMs - lastMs > MAX_STEP_MS) lastMs = nowMs
    }

    private fun stir(nowMs: Long) {
        calmAt = nowMs + LIVELY_MS
        blinkAt = nowMs + later(1_200, 3_000)
        twitchAt = nowMs + later(3_000, 5_000)
        // Soon enough to be seen before it gets sleepy, but after it has stretched.
        lookAt = nowMs + later(4_000, 6_000)
        swayed = false
    }

    private fun sleepFrom(nowMs: Long) {
        calmAt = nowMs + FIRST_SLEEP_MS
        snoreAt = nowMs + 1_200
        dreamGap = DREAM_GAP_MS
        dreamAt = calmAt + dreamGap
    }

    private fun emerge(from: Float) {
        emergeFrom = from
        emerging = 0f
    }

    private fun drowse() = if (nextPose == CapsulePeekPose.IDLE) DROWSE_SECONDS else 0f

    private fun hides() = asleep || nextPose == CapsulePeekPose.IDLE

    /** How far the pet has pulled back behind the edge. */
    private fun slide(): Float = when {
        nextPose != null -> if (hides()) HIDDEN * ramp(0f, HIDE_SECONDS, leaving - drowse()) else 0f
        emerging < EMERGE_SECONDS -> emergeFrom * (1f - ramp(0f, 0.3f, emerging)) -
            2.5f * sin((emerging / 0.42f).coerceIn(0f, 1f) * PI.toFloat()) * ramp(0.18f, 0.4f, emerging)
        else -> 0f
    }

    /** [dragTiltDeg] and [facingLeft] describe the carried sprite; they do not matter while docked. */
    fun advance(nowMs: Long, dragTiltDeg: Float = 0f, facingLeft: Boolean = true): PetFrame {
        val dt = (nowMs - lastMs).coerceIn(0L, MAX_STEP_MS) / 1000f
        lastMs = nowMs
        clock += dt
        frame.reset()
        frame.clock = clock
        schedule(nowMs)
        ambient = if (nowMs < calmAt) min(1f, ambient + dt / 0.8f) else max(0f, ambient - dt / 1.2f)

        breathe()
        fidget(dt)
        listen(dt)
        perform(dt)
        change(dt, nowMs)
        if (landing < LANDING_SECONDS) {
            landing += dt
            val k = spring(landing, 3.4f, 5.5f)
            frame.ear += 12f * k
            frame.ornament += 16f * k
        }
        if (upset && lifted) {
            frame.eyes = PetEyes.SQUEEZED
            frame.ear += 14f
        } else if (dizzy > 0f) {
            frame.eyes = PetEyes.DIZZY
            frame.tilt += 5f * sin(clock * 6f) * min(1f, dizzy)
        }
        dizzy = max(0f, dizzy - dt)
        if (lifted) dangle(dt, dragTiltDeg, facingLeft) else follow(dt)
        activeSparks.removeAll { !it.step(dt) }
        return frame
    }

    private fun schedule(nowMs: Long) {
        if (lifted) {
            if (nowMs >= blinkAt) { blinking = 0f; blinkAt = nowMs + later(2_200, 5_000) }
            return
        }
        if (asleep) {
            if (nextPose != null) return
            if (nowMs >= dreamAt) {
                calmAt = nowMs + DREAM_MS
                snoreAt = nowMs + 1_000
                dreamGap = min(MAX_DREAM_GAP_MS, dreamGap * 14 / 10)
                dreamAt = calmAt + dreamGap
            }
            if (nowMs >= snoreAt && nowMs < calmAt) {
                snoreAt = nowMs + 1_500
                activeSparks += PetSpark(
                    PetSpark.Kind.SNORE, spriteWidth() * 0.95f, -7f, 2.8f, -4.6f, 0f, between(5f, 7f), 2.3f,
                )
            }
            return
        }
        val lively = nowMs < calmAt
        if (nowMs >= blinkAt) {
            blinking = 0f
            blinkAt = nowMs + when {
                random.nextFloat() < 0.2f -> 320L
                lively -> later(2_200, 5_000)
                else -> later(4_000, 9_000)
            }
        }
        val free = act == null && !listening && nextPose == null
        if (nowMs >= twitchAt) {
            if (free) twitching = 0f
            twitchAt = nowMs + if (lively) later(5_000, 10_000) else later(18_000, 30_000)
        }
        if (nowMs >= lookAt) {
            if (free && pose == CapsulePeekPose.ACTIVE) {
                if (!swayed || random.nextFloat() < 0.5f) {
                    sway(nowMs)
                } else {
                    act = Act.LOOK
                    acting = 0f
                }
            }
            lookAt = nowMs + if (lively) later(6_000, 9_000) else later(45_000, 75_000)
        }
    }

    private fun breathe() {
        val breath = sin(clock * if (asleep) 1.35f else 2.3f) * ambient
        frame.scaleY += (if (asleep) 0.022f else 0.013f) * breath
        frame.scaleX += (if (asleep) 0.012f else 0.006f) * breath
        frame.hairPhase = clock * 1.7f
        frame.hair = sin(frame.hairPhase) * (if (asleep) 0.5f else 1f) * ambient
        frame.ornament += sin(clock * 1.9f + 1f) * (if (asleep) 1.5f else 3.5f) * ambient
        frame.tilt += sin(clock * 0.8f) * (if (asleep) 0.4f else 1.1f) * ambient
    }

    private fun fidget(dt: Float) {
        if (blinking < BLINK_SECONDS) {
            blinking += dt
            if (!asleep) closeEyes(ramp(0f, 0.07f, blinking) * (1f - ramp(0.1f, BLINK_SECONDS, blinking)))
        }
        if (twitching >= TWITCH_SECONDS) return
        twitching += dt
        val t = twitching
        if (style == CapsuleStyle.PEEK_CAT) {
            frame.ear += 15f * sin(t * 34f) * exp(-t * 5f)
            if (t > 0.25f) frame.farEar += 11f * sin((t - 0.25f) * 34f) * exp(-(t - 0.25f) * 6f)
        } else {
            frame.ornament += 26f * sin(t * 9f) * exp(-t * 2.6f)
            frame.tilt += 3.5f * sin(t * 5f) * exp(-t * 3f)
            frame.hair += 2.5f * sin(t * 8f) * exp(-t * 2f)
        }
    }

    private fun listen(dt: Float) {
        listen = if (listening) min(1f, listen + dt * 6f) else max(0f, listen - dt * 6f)
        level += ((if (listening) heard else 0f) - level) * min(1f, dt * 14f)
        if (listen <= 0f) return
        val k = ramp(0f, 1f, listen)
        frame.voice = level * k
        frame.x -= 4f * k
        frame.tilt -= (5f - 3f * level) * k
        frame.ear -= (12f * level + 6f) * k
        frame.farEar -= 8f * level * k
        frame.scaleY += 0.03f * level * k
        frame.ornament += 6f * level * sin(clock * 8f) * k
    }

    private fun perform(dt: Float) {
        val current = act ?: return
        acting += dt
        val t = acting
        when (current) {
            Act.LOOK -> {
                frame.tilt += snap(t, LOOK_TILT)
                frame.x += snap(t, LOOK_X)
                frame.ear += snap(t, LOOK_EAR)
                closeEyes(track(t, LOOK_BLINK))
            }
            Act.SWAY -> if (style == CapsuleStyle.PEEK_CAT) {
                frame.ear += snap(t, FLOP_EAR)
                frame.farEar += snap(t, FLOP_FAR_EAR)
                frame.tilt += snap(t, FLOP_TILT)
                frame.x += snap(t, FLOP_X)
                frame.reach += snap(t, FLOP_REACH)
                closeEyes(track(t, FLOP_BLINK))
            } else {
                frame.tilt += snap(t, SWAY_TILT)
                frame.x += snap(t, SWAY_X)
                for (i in 0..2) frame.scaleY -= 0.05f * sin(((t - SWAY_TILT[i * 2]) / 0.22f).coerceIn(0f, 1f) * PI.toFloat())
                closeEyes(track(t, SWAY_BLINK))
            }
            Act.POKE -> {
                // The press itself is squashed by the view; this is what the pet does about it.
                val k = if (t < 0.09f) t / 0.09f else spring(t - 0.09f, 3.4f, 5.5f)
                frame.ear += 16f * k
                frame.ornament += 14f * spring(t, 2.2f, 2.4f) * ramp(0f, 0.1f, t)
                // The smile opens through a blink instead of jumping open.
                if (t < 1.15f) frame.eyes = PetEyes.HAPPY else closeEyes(1f - ramp(1.15f, 1.33f, t))
            }
            Act.STRETCH -> stretching(t)
            Act.SULK -> {
                if (t < 0.75f) {
                    frame.x += 1.6f * sin(t * 70f)
                    frame.eyes = PetEyes.SQUEEZED
                    frame.ear += 18f
                }
                frame.x += track(t, SULK_X)
                frame.tilt += track(t, SULK_TILT)
                closeEyes(track(t, SULK_BLINK))
                if (t > 3.35f) {
                    val k = spring(t - 3.35f, 3f, 6f)
                    frame.scaleX += 0.07f * k
                    frame.scaleY -= 0.06f * k
                }
            }
        }
        if (acting >= current.seconds) act = null
    }

    /**
     * Still half asleep it curls up, reaches out slowly, holds that trembling, lets go and shakes
     * itself awake. The window is only 3dp taller than the pet on each side, so most of the
     * stretch comes from curling up first; a test checks that nothing is cut off.
     */
    private fun stretching(t: Float) {
        val curl = track(t, STRETCH_CURL)
        val k = track(t, STRETCH_REACH)
        val further = ramp(1.4f, 2.2f, t) * k
        val tremble = track(t, STRETCH_HOLD) * sin(t * 78f)
        frame.reach += -4.8f * curl + 3.7f * k + 0.5f * further + 0.25f * tremble
        frame.scaleX += 0.035f * curl - 0.03f * k
        frame.x += 1.5f * curl - 4f * k - further
        frame.tilt += 3.5f * curl - 4.5f * k - 3f * further + 0.5f * tremble
        frame.ear += 9f * curl - 17f * k + 1.6f * tremble
        frame.farEar += 26f * k
        frame.ornament += 5f * k + 3.5f * tremble
        frame.hair += 1.5f * k
        closeEyes(track(t, STRETCH_BLINK))
        // The pictures change while it is curled up, and back before the eyes open.
        frame.picture = track(t, STRETCH_PICTURE)
        frame.yawn = track(t, STRETCH_YAWN)
        frame.arm = track(t, STRETCH_ARM)
        frame.armTurn = 1.6f * tremble - 3f * further - 7f * sin(ramp(1.2f, 1.75f, t) * PI.toFloat())
        if (t > 2.3f) {
            val bounce = spring(t - 2.3f, 2.7f, 5.5f) * ramp(2.3f, 2.36f, t)
            frame.reach -= 3.2f * bounce
            frame.scaleX += 0.05f * bounce
            frame.ear += 12f * bounce
        }
        if (t > 2.5f) {
            val s = t - 2.5f
            val shake = sin(s * 30f) * exp(-s * 5.5f)
            frame.tilt += 2.6f * shake
            frame.ear += 13f * shake
            frame.farEar -= 22f * shake
            frame.ornament += 20f * sin(s * 10f) * exp(-s * 2.6f)
            frame.hair += 2f * sin(s * 9f) * exp(-s * 2.4f)
        }
    }

    private fun change(dt: Float, nowMs: Long) {
        val target = nextPose
        if (target != null) {
            leaving += dt
            if (target == CapsulePeekPose.IDLE) {
                closeEyes(0.95f * ramp(0f, DROWSE_SECONDS * 0.75f, leaving))
                frame.tilt -= 4f * ramp(0f, DROWSE_SECONDS, leaving)
                frame.ear += 8f * ramp(0f, DROWSE_SECONDS, leaving)
            }
            val hides = hides()
            if (leaving >= drowse() + if (hides) HIDE_SECONDS else SQUASH_SECONDS) {
                pose = target
                nextPose = null
                emerge(from = if (hides) HIDDEN else 0f)
                if (asleep) sleepFrom(nowMs)
            } else if (!hides) {
                squash(ramp(0f, SQUASH_SECONDS, leaving))
            }
        }
        frame.x += slide()
        if (nextPose == null && emerging < EMERGE_SECONDS) {
            if (emergeFrom < HIDDEN) squash(spring(emerging, 3.4f, 8f))
            emerging += dt
        }
    }

    private fun squash(k: Float) {
        frame.scaleY -= 0.10f * k
        frame.scaleX += 0.06f * k
    }

    private fun dangle(dt: Float, dragTiltDeg: Float, facingLeft: Boolean) {
        // The legs follow the body on a second, softer spring. Small steps keep it stable at low frame rates.
        var left = dt
        while (left > 0f) {
            val step = min(left, 0.02f)
            bendSpeed += (95f * (dragTiltDeg * 1.9f - bend) - 6.5f * bendSpeed) * step
            bend = (bend + bendSpeed * step).coerceIn(-30f, 30f)
            left -= step
        }
        val side = if (facingLeft) 1f else -1f
        frame.bend = (bend - dragTiltDeg).coerceIn(-MAX_BEND, MAX_BEND) * side
        frame.hair -= bend * 0.35f * side
        frame.ornament += bend * 1.2f * side
        frame.ear += bend * 0.5f * side
    }

    /** Whatever hangs loose comes after the head, swings past it and settles. Hair ornaments hang straight down. */
    private fun follow(dt: Float) {
        var left = dt
        while (left > 0f) {
            val step = min(left, 0.01f)
            trailSpeed += (150f * (frame.tilt - trail) - 6.5f * trailSpeed) * step
            trail += trailSpeed * step
            left -= step
        }
        val late = (trail - frame.tilt).coerceIn(-12f, 12f)
        trailing = abs(late) > 0.2f || abs(trailSpeed) > 1.5f
        frame.hair += late * 0.34f
        frame.ornament += late * 1.9f - frame.tilt * 0.6f
        frame.ear += late * 0.8f
    }

    /** Whether something it does by itself is in the middle of a flick, which needs every frame. */
    private fun flicking(): Boolean {
        val poses = when (act) {
            Act.LOOK -> LOOK_TILT
            Act.SWAY -> if (style == CapsuleStyle.PEEK_CAT) FLOP_TILT else SWAY_TILT
            else -> return false
        }
        for (i in poses.indices step 2) if (acting >= poses[i] - 0.03f && acting < poses[i] + 0.3f) return true
        return false
    }

    private fun closeEyes(amount: Float) { frame.blink = max(frame.blink, amount) }

    /** Milliseconds until the next frame is worth drawing. */
    fun frameDelayMs(nowMs: Long): Long {
        val byItself = act == Act.LOOK || act == Act.SWAY
        val touched = lifted || (act != null && !byItself) || flicking() || nextPose != null || listen > 0f || listening ||
            dizzy > 0f || emerging < EMERGE_SECONDS || landing < LANDING_SECONDS
        if (touched) return FAST_FRAME_MS
        // What it does by itself is slow enough for half the frames.
        val moving = act != null || blinking < BLINK_SECONDS || twitching < TWITCH_SECONDS ||
            ambient > 0f || nowMs < calmAt || activeSparks.isNotEmpty() || trailing
        if (moving) return if (asleep) SLEEP_FRAME_MS else CALM_FRAME_MS
        val next = when {
            asleep -> dreamAt
            pose == CapsulePeekPose.ACTIVE -> min(blinkAt, min(twitchAt, lookAt))
            else -> min(blinkAt, twitchAt)
        }
        return max(FAST_FRAME_MS, next - nowMs)
    }

    private fun spriteWidth(): Float {
        val aspect = CapsulePetRigs.of(style, pose)?.aspect ?: 0.6f
        return if (asleep) min(23f, 46f * aspect) else min(44f, 54f * aspect)
    }

    private fun between(from: Float, to: Float) = from + random.nextFloat() * (to - from)
    private fun later(fromMs: Long, toMs: Long) = random.nextLong(fromMs, toMs)

    companion object {
        /** How long it keeps breathing and swaying after it was last touched. */
        const val LIVELY_MS = 20_000L
        const val FIRST_SLEEP_MS = 9_000L
        const val DREAM_MS = 4_600L
        const val DREAM_GAP_MS = 16_000L
        const val MAX_DREAM_GAP_MS = 60_000L

        /** Slightly under one 60 Hz frame, so 120 Hz screens draw every second frame. */
        const val FAST_FRAME_MS = 10L
        const val CALM_FRAME_MS = 28L
        const val SLEEP_FRAME_MS = 45L

        const val HIDDEN = 36f
        const val MAX_BEND = 14f
        const val SWING_SPEED = 220f
        const val SWING_TURNS = 4
        const val SWING_WINDOW_MS = 1_400L
        const val SULK_WINDOW_MS = 20_000L
        const val DIZZY_SECONDS = 1.9f

        private const val MAX_STEP_MS = 100L
        private const val BRIEF_MS = 2_500L
        private const val SETTLED = 99f
        private const val WAKE_SLIDE = 12f
        private const val DROWSE_SECONDS = 0.65f
        private const val HIDE_SECONDS = 0.2f
        private const val SQUASH_SECONDS = 0.09f
        private const val EMERGE_SECONDS = 0.5f
        private const val LANDING_SECONDS = 0.8f
        private const val BLINK_SECONDS = 0.2f
        private const val TWITCH_SECONDS = 1.2f
        private const val DOODLE_REACH = 49f

        // Keyframes: time, value, time, value …
        private val LOOK_BLINK = floatArrayOf(1.18f, 0f, 1.26f, 1f, 1.32f, 1f, 1.42f, 0f)
        private val SWAY_BLINK = floatArrayOf(0f, 0f, 0.09f, 1f, 2.2f, 1f, 2.32f, 0f)
        private val FLOP_BLINK = floatArrayOf(0.02f, 0f, 0.12f, 1f, 1.2f, 1f, 1.3f, 0f)
        private val STRETCH_CURL = floatArrayOf(0.1f, 0f, 0.55f, 1f, 0.8f, 1f, 1.2f, 0f)
        private val STRETCH_REACH = floatArrayOf(0.8f, 0f, 1.5f, 1f, 2.2f, 1f, 2.38f, 0f)
        private val STRETCH_HOLD = floatArrayOf(1.35f, 0f, 1.65f, 1f, 2.1f, 1f, 2.2f, 0f)
        // Closed from the first frame: it comes out from under the panel still asleep.
        private val STRETCH_BLINK = floatArrayOf(2.46f, 1f, 2.6f, 0f, 2.95f, 0f, 3.03f, 1f, 3.08f, 1f, 3.2f, 0f)
        private val STRETCH_PICTURE = floatArrayOf(0.66f, 0f, 0.75f, 1f, 2.35f, 1f, 2.44f, 0f)
        private val STRETCH_YAWN = floatArrayOf(0.9f, 0f, 1.35f, 1f, 2.12f, 1f, 2.34f, 0f)
        private val STRETCH_ARM = floatArrayOf(0.82f, 0f, 1.45f, 1f, 2.14f, 1f, 2.36f, 0f)
        private val SULK_X = floatArrayOf(0.7f, 0f, 0.95f, 40f, 1.9f, 40f, 2.3f, 17f, 3.1f, 17f, 3.45f, 0f)
        private val SULK_TILT = floatArrayOf(1.9f, 0f, 2.3f, -6f, 3.1f, -6f, 3.4f, 0f)
        private val SULK_BLINK = floatArrayOf(2.55f, 0f, 2.63f, 1f, 2.7f, 1f, 2.8f, 0f)

        // Poses for [snap]: time, value, time, value …
        private val LOOK_TILT = floatArrayOf(0.05f, -8f, 1.3f, 6f, 2.3f, 0f)
        private val LOOK_X = floatArrayOf(0.05f, -3f, 1.3f, 1.5f, 2.3f, 0f)
        private val LOOK_EAR = floatArrayOf(0.12f, 6f, 0.5f, 0f, 1.36f, -6f, 1.8f, 0f)
        private val SWAY_TILT = floatArrayOf(0.04f, -8f, 0.66f, 6f, 1.28f, -8f, 2.15f, 0f)
        private val SWAY_X = floatArrayOf(0.04f, -2.5f, 0.66f, 1f, 1.28f, -2.5f, 2.15f, 0f)
        private val FLOP_EAR = floatArrayOf(0f, -36f, 1.25f, 10f, 1.75f, 0f)
        private val FLOP_FAR_EAR = floatArrayOf(0.05f, 72f, 1.25f, -6f, 1.75f, 0f)
        private val FLOP_TILT = floatArrayOf(0f, 3f, 1.25f, -8f, 2.3f, 0f)
        private val FLOP_X = floatArrayOf(0f, 1f, 1.25f, -3f, 2.3f, 0f)
        private val FLOP_REACH = floatArrayOf(0f, -2.5f, 1.25f, 1.2f, 1.6f, 0f)

        /** Goes from pose to pose. Each one starts from wherever the last has got to, so nothing jumps. */
        private fun snap(t: Float, poses: FloatArray): Float {
            var value = 0f
            var last = 0f
            for (i in poses.indices step 2) {
                value += (poses[i + 1] - last) * flick(t - poses[i])
                last = poses[i + 1]
            }
            return value
        }

        private fun track(t: Float, keys: FloatArray): Float {
            if (t <= keys[0]) return keys[1]
            var i = 2
            while (i < keys.size) {
                if (t < keys[i]) return keys[i - 1] + (keys[i + 1] - keys[i - 1]) * ramp(keys[i - 2], keys[i], t)
                i += 2
            }
            return keys[keys.size - 1]
        }

        private fun spring(t: Float, frequency: Float, damping: Float) =
            exp(-damping * t) * cos(frequency * 2f * PI.toFloat() * t)
    }
}

/** From 0 to 1 in 0.15 seconds, a seventh too far, back and still. This is what makes a small movement look lively. */
internal fun flick(t: Float): Float =
    if (t <= 0f) 0f else 1f - exp(-FLICK_DAMPING * t) * (cos(FLICK_SPEED * t) + FLICK_DAMPING / FLICK_SPEED * sin(FLICK_SPEED * t))

internal const val FLICK_DAMPING = 8.5f
internal const val FLICK_SPEED = 14f
