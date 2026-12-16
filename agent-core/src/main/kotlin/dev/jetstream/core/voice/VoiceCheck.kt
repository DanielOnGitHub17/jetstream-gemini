package dev.jetstream.core.voice

/** What the voice says about who spoke. It is one signal: SAME alone is never permission for anything, and UNKNOWN means "decide without it". */
enum class VoiceMatch { SAME, DIFFERENT, UNKNOWN }

/** Turns speech (16 kHz mono PCM) into a vector that is close for the same speaker. The real one needs a model file; tests use a fake. */
interface SpeakerEncoder {
    /** Names the model and its version; a profile made by another encoder is useless. */
    val id: String
    /** Cosine similarity at or above which it is the same speaker. */
    val sameAbove: Float
    /** Cosine similarity at or below which it is someone else. Between the two nothing can be said. */
    val differentBelow: Float
    /** Null when it cannot. */
    fun embed(pcm: ShortArray): FloatArray?
}

/** The direction [pcm] points in, or null when the encoder fails in any way. A model that cannot load throws an Error, not an Exception. */
internal fun SpeakerEncoder.direction(pcm: ShortArray): FloatArray? = try {
    embed(pcm)?.let(::unit)
} catch (_: Throwable) {
    null
}

/** Compares an utterance with the enrolled voice. Never throws: whatever keeps it from a fair comparison is UNKNOWN. */
class VoiceCheck(private val encoder: SpeakerEncoder, private val profile: VoiceProfile) {
    fun check(pcm: ShortArray): VoiceMatch {
        if (profile.encoder != encoder.id) return VoiceMatch.UNKNOWN
        val heard = Loudness.of(pcm)
        if (heard.speechMs < MIN_SPEECH_MS || heard.noisy || heard.clipped) return VoiceMatch.UNKNOWN
        val score = encoder.direction(pcm)?.let { similarity(it, profile.centroid) } ?: return VoiceMatch.UNKNOWN
        return when {
            score >= encoder.sameAbove -> VoiceMatch.SAME
            score <= encoder.differentBelow -> VoiceMatch.DIFFERENT
            else -> VoiceMatch.UNKNOWN
        }
    }

    private companion object {
        /** A guess, not measured on a device: shorter speech says too little about the speaker. */
        const val MIN_SPEECH_MS = 1_000L
    }
}
