package dev.jetstream.app.overlay.motion

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * A damped spring for sizes and fades that can be retargeted at any moment: changing [target] keeps the
 * current position and velocity, so a change of mind mid-move bends the motion instead of jumping it.
 * [stiffness] is per second squared; a [dampingRatio] of 1 arrives without overshoot.
 */
class Spring(initial: Float, private val stiffness: Float = 420f, dampingRatio: Float = .9f, private val precision: Float = .001f) {
    var value = initial
        private set
    var velocity = 0f
        private set
    var target = initial
    private val damping = 2f * dampingRatio * sqrt(stiffness)

    val moving: Boolean get() = abs(target - value) > precision || abs(velocity) > precision * 10f

    fun snap(to: Float) {
        value = to
        target = to
        velocity = 0f
    }

    /** Advances by [dtMs]; returns whether it is still moving. Small fixed substeps keep it stable at any frame rate. */
    fun step(dtMs: Float): Boolean {
        var remaining = dtMs.coerceIn(0f, 64f) / 1000f
        while (remaining > 0f) {
            val h = minOf(remaining, MAX_STEP_S)
            val acceleration = -stiffness * (value - target) - damping * velocity
            velocity += acceleration * h
            value += velocity * h
            remaining -= h
        }
        if (!moving) snap(target)
        return moving
    }

    private companion object {
        const val MAX_STEP_S = .004f
    }
}
