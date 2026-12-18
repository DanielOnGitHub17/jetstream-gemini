package dev.jetstream.core

import dev.jetstream.core.gesture.Bounds
import dev.jetstream.core.gesture.Gesture
import dev.jetstream.core.gesture.Gestures
import dev.jetstream.core.gesture.Point
import dev.jetstream.core.gesture.Stroke
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GestureTest {
    private val screen = Bounds(0f, 0f, 1079f, 2339f)

    @Test
    fun `tap is one short stroke at the point`() {
        val g = Gestures.tap(Point(10f, 20f))
        assertEquals(listOf(Stroke(listOf(Point(10f, 20f)), 0, Gestures.TAP_MS)), g.strokes)
    }

    @Test
    fun `double tap is two taps that do not overlap in time`() {
        val (first, second) = Gestures.doubleTap(Point(5f, 5f)).strokes
        assertTrue(second.startMs > first.endMs)
        assertTrue(second.startMs - first.endMs < 300, "gap must stay under the double-tap timeout")
        assertEquals(first.points, second.points)
    }

    @Test
    fun `drag holds at the start before moving`() {
        val stroke = Gestures.drag(Point(0f, 0f), Point(100f, 0f), holdMs = 600, moveMs = 400).strokes.single()
        assertEquals(600, stroke.holdMs)
        assertEquals(1000, stroke.endMs)
        assertEquals(listOf(Point(0f, 0f), Point(100f, 0f)), stroke.points)
    }

    @Test
    fun `pinch out moves two fingers apart symmetrically around the centre`() {
        val center = Point(500f, 1000f)
        val (a, b) = Gestures.pinch(center, 100f, 400f, screen).strokes
        assertEquals(Point(450f, 1000f), a.points.first())
        assertEquals(Point(300f, 1000f), a.points.last())
        assertEquals(Point(550f, 1000f), b.points.first())
        assertEquals(Point(700f, 1000f), b.points.last())
        assertEquals(a.startMs, b.startMs)
        assertEquals(a.durationMs, b.durationMs)
    }

    @Test
    fun `pinch near an edge stays on screen and keeps its centre`() {
        val center = Point(50f, 1000f)
        val strokes = Gestures.pinch(center, 100f, 2000f, screen).strokes
        strokes.flatMap { it.points }.forEach { assertTrue(screen.contains(it), "$it is off screen") }
        val ends = strokes.map { it.points.last() }
        assertTrue(abs((ends[0].x + ends[1].x) / 2f - center.x) < 0.01f)
    }

    @Test
    fun `pinch in ends closer than it starts`() {
        val (a, b) = Gestures.pinch(Point(500f, 500f), 600f, 100f, screen).strokes
        assertTrue(abs(a.points.last().x - b.points.last().x) < abs(a.points.first().x - b.points.first().x))
    }

    @Test
    fun `gesture limits are enforced`() {
        val one = Stroke(listOf(Point(0f, 0f)), 0, 50)
        assertFailsWith<IllegalArgumentException> { Gesture(emptyList()) }
        assertFailsWith<IllegalArgumentException> { Gesture(List(Gesture.MAX_STROKES + 1) { one }) }
        assertFailsWith<IllegalArgumentException> { Gesture(listOf(one.copy(durationMs = Gesture.MAX_DURATION_MS + 1))) }
        assertFailsWith<IllegalArgumentException> { Stroke(emptyList(), 0, 50) }
        assertFailsWith<IllegalArgumentException> { Stroke(listOf(Point(0f, 0f)), 0, 0) }
        assertEquals(350, Gesture(listOf(one, one.copy(startMs = 300))).totalDurationMs)
        assertEquals(1, Gesture(List(Gesture.MAX_STROKES) { one.copy(startMs = it * 100L) }).mostDownAtOnce())
        assertFailsWith<IllegalArgumentException> { Gesture(List(Gesture.MAX_FINGERS + 1) { one }) }
    }
}
