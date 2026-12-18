package dev.jetstream.core

import dev.jetstream.core.agent.SpeechKind
import dev.jetstream.core.agent.Triage
import dev.jetstream.core.agent.UtteranceJudge
import dev.jetstream.core.agent.Verdict
import dev.jetstream.core.attention.Attention
import dev.jetstream.core.attention.BargeIn
import dev.jetstream.core.attention.BargeIn.Call
import dev.jetstream.core.attention.Hearing
import dev.jetstream.core.attention.Moment
import dev.jetstream.core.attention.Scene
import dev.jetstream.core.attention.Utterance
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BargeInTest {
    private var now = 0L
    private val bargeIn = BargeIn { now }

    private fun at(seconds: Double, text: String, rose: Boolean = false, waiting: Boolean = false): Call {
        now = (seconds * 1000).toLong()
        return bargeIn.judge(text, rose, waiting)
    }

    @Test
    fun `stop at the end of what music was making of the last seconds stops at once`() {
        assertEquals(Call.Nothing, at(0.0, "Dancing in the moonlight, everybody's feeling warm and bright"))
        assertEquals(Call.Stop, at(1.5, "feeling warm and bright. Stop!"))
        assertEquals(Call.Stop, at(2.0, "No, stop, stop it."))
    }

    @Test
    fun `a stop in the middle of a sentence passed on from a song is found, even if the song's lines are in it`() {
        now = 0
        assertFalse(bargeIn.lyric("Dancing all night under the city lights, we keep on moving till the morning light."))
        now = 20_000
        assertEquals(Call.Stop, bargeIn.commandIn("Dancing all night under the city lights. Stop, stop it now. We keep on moving till the morning light."))
        assertEquals(null, bargeIn.commandIn("Paper boats are sailing down the river."))
    }

    @Test
    fun `a stop the recognizer wrote into a line the song sang before is still a stop, and a song's own stop is not`() {
        assertEquals(Call.Nothing, at(0.0, "City lights, we keep on moving till the morning light."))
        assertEquals(Call.Stop, at(9.0, "Lights, we stop moving till the morning."))
        assertEquals(Call.Nothing, at(20.0, "Don't stop me now, I'm having such a good time."))
        assertEquals(Call.Nothing, at(40.0, "Don't stop me now, I'm having such a good time."))
    }

    @Test
    fun `while a question waits, a one-word answer that rose is sorted, also said again, but not a third time like a chorus`() {
        assertEquals(Call.Nothing, at(0.0, "ChatGPT.", rose = true))
        assertEquals(Call.Check("chatgpt"), at(15.0, "ChatGPT.", rose = true, waiting = true))
        assertEquals(Call.Nothing, at(15.5, "ChatGPT.", rose = true, waiting = true))
        assertEquals(Call.Nothing, at(16.0, "Yeah.", rose = true, waiting = true))
        assertEquals(Call.Nothing, at(30.0, "ChatGPT.", rose = true, waiting = true))
    }

    @Test
    fun `a protest pauses, and the overlapping look at the same seconds says the same`() {
        assertEquals(Call.Pause, at(0.0, "it's such a fine and natural sight. No no no."))
        assertEquals(Call.Pause, at(1.5, "no no no"))
    }

    @Test
    fun `a chorus that keeps shouting stop is a song's after it has come back twice`() {
        assertEquals(Call.Stop, at(0.0, "Stop! Stop!"))
        assertEquals(Call.Stop, at(30.0, "Stop! Stop!"))
        assertEquals(Call.Nothing, at(60.0, "Stop! Stop!"))
    }

    @Test
    fun `only words that rose over the sound go to the sorter, and never a line heard before`() {
        assertEquals(Call.Nothing, at(0.0, "I want it that way"))
        assertEquals(Call.Check("open settings instead"), at(10.0, "tell me why. Open settings instead.", rose = true))
        assertEquals(Call.Nothing, at(40.0, "I want it that way", rose = true), "the same lyric half a minute later")
        assertEquals(Call.Nothing, at(50.0, "oh yeah", rose = true), "a murmur is no order")
    }

    @Test
    fun `a whole sentence that repeats an earlier line is a lyric, a new one is not`() {
        at(0.0, "You're just too good to be true, can't take my eyes off of you")
        now = 25_000
        assertTrue(bargeIn.lyric("Can't take my eyes off you."))
        assertFalse(bargeIn.lyric("Turn the brightness down instead."))
        assertFalse(bargeIn.lyric("Stop."), "too short to tell")
    }

    @Test
    fun `the words acted on mid-sound are left out of the sentence they end up in`() {
        at(0.0, "and the music plays on. Stop.")
        now = 4_000
        assertEquals("and the music plays on.", bargeIn.unacted("and the music plays on. Stop."))
        at(5.0, "go to my other account instead", rose = true)
        assertEquals("", bargeIn.unacted("Go to my other account instead."))
        assertEquals("Turn up the volume.", bargeIn.unacted("Turn up the volume."))
    }

    @Test
    fun `lines are matched in order, and long ones despite a misheard word`() {
        fun w(s: String) = Triage.words(s).split(' ')
        assertTrue(BargeIn.contains(w("can't take my eyes off of you"), w("eyes off of")))
        assertFalse(BargeIn.contains(w("can't take my eyes off of you"), w("off eyes")))
        assertTrue(BargeIn.contains(w("can't take my eyes off of you"), w("can't take my eye off of you")))
    }

    private class Judge(private val kind: SpeechKind) : UtteranceJudge {
        override suspend fun judge(utterance: String, scene: Scene) = Verdict(kind, source = "judge")
    }

    @Test
    fun `a doubtful sentence heard amid music is dropped mid-task, and never taken for an answer`() = runTest {
        val working = Moment.Working("forward the AWS email")
        val unsure = Attention({ Triage(Judge(SpeechKind.UNSURE)) }, { emptyList() }, { currentTime })
        assertEquals(Hearing.Ignore, unsure.hear(Utterance("show me your best", amidSound = true)) { working })
        assertEquals(Hearing.Add("show me your best", sure = false), unsure.hear(Utterance("show me your best")) { working })

        val talk = Attention({ Triage(Judge(SpeechKind.IGNORE)) }, { emptyList() }, { currentTime })
        val asking = Moment.Asking("Which account?", number = 1)
        assertEquals(Hearing.Ignore, talk.hear(Utterance("show me your best", amidSound = true)) { asking })
        assertEquals(Hearing.Answer("show me your best", sure = false), talk.hear(Utterance("show me your best")) { asking })
    }

    /** From the tablet log: "Hey JetStream" twice in a room's talk while a question waited, and room talk after it. */
    @Test
    fun `a name heard amid a room's talk does not make the room's next words an answer`() = runTest {
        val asking = Moment.Asking("Who should I forward it to?", number = 1)
        val talk = Attention({ Triage(Judge(SpeechKind.IGNORE)) }, { emptyList() }, { currentTime })
        assertEquals(Hearing.Attend, talk.hear(Utterance("hey jetstream", amidSound = true)) { asking })
        assertEquals(Hearing.Ignore, talk.hear(Utterance("What? I said I'm.", amidSound = true)) { asking })
        assertEquals(Hearing.Ignore, talk.hear(Utterance("Hey JetStream. What? I said I'm.", amidSound = true)) { asking })

        val answer = Attention({ Triage(Judge(SpeechKind.ANSWER)) }, { emptyList() }, { currentTime })
        assertEquals(Hearing.Answer("ChatGPT."), answer.hear(Utterance("ChatGPT.", amidSound = true)) { asking })
        val quiet = Attention({ Triage(Judge(SpeechKind.IGNORE)) }, { emptyList() }, { currentTime })
        quiet.hear(Utterance("hey jetstream")) { asking }
        assertEquals(Hearing.Answer("Angel."), quiet.hear(Utterance("Angel.")) { asking }, "a name said in a quiet room still opens the way")
    }
}
