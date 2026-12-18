package dev.jetstream.core

import dev.jetstream.core.attention.OfferReply
import dev.jetstream.core.attention.OfferReply.Kind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Sentences heard on the tablet on 18 December while "Was that for me?" was up, with a friend talking nearby. */
class OfferReplyTest {
    @Test
    fun `the yes that was ignored at 03_30 answers the offer`() {
        assertEquals(OfferReply.Reply(Kind.YES, ""), OfferReply.read("Yes, that was for you."))
    }

    @Test
    fun `a yes at the end of more words carries those words with the offered ones`() {
        val reply = OfferReply.read("A cut in a house or something, that kind of design. Yes, that was for you.")
        assertEquals(Kind.YES, reply?.kind)
        assertEquals("A cut in a house or something, that kind of design.", reply?.before)
    }

    @Test
    fun `short yes and no answers are read either way`() {
        for (yes in listOf("Yes.", "Yeah, do it.", "Go ahead.", "Sure.", "That's for you.")) assertEquals(Kind.YES, OfferReply.read(yes)?.kind, yes)
        for (no in listOf("No.", "Nope.", "No, that wasn't for you.", "Not you.", "Ignore that.", "Never mind.")) assertEquals(Kind.NO, OfferReply.read(no)?.kind, no)
    }

    @Test
    fun `the room's talk does not answer for the user`() {
        for (talk in listOf(
            "The Terra on priorities faster.",
            "It's done.",
            "Let me see. You guys should buy bread. I'm buying bread.",
            "No, no, no, like, I, I'm assuming you get like Walmart, so like normal size.",
            "So, the youngs, youngs beats the well-rested sleep. Yeah.",
            "I want to make sure we are thorough with these things.",
        )) assertNull(OfferReply.read(talk), talk)
    }

    @Test
    fun `a stop is left for the task, not taken as an answer`() {
        assertNull(OfferReply.read("No, stop."))
        assertTrue(OfferReply.hasStop("Okay, stop. You did for Android, right."))
        assertFalse(OfferReply.hasStop("Change the color to something else, maybe like, I don't know."))
    }

    @Test
    fun `saying the request again means it was meant`() {
        val offered = "Change the color to something else, maybe like, I don't know."
        assertTrue(OfferReply.repeats(offered, "Change the colour to something else."))
        assertFalse(OfferReply.repeats(offered, "It's done."))
        assertFalse(OfferReply.repeats("Draw a chicken in that sketch.", "This chicken."))
    }
}
