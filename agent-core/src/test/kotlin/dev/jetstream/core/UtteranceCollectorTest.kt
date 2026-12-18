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

    /** The opening, pauses and end, without the looks taken during long unbroken sound. */
    private fun List<Event>.shape() = filter { it !is Event.GoingOn }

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
        val events = run(UtteranceCollector(rate, holdMs = 2500), room(500), voice(4500), room(1600), voice(7000), room(3000)).shape()
        assertEquals(listOf("Began", "Paused", "Resumed", "Paused", "Ended"), events.map { it::class.simpleName })
        assertTrue(events.last().ms() >= 4500 + 1600 + 7000)
    }

    @Test
    fun `sound that goes on with no pause is offered for a look every five seconds, and a pause starts the count again`() {
        // The shape of a real answer in a quiet room that stayed open for thirty seconds: a voice, then a steady sound close to its level.
        val events = run(UtteranceCollector(rate, holdMs = 1500), room(500), voice(3000), sound(9000, 4000))
        assertEquals(listOf("Began", "GoingOn", "GoingOn"), events.map { it::class.simpleName })
        assertEquals(listOf(5400, 10400), events.filterIsInstance<Event.GoingOn>().map { it.pcm.size * 1000 / rate })
        val paused = run(UtteranceCollector(rate, holdMs = 1500), room(500), voice(4000), room(800), voice(4000))
        assertEquals(listOf("Began", "Paused", "Resumed"), paused.map { it::class.simpleName })
    }

    @Test
    fun `a stretch given up as no one speaking leaves the collector waiting for a voice`() {
        // The shape of a real five minutes in a hotel lobby: background music near -47 dB that opened stretch after stretch.
        val music = { ms: Int -> sound(ms, 200) }
        val collector = UtteranceCollector(rate, holdMs = 1500)
        assertEquals(listOf("Began", "GoingOn"), run(collector, room(500), music(6000)).map { it::class.simpleName })
        collector.drop()
        assertTrue(!collector.isOpen)
        assertEquals("Began", run(collector, voice(1000)).first()::class.simpleName)
    }

    @Test
    fun `audio whose words were passed on is let go, and the stretch goes on with the rest`() {
        val collector = UtteranceCollector(rate, holdMs = 1500)
        val looks = run(collector, room(500), voice(6000)).filterIsInstance<Event.GoingOn>()
        collector.trim(looks.single().pcm.size)
        val end = run(collector, voice(2000), room(2000)).last()
        assertTrue(end is Event.Ended)
        // What was said after the look, 900 ms of the first stretch and 2 s more, and the hold.
        assertEquals(900 + 2000 + 1500, end.ms())
    }

    private fun sound(ms: Int, amplitude: Int, hz: Int = 330) =
        List(ms / 20) { n -> ShortArray(frame) { i -> (amplitude * sin(2 * PI * hz * (n * frame + i) / rate)).toInt().toShort() } }

    @Test
    fun `music and other voices do not hold a sentence open once its speaker has stopped`() {
        // The shape of a real request in a loud room: five seconds of speech, then quieter sound coming and going for twenty more.
        val others = (1..8).flatMap { sound(2000, 1200) + room(400) }
        val collector = UtteranceCollector(rate, holdMs = 1500)
        val events = run(collector, room(500), voice(5000), others).shape()
        // What goes on after the sentence has closed is sound like any other, and may open a stretch of its own.
        assertEquals(listOf("Began", "Paused", "Ended"), events.take(3).map { it::class.simpleName })
        assertEquals(300 + 5000 + 1500, events[2].ms())
    }

    @Test
    fun `the speaker going on more quietly, or louder, is still the speaker`() {
        val softer = run(UtteranceCollector(rate, holdMs = 1500), room(500), voice(2000), room(800), sound(2000, 3000), room(2000))
        assertEquals(listOf("Began", "Paused", "Resumed", "Paused", "Ended"), softer.map { it::class.simpleName })
        // Opened by someone across the room; the user then speaks up close, pauses, and goes on at their own level.
        val collector = UtteranceCollector(rate, holdMs = 1500)
        val louder = run(collector, room(500), sound(600, 1200), voice(2000), room(800), voice(1500), sound(1400, 1200))
        assertEquals(listOf("Began", "Paused", "Resumed", "Paused"), louder.map { it::class.simpleName })
        assertTrue(collector.passedOverMs >= 1000, "the quieter sound after it was heard and not counted")
        assertEquals("Ended", run(collector, sound(400, 1200)).first()::class.simpleName)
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

    @Test
    fun `a voice that rises over music is handed out once, with a moment before it, and steady music gives none`() {
        val collector = UtteranceCollector(rate, holdMs = 1500)
        val loudVoice = List(30) { n -> ShortArray(frame) { i -> (12000 * sin(2 * PI * 180 * (n * frame + i) / rate)).toInt().toShort() } }
        run(collector, room(500), sound(3000, 1500))
        assertEquals(null, collector.takeSurge(), "music alone")
        run(collector, loudVoice, sound(400, 1500))
        val samples = collector.takeSurge()!!
        // The 600 ms of voice and the 300 ms before it, give or take how long it took to rise and to let up.
        assertTrue(samples in (800 * rate / 1000)..(1300 * rate / 1000), "$samples samples")
        assertEquals(null, collector.takeSurge(), "taken once")
        assertEquals(samples, collector.tail(samples * 1000L / rate).size)
    }

    @Test
    fun `a second voice that rises before the first was looked at is taken in the same look`() {
        val collector = UtteranceCollector(rate, holdMs = 1500)
        val loudVoice = List(30) { n -> ShortArray(frame) { i -> (12000 * sin(2 * PI * 180 * (n * frame + i) / rate)).toInt().toShort() } }
        run(collector, room(500), sound(3000, 1500), loudVoice, sound(400, 1500))
        run(collector, loudVoice, sound(400, 1500))
        val samples = collector.takeSurge()!!
        assertTrue(samples >= 2000 * rate / 1000, "both voices and the music between: $samples samples")
    }
}
