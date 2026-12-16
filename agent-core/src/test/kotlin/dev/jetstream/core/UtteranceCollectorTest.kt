package dev.jetstream.core

import dev.jetstream.core.voice.UtteranceCollector
import dev.jetstream.core.voice.UtteranceCollector.Event
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UtteranceCollectorTest {
    private val rate = 16_000
    private val frame = 320

    private fun room(ms: Int) = List(ms / 20) { n -> ShortArray(frame) { i -> (30 * sin((n * frame + i) * 0.7)).toInt().toShort() } }
    private fun voice(ms: Int) = List(ms / 20) { n -> ShortArray(frame) { i -> (6000 * sin(2 * PI * 220 * (n * frame + i) / rate)).toInt().toShort() } }

    private fun run(collector: UtteranceCollector, vararg audio: List<ShortArray>): List<Event> = audio.flatMap { it }.mapNotNull(collector::add)

    private fun Event.ms() = when (this) {
        is Event.Ended -> pcm.size * 1000 / rate
        is Event.Paused -> pcm.size * 1000 / rate
        else -> 0
    }

    @Test
    fun `an utterance opens on a voice with what came just before it, and ends after the hold`() {
        val events = run(UtteranceCollector(rate, holdMs = 1500), room(1000), voice(800), room(2000))
        assertEquals(listOf("Began", "Paused", "Ended"), events.map { it::class.simpleName })
        // 300 ms before the voice, the voice, and the 1.5 s it took to be sure it was over.
        assertEquals(300 + 800 + 1500, events.last().ms())
    }

    @Test
    fun `a pause inside a sentence does not end it, however long the sentence runs`() {
        // The shape of a real sentence that the recognizer cut in two: 4.5 s, a 1.6 s pause, then 7 s more.
        val events = run(UtteranceCollector(rate, holdMs = 2500), room(500), voice(4500), room(1600), voice(7000), room(3000))
        assertEquals(listOf("Began", "Paused", "Resumed", "Paused", "Ended"), events.map { it::class.simpleName })
        assertTrue(events.last().ms() >= 4500 + 1600 + 7000)
    }

    @Test
    fun `the room alone opens nothing, and a louder room is learned`() {
        val collector = UtteranceCollector(rate, holdMs = 1500)
        assertEquals(emptyList(), run(collector, room(5000)))
        val hum = List(1500) { n -> ShortArray(frame) { i -> (400 * sin((n * frame + i) * 0.3)).toInt().toShort() } }
        val events = run(collector, hum)
        assertTrue(events.count { it is Event.Began } <= 1, "a steady hum is at most taken for a voice once")
        assertEquals(emptyList(), run(collector, hum).filterIsInstance<Event.Began>())
    }

    @Test
    fun `a longer hold can be asked for while the utterance is open, and nothing runs for ever`() {
        val collector = UtteranceCollector(rate, holdMs = 1000)
        val first = run(collector, room(400), voice(600), room(700))
        assertEquals(listOf("Began", "Paused"), first.map { it::class.simpleName })
        collector.holdMs = 3000
        assertEquals(emptyList(), run(collector, room(2000)))
        assertEquals(listOf("Ended"), run(collector, room(400)).map { it::class.simpleName })
        val endless = run(UtteranceCollector(rate, holdMs = 1000, longestMs = 5000), voice(9000))
        assertEquals(listOf("Began", "Ended"), endless.take(2).map { it::class.simpleName })
    }
}
