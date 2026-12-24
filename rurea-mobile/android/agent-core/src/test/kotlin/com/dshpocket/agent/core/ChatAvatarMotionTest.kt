package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random

class ChatAvatarMotionTest {
    /** Asks for frames the way the view does, for [seconds]. Returns how many were drawn. */
    private fun ChatAvatarMotion.run(seconds: Float, each: () -> Unit = {}): Int {
        var left = (seconds * 1000).toLong()
        var frames = 0
        while (true) {
            val delay = delayMs()
            assertTrue("delay $delay", delay >= ChatAvatarMotion.FAST_MS)
            if (delay > left) return frames
            left -= delay
            step(delay / 1000f)
            frames++
            each()
        }
    }

    private fun avatar(seed: Int, face: Boolean = false) = ChatAvatarMotion(Random(seed)).also { it.face = face }

    private fun ChatAvatarMotion.kinds() = marks.map { it.kind }

    @Test
    fun marksStayBesideTheDiscAndInsideTheWindow() {
        for (seed in 1..12) for (face in listOf(false, true)) {
            val motion = avatar(seed, face)
            for (mood in AvatarMood.entries + AvatarMood.IDLE) {
                motion.setMood(mood)
                motion.run(6f) {
                    for (mark in motion.marks) if (mark.kind != AvatarMark.Kind.TICKS) {
                        val size = mark.size * mark.scale
                        assertTrue("$mood ${mark.kind} sideways", abs(mark.x) + size <= ChatAvatarMotion.REACH_X)
                        assertTrue("$mood ${mark.kind} up or down", abs(mark.y) + size <= ChatAvatarMotion.REACH_Y)
                        assertTrue("$mood ${mark.kind} covers the face", hypot(mark.x, mark.y) - size > ChatAvatarMotion.DISC)
                    }
                    assertTrue(abs(motion.pose.tilt) < 14f)
                }
            }
        }
    }

    @Test
    fun everyMoodHasItsOwnSign() {
        val motion = avatar(3, face = true)
        val seen = HashSet<AvatarMark.Kind>()
        motion.setMood(AvatarMood.THINKING)
        motion.run(4f) { seen += motion.kinds() }
        assertTrue(AvatarMark.Kind.DOT in seen)

        motion.setMood(AvatarMood.REPLYING)
        var open = 0f
        var shut = 0
        motion.run(1f)
        motion.run(6f) {
            assertFalse("no dots while answering", AvatarMark.Kind.DOT in motion.kinds())
            open = maxOf(open, motion.pose.mouth)
            if (motion.pose.quiet) shut++
        }
        assertTrue("the mouth opens and closes", open > 0.8f && shut > 0)

        motion.setMood(AvatarMood.WAITING)
        motion.run(12f) { assertTrue("the sign stays until the user has answered", AvatarMark.Kind.CALL in motion.kinds()) }
        motion.setMood(AvatarMood.THINKING)
        motion.run(0.5f)
        assertFalse(AvatarMark.Kind.CALL in motion.kinds())
    }

    @Test
    fun theWaitingSignStandsUprightAndShakesOnlyNowAndThen() {
        val still = ChatAvatarMotion(Random(2))
        still.setMood(AvatarMood.WAITING)
        still.still()
        assertTrue(AvatarMark.Kind.CALL in still.kinds())
        assertEquals("upright without animations", 0f, still.nudge, 0f)

        val motion = ChatAvatarMotion(Random(2))
        motion.setMood(AvatarMood.WAITING)
        assertEquals("upright before its first shake", 0f, motion.nudge, 0f)
        var most = 0f
        var upright = 0
        motion.run(12f) {
            most = maxOf(most, abs(motion.nudge))
            if (motion.nudge == 0f) upright++
        }
        assertTrue("shakes, but does not fall over: $most", most > 4f && most <= 15f)
        assertTrue("upright between shakes", upright > 0)
    }

    @Test
    fun aNewMoodClearsTheMarksOfTheLast() {
        for (seed in 1..12) {
            val motion = ChatAvatarMotion(Random(seed))
            motion.setMood(AvatarMood.REPLYING)
            motion.run(3f)
            motion.setMood(AvatarMood.DONE)
            motion.run(0.4f)
            motion.setMood(AvatarMood.WAITING)
            motion.run(1f)
            for (mark in motion.marks) if (mark.kind != AvatarMark.Kind.CALL) {
                assertTrue("${mark.kind} from the last mood is still there", mark.age < 1f)
            }
        }
    }

    @Test
    fun aFinishedAnswerIsCelebratedOnce() {
        val motion = ChatAvatarMotion(Random(5))
        motion.setMood(AvatarMood.REPLYING)
        motion.run(3f)
        motion.setMood(AvatarMood.DONE)
        motion.run(0.6f)
        assertTrue(motion.marks.count { it.kind == AvatarMark.Kind.FLOWER } >= 2)
        assertTrue("smiling eyes", motion.pose.shut)
    }

    /** Counts jumps, and how high the highest was. */
    private fun ChatAvatarMotion.jumps(seconds: Float): Pair<Int, Float> {
        var count = 0
        var highest = 0f
        var before = pose.hop
        run(seconds) {
            if (before == 0f && pose.hop > 0f) count++
            before = pose.hop
            highest = maxOf(highest, before)
        }
        return count to highest
    }

    @Test
    fun aFaceOnlyBlinksUntilItHasAnswered() {
        for (seed in 1..8) {
            val motion = avatar(seed, face = true)
            var blinks = 0
            var shut = false
            motion.run(30f) {
                assertTrue("no marks while nothing happens", motion.marks.isEmpty())
                assertEquals(0f, motion.pose.tilt, 0.01f)
                assertEquals(0f, motion.pose.hop, 0f)
                assertTrue("mouth stays closed", motion.pose.quiet)
                if (motion.pose.shut && !shut) blinks++
                shut = motion.pose.shut
            }
            assertTrue("$blinks blinks in 30 s", blinks in 6..16)

            motion.setMood(AvatarMood.THINKING)
            assertEquals("does not jump while thinking", 0, motion.jumps(4f).first)
            motion.setMood(AvatarMood.REPLYING)
            motion.run(0.1f)
            var smiled = 0
            assertEquals("does not jump while speaking", 0, motion.jumps(8f).first)
            motion.run(8f) {
                smiled += if (motion.pose.shut) 1 else 0
                assertTrue("flowers wait for the end", motion.marks.all { it.kind == AvatarMark.Kind.TICKS })
            }
            assertTrue("blinks, but does not laugh yet: $smiled", smiled < 40)

            motion.setMood(AvatarMood.DONE)
            val (jumps, highest) = motion.jumps(2.1f)
            assertEquals("jumps for joy", 4, jumps)
            assertTrue(highest > 0.95f)
            motion.run(1.5f)
            assertEquals("calm again", 0, motion.jumps(20f).first)
            assertEquals(0f, motion.pose.tilt, 0.1f)
            assertTrue(motion.marks.isEmpty())
        }
    }

    @Test
    fun onlyAFinishedAnswerIsCelebrated() {
        for (face in listOf(false, true)) for (before in listOf(AvatarMood.THINKING, AvatarMood.REPLYING, AvatarMood.WAITING)) {
            // Stopped, failed or refused.
            val stopped = avatar(5, face)
            stopped.setMood(before)
            stopped.run(3f)
            stopped.setMood(AvatarMood.IDLE)
            stopped.step(0.02f)
            assertTrue("$before", stopped.marks.count { it.kind == AvatarMark.Kind.FLOWER && it.age < 1f } <= 1)
            if (face) assertEquals(0, stopped.jumps(4f).first)

            val finished = avatar(5, face)
            finished.setMood(before)
            finished.run(3f)
            finished.setMood(AvatarMood.DONE)
            finished.step(0.02f)
            assertTrue("$before", finished.marks.count { it.kind == AvatarMark.Kind.FLOWER } >= 3)
        }
        // A chat that was finished long ago is opened.
        val opened = avatar(5, face = true)
        opened.setMood(AvatarMood.DONE)
        assertEquals(0, opened.jumps(4f).first)
        assertTrue(opened.marks.isEmpty())
    }

    @Test
    fun theCelebrationGoesOnWhenThePageOnlyForgetsThatItWasFinished() {
        val motion = avatar(5, face = true)
        motion.setMood(AvatarMood.REPLYING)
        motion.run(3f)
        motion.setMood(AvatarMood.DONE)
        motion.run(0.3f)
        motion.setMood(AvatarMood.IDLE)
        assertTrue(motion.jumps(2f).first >= 3)
        // The next question ends it.
        motion.setMood(AvatarMood.REPLYING)
        motion.run(1f)
        motion.setMood(AvatarMood.DONE)
        motion.run(0.3f)
        motion.setMood(AvatarMood.THINKING)
        motion.run(0.4f)
        assertEquals(0, motion.jumps(3f).first)
    }

    @Test
    fun aTapIsAnsweredWithOneJump() {
        val motion = avatar(5, face = true)
        motion.run(2f)
        motion.poke()
        assertEquals(1, motion.jumps(4f).first)
        assertEquals(0f, motion.pose.tilt, 0.1f)
    }

    @Test
    fun aJumpStartsAndEndsPressedFlatOnTheGround() {
        val motion = avatar(5, face = true)
        motion.setMood(AvatarMood.REPLYING)
        motion.setMood(AvatarMood.DONE)
        var flat = 0f
        repeat(400) {
            motion.step(0.008f)
            flat = maxOf(flat, motion.pose.squash)
            assertTrue("pressed flat in the air", motion.pose.squash < 0.01f || motion.pose.hop < 0.2f)
            assertTrue(motion.pose.squash in 0f..1f && motion.pose.hop in 0f..1f)
        }
        assertTrue(flat > 0.9f)
        assertEquals(0f, motion.pose.squash, 0f)
    }

    @Test
    fun aPoseIsReachedQuicklyAndThenHeld() {
        val motion = ChatAvatarMotion(Random(9))
        motion.poke()
        motion.step(0.16f)
        assertTrue("the flick is over in 0.16 s, was ${motion.pose.tilt}", abs(motion.pose.tilt) > 7.5f)
        motion.step(0.45f)
        val held = motion.pose.tilt
        motion.step(0.2f)
        assertEquals(held, motion.pose.tilt, 0.25f)
    }

    @Test
    fun restingComesToAStopAndATouchWakesIt() {
        for (seed in 1..8) {
            val motion = ChatAvatarMotion(Random(seed))
            motion.run(5f)
            motion.resting = true
            motion.run(8f)
            assertEquals("seed $seed", ChatAvatarMotion.FOREVER, motion.delayMs())
            assertEquals(0f, motion.pose.tilt, 0.1f)
            assertTrue(motion.marks.isEmpty())
            motion.resting = false
            assertTrue(motion.run(5f) > 0)
        }
    }

    @Test
    fun aFaceAtRestGoesOnBlinkingForNextToNothing() {
        for (seed in 1..8) {
            val motion = avatar(seed, face = true)
            motion.run(5f)
            motion.resting = true
            motion.run(6f)
            val clock = motion.pose.clock
            val breath = motion.pose.breath
            var blinks = 0
            var shut = motion.pose.shut
            val frames = motion.run(60f) {
                if (motion.pose.shut && !shut) blinks++
                shut = motion.pose.shut
                assertEquals("hair and breath do not jump from blink to blink", clock, motion.pose.clock, 0f)
                assertEquals(breath, motion.pose.breath, 0f)
                assertEquals(0f, motion.pose.tilt, 0.1f)
            }
            assertTrue("$blinks blinks in a minute", blinks in 11..32)
            assertTrue("$frames frames in a minute", frames < 60 * 5)
            motion.resting = false
            motion.run(1f)
            assertTrue("breathes again", motion.pose.clock > clock)
        }
    }

    @Test
    fun aHeldPoseCostsFewFrames() {
        val motion = ChatAvatarMotion(Random(2))
        // The four loops this replaces asked for 60 frames in every second.
        val quiet = motion.run(60f) / 60f
        assertTrue("$quiet frames a second around a painted picture", quiet < 32f)
        val face = avatar(2, face = true).run(60f) / 60f
        assertTrue("$face frames a second with a face", face < 24f)
    }

    @Test
    fun withoutAnimationsEachMoodIsOneStillPicture() {
        val motion = ChatAvatarMotion(Random(4))
        motion.run(3f)
        for ((mood, sign) in mapOf(AvatarMood.IDLE to null, AvatarMood.THINKING to AvatarMark.Kind.DOT, AvatarMood.WAITING to AvatarMark.Kind.CALL)) {
            motion.setMood(mood)
            motion.still()
            assertEquals(if (sign == null) emptySet<AvatarMark.Kind>() else setOf(sign), motion.kinds().toSet())
            for (mark in motion.marks) assertEquals(1f, mark.alpha, 0.001f)
            assertFalse(motion.pose.shut)
            assertEquals(0f, motion.pose.late, 0.001f)
        }
    }

    @Test
    fun theSketchKeepsItsShape() {
        for (brand in listOf("hotaru", "rurea")) {
            val rig = requireNotNull(SketchRig.of(brand))
            val mesh = SketchHeadMesh(rig)
            mesh.bend(AvatarPose())
            for (row in 0..SketchHeadMesh.ROWS) for (column in 0..SketchHeadMesh.COLUMNS) {
                val i = (row * (SketchHeadMesh.COLUMNS + 1) + column) * 2
                // Loose hair is never quite still, everything else lies where it was drawn.
                assertEquals(column * SketchRig.WIDTH / SketchHeadMesh.COLUMNS, mesh.points[i], 8f)
                assertEquals(row * SketchRig.HEIGHT / SketchHeadMesh.ROWS, mesh.points[i + 1], 8f)
            }
            val motion = avatar(6, face = true)
            for (mood in AvatarMood.entries + AvatarMood.IDLE) {
                motion.setMood(mood)
                if (mood == AvatarMood.IDLE) motion.poke()
                motion.run(8f) {
                    mesh.bend(motion.pose)
                    assertKeepsItsFace(rig, mesh.points)
                }
            }
        }
        assertNull(SketchRig.of("someone"))
        assertNull(SketchRig.of(null))
    }

    /** A cell that turned over shows its back. A few under a swinging ribbon go unnoticed, on the face none would. */
    private fun assertKeepsItsFace(rig: SketchRig, p: FloatArray) {
        val wide = SketchHeadMesh.COLUMNS + 1
        var folded = 0
        for (row in 0 until SketchHeadMesh.ROWS) for (column in 0 until SketchHeadMesh.COLUMNS) {
            val a = (row * wide + column) * 2
            val b = a + 2
            val c = a + wide * 2
            if ((p[b] - p[a]) * (p[c + 1] - p[a + 1]) > (p[b + 1] - p[a + 1]) * (p[c] - p[a])) continue
            folded++
            val x = column * SketchRig.WIDTH / SketchHeadMesh.COLUMNS
            val y = row * SketchRig.HEIGHT / SketchHeadMesh.ROWS
            assertTrue("${rig.picture} folds at $x, $y", abs(x - rig.faceX) > 100f || abs(y - rig.faceY) > 110f)
        }
        assertTrue("${rig.picture}: $folded cells turned over", folded <= 10)
    }

    /** The call portrait bends the same pictures, so both must have been measured alike. */
    @Test
    fun theRigsMatchTheCallPortrait() {
        val assets = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "app/src/main/assets/rurea-sketch") }.first { it.isDirectory }
        val page = File(assets, "portrait.js").readText()
        for (brand in listOf("hotaru", "rurea")) {
            val rig = requireNotNull(SketchRig.of(brand))
            val block = page.substringAfter("  $brand: {").substringBefore("day:")
            fun numbers(name: String) = requireNotNull(Regex("""\b$name: \[?([-\d., ]+)""").find(block)) { "$brand $name" }
                .groupValues[1].split(",").mapNotNull { it.trim().toFloatOrNull() }
            assertEquals(listOf(rig.neckX, rig.neckY), numbers("neck"))
            assertEquals(listOf(rig.chin), numbers("chin"))
            assertEquals(listOf(rig.faceX, rig.faceY), numbers("face"))
            assertEquals(listOf(rig.mouthX, rig.mouthY, rig.mouthRx, rig.mouthRy), numbers("mouth"))
            assertEquals(listOf(rig.roll), numbers("roll"))
            assertEquals(listOf(rig.bunX, rig.bunY), numbers("bun"))
            assertEquals(rig.tassel.toList(), numbers("tassel"))
            assertEquals(rig.ribbon.toList(), numbers("ribbon"))
            for (part in listOf("", "_closed", "_quiet")) assertNotNull(File(assets, "$brand$part.webp").takeIf { it.length() > 1000 })
            // The round cut-out must not show where the drawing ends.
            assertTrue(rig.viewY + rig.view / 2f <= 668f)
        }
    }
}
