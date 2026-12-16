package dev.jetstream.core.voice

import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Cuts microphone audio into utterances on the device, so that only speech leaves it. An utterance opens on a voice,
 * with a little of what came before so the first word is whole, stays open through short pauses, and ends after
 * [holdMs] of silence. Sound is told from the room by its level over a floor that follows the room.
 */
class UtteranceCollector(
    private val rate: Int,
    /** Silence that ends an utterance. May be changed while one is open, to wait longer for a sentence that stops mid-way. */
    @Volatile var holdMs: Long,
    /** Silence after which the audio so far is worth transcribing ahead of the end. */
    private val earlyMs: Long = 600,
    private val preRollMs: Long = 300,
    private val openAfterMs: Long = 100,
    private val longestMs: Long = 30_000,
) {
    sealed interface Event {
        data object Began : Event

        /** The speaker has paused: [pcm] is everything so far, in case this is the end. */
        class Paused(val pcm: ShortArray) : Event

        /** They went on after a pause; what was made of the audio so far is out of date. */
        data object Resumed : Event
        class Ended(val pcm: ShortArray) : Event
    }

    private val before = ArrayDeque<ShortArray>()
    private var beforeSamples = 0
    private val taken = ArrayList<ShortArray>()
    private var open = false
    private var floor = Float.NaN
    private var voicedRun = 0L
    private var silence = 0L
    private var length = 0L
    private var paused = false

    val isOpen: Boolean get() = open
    val silentMs: Long get() = silence

    /** Takes the next stretch of audio, a few tens of milliseconds, and says what changed, if anything. */
    fun add(frame: ShortArray): Event? {
        val ms = frame.size * 1000L / rate
        val voiced = voiced(level(frame))
        if (!open) {
            before.addLast(frame)
            beforeSamples += frame.size
            while (beforeSamples - before.first().size >= (preRollMs + openAfterMs) * rate / 1000) beforeSamples -= before.removeFirst().size
            voicedRun = if (voiced) voicedRun + ms else 0
            if (voicedRun < openAfterMs) return null
            open = true
            taken += before
            before.clear()
            beforeSamples = 0
            length = taken.sumOf { it.size } * 1000L / rate
            silence = 0
            paused = false
            return Event.Began
        }
        taken += frame
        length += ms
        if (voiced) {
            silence = 0
            if (paused) {
                paused = false
                return Event.Resumed
            }
            if (length < longestMs) return null
        } else silence += ms
        if (silence >= holdMs || length >= longestMs) {
            val pcm = joined()
            taken.clear()
            open = false
            voicedRun = 0
            return Event.Ended(pcm)
        }
        if (!paused && silence >= earlyMs) {
            paused = true
            return Event.Paused(joined())
        }
        return null
    }

    private fun joined(): ShortArray {
        val all = ShortArray(taken.sumOf { it.size })
        var at = 0
        for (part in taken) {
            part.copyInto(all, at)
            at += part.size
        }
        return all
    }

    private fun voiced(db: Float): Boolean {
        // The floor drops to a quieter room at once and climbs towards a louder one slowly, so a voice does not raise it.
        // Listening may open on someone already speaking, so the first level heard is not trusted to be the room past a point.
        floor = if (floor.isNaN()) minOf(db, LOUDEST_FIRST_FLOOR_DB) else if (db < floor) db else floor + FLOOR_RISE_DB
        return db > floor + OVER_FLOOR_DB && db > QUIETEST_VOICE_DB
    }

    companion object {
        private const val FLOOR_RISE_DB = 0.02f
        private const val OVER_FLOOR_DB = 10f
        private const val LOUDEST_FIRST_FLOOR_DB = -45f
        private const val QUIETEST_VOICE_DB = -50f

        /** Level in decibels below full scale; silence is far below any voice. */
        fun level(frame: ShortArray): Float {
            if (frame.isEmpty()) return -120f
            var sum = 0.0
            for (s in frame) sum += s.toDouble() * s
            val rms = sqrt(sum / frame.size) / 32768.0
            return if (rms <= 0) -120f else (20 * log10(rms)).toFloat()
        }
    }
}
