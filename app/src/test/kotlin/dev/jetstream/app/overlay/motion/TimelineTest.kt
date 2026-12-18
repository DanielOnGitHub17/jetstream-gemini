package dev.jetstream.app.overlay.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The timeline read at the reference's own keyframe times. */
class TimelineTest {
    private val eps = 1e-3f

    @Test
    fun listeningInReachesItsKeyframes() {
        val track = Timeline.listenIn
        assertEquals(0f, track.valueAt(0f), eps)
        assertEquals(.648f * Easing.timed(0f, .555556f)(.5f), track.valueAt(110f), eps)
        assertEquals(.648f, track.valueAt(220f), eps)
        assertEquals(1f, track.valueAt(495f), eps)
        assertEquals(495f, track.durationMs, eps)
    }

    @Test
    fun microphoneLeavesAfterItsDelay() {
        assertEquals(1f, Timeline.micOut.valueAt(45f), eps)
        assertEquals(.5f, Timeline.micOut.valueAt(45f + 137.5f), eps)
        assertEquals(0f, Timeline.micOut.valueAt(320f), eps)
        assertEquals(1f, Timeline.micIn.valueAt(83.333333f + 136.666667f + 275f), eps)
        assertEquals(.47354f, Timeline.micIn.valueAt(83.333333f + 136.666667f), eps)
    }

    @Test
    fun stopButtonFollowsListening() {
        val pose = Pose()
        val c = Choreography()
        c.listening.snap(.5f)
        pose.read(c)
        assertEquals(smoothstep(.08f, .88f, .5f), pose.stopOpacity, eps)
        assertEquals(.73f, pose.stopScale, eps)
        c.listening.snap(0f)
        pose.read(c)
        assertEquals(0f, pose.stopOpacity, eps)
        assertEquals(.46f, pose.stopScale, eps)
    }

    @Test
    fun morphAndUnfoldRunOnTheirOwnClocks() {
        assertEquals(.5f, Timeline.morphIn.valueAt(688.333333f / 2f), eps)
        assertEquals(1f, Timeline.morphIn.valueAt(688.333333f), eps)
        assertEquals(0f, Timeline.unfold.valueAt(200f), eps)
        assertEquals(.5f, Timeline.unfold.valueAt(200f + 488.333333f / 2f), eps)
        assertEquals(1f, Timeline.unfold.valueAt(688.333333f), eps)
    }

    @Test
    fun collapseStepsThenGlides() {
        val track = Timeline.morphOut
        assertEquals(.708333f, track.valueAt(16.666667f), eps)
        assertEquals(.416667f, track.valueAt(83.333333f), eps)
        assertEquals(.208333f, track.valueAt(166.666667f), eps)
        assertEquals(0f, track.valueAt(250f), eps)
        assertEquals(250f, track.durationMs, eps)
    }

    @Test
    fun barBouncesAsItLands() {
        val track = Timeline.bounce
        assertEquals(0f, track.valueAt(200f), eps)
        assertEquals(18f, track.valueAt(316.666667f), eps)
        assertEquals(6f, track.valueAt(500f), eps)
        assertEquals(0f, track.valueAt(666.666667f), eps)
    }

    @Test
    fun lightSweepsAcrossOnArrival() {
        assertEquals(1f, Timeline.flare.valueAt(166.666667f), eps)
        assertEquals(.94f, Timeline.flare.valueAt(366.666667f), eps)
        assertEquals(0f, Timeline.flare.valueAt(666.666667f), eps)
        assertEquals(0f, Timeline.flare.end, eps)
        assertEquals(-18f, Timeline.lightAngle.valueAt(333.333333f + 416.666667f), eps)
        assertEquals(52f, Timeline.lightAngle.end, eps)
        assertEquals(.78f, Timeline.fill.valueAt(833.333333f + 666.666667f), eps)
    }

    @Test
    fun breathingLoopsSeamlessly() {
        val track = Timeline.breathe
        assertEquals(track.from, track.end, eps)
        assertEquals(5f, track.valueAt(1016.666666f), eps)
        assertEquals(-5f, track.valueAt(3516.666666f), eps)
    }

    @Test
    fun breathingStopsAndSettlesWhenCalledEveryFrame() {
        // The view asks for breathing on or off every frame; once off, the fade must finish and frames stop.
        val c = Choreography()
        c.go(Mode.WORKING, 0L, animate = true)
        var now = 0L
        while (now < 3000L) { c.breathing(now, on = true); c.update(now); now += 16L }
        c.go(Mode.IDLE, now, animate = true)
        val stopAt = now
        while (now < stopAt + 2000L) { c.breathing(now, on = false); c.update(now); now += 16L }
        assertEquals(false, c.breathe.moving)
        assertEquals(0f, c.breathe.value, eps)
        assertEquals(false, c.update(now))
    }

    @Test
    fun openingTheFlowerTakesTheReferenceTime() {
        val c = Choreography()
        c.go(Mode.LISTENING, 0L, animate = true)
        c.update(344L)
        assertEquals(.5f, c.morph.value, 2e-3f)
        c.update(689L)
        assertEquals(1f, c.morph.value, eps)
        assertEquals(1f, c.unfold.value, eps)
        val pose = Pose().apply { read(c) }
        assertEquals(1f, pose.tint, eps)
        assertEquals(1f, pose.cursor, eps)
        assertEquals(0f, pose.content, eps)
        assertEquals(0f, pose.widthBlend, 5e-3f)
        assertEquals(1f, pose.heightBlend, eps)
        c.update(5_000L)
        assertFalse(c.transitioning)
        assertEquals(1f, c.pill.value, eps)
    }

    @Test
    fun aCloseThatInterruptsAnOpenTurnsBackWithoutAJump() {
        val c = Choreography()
        c.go(Mode.WORKING, 0L, animate = true)
        c.update(300L)
        val mid = c.morph.value
        assertTrue(mid > 0f && mid < 1f)
        c.go(Mode.IDLE, 300L, animate = true)
        c.update(300L)
        assertEquals(mid, c.morph.value, eps)
        var before = mid
        var t = 300L
        while (t < 1_200L) {
            t += 8L
            c.update(t)
            assertTrue("morph rose again at $t ms", c.morph.value <= before + 1e-4f)
            before = c.morph.value
        }
        assertEquals(0f, c.morph.value, eps)
    }

    @Test
    fun anOpenThatInterruptsACloseResumesFromThere() {
        val c = Choreography()
        c.go(Mode.WORKING, 0L, animate = true)
        c.update(2_000L)
        c.go(Mode.IDLE, 2_000L, animate = true)
        c.update(2_100L)
        val partway = c.morph.value
        assertTrue(partway > 0f && partway < 1f)
        c.go(Mode.LISTENING, 2_100L, animate = true)
        c.update(2_100L)
        assertEquals(partway, c.morph.value, eps)
        // The rest of the way takes the matching share of the 688 ms.
        c.update(2_100L + (688.333333f * (1f - partway)).toLong() + 1L)
        assertEquals(1f, c.morph.value, eps)
    }

    @Test
    fun restingFrostsThenWakes() {
        val c = Choreography()
        c.go(Mode.WORKING, 0L, animate = true)
        c.update(2_000L)
        c.go(Mode.RESTING, 2_000L, animate = true)
        c.update(2_450L)
        val pose = Pose().apply { read(c) }
        assertEquals(1f, pose.resting, eps)
        assertEquals(0f, pose.glint, eps)
        c.update(2_450L + 1_167L)
        assertEquals(1f, c.glint.value, eps)
        c.go(Mode.LISTENING, 4_000L, animate = true)
        c.update(4_450L)
        assertEquals(0f, c.rest.value, eps)
    }

    @Test
    fun withoutAnimationEveryValueSnaps() {
        val c = Choreography()
        c.go(Mode.WORKING, 0L, animate = false)
        assertFalse(c.transitioning)
        assertEquals(1f, c.morph.value, eps)
        assertEquals(1f, c.pill.value, eps)
        c.go(Mode.IDLE, 10L, animate = false)
        assertEquals(0f, c.morph.value, eps)
        assertEquals(1f, c.mic.value, eps)
    }
}
