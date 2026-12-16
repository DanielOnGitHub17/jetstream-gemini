package dev.jetstream.core

import dev.jetstream.core.attention.CalledByName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CalledByNameTest {
    private fun heard(utterance: String) = CalledByName.find(utterance)?.let { it.rest to it.sure }

    @Test
    fun `hailed by name, what follows is for it`() {
        assertEquals("open Clock." to true, heard("Hey JetStream. open Clock."))
        assertEquals("can you open Maps?" to true, heard("um, hello jetstream can you open Maps?"))
        assertEquals("go home" to true, heard("okay hey jet stream go home"))
    }

    @Test
    fun `the name alone is a call`() {
        listOf("Hey JetStream!", "jet stream", "okay JetStream", "hey just stream", "hi Jetson").forEach { assertEquals("" to true, heard(it), it) }
    }

    @Test
    fun `the name followed by words may be to it or about it`() {
        assertEquals("turn on dark mode" to false, heard("JetStream, turn on dark mode"))
        assertEquals("opened the wrong app again" to false, heard("okay JetStream opened the wrong app again"))
        assertEquals("move storms across the Atlantic" to false, heard("Jet streams move storms across the Atlantic"))
    }

    @Test
    fun `what a recognizer may write instead counts too`() {
        listOf("jet stream", "Jet-Stream", "jet streams", "jet steam", "jets dream", "jed stream", "jet scream").forEach {
            assertEquals("go home" to true, heard("hey $it go home"), it)
        }
    }

    @Test
    fun `ordinary words that sound like it are not a call`() {
        listOf(
            "just stream it on the television", "okay just stream it on the television", "hey just stream it", "get steam out of the bathroom",
            "hey that screen is cracked", "okay that dream was so weird", "ok set screen brightness to fifty percent", "okay just stream",
        ).forEach { assertNull(heard(it), it) }
    }

    @Test
    fun `talking about it is not calling it`() {
        listOf(
            "JetStream is really clever", "hey JetStream is really clever", "jetstream's great isn't it", "jet stream winds will bring rain by Friday",
            "JetStream can open apps by itself", "the jet stream has moved south", "have you tried JetStream", "jetstreaming is a word",
        ).forEach { assertNull(heard(it), it) }
    }
}
