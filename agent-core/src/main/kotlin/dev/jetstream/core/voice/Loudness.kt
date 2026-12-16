package dev.jetstream.core.voice

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

internal const val SAMPLES_PER_MS = 16

/**
 * Loudness of a stretch of 16 kHz PCM in dBFS, split into the speech and the room behind it.
 *
 * The room can only be heard in a pause. When the stretch never pauses, [noiseDb] is [SILENT_DB]: nothing is
 * known against the room, so such speech is never [noisy]. A pause is told from a softly spoken syllable by
 * being either far below the speech or steady, as a fan is and a voice is not. It follows that a sound which
 * is steady from end to end is all room, and that a room full of other voices passes unnoticed here.
 * Including a moment from before the speech in the stretch makes the figure better.
 */
data class Loudness(val speechDb: Float, val noiseDb: Float, val speechMs: Long, val clipped: Boolean) {
    val aboveNoiseDb: Float get() = speechDb - noiseDb
    val noisy: Boolean get() = aboveNoiseDb < MIN_ABOVE_NOISE_DB

    /** One short slice; [energy] is the mean square around the slice's own mean, so a constant offset is not sound. */
    private class Frame(val energy: Double, val fullScale: Int) {
        val db = decibels(energy)
    }

    companion object {
        /** The level given to no sound at all, about the smallest 16 bits can hold. */
        const val SILENT_DB = -96f

        // Guesses from how speech usually looks; none was measured on a device.
        private const val MIN_ABOVE_NOISE_DB = 10f
        private const val SPEECH_FLOOR_DB = -60f
        private const val SPEECH_ABOVE_ROOM_DB = 10f
        private const val PAUSE_FRAMES = 10
        private const val STEADY_SPREAD_DB = 2.0
        private const val FULL_SCALE = 32_700
        private const val CLIPPED_SHARE = 0.005

        private const val FRAME_MS = 20
        private const val FRAME = FRAME_MS * SAMPLES_PER_MS

        fun of(pcm: ShortArray): Loudness {
            // A frame without any change in it is Android handing out silence, which says nothing about the room.
            val frames = List(pcm.size / FRAME) { frame(pcm, it * FRAME) }.filter { it.energy > 0.0 }
            if (frames.isEmpty()) return Loudness(SILENT_DB, SILENT_DB, 0, false)

            val stretches = frames.windowed(PAUSE_FRAMES.coerceAtMost(frames.size))
            val quietest = stretches.minBy(::level)
            val room = level(quietest)
            val drop = stretches.maxOf(::level) - room
            val paused = drop >= 2 * SPEECH_ABOVE_ROOM_DB || spread(quietest) <= STEADY_SPREAD_DB

            val threshold = if (paused) room + (drop / 2).coerceAtMost(SPEECH_ABOVE_ROOM_DB) else SPEECH_FLOOR_DB
            val speech = frames.filter { it.db >= threshold.coerceAtLeast(SPEECH_FLOOR_DB) }
            if (speech.isEmpty()) return level(frames).let { Loudness(it, it, 0, false) }
            return Loudness(
                // The middle one, so that a door slamming does not pass for a loud voice.
                speechDb = speech.map { it.db }.sorted()[speech.size / 2],
                noiseDb = if (paused) room else SILENT_DB,
                speechMs = speech.size.toLong() * FRAME_MS,
                clipped = speech.sumOf { it.fullScale } > speech.size * FRAME * CLIPPED_SHARE,
            )
        }

        private fun frame(pcm: ShortArray, from: Int): Frame {
            val samples = from until from + FRAME
            val mean = samples.sumOf { pcm[it].toInt() } / FRAME.toDouble()
            return Frame(samples.sumOf { (pcm[it] - mean) * (pcm[it] - mean) } / FRAME, samples.count { abs(pcm[it].toInt()) >= FULL_SCALE })
        }

        private fun level(frames: List<Frame>): Float = decibels(frames.sumOf { it.energy } / frames.size)

        private fun spread(frames: List<Frame>): Double {
            val mean = frames.sumOf { it.db.toDouble() } / frames.size
            return sqrt(frames.sumOf { (it.db - mean) * (it.db - mean) } / frames.size)
        }

        private fun decibels(energy: Double): Float = (10 * log10(energy / (32_768.0 * 32_768.0))).toFloat().coerceAtLeast(SILENT_DB)
    }
}
