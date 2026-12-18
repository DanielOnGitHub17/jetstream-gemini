package dev.jetstream.core

import dev.jetstream.core.voice.QuickWords
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** From a tablet log of a task in a noisy room, where the recognizer found no words in a 10 s stretch the looks had caught. */
class QuickWordsTest {
    @Test
    fun `the looks at one stretch are joined without the words they share`() {
        val looks = listOf("Hey JetStream.", "This was something we took from.", "Hey JetStream.", "What?", "I'm.", "I said I'm.")
        assertEquals("Hey JetStream. This was something we took from. What? I said I'm.", QuickWords.merge(looks))
    }

    @Test
    fun `a look that starts where the last one ended adds only its new words`() {
        val looks = listOf("I can see you both go.", "I see you both go blue big answers.", "JetStream.")
        assertEquals("I can see you both go. I see you both go blue big answers. JetStream.", QuickWords.merge(looks))
        assertEquals("What is NMC? What is it", QuickWords.merge(listOf("What is NMC?", "What is NMC? What is", "What is it")))
    }

    @Test
    fun `looks asked for before the stretch was handed on are let go, and nothing found is null`() {
        val quick = QuickWords()
        val before = quick.restart()
        quick.add(before, "ChatGPT.")
        val after = quick.restart()
        quick.add(before, "Yeah.")
        assertNull(quick.joined())
        quick.add(after, "")
        assertNull(quick.joined())
        quick.add(after, "ChatGPT.")
        assertEquals("ChatGPT.", quick.joined())
    }
}
