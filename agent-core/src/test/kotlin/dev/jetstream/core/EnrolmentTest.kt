package dev.jetstream.core

import dev.jetstream.core.VoiceAudio.ANNA
import dev.jetstream.core.VoiceAudio.BEN
import dev.jetstream.core.VoiceAudio.EITHER
import dev.jetstream.core.VoiceAudio.recording
import dev.jetstream.core.voice.Enrolment
import dev.jetstream.core.voice.Take
import dev.jetstream.core.voice.VoiceCheck
import dev.jetstream.core.voice.VoiceMatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EnrolmentTest {
    private val encoder = FakeEncoder()
    private val enrolment = Enrolment(encoder)

    private fun enrolled(voice: List<Int>) = VoiceCheck(encoder, assertNotNull(enrolment.profile())).check(recording(voice, seed = 9))

    @Test
    fun `three good sentences make a profile of that voice`() {
        for (i in 1..3) {
            assertFalse(enrolment.done)
            assertNull(enrolment.profile())
            assertEquals(Take.GOOD, enrolment.add(recording(ANNA, seed = i)))
            assertEquals(i, enrolment.taken)
        }
        assertTrue(enrolment.done)
        assertEquals(3, enrolment.sentences.distinct().size)
        assertEquals(encoder.id, enrolment.profile()?.encoder)
        assertEquals(VoiceMatch.SAME, enrolled(ANNA))
        assertEquals(VoiceMatch.DIFFERENT, enrolled(BEN))
    }

    @Test
    fun `a sentence that is not good enough is asked for again`() {
        enrolment.add(recording(ANNA))
        val bad = listOf(
            Take.TOO_SHORT to recording(ANNA, ms = 700),
            Take.TOO_QUIET to recording(ANNA, db = -54.0, roomDb = -80.0),
            Take.TOO_QUIET to VoiceAudio.silence(4_000),
            Take.TOO_NOISY to recording(ANNA, db = -25.0, roomDb = -30.0),
            Take.TOO_NOISY to VoiceAudio.noise(4_000, -30.0),
            Take.TOO_LOUD to recording(ANNA, db = 3.0),
            Take.NOT_THE_SAME_VOICE to recording(BEN),
            Take.NOT_THE_SAME_VOICE to recording(EITHER),
        )
        for ((expected, pcm) in bad) {
            assertEquals(expected, enrolment.add(pcm))
            assertEquals(1, enrolment.taken)
        }
        assertEquals(Take.GOOD, enrolment.add(recording(ANNA)))
        assertEquals(Take.GOOD, enrolment.add(VoiceAudio.speech(ANNA, 3_000)), "a reader who never pauses")
        assertEquals(VoiceMatch.SAME, enrolled(ANNA))
    }

    @Test
    fun `an encoder that fails costs a take and not the setup`() {
        var broken = true
        val enrolment = Enrolment(FakeEncoder { pcm -> if (broken) error("broken") else encoder.embed(pcm) })
        assertEquals(Take.FAILED, enrolment.add(recording(ANNA)))
        assertEquals(0, enrolment.taken)
        broken = false
        repeat(3) { assertEquals(Take.GOOD, enrolment.add(recording(ANNA))) }
        assertTrue(enrolment.done)
    }

    @Test
    fun `when the first take was the odd one out the user's own voice wins`() {
        assertEquals(Take.GOOD, enrolment.add(recording(BEN)))
        assertEquals(Take.NOT_THE_SAME_VOICE, enrolment.add(recording(ANNA)))
        assertEquals(1, enrolment.taken)
        assertEquals(Take.GOOD, enrolment.add(recording(ANNA)))
        assertEquals(2, enrolment.taken)
        assertEquals(Take.GOOD, enrolment.add(recording(ANNA)))
        assertEquals(VoiceMatch.SAME, enrolled(ANNA))
        assertEquals(VoiceMatch.DIFFERENT, enrolled(BEN))
    }

    @Test
    fun `even two odd takes at the start do not trap the user`() {
        repeat(2) { enrolment.add(recording(BEN)) }
        repeat(2) { assertEquals(Take.NOT_THE_SAME_VOICE, enrolment.add(recording(ANNA))) }
        assertEquals(Take.GOOD, enrolment.add(recording(ANNA)))
        assertTrue(enrolment.done)
        assertEquals(VoiceMatch.SAME, enrolled(ANNA))
    }

    @Test
    fun `takes after the last one change nothing`() {
        repeat(3) { enrolment.add(recording(ANNA)) }
        repeat(4) { enrolment.add(recording(BEN)) }
        assertEquals(3, enrolment.taken)
        assertEquals(VoiceMatch.SAME, enrolled(ANNA))
    }

    @Test
    fun `what is stored is the encoder's few numbers however long the recordings were`() {
        fun stored(ms: Int) = Enrolment(encoder).also { e -> repeat(3) { e.add(recording(ANNA, ms)) } }.profile()!!.also { assertEquals(2, it.centroid.size) }.serialize()
        assertEquals(stored(2_000).length, stored(9_000).length)
    }
}
