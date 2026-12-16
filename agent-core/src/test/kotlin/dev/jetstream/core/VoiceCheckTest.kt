package dev.jetstream.core

import dev.jetstream.core.VoiceAudio.ANNA
import dev.jetstream.core.VoiceAudio.BEN
import dev.jetstream.core.VoiceAudio.EITHER
import dev.jetstream.core.VoiceAudio.recording
import dev.jetstream.core.voice.SpeakerEncoder
import dev.jetstream.core.voice.VoiceCheck
import dev.jetstream.core.voice.VoiceMatch
import dev.jetstream.core.voice.VoiceProfile
import java.util.Base64
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class VoiceCheckTest {
    private val anna = VoiceProfile("fake-1", floatArrayOf(1f, 0f))
    private fun check(pcm: ShortArray, encoder: SpeakerEncoder = FakeEncoder(), profile: VoiceProfile = anna) = VoiceCheck(encoder, profile).check(pcm)

    @Test
    fun `the enrolled voice is the same, another is different, and one in between is unknown`() {
        assertEquals(VoiceMatch.SAME, check(recording(ANNA)))
        assertEquals(VoiceMatch.DIFFERENT, check(recording(BEN)))
        assertEquals(VoiceMatch.UNKNOWN, check(recording(EITHER)))
    }

    @Test
    fun `a score exactly on a threshold counts`() {
        fun scoring(score: Float) = FakeEncoder { floatArrayOf(score, sqrt(1 - score * score)) }
        assertEquals(VoiceMatch.SAME, check(recording(ANNA), scoring(0.8f)))
        assertEquals(VoiceMatch.DIFFERENT, check(recording(ANNA), scoring(0.5f)))
    }

    @Test
    fun `the length of the encoder's vector does not matter`() {
        assertEquals(VoiceMatch.SAME, check(recording(ANNA), FakeEncoder { floatArrayOf(0.001f, 0f) }))
        assertEquals(VoiceMatch.UNKNOWN, check(recording(ANNA), FakeEncoder { floatArrayOf(700f, 700f) }))
    }

    @Test
    fun `a profile made by another encoder says nothing`() {
        assertEquals(VoiceMatch.UNKNOWN, check(recording(ANNA), FakeEncoder(id = "fake-2")))
        assertEquals(VoiceMatch.UNKNOWN, check(recording(ANNA), profile = VoiceProfile("fake-1", floatArrayOf(1f, 0f, 0f))))
    }

    @Test
    fun `audio that allows no fair comparison is unknown, for the enrolled voice and for another`() {
        for (voice in listOf(ANNA, BEN)) {
            assertEquals(VoiceMatch.UNKNOWN, check(recording(voice, ms = 600)), "short")
            assertEquals(VoiceMatch.UNKNOWN, check(recording(voice, db = -25.0, roomDb = -30.0)), "noisy")
            assertEquals(VoiceMatch.UNKNOWN, check(recording(voice, db = 3.0)), "clipped")
        }
        val sure = FakeEncoder { floatArrayOf(1f, 0f) }
        assertEquals(VoiceMatch.UNKNOWN, check(VoiceAudio.silence(3_000), sure), "silent")
        assertEquals(VoiceMatch.UNKNOWN, check(ShortArray(0), sure), "empty")
    }

    @Test
    fun `speech without a pause is still compared`() {
        assertEquals(VoiceMatch.SAME, check(VoiceAudio.speech(ANNA, 1_500)))
        assertEquals(VoiceMatch.DIFFERENT, check(VoiceAudio.speech(BEN, 1_500)))
    }

    @Test
    fun `an encoder that fails in any way is unknown`() {
        val failures = listOf<(ShortArray) -> FloatArray?>(
            { null }, { throw IllegalStateException("broken") }, { throw UnsatisfiedLinkError("no model") },
            { FloatArray(0) }, { FloatArray(2) }, { floatArrayOf(Float.NaN, 1f) }, { floatArrayOf(Float.POSITIVE_INFINITY, 0f) },
        )
        for (failure in failures) assertEquals(VoiceMatch.UNKNOWN, check(recording(ANNA), FakeEncoder(embedding = failure)))
    }

    @Test
    fun `a stored profile recognises the same voice`() {
        val stored = assertNotNull(VoiceProfile.parse(VoiceProfile("fake-1", floatArrayOf(3f, 0.5f)).serialize()))
        assertEquals("fake-1", stored.encoder)
        assertEquals(1f, sqrt(stored.centroid.sumOf { it.toDouble() * it }).toFloat(), 1e-5f)
        assertEquals(6f, stored.centroid[0] / stored.centroid[1], 1e-4f)
        assertEquals(VoiceMatch.SAME, check(recording(ANNA), profile = stored))
        assertEquals(VoiceMatch.DIFFERENT, check(recording(BEN), profile = stored))
    }

    @Test
    fun `stored text that is not a whole profile of this version is no profile`() {
        fun stored(version: Any = 1, encoder: Any? = "fake-1", centroid: String = "P4AAAAAAAAA=") =
            """{"version":$version,"encoder":${encoder?.let { "\"$it\"" }},"centroid":"$centroid"}"""
        fun numbers(vararg v: Float) = Base64.getEncoder().encodeToString(v.flatMap { f -> f.toRawBits().let { listOf(it shr 24, it shr 16, it shr 8, it) } }.map { it.toByte() }.toByteArray())
        assertNotNull(VoiceProfile.parse(stored()))
        assertNotNull(VoiceProfile.parse(stored(centroid = numbers(0f, 1f))))

        val garbage = listOf(
            null, "", " ", "null", "[]", "{}", "hello", stored().dropLast(5), stored() + "x",
            stored(version = 2), stored(version = "\"1\""), stored(encoder = null), stored(encoder = ""),
            stored(centroid = ""), stored(centroid = "%%%"), stored(centroid = "P4AAAAA="),
            stored(centroid = numbers(Float.NaN, 1f)), stored(centroid = numbers(Float.POSITIVE_INFINITY)),
            stored(centroid = numbers(0f, 0f)), stored(centroid = numbers(3f, 4f)),
        )
        for (text in garbage) assertNull(VoiceProfile.parse(text), "$text")
    }

    @Test
    fun `a profile does not print its numbers and cannot be made of nothing`() {
        val shown = VoiceProfile("encoder", floatArrayOf(0.6f, 0.8f)).toString()
        assertFalse(shown.any { it.isDigit() }, shown)
        assertFailsWith<IllegalArgumentException> { VoiceProfile("fake-1", FloatArray(4)) }
    }
}
