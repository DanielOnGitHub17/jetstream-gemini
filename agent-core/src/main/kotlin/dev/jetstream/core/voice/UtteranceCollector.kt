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
    /** Sound without a pause for this long is worth transcribing, to find out whether words are still being added. */
    private val checkEveryMs: Long = 5_000,
) {
    sealed interface Event {
        data object Began : Event

        /** The speaker has paused: [pcm] is everything so far, in case this is the end. */
        class Paused(val pcm: ShortArray) : Event

        /** They went on after a pause; what was made of the audio so far is out of date. */
        data object Resumed : Event

        /** Sound has gone on for [checkEveryMs] with no pause in it: [pcm] is everything so far. A steady noise near the voice looks like this too. */
        class GoingOn(val pcm: ShortArray) : Event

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
    private var speaker = Float.NaN
    private var openingSum = 0f
    private var openingFrames = 0
    private var nearRun = 0L
    private var passedOver = 0L
    private var markedAt = 0L
    private var bed = Float.NaN
    private var loudRun = 0L
    private var softRun = 0L
    private var surgeFrom: Long? = null
    private var surged: Long? = null

    /** The level of the voice that opened the utterance, in decibels below full scale, followed as it rises and falls. */
    val speakerDb: Float get() = speaker
    val roomDb: Float get() = floor

    /** Sound in the open utterance that was louder than the room and too quiet to be its speaker: other people, music. */
    val passedOverMs: Long get() = passedOver

    val isOpen: Boolean get() = open

    /** How long the open stretch has gone on, what was let go by [trim] included. */
    var soundMs = 0L
        private set
    val silentMs: Long get() = silence

    /** Takes the next stretch of audio, a few tens of milliseconds, and says what changed, if anything. */
    fun add(frame: ShortArray): Event? {
        val ms = frame.size * 1000L / rate
        val db = level(frame)
        val voiced = voiced(db)
        if (!open) {
            before.addLast(frame)
            beforeSamples += frame.size
            while (beforeSamples - before.first().size >= (preRollMs + openAfterMs) * rate / 1000) beforeSamples -= before.removeFirst().size
            if (voiced) {
                voicedRun += ms
                openingSum += db
                openingFrames++
            } else {
                voicedRun = 0
                openingSum = 0f
                openingFrames = 0
            }
            if (voicedRun < openAfterMs) return null
            open = true
            speaker = openingSum / openingFrames
            openingSum = 0f
            openingFrames = 0
            nearRun = 0
            passedOver = 0
            taken += before
            before.clear()
            beforeSamples = 0
            length = taken.sumOf { it.size } * 1000L / rate
            silence = 0
            paused = false
            markedAt = length
            soundMs = length
            bed = speaker
            loudRun = 0
            softRun = 0
            surgeFrom = null
            surged = null
            return Event.Began
        }
        taken += frame
        length += ms
        soundMs += ms
        followSurge(db, ms)
        // In a room with music or other people talking, only sound near the level of the voice that began counts as that voice going on.
        val near = voiced && db > speaker - QUIETER_THAN_SPEAKER_DB
        if (near && db > speaker - FOLLOWS_WITHIN_DB) speaker += FOLLOW_RATE * (db - speaker)
        nearRun = if (near) nearRun + ms else 0
        if (voiced && !near) passedOver += ms
        if (nearRun >= GOES_ON_AFTER_MS) {
            silence = 0
            if (paused) {
                paused = false
                markedAt = length
                return Event.Resumed
            }
            if (length < longestMs) return if (length - markedAt >= checkEveryMs) goingOn() else null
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
        if (!paused && length - markedAt >= checkEveryMs) return goingOn()
        return null
    }

    /**
     * A voice that rose well above the sound the stretch is made of, as someone near the device does over music: once it
     * has let up again, or gone on for a while, the number of samples at the end of the stretch that hold it. Taken once.
     */
    fun takeSurge(): Int? {
        val from = surged ?: return null
        surged = null
        val ms = (length - from + SURGE_PRE_ROLL_MS).coerceIn(0, length)
        return (ms * rate / 1000).toInt()
    }

    /** The last [ms] of the open stretch. */
    fun tail(ms: Long): ShortArray {
        val all = joined()
        val samples = (ms * rate / 1000).toInt().coerceAtMost(all.size)
        return all.copyOfRange(all.size - samples, all.size)
    }

    private fun followSurge(db: Float, ms: Long) {
        // The bed is what the stretch sounds like; it follows slowly, so a voice over it does not become it.
        bed = if (bed.isNaN()) db else bed + BED_RATE * (db - bed)
        if (db > bed + SURGE_DB) {
            loudRun += ms
            softRun = 0
        } else {
            softRun += ms
            if (softRun >= SURGE_END_MS) loudRun = 0
        }
        val from = surgeFrom
        if (from == null) {
            if (loudRun >= SURGE_MIN_MS) surgeFrom = length - loudRun
        } else if (softRun >= SURGE_END_MS || length - from >= SURGE_LONGEST_MS) {
            // One still waiting to be looked at is kept, so the look takes in both.
            surged = surged ?: from
            surgeFrom = null
            loudRun = 0
        }
    }

    /** Lets go of the first [samples] of the open stretch, whose words have been dealt with; the rest stays open. */
    fun trim(samples: Int) {
        if (!open) return
        val all = joined()
        val cut = samples.coerceIn(0, all.size)
        taken.clear()
        taken += all.copyOfRange(cut, all.size)
        val before = length
        length = (all.size - cut) * 1000L / rate
        markedAt = length
        surgeFrom = surgeFrom?.let { it - (before - length) }?.takeIf { it >= 0 }
        surged = surged?.let { it - (before - length) }?.takeIf { it >= 0 }
    }

    /** Gives up the open stretch as no one speaking, and waits for a voice again. */
    fun drop() {
        taken.clear()
        open = false
        voicedRun = 0
        openingSum = 0f
        openingFrames = 0
    }

    private fun goingOn(): Event {
        markedAt = length
        return Event.GoingOn(joined())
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
        private const val QUIETER_THAN_SPEAKER_DB = 12f
        private const val FOLLOWS_WITHIN_DB = 6f
        private const val FOLLOW_RATE = 0.05f
        private const val GOES_ON_AFTER_MS = 60L
        private const val QUIETEST_VOICE_DB = -50f
        private const val BED_RATE = 0.005f
        private const val SURGE_DB = 6f
        private const val SURGE_MIN_MS = 120L
        private const val SURGE_END_MS = 300L
        private const val SURGE_LONGEST_MS = 1_200L
        private const val SURGE_PRE_ROLL_MS = 300L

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
