package dev.jetstream.core.voice

/** What became of one sentence, and what to tell the user about it. */
enum class Take(val message: String) {
    GOOD("Got it."),
    TOO_SHORT("That was too short. Please read the whole sentence."),
    TOO_QUIET("I could hardly hear you. Please speak up or come closer."),
    TOO_NOISY("It is too noisy here. Please try again somewhere quieter."),
    TOO_LOUD("That was too loud. Please move back a little."),
    NOT_THE_SAME_VOICE("That did not sound like the same voice as before. Please read it again, with nobody else talking."),
    FAILED("Something went wrong with that one. Please read it again."),
}

/**
 * The setup in which the user says a few sentences. Holds embeddings, never recordings. Use it from one thread.
 *
 * No take is trusted for coming first. Takes are grouped by voice, and the voice heard most often is the one
 * being enrolled; on a tie it stays the earlier one. So when a television spoke over the first sentence, the
 * second is refused, the third agrees with the second, and the first is out.
 */
class Enrolment(private val encoder: SpeakerEncoder) {
    private val voices = mutableListOf<MutableList<FloatArray>>()
    private val enrolling: List<FloatArray> get() = voices.maxByOrNull { it.size }.orEmpty()

    /** To be read aloud, the next one being the one at [taken]. */
    val sentences: List<String> = listOf(
        "The kettle was boiling while my sister looked for her other blue shoe.",
        "We walked along the river on Thursday and shared a bag of warm chestnuts.",
        "Nobody in the village could remember such a quiet, foggy morning in June.",
    )

    val taken: Int get() = enrolling.size
    val done: Boolean get() = taken >= sentences.size

    /** Anything but [Take.GOOD] means the same sentence again. Once [done], further takes are ignored. */
    fun add(pcm: ShortArray): Take {
        if (done) return Take.GOOD
        val heard = Loudness.of(pcm)
        when {
            heard.clipped -> return Take.TOO_LOUD
            heard.speechMs == 0L || heard.speechDb < MIN_SPEECH_DB -> return Take.TOO_QUIET
            heard.noisy -> return Take.TOO_NOISY
            heard.speechMs < MIN_SPEECH_MS -> return Take.TOO_SHORT
        }
        val take = encoder.direction(pcm) ?: return Take.FAILED
        val voice = voices.filter { likeness(it, take) >= encoder.sameAbove }.maxByOrNull { likeness(it, take) }
            ?: mutableListOf<FloatArray>().also(voices::add)
        voice += take
        return if (voice === enrolling) Take.GOOD else Take.NOT_THE_SAME_VOICE
    }

    /** Null until [done]. */
    fun profile(): VoiceProfile? = if (done) middle(enrolling)?.let { VoiceProfile(encoder.id, it) } else null

    private fun likeness(voice: List<FloatArray>, take: FloatArray): Float = middle(voice)?.let { similarity(it, take) } ?: -1f

    private fun middle(voice: List<FloatArray>): FloatArray? = unit(FloatArray(voice.first().size) { i -> voice.sumOf { it[i].toDouble() }.toFloat() })

    private companion object {
        // Guesses; neither was measured on a device. The first is well under the sentences' 3 to 5 seconds, so that a fast reader passes.
        const val MIN_SPEECH_MS = 1_500L
        const val MIN_SPEECH_DB = -50f
    }
}
