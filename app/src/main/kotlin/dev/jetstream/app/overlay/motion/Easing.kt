package dev.jetstream.app.overlay.motion

import kotlin.math.abs

/** Maps progress 0..1 to eased progress. Plain functions so the motion code stays free of Android. */
fun interface Easing {
    operator fun invoke(t: Float): Float

    companion object {
        val Linear = Easing { it }

        /**
         * A cubic Bézier whose x handles sit at 1/3 and 2/3, so x moves evenly with time and only y bends.
         * [y1] and [y2] are the heights of the two handles. Most of the indicator's keyframes ease this way.
         */
        fun timed(y1: Float, y2: Float) = Easing { t ->
            val u = 1f - t
            3f * u * u * t * y1 + 3f * u * t * t * y2 + t * t * t
        }

        /** The same curve as CSS `cubic-bezier(x1, y1, x2, y2)`. */
        fun bezier(x1: Float, y1: Float, x2: Float, y2: Float): Easing = CubicBezier(x1, y1, x2, y2)

        /** Ease in and out with straight halves, for steps that should read as one even move. */
        val InOutQuad = Easing { t -> if (t < .5f) 2f * t * t else 1f - 2f * (1f - t) * (1f - t) }

        /** Ease in and out for whole moves: `timed(0, 1)`. */
        val Standard = timed(0f, 1f)
    }
}

/** A CSS-style cubic Bézier: find the curve parameter whose x is the time, then read y there. */
private class CubicBezier(private val x1: Float, private val y1: Float, private val x2: Float, private val y2: Float) : Easing {
    private fun coordinate(s: Float, a: Float, b: Float): Float {
        val u = 1f - s
        return 3f * u * u * s * a + 3f * u * s * s * b + s * s * s
    }

    private fun slope(s: Float, a: Float, b: Float): Float {
        val u = 1f - s
        return 3f * u * u * a + 6f * u * s * (b - a) + 3f * s * s * (1f - b)
    }

    override fun invoke(t: Float): Float {
        if (t <= 0f) return 0f
        if (t >= 1f) return 1f
        // Newton's method converges in a few steps for well-behaved handles; bisection catches the rest.
        var s = t
        repeat(8) {
            val error = coordinate(s, x1, x2) - t
            if (abs(error) < 1e-6f) return coordinate(s, y1, y2)
            val d = slope(s, x1, x2)
            if (abs(d) < 1e-6f) return@repeat
            s = (s - error / d).coerceIn(0f, 1f)
        }
        var lo = 0f
        var hi = 1f
        s = t
        repeat(24) {
            val x = coordinate(s, x1, x2)
            if (abs(x - t) < 1e-6f) return coordinate(s, y1, y2)
            if (x < t) lo = s else hi = s
            s = (lo + hi) / 2f
        }
        return coordinate(s, y1, y2)
    }
}

fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

fun clamp01(x: Float) = x.coerceIn(0f, 1f)

/** Hermite smoothstep between [edge0] and [edge1], as in shading languages. */
fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
    val t = clamp01((x - edge0) / (edge1 - edge0))
    return t * t * (3f - 2f * t)
}
