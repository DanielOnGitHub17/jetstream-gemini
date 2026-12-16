package dev.jetstream.core

import dev.jetstream.core.voice.ListeningWatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ListeningWatchTest {
    @Test
    fun `a session the recognizer never answers is hung`() {
        assertNull(ListeningWatch.stalled(now = 2_000, started = 0, ready = 0, began = 0, lastSign = 0))
        assertNotNull(ListeningWatch.stalled(now = 3_500, started = 0, ready = 0, began = 0, lastSign = 0))
    }

    @Test
    fun `a ready session that neither hears speech nor gives up is hung`() {
        assertNull(ListeningWatch.stalled(now = 6_000, started = 0, ready = 100, began = 0, lastSign = 100))
        assertNotNull(ListeningWatch.stalled(now = 120_000, started = 0, ready = 100, began = 0, lastSign = 100))
    }

    @Test
    fun `a session that has begun hearing speech is left alone while it shows signs of life`() {
        assertNull(ListeningWatch.stalled(now = 60_000, started = 0, ready = 100, began = 500, lastSign = 59_000))
        assertNotNull(ListeningWatch.stalled(now = 60_000, started = 0, ready = 100, began = 500, lastSign = 50_000))
    }

    @Test
    fun `a long session may stay silent once it is ready`() {
        assertNull(ListeningWatch.stalled(now = 600_000, started = 0, ready = 100, began = 0, lastSign = 100, longSession = true))
        assertNotNull(ListeningWatch.stalled(now = 600_000, started = 0, ready = 0, began = 0, lastSign = 0, longSession = true))
    }

    @Test
    fun `repeated trouble backs off instead of spinning`() {
        assertEquals(120, ListeningWatch.retryDelay(0))
        assertEquals(listOf(400L, 800L, 1600L, 3000L, 3000L, 3000L), (1..6).map(ListeningWatch::retryDelay))
    }
}
