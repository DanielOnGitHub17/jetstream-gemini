package dev.jetstream.core

import dev.jetstream.core.voice.RollingAudio
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RollingAudioTest {
    /** A tenth of a second in which every sample is [mark]. */
    private fun tenth(mark: Int) = ShortArray(1_600) { mark.toShort() }
    private fun RollingAudio.marks(fromMs: Long, toMs: Long) = between(fromMs, toMs).toList().chunked(1_600).map { it.first().toInt() to it.size }

    @Test
    fun `gives back the stretch asked for to the millisecond`() {
        val audio = RollingAudio(1)
        audio.add(ShortArray(1_600) { it.toShort() }, 1_600, endedAtMs = 1_100)
        assertContentEquals(ShortArray(320) { (160 + it).toShort() }, audio.between(1_010, 1_030))
        assertEquals(1_600, audio.between(0, Long.MAX_VALUE).size)
        assertEquals(0, audio.between(1_030, 1_010).size)
        assertEquals(0, audio.between(1_100, 1_500).size)
        assertEquals(0, audio.between(0, 1_000).size)
    }

    @Test
    fun `keeps only the last seconds, in order, however often it wraps around`() {
        val audio = RollingAudio(1)
        for (i in 1..37) audio.add(tenth(i), 1_600, endedAtMs = i * 100L)
        assertEquals((28..37).map { it to 1_600 }, audio.marks(0, 3_700))
        assertEquals((30..31).map { it to 1_600 }, audio.marks(2_900, 3_100))
    }

    @Test
    fun `a piece that is partly pushed out gives what is left of it`() {
        val audio = RollingAudio(1)
        audio.add(ShortArray(16_000) { 1 }, 16_000, endedAtMs = 1_000)
        audio.add(ShortArray(800) { 2 }, 800, endedAtMs = 1_050)
        val heard = audio.between(0, 1_050)
        assertEquals(15_200, heard.count { it == 1.toShort() })
        assertEquals(800, heard.count { it == 2.toShort() })
    }

    @Test
    fun `one piece longer than the buffer leaves its end`() {
        val audio = RollingAudio(1)
        audio.add(ShortArray(20_000) { it.toShort() }, 20_000, endedAtMs = 5_000)
        assertContentEquals(ShortArray(16_000) { (4_000 + it).toShort() }, audio.between(0, 5_000))
    }

    @Test
    fun `time in which nothing was recorded is left out`() {
        val audio = RollingAudio(5)
        audio.add(tenth(1), 1_600, endedAtMs = 100)
        audio.add(tenth(2), 1_600, endedAtMs = 60_000)
        assertEquals(listOf(1 to 1_600, 2 to 1_600), audio.marks(0, 60_000))
        assertEquals(0, audio.between(200, 50_000).size)
    }

    @Test
    fun `only the filled part of the recorder's array is taken, and an error code adds nothing`() {
        val audio = RollingAudio(1)
        audio.add(tenth(1), 800, endedAtMs = 50)
        audio.add(tenth(2), -3, endedAtMs = 100)
        audio.add(tenth(3), 0, endedAtMs = 150)
        assertEquals(listOf(1 to 800), audio.marks(0, 1_000))
    }

    @Test
    fun `nothing from before a clear comes back`() {
        val audio = RollingAudio(1)
        for (i in 1..15) audio.add(tenth(i), 1_600, endedAtMs = i * 100L)
        audio.clear()
        assertEquals(0, audio.between(0, Long.MAX_VALUE).size)
        audio.add(tenth(99), 1_600, endedAtMs = 1_600)
        assertEquals(listOf(99 to 1_600), audio.marks(0, 1_600))
    }

    @Test
    fun `reading while recording never sees half a piece`() {
        val audio = RollingAudio(1)
        var count = 0
        val recorder = thread { for (i in 1..3_000) audio.add(ShortArray(160) { (count++).toShort() }, 160, endedAtMs = i * 10L) }
        do {
            val running = recorder.isAlive
            val heard = audio.between(0, Long.MAX_VALUE)
            assertTrue((1 until heard.size).all { heard[it] == (heard[it - 1] + 1).toShort() })
        } while (running)
        assertEquals(16_000, audio.between(0, Long.MAX_VALUE).size)
    }
}
