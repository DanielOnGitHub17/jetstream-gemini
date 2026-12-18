package dev.jetstream.app.overlay.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionMathTest {
    private val eps = 1e-3f

    @Test
    fun timedEaseIsACubicInYWithEvenX() {
        val ease = Easing.timed(0f, .555556f)
        assertEquals(0f, ease(0f), eps)
        assertEquals(1f, ease(1f), eps)
        // 3(1-t)t²·b + t³ at t = 1/2
        assertEquals(3f * .5f * .25f * .555556f + .125f, ease(.5f), eps)
        assertEquals(.5f, Easing.Standard(.5f), eps)
    }

    @Test
    fun bezierMatchesCss() {
        // CSS `ease` is cubic-bezier(.25, .1, .25, 1); browsers give about 0.8024 halfway.
        val ease = Easing.bezier(.25f, .1f, .25f, 1f)
        assertEquals(.8024f, ease(.5f), 2e-3f)
        assertEquals(0f, ease(0f), eps)
        assertEquals(1f, ease(1f), eps)
        // A straight diagonal is linear.
        val linear = Easing.bezier(1f / 3f, 1f / 3f, 2f / 3f, 2f / 3f)
        for (i in 0..10) assertEquals(i / 10f, linear(i / 10f), eps)
    }

    @Test
    fun skydiveBezierRisesWithoutOvershoot() {
        val ease = Easing.bezier(.25f, .767046f, .53f, 1f)
        var before = 0f
        for (i in 1..100) {
            val y = ease(i / 100f)
            assertTrue(y >= before - 1e-5f)
            assertTrue(y <= 1f + 1e-5f)
            before = y
        }
    }

    @Test
    fun monotoneCurvePassesThroughKnotsAndNeverOvershoots() {
        val curve = MonotoneCurve(0f to 0f, 1f to 1f, 2f to 1f, 3f to 4f)
        assertEquals(0f, curve(0f), eps)
        assertEquals(1f, curve(1f), eps)
        assertEquals(1f, curve(2f), eps)
        assertEquals(4f, curve(3f), eps)
        // Flat between equal knots: a plain spline would bulge here.
        for (i in 0..20) assertEquals(1f, curve(1f + i / 20f), eps)
        assertEquals(0f, curve(-5f), eps)
        assertEquals(4f, curve(9f), eps)
    }

    @Test
    fun poseTablesHitTheReferenceValues() {
        assertEquals(547f, Pose.halfWidthAt(220f), eps)
        assertEquals(486f, Pose.halfWidthAt(225f), eps)
        assertEquals(243f, Pose.halfWidthAt(239f), eps)
        assertEquals(82f, Pose.halfHeightAt(220f), eps)
        assertEquals(251f, Pose.halfHeightAt(244f), eps)
        assertEquals(.72f, Pose.petalsAt(232f), eps)
        assertEquals(.97f, Pose.tintAt(233f), eps)
        assertEquals(.65f, Pose.contentAt(225f), eps)
        // The width only falls while the bar closes up.
        var before = Float.MAX_VALUE
        var g = 220f
        while (g <= 239f) {
            val w = Pose.halfWidthAt(g)
            assertTrue(w <= before + 1e-3f)
            before = w
            g += .25f
        }
    }

    @Test
    fun springRetargetKeepsPositionAndVelocity() {
        val spring = Spring(0f)
        spring.target = 1f
        repeat(5) { spring.step(16f) }
        val value = spring.value
        val velocity = spring.velocity
        assertTrue(velocity > 0f)
        spring.target = -1f
        assertEquals(value, spring.value, 0f)
        assertEquals(velocity, spring.velocity, 0f)
        repeat(200) { spring.step(16f) }
        assertFalse(spring.moving)
        assertEquals(-1f, spring.value, 0f)
    }
}
