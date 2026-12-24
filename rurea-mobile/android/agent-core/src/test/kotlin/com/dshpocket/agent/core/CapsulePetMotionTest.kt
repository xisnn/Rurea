package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

class CapsulePetMotionTest {
    private val styles = listOf(CapsuleStyle.PEEK_CAT, CapsuleStyle.PEEK_HOTARU, CapsuleStyle.PEEK_RUREA)

    private class Stage(style: CapsuleStyle = CapsuleStyle.PEEK_CAT, pose: CapsulePeekPose = CapsulePeekPose.ACTIVE, seed: Int = 7) {
        var now = 1_000L
        val pet = CapsulePetMotion(Random(seed)).also { it.reset(style, pose, now) }

        /** Draws the way the view does: only when the pet asks for a frame. Returns the number of frames. */
        fun run(ms: Long, tilt: Float = 0f, each: (PetFrame) -> Unit = {}): Int {
            val end = now + ms
            var frames = 0
            while (true) {
                val delay = pet.frameDelayMs(now)
                assertTrue("frame delay $delay", delay >= CapsulePetMotion.FAST_FRAME_MS)
                if (now + delay > end) break
                now += delay
                each(pet.advance(now, tilt))
                frames++
            }
            now = end
            return frames
        }
    }

    @Test
    fun fallingAsleepChangesThePictureOnlyBehindTheEdge() {
        val stage = Stage()
        stage.pet.setPose(CapsulePeekPose.IDLE, stage.now)
        var before = CapsulePeekPose.ACTIVE
        var hiddenAtChange = 0f
        var lastX = 0f
        stage.run(1_400) {
            if (stage.pet.pose != before) { hiddenAtChange = it.x; before = stage.pet.pose }
            lastX = it.x
        }
        assertEquals(CapsulePeekPose.IDLE, before)
        assertTrue("changed at ${hiddenAtChange}dp", hiddenAtChange > 30f)
        assertEquals(0f, lastX, 0.5f)
    }

    @Test
    fun aTouchWakesItAtOnceAndAlsoWhileItIsDozingOff() {
        val asleep = Stage(pose = CapsulePeekPose.IDLE)
        asleep.pet.setPose(CapsulePeekPose.ACTIVE, asleep.now)
        assertEquals(CapsulePeekPose.ACTIVE, asleep.pet.pose)

        val dozing = Stage()
        dozing.pet.setPose(CapsulePeekPose.IDLE, dozing.now)
        dozing.run(400)
        assertEquals(CapsulePeekPose.ACTIVE, dozing.pet.pose)
        dozing.pet.setPose(CapsulePeekPose.ACTIVE, dozing.now)
        dozing.run(3_000) { assertEquals(CapsulePeekPose.ACTIVE, dozing.pet.pose) }
    }

    @Test
    fun aPageChangeDoesNotCutItsStretchShort() {
        val stage = Stage()
        stage.run(1_000)
        stage.pet.stretch(stage.now)
        stage.run(300)
        stage.now += 700
        stage.pet.reset(CapsuleStyle.PEEK_CAT, CapsulePeekPose.ACTIVE, stage.now)
        var longest = 0f
        stage.run(2_000) { longest = maxOf(longest, it.reach) }
        assertTrue("stretched to $longest", longest > 4f)
    }

    @Test
    fun aStretchCurlsUpFirstAndOnlyThenOpensTheEyes() {
        val stage = Stage()
        stage.run(1_000)
        stage.pet.poke(stage.now)
        stage.run(300)
        stage.pet.stretch(stage.now)
        assertTrue("no hearts while half asleep", stage.pet.sparks.isEmpty())
        val start = stage.now
        var shortestAt = 0L; var shortest = 0f
        var longestAt = 0L; var longest = 0f
        stage.run(3_600) {
            val at = stage.now - start
            if (it.reach < shortest) { shortest = it.reach; shortestAt = at }
            if (it.reach > longest) { longest = it.reach; longestAt = at }
            if (at <= 2_300L) assertTrue("eyes open after $at ms", it.blink > 0.95f)
        }
        assertTrue("curls to $shortest, reaches $longest", shortest < -4f && longest > 4f)
        assertTrue("curls at $shortestAt ms, reaches at $longestAt ms", shortestAt < longestAt)
        val after = stage.pet.advance(stage.now)
        assertEquals(0f, after.reach, 0.01f)
        assertEquals(PetEyes.OPEN, after.eyes)
    }

    @Test
    fun aStretchLengthensTheBodyAndLeavesTheFaceAlone() {
        for (style in styles) {
            val rig = requireNotNull(CapsulePetRigs.of(style, CapsulePeekPose.ACTIVE))
            val mesh = CapsulePetMesh(rig, lifted = false)
            fun eyeDistance() = hypot(mesh.eyeX(1) - mesh.eyeX(0), mesh.eyeY(1) - mesh.eyeY(0))
            fun bodyLength(): Float {
                val last = CapsulePetMesh.ROWS * (CapsulePetMesh.COLUMNS + 1) * 2 + 1
                return mesh.points[last] - mesh.eyeY(0)
            }
            mesh.deform(PetFrame(), 100f, 162f, 3f)
            val eyes = eyeDistance()
            val body = bodyLength()
            mesh.deform(PetFrame().apply { reach = 5f }, 100f, 162f, 3f)
            assertEquals("$style face", eyes, eyeDistance(), 0.2f)
            assertEquals("$style body", body + 15f, bodyLength(), 0.3f)
        }
    }

    @Test
    fun aStretchFitsTheWindowInEverySize() {
        for (style in styles) {
            val picture = ImageIO.read(File("../app/src/main/assets/capsule/${style.wire}_active.png"))
            val rig = requireNotNull(CapsulePetRigs.of(style, CapsulePeekPose.ACTIVE))
            for (size in CapsuleSize.entries) {
                val window = CapsuleMetrics.compute(style, size, peekPose = CapsulePeekPose.ACTIVE)
                val height = window.visualHeightDp.toFloat()
                val margin = (window.windowHeightDp - height) / 2f
                val mesh = CapsulePetMesh(rig, lifted = false)
                val stage = Stage(style)
                stage.run(1_000)
                stage.pet.stretch(stage.now)
                var top = 0f
                var bottom = height
                stage.run(3_600) { frame ->
                    mesh.deform(frame, height * rig.aspect, height, height / PET_DESIGN_HEIGHT_DP)
                    var i = 0
                    for (row in 0..CapsulePetMesh.ROWS) for (column in 0..CapsulePetMesh.COLUMNS) {
                        val y = mesh.points[i * 2 + 1]
                        i++
                        val px = (column * picture.width / CapsulePetMesh.COLUMNS).coerceAtMost(picture.width - 1)
                        val py = (row * picture.height / CapsulePetMesh.ROWS).coerceAtMost(picture.height - 1)
                        if (picture.getRGB(px, py) ushr 24 < 26) continue
                        top = minOf(top, y)
                        bottom = maxOf(bottom, y)
                    }
                }
                assertTrue("$style $size reaches from $top to $bottom of $height", top >= -margin && bottom <= height + margin)
            }
        }
    }

    @Test
    fun theStretchedArmFitsTheWindowInEverySize() {
        for (style in styles) {
            val rig = requireNotNull(CapsulePetRigs.stretch(style))
            val arm = requireNotNull(rig.arm)
            val slug = style.wire
            val front = ImageIO.read(File("../app/src/main/assets/capsule/${slug}_stretch.png"))
            val sleeve = ImageIO.read(File("../app/src/main/assets/capsule/${slug}_arm.png"))
            for (size in CapsuleSize.entries) {
                val window = CapsuleMetrics.compute(style, size, peekPose = CapsulePeekPose.ACTIVE)
                val height = window.visualHeightDp.toFloat()
                val width = height * rig.aspect
                val margin = (window.windowHeightDp - height) / 2f
                val mesh = CapsulePetMesh(rig, lifted = false)
                val stage = Stage(style)
                stage.run(1_000)
                stage.pet.stretch(stage.now)
                var out = 0f
                var top = 0f
                var bottom = height
                fun seen(x: Float, y: Float) {
                    out = maxOf(out, width - x); top = minOf(top, y); bottom = maxOf(bottom, y)
                }
                stage.run(3_600) { frame ->
                    if (frame.picture <= 0f) return@run
                    assertTrue("$style opens its eyes in the wrong picture", frame.blink > 0.95f)
                    mesh.deform(frame, width, height, height / PET_DESIGN_HEIGHT_DP)
                    for (row in 0..CapsulePetMesh.ROWS) for (column in 0..CapsulePetMesh.COLUMNS) {
                        val px = (column * front.width / CapsulePetMesh.COLUMNS).coerceAtMost(front.width - 1)
                        val py = (row * front.height / CapsulePetMesh.ROWS).coerceAtMost(front.height - 1)
                        if (front.getRGB(px, py) ushr 24 < 26) continue
                        val i = (row * (CapsulePetMesh.COLUMNS + 1) + column) * 2
                        seen(mesh.points[i], mesh.points[i + 1])
                    }
                    if (frame.arm <= 0f) return@run
                    val angle = Math.toRadians(mesh.armDegrees(frame).toDouble())
                    val scale = height * mesh.armSize(frame)
                    for (py in 0 until sleeve.height step 3) for (px in 0 until sleeve.width step 3) {
                        if (sleeve.getRGB(px, py) ushr 24 < 26) continue
                        val x = (px.toDouble() / sleeve.width - arm.pivotX) * arm.width * scale
                        val y = (py.toDouble() / sleeve.height - arm.pivotY) * arm.height * scale
                        seen(
                            mesh.shoulderX() + (x * cos(angle) - y * sin(angle)).toFloat(),
                            mesh.shoulderY() + (x * sin(angle) + y * cos(angle)).toFloat(),
                        )
                    }
                }
                assertTrue("$style $size reaches ${out}dp of ${window.windowWidthDp}", out <= window.windowWidthDp)
                assertTrue("$style $size reaches from $top to $bottom of $height", top >= -margin && bottom <= height + margin)
            }
        }
    }

    @Test
    fun itFlicksFromSideToSideAndHoldsEachPose() {
        for (style in listOf(CapsuleStyle.PEEK_HOTARU, CapsuleStyle.PEEK_RUREA)) {
            val stage = Stage(style)
            stage.run(1_000)
            stage.pet.sway(stage.now)
            val start = stage.now
            var arrived = 0L
            var furthest = 0f
            var latest = 0f
            var held = 0
            var resting = 0f
            var other = 0f
            stage.run(3_400) {
                val at = stage.now - start
                if (arrived == 0L && it.tilt < -7f) arrived = at
                if (at < 600) furthest = minOf(furthest, it.tilt)
                if (at in 100..250) latest = maxOf(latest, it.ornament)
                if (at in 400..640) { held++; resting = it.tilt; assertEquals("$style moves at $at ms", -8f, it.tilt, 1.8f) }
                if (at in 700..1_250) other = maxOf(other, it.tilt)
                if (at in 200..2_150) assertTrue("$style looks at $at ms", it.blink > 0.95f)
            }
            assertTrue("$style takes $arrived ms", arrived in 80L..230L)
            assertTrue("$style leans to $furthest, rests at $resting, then $other", furthest < resting - 0.6f && other > 5.5f)
            assertTrue("$style is not seen holding", held > 5)
            assertTrue("$style ornament at $latest", latest > 5f)
            val after = stage.pet.advance(stage.now)
            assertEquals(0f, after.tilt, 1.5f)
            assertEquals(0f, after.blink, 0.01f)
        }
    }

    @Test
    fun theCatDropsItsEarsAndPricksThemUpAwake() {
        val stage = Stage()
        stage.run(1_000)
        stage.pet.sway(stage.now)
        val start = stage.now
        stage.run(3_400) {
            val at = stage.now - start
            if (at in 350..1_150) assertTrue("ears ${it.ear} ${it.farEar} at $at", it.ear < -25f && it.farEar > 50f && it.blink > 0.95f)
            if (at in 1_480..1_650) assertTrue("ears ${it.ear} at $at, eyes ${it.blink}", it.ear > 3f)
        }
        assertEquals(0f, stage.pet.advance(stage.now).farEar, 1f)
    }

    @Test
    fun whatItDoesByItselfFitsTheWindowInEverySize() {
        for (style in styles) for (size in CapsuleSize.entries) {
            val picture = ImageIO.read(File("../app/src/main/assets/capsule/${style.wire}_active.png"))
            val rig = requireNotNull(CapsulePetRigs.of(style, CapsulePeekPose.ACTIVE))
            val window = CapsuleMetrics.compute(style, size, peekPose = CapsulePeekPose.ACTIVE)
            val height = window.visualHeightDp.toFloat()
            val width = height * rig.aspect
            val unit = height / PET_DESIGN_HEIGHT_DP
            val margin = (window.windowHeightDp - height) / 2f
            val mesh = CapsulePetMesh(rig, lifted = false)
            val stage = Stage(style)
            var out = 0f
            var top = 0f
            var bottom = height
            stage.run(1_000)
            // Rocking first, then a look around: long enough for both to come up several times.
            repeat(4) {
                stage.pet.sway(stage.now)
                stage.run(12_000) { frame ->
                    mesh.deform(frame, width, height, unit)
                    for (row in 0..CapsulePetMesh.ROWS) for (column in 0..CapsulePetMesh.COLUMNS) {
                        val px = (column * picture.width / CapsulePetMesh.COLUMNS).coerceAtMost(picture.width - 1)
                        val py = (row * picture.height / CapsulePetMesh.ROWS).coerceAtMost(picture.height - 1)
                        // Wisps of hair that are hardly there do not count.
                        if (picture.getRGB(px, py) ushr 24 < 128) continue
                        val i = (row * (CapsulePetMesh.COLUMNS + 1) + column) * 2
                        out = maxOf(out, width - mesh.points[i])
                        top = minOf(top, mesh.points[i + 1])
                        bottom = maxOf(bottom, mesh.points[i + 1])
                    }
                    for (spark in stage.pet.sparks) if (spark.alpha > 0.05f) {
                        val reach = spark.size * spark.pop * unit
                        assertTrue("$style $size ${spark.kind} at ${spark.out}", spark.out * unit + reach <= window.windowWidthDp + 0.5f)
                        assertTrue("$style $size ${spark.kind} at ${spark.y}", abs(spark.y) * unit + reach <= window.windowHeightDp / 2f + 0.5f)
                    }
                }
            }
            assertTrue("$style $size reaches ${out}dp of ${window.windowWidthDp}", out <= window.windowWidthDp)
            assertTrue("$style $size reaches from $top to $bottom of $height, margin $margin", top >= -margin && bottom <= height + margin)
        }
    }

    @Test
    fun aPetLeftAloneAlmostStopsDrawing() {
        for (pose in listOf(CapsulePeekPose.ACTIVE, CapsulePeekPose.ALERT, CapsulePeekPose.IDLE)) {
            val stage = Stage(pose = pose)
            stage.run(5 * 60_000L)
            val perSecond = stage.run(10 * 60_000L) / 600f
            // Drawing all the time would be 20 to 60 frames a second.
            assertTrue("$pose draws $perSecond frames a second", perSecond in 0.05f..6f)
        }
    }

    @Test
    fun aPokeMakesItSmileWithHeartsInsideTheWindow() {
        for (style in styles) {
            val stage = Stage(style)
            stage.pet.poke(stage.now)
            assertEquals(3, stage.pet.sparks.size)
            var smiled = false
            var last = PetEyes.OPEN
            stage.run(1_500) { frame ->
                smiled = smiled || frame.eyes == PetEyes.HAPPY
                if (last == PetEyes.HAPPY && frame.eyes == PetEyes.OPEN) assertTrue("jumped open", frame.blink > 0.8f)
                last = frame.eyes
                for (spark in stage.pet.sparks) if (spark.alpha > 0.05f) {
                    assertTrue("heart at ${spark.out}, ${spark.y}", spark.out <= 50f && abs(spark.y) + spark.size <= 30f)
                }
            }
            assertTrue(smiled)
            assertEquals(PetEyes.OPEN, stage.pet.advance(stage.now + 20).eyes)
        }
    }

    @Test
    fun snoresStayInsideTheSmallSleepingWindow() {
        for (style in styles) {
            val stage = Stage(style, CapsulePeekPose.IDLE)
            var seen = 0
            stage.run(8_000) {
                for (spark in stage.pet.sparks) if (spark.alpha > 0.05f) {
                    seen++
                    assertTrue("snore at ${spark.out}, ${spark.y}", spark.out + spark.size <= 44f && spark.y - spark.size > -26f)
                }
            }
            assertTrue(seen > 0)
        }
    }

    @Test
    fun onlyWildSwingingMakesItDizzyAndASecondTimeMakesItSulk() {
        val stage = Stage()
        fun shake(speed: Float) = repeat(4) { i ->
            stage.pet.swing(if (i % 2 == 0) speed else -speed, stage.now)
            stage.run(150)
        }
        stage.pet.lift(stage.now)
        assertEquals(CapsulePeekPose.DRAG, stage.pet.pose)
        shake(90f)
        assertEquals(PetEyes.OPEN, stage.pet.advance(stage.now).eyes)
        shake(900f)
        assertEquals(PetEyes.DIZZY, stage.pet.advance(stage.now).eyes)
        stage.pet.land(CapsulePeekPose.ACTIVE, bounce = true, nowMs = stage.now)
        assertEquals(PetEyes.DIZZY, stage.pet.advance(stage.now).eyes)
        stage.run(3_000)
        assertEquals(PetEyes.OPEN, stage.pet.advance(stage.now).eyes)

        stage.pet.lift(stage.now)
        shake(900f)
        stage.pet.land(CapsulePeekPose.ACTIVE, bounce = true, nowMs = stage.now)
        var deepest = 0f
        stage.run(4_200) { deepest = maxOf(deepest, it.x) }
        assertTrue("sulks behind the edge: $deepest", deepest > 30f)
        assertEquals(0f, stage.pet.advance(stage.now).x, 0.5f)
    }

    @Test
    fun listeningFollowsTheVoiceAndEndsNeutral() {
        val stage = Stage()
        stage.pet.setListening(true, stage.now)
        stage.run(500)
        val quiet = stage.pet.advance(stage.now).ear
        stage.pet.voiceLevel(1f)
        stage.run(400)
        val loud = stage.pet.advance(stage.now)
        assertTrue(loud.voice > 0.9f)
        assertTrue("ears $quiet -> ${loud.ear}", loud.ear < quiet - 5f)
        stage.pet.setListening(false, stage.now)
        stage.pet.voiceLevel(1f)
        stage.run(600)
        assertEquals(0f, stage.pet.advance(stage.now).voice, 0.01f)
        assertEquals(0f, stage.pet.advance(stage.now).x, 0.01f)
    }

    @Test
    fun aStillPetShowsItsPictureUnchanged() {
        for (style in styles) for (pose in CapsulePeekPose.entries) {
            val rig = requireNotNull(CapsulePetRigs.of(style, pose))
            val mesh = CapsulePetMesh(rig, lifted = pose == CapsulePeekPose.DRAG)
            val height = 160f
            val width = height * rig.aspect
            mesh.deform(PetFrame(), width, height, unit = 3f)
            var i = 0
            for (row in 0..CapsulePetMesh.ROWS) for (column in 0..CapsulePetMesh.COLUMNS) {
                assertEquals(width * column / CapsulePetMesh.COLUMNS, mesh.points[i++], 0.01f)
                assertEquals(height * row / CapsulePetMesh.ROWS, mesh.points[i++], 0.01f)
            }
        }
    }

    @Test
    fun noMotionPullsTheCutSideOffTheScreenEdge() {
        for (style in styles) {
            val stage = Stage(style, seed = 3)
            val meshes = CapsulePeekPose.entries.associateWith {
                CapsulePetMesh(requireNotNull(CapsulePetRigs.of(style, it)), lifted = it == CapsulePeekPose.DRAG)
            }
            val unit = 3f
            fun check(frame: PetFrame) {
                val pose = stage.pet.pose
                val height = unit * if (pose == CapsulePeekPose.IDLE) 46f else 54f
                val width = height * requireNotNull(CapsulePetRigs.of(style, pose)).aspect
                val mesh = meshes.getValue(pose)
                mesh.deform(frame, width, height, unit)
                for (row in 0..CapsulePetMesh.ROWS) {
                    val x = mesh.points[(row * (CapsulePetMesh.COLUMNS + 1) + CapsulePetMesh.COLUMNS) * 2]
                    assertTrue("$style $pose row $row leaves a gap: $x of $width", x >= width - 0.05f)
                }
            }
            stage.run(16_000, each = ::check)
            stage.pet.stretch(stage.now); stage.run(3_600, each = ::check)
            stage.pet.poke(stage.now); stage.run(1_600, each = ::check)
            stage.pet.setListening(true, stage.now); stage.pet.voiceLevel(0.8f); stage.run(1_500, each = ::check)
            stage.pet.setListening(false, stage.now)
            stage.pet.setPose(CapsulePeekPose.ALERT, stage.now); stage.run(2_000, each = ::check)
            stage.pet.setPose(CapsulePeekPose.IDLE, stage.now); stage.run(20_000, each = ::check)
        }
    }

    @Test
    fun closingTheEyesSqueezesOnlyTheEyes() {
        val rig = requireNotNull(CapsulePetRigs.of(CapsuleStyle.PEEK_RUREA, CapsulePeekPose.ACTIVE))
        val mesh = CapsulePetMesh(rig, lifted = false)
        val open = PetFrame()
        val closed = PetFrame().apply { blink = 1f }
        mesh.deform(open, 100f, 200f, 3f)
        val before = mesh.points.copyOf()
        mesh.deform(closed, 100f, 200f, 3f)
        val eye = rig.eyes.first()
        var moved = 0
        for (i in before.indices step 2) {
            if (abs(mesh.points[i + 1] - before[i + 1]) < 0.01f) continue
            moved++
            assertTrue(rig.eyes.any { abs(before[i] / 100f - it.x) < it.rx * 1.6f && abs(before[i + 1] / 200f - it.y) < it.ry * 2.4f })
        }
        assertTrue(moved > 0)
        assertEquals((eye.y + eye.ry * CapsulePetMesh.LID_DROP) * 200f, mesh.eyeY(0), 0.01f)
        // Nothing of the eye may be left beside the drawn line, and no part of the face may fold over.
        for (row in 1..CapsulePetMesh.ROWS) for (column in 0..CapsulePetMesh.COLUMNS) {
            val below = (row * (CapsulePetMesh.COLUMNS + 1) + column) * 2 + 1
            val above = below - (CapsulePetMesh.COLUMNS + 1) * 2
            assertTrue(mesh.points[below] >= mesh.points[above] - 0.01f)
            val inEye = abs(before[below] / 200f - eye.y) < eye.ry && abs(before[above] / 200f - eye.y) < eye.ry &&
                abs(before[below - 1] / 100f - eye.x) < eye.rx * 0.8f
            if (inEye) assertEquals(mesh.points[above], mesh.points[below], 0.01f)
        }
        assertFalse(CapsulePetRigs.of(CapsuleStyle.DOT_MATRIX, CapsulePeekPose.ACTIVE) != null)
    }
}
