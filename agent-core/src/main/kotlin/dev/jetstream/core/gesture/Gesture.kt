package dev.jetstream.core.gesture

import kotlin.math.cos
import kotlin.math.sin

data class Point(val x: Float, val y: Float)

/**
 * One finger's path. The finger goes down at [points].first() at [startMs], optionally stays
 * there for [holdMs], then travels through the remaining points over [durationMs].
 */
data class Stroke(
    val points: List<Point>,
    val startMs: Long,
    val durationMs: Long,
    val holdMs: Long = 0,
) {
    init {
        require(points.isNotEmpty()) { "a stroke needs at least one point" }
        require(startMs >= 0) { "startMs must not be negative" }
        require(durationMs > 0) { "durationMs must be positive" }
        require(holdMs >= 0) { "holdMs must not be negative" }
    }

    val endMs: Long get() = startMs + holdMs + durationMs
}

data class Gesture(val strokes: List<Stroke>) {
    init {
        require(strokes.isNotEmpty()) { "a gesture needs at least one stroke" }
        require(strokes.size <= MAX_STROKES) { "at most $MAX_STROKES strokes per gesture" }
        require(mostDownAtOnce() <= MAX_FINGERS) { "at most $MAX_FINGERS fingers down at once" }
        require(totalDurationMs <= MAX_DURATION_MS) { "gesture longer than $MAX_DURATION_MS ms" }
    }

    val totalDurationMs: Long get() = strokes.maxOf { it.endMs }

    fun mostDownAtOnce(): Int = strokes.maxOf { s -> strokes.count { it.startMs <= s.startMs && s.startMs < it.endMs } }

    companion object {
        /** Android's own limit per gesture; strokes one after another are how a picture is drawn in one turn. */
        const val MAX_STROKES = 20
        const val MAX_FINGERS = 10
        const val MAX_DURATION_MS = 30_000L
    }
}

object Gestures {
    const val TAP_MS = 60L
    const val DOUBLE_TAP_GAP_MS = 120L

    fun tap(at: Point): Gesture = Gesture(listOf(Stroke(listOf(at), 0, TAP_MS)))

    fun doubleTap(at: Point): Gesture = Gesture(
        listOf(
            Stroke(listOf(at), 0, TAP_MS),
            Stroke(listOf(at), TAP_MS + DOUBLE_TAP_GAP_MS, TAP_MS),
        )
    )

    fun longPress(at: Point, durationMs: Long): Gesture =
        Gesture(listOf(Stroke(listOf(at), 0, durationMs)))

    fun swipe(from: Point, to: Point, durationMs: Long): Gesture =
        Gesture(listOf(Stroke(listOf(from, to), 0, durationMs)))

    fun drag(from: Point, to: Point, holdMs: Long, moveMs: Long = 600): Gesture =
        Gesture(listOf(Stroke(listOf(from, to), 0, moveMs, holdMs)))

    /**
     * Two fingers on a line through [center], moving from [startDistance] apart to [endDistance]
     * apart. Fingers are kept inside [bounds] by shrinking the distances, never by moving the centre.
     */
    fun pinch(
        center: Point,
        startDistance: Float,
        endDistance: Float,
        bounds: Bounds,
        durationMs: Long = 500,
        angleRadians: Double = 0.0,
    ): Gesture {
        val dx = cos(angleRadians).toFloat()
        val dy = sin(angleRadians).toFloat()
        val limit = maxHalfDistance(center, dx, dy, bounds)
        fun finger(sign: Int, distance: Float): Point {
            val half = (distance / 2f).coerceIn(MIN_PINCH_HALF, maxOf(MIN_PINCH_HALF, limit))
            return Point(center.x + sign * dx * half, center.y + sign * dy * half)
        }
        return Gesture(
            listOf(
                Stroke(listOf(finger(-1, startDistance), finger(-1, endDistance)), 0, durationMs),
                Stroke(listOf(finger(1, startDistance), finger(1, endDistance)), 0, durationMs),
            )
        )
    }

    private const val MIN_PINCH_HALF = 8f
    private const val EDGE_MARGIN = 4f

    private fun maxHalfDistance(c: Point, dx: Float, dy: Float, b: Bounds): Float {
        var limit = Float.MAX_VALUE
        if (dx != 0f) limit = minOf(limit, (minOf(c.x - b.left, b.right - c.x) - EDGE_MARGIN) / kotlin.math.abs(dx))
        if (dy != 0f) limit = minOf(limit, (minOf(c.y - b.top, b.bottom - c.y) - EDGE_MARGIN) / kotlin.math.abs(dy))
        return limit
    }
}

data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    fun contains(p: Point): Boolean = p.x >= left && p.x <= right && p.y >= top && p.y <= bottom
}
