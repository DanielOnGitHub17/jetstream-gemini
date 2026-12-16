package dev.jetstream.core

import dev.jetstream.core.voice.Loudness
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LoudnessTest {
    @Test
    fun `speech is told from the room around it`() {
        val heard = Loudness.of(VoiceAudio.recording(VoiceAudio.ANNA, ms = 2_000, db = -20.0, roomDb = -55.0))
        assertEquals(-23f, heard.speechDb, 4f)
        assertEquals(-55f, heard.noiseDb, 1f)
        assertEquals(heard.speechDb - heard.noiseDb, heard.aboveNoiseDb)
        assertTrue(heard.speechMs in 1_800..2_100, "$heard")
        assertFalse(heard.noisy || heard.clipped)
    }

    @Test
    fun `a room nearly as loud as the voice is noisy`() {
        assertTrue(Loudness.of(VoiceAudio.recording(VoiceAudio.ANNA, db = -25.0, roomDb = -30.0)).noisy)
        assertFalse(Loudness.of(VoiceAudio.recording(VoiceAudio.ANNA, db = -25.0, roomDb = -45.0)).noisy)
    }

    @Test
    fun `speech that never pauses counts in full and is not noisy`() {
        val heard = Loudness.of(VoiceAudio.speech(VoiceAudio.ANNA, 2_000))
        assertEquals(2_000, heard.speechMs)
        assertEquals(Loudness.SILENT_DB, heard.noiseDb)
        assertFalse(heard.noisy)
    }

    @Test
    fun `a fan running from end to end is a noisy room and not a voice without pauses`() {
        assertTrue(Loudness.of(VoiceAudio.noise(3_000, -30.0)).noisy)
    }

    @Test
    fun `silence, nothing and a constant offset hold no speech`() {
        for (pcm in listOf(VoiceAudio.silence(3_000), ShortArray(0), ShortArray(48_000) { 900 }, VoiceAudio.noise(3_000, -75.0)))
            assertEquals(0, Loudness.of(pcm).speechMs)
    }

    @Test
    fun `silence handed out in the middle of a recording is not taken for the room`() {
        val heard = Loudness.of(VoiceAudio.silence(1_000) + VoiceAudio.recording(VoiceAudio.ANNA, db = -25.0, roomDb = -30.0))
        assertTrue(heard.noisy, "$heard")
    }

    @Test
    fun `an overdriven voice is clipped and one loud click is not`() {
        assertTrue(Loudness.of(VoiceAudio.recording(VoiceAudio.ANNA, db = 3.0)).clipped)
        assertFalse(Loudness.of(VoiceAudio.recording(VoiceAudio.ANNA).also { it[20_000] = Short.MAX_VALUE }).clipped)
    }
}
