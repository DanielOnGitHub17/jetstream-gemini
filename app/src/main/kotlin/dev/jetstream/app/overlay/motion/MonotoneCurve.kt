package dev.jetstream.app.overlay.motion

/**
 * A smooth curve through knots that never overshoots them: cubic Hermite pieces whose tangents are the
 * harmonic mean of the neighbouring slopes (zero where the data turns, and flat at both ends).
 * Outside the knots the curve holds the first or last value.
 */
class MonotoneCurve(vararg knots: Pair<Float, Float>) {
    private val xs = FloatArray(knots.size) { knots[it].first }
    private val ys = FloatArray(knots.size) { knots[it].second }
    private val tangents = FloatArray(knots.size)

    init {
        require(knots.size >= 2) { "a curve needs two knots" }
        for (i in 1 until xs.size) require(xs[i] > xs[i - 1]) { "knots must rise in x" }
        val slopes = FloatArray(xs.size - 1) { (ys[it + 1] - ys[it]) / (xs[it + 1] - xs[it]) }
        for (i in 1 until xs.size - 1) {
            val before = slopes[i - 1]
            val after = slopes[i]
            tangents[i] = if (before * after > 0f) 2f * before * after / (before + after) else 0f
        }
    }

    operator fun invoke(x: Float): Float {
        if (x <= xs.first()) return ys.first()
        if (x >= xs.last()) return ys.last()
        var i = 1
        while (xs[i] < x) i++
        val width = xs[i] - xs[i - 1]
        val t = (x - xs[i - 1]) / width
        val t2 = t * t
        val t3 = t2 * t
        return (2f * t3 - 3f * t2 + 1f) * ys[i - 1] +
            (t3 - 2f * t2 + t) * width * tangents[i - 1] +
            (-2f * t3 + 3f * t2) * ys[i] +
            (t3 - t2) * width * tangents[i]
    }
}
