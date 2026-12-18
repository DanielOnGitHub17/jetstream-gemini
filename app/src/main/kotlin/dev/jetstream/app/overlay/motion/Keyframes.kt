package dev.jetstream.app.overlay.motion

/** One leg of a [Track]: move to [to] over [durationMs], shaped by [ease]. */
class Segment(val to: Float, val durationMs: Float, val ease: Easing = Easing.Standard)

/**
 * A value moving through keyframes: it waits [delayMs] at [from], then runs each segment in turn and
 * stays at the last value. Times are in milliseconds since the track started.
 */
class Track(val from: Float, val segments: List<Segment>, val delayMs: Float = 0f) {
    val durationMs: Float = delayMs + segments.sumOf { it.durationMs.toDouble() }.toFloat()
    val end: Float get() = segments.lastOrNull()?.to ?: from

    fun valueAt(elapsedMs: Float): Float {
        var t = elapsedMs - delayMs
        if (t <= 0f) return from
        var start = from
        for (segment in segments) {
            if (t < segment.durationMs) return lerp(start, segment.to, segment.ease(t / segment.durationMs))
            t -= segment.durationMs
            start = segment.to
        }
        return end
    }

    /** The same moves begun from [value] instead, so that taking over a value halfway never makes it jump. */
    fun from(value: Float) = Track(value, segments, delayMs)

    /** Every duration and the delay multiplied by [factor]: a move that has less way to go takes less time. */
    fun scaled(factor: Float) = Track(from, segments.map { Segment(it.to, it.durationMs * factor, it.ease) }, delayMs * factor)

    fun delayed(ms: Float) = Track(from, segments, delayMs + ms)

    companion object {
        fun to(from: Float, to: Float, durationMs: Float, ease: Easing = Easing.Standard, delayMs: Float = 0f) =
            Track(from, listOf(Segment(to, durationMs, ease)), delayMs)
    }
}

/**
 * A value the indicator draws from. It either rests or follows one [Track]; a new track always starts
 * where the value is now, so a transition cut short turns around without a jump. A [looping] track
 * repeats until replaced and must end where it began.
 */
class Channel(initial: Float) {
    var value: Float = initial
        private set
    private var track: Track? = null
    private var startedAt = 0L
    /** Whether it is playing a track over and over rather than once. */
    var looping = false
        private set

    val moving: Boolean get() = track != null
    val target: Float get() = track?.end ?: value

    fun play(track: Track, now: Long, startFromCurrent: Boolean = true) {
        this.track = if (startFromCurrent) track.from(value) else track
        startedAt = now
        looping = false
        if (track.durationMs <= 0f) settle()
    }

    fun loop(track: Track, now: Long) {
        this.track = track
        startedAt = now
        looping = true
    }

    fun snap(to: Float) {
        track = null
        value = to
    }

    /** Moves to [now]; returns whether the channel is still moving. */
    fun update(now: Long): Boolean {
        val current = track ?: return false
        val elapsed = (now - startedAt).toFloat()
        if (looping) {
            value = current.valueAt(elapsed % current.durationMs)
            return true
        }
        if (elapsed >= current.durationMs) {
            settle()
            return false
        }
        value = current.valueAt(elapsed)
        return true
    }

    private fun settle() {
        value = track?.end ?: value
        track = null
    }
}
