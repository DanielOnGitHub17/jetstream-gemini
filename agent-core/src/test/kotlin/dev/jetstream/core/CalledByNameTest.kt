package dev.jetstream.core

import dev.jetstream.core.attention.CalledByName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CalledByNameTest {
    @Test
    fun `the name at the start is found and taken off`() {
        assertEquals("turn on dark mode", CalledByName.restOf("JetStream, turn on dark mode"))
        assertEquals("Open Clock.", CalledByName.restOf("Hey JetStream. Open Clock."))
        assertEquals("can you open Maps?", CalledByName.restOf("um, jetstream can you open Maps?"))
        assertEquals("", CalledByName.restOf("Hey JetStream!"))
        assertEquals("", CalledByName.restOf("jet stream"))
    }

    @Test
    fun `what a recognizer may write instead counts too`() {
        listOf("jet stream", "Jet-Stream", "jet streams", "jet steam", "jets dream", "jed stream", "jet scream").forEach {
            assertEquals("go home", CalledByName.restOf("$it go home"), it)
        }
        listOf("get stream", "just stream", "chat stream", "yet stream", "just dream").forEach {
            assertEquals("go home", CalledByName.restOf("hey $it, go home"), it)
        }
    }

    @Test
    fun `ordinary words that sound like it need a greeting`() {
        assertNull(CalledByName.restOf("just stream it on the television"))
        assertNull(CalledByName.restOf("get steam out of the bathroom"))
        assertNull(CalledByName.restOf("that screen is broken"))
    }

    @Test
    fun `talking about it is not calling it`() {
        assertNull(CalledByName.restOf("JetStream is really clever"))
        assertNull(CalledByName.restOf("jetstream's great isn't it"))
        assertNull(CalledByName.restOf("jet stream winds will bring rain by Friday"))
        assertNull(CalledByName.restOf("JetStream can open apps by itself"))
        assertNull(CalledByName.restOf("the jet stream has moved south"))
        assertNull(CalledByName.restOf("have you tried JetStream"))
        assertNull(CalledByName.restOf("jetstreaming is a word"))
    }
}
