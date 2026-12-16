package dev.jetstream.app.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.SystemClock
import dev.jetstream.core.gesture.Gesture
import dev.jetstream.core.gesture.Point
import dev.jetstream.core.gesture.Stroke
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/** Turns core gestures into framework gestures, including press-hold-then-move as a continued stroke. */
class GestureDispatcher(private val service: AccessibilityService) {

    suspend fun dispatch(gesture: Gesture): Boolean {
        val held = gesture.strokes.filter { it.holdMs > 0 }
        if (held.isEmpty()) return dispatch(gesture.strokes.map(::simpleStroke))
        if (held.size != gesture.strokes.size) return false

        val holds = held.map { stroke ->
            GestureDescription.StrokeDescription(pointPath(stroke.points.first()), stroke.startMs, stroke.holdMs, true)
        }
        val pressedAt = SystemClock.uptimeMillis()
        if (!dispatch(holds)) return false
        // The system reports a stationary continued stroke as finished almost at once, with the
        // finger still down, so the rest of the hold has to be waited out here.
        val longestHold = held.maxOf { it.startMs + it.holdMs }
        try {
            delay(longestHold - (SystemClock.uptimeMillis() - pressedAt))
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                dispatch(held.mapIndexed { i, stroke -> holds[i].continueStroke(pointPath(stroke.points.first()), 0, 1, false) })
            }
            throw e
        }
        val moves = held.mapIndexed { i, stroke ->
            holds[i].continueStroke(path(stroke.points), 0, stroke.durationMs, false)
        }
        return dispatch(moves)
    }

    private fun simpleStroke(stroke: Stroke) =
        GestureDescription.StrokeDescription(path(stroke.points), stroke.startMs, stroke.durationMs)

    private suspend fun dispatch(strokes: List<GestureDescription.StrokeDescription>): Boolean {
        val description = GestureDescription.Builder().apply { strokes.forEach(::addStroke) }.build()
        return suspendCancellableCoroutine { continuation ->
            val callback = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription) {
                    if (continuation.isActive) continuation.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription) {
                    if (continuation.isActive) continuation.resume(false)
                }
            }
            if (!service.dispatchGesture(description, callback, null) && continuation.isActive) {
                continuation.resume(false)
            }
        }
    }

    private fun path(points: List<Point>): Path {
        if (points.size == 1) return pointPath(points.first())
        return Path().apply {
            moveTo(points.first().x, points.first().y)
            points.drop(1).forEach { lineTo(it.x, it.y) }
        }
    }

    // A path needs at least one segment, so a stationary finger is a zero-length line.
    private fun pointPath(p: Point) = Path().apply {
        moveTo(p.x, p.y)
        lineTo(p.x, p.y)
    }
}
