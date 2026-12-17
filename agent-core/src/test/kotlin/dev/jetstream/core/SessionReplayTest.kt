package dev.jetstream.core

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import dev.jetstream.core.agent.SpeechKind
import dev.jetstream.core.agent.Triage
import dev.jetstream.core.agent.UtteranceJudge
import dev.jetstream.core.agent.Verdict
import dev.jetstream.core.attention.Attention
import dev.jetstream.core.attention.Hearing
import dev.jetstream.core.attention.Moment
import dev.jetstream.core.attention.Utterance
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Replays a real session, rewritten so that nothing in it is anyone's: each phrase is heard in the moment it was said in,
 * and the judge answers what it answered then. What the rules alone make of it is checked here; the judge and the
 * joining of chopped sentences are scored against the same file elsewhere.
 */
class SessionReplayTest {
    private val events: List<JsonNode> = ObjectMapper().readTree(File("../scripts/sessions/2026-12-16.json")).path("events").toList()
    private val phrases = events.filter { it.has("said") }

    private fun moment(name: String): Moment = when (name) {
        "working" -> Moment.Working("sign in to the deals page")
        "asking" -> Moment.Asking("Which address should I send it from?", number = 1)
        else -> Moment.Idle
    }

    private suspend fun kotlinx.coroutines.test.TestScope.replay(row: JsonNode, apps: List<String> = emptyList()): String {
        val judged = row.path("judged").takeIf { it.isTextual }?.asText()
        val judge = UtteranceJudge { _, _ -> Verdict(SpeechKind.valueOf((judged ?: "unsure").uppercase()), source = "judge") }
        val attention = Attention({ Triage(judge) }, { apps }, clock = { currentTime })
        val hearing = attention.hear(Utterance(row.path("said").asText(), vouched = row.path("after_mic_press").asBoolean())) { moment(row.path("moment").asText()) }
        return hearing.label
    }

    @Test
    fun `what a rule can settle in the session is settled rightly`() = runTest {
        val wrong = phrases.filter { it.path("fix").asText() == "rule" }.mapNotNull { row ->
            val got = replay(row)
            val want = row.path("want").map { it.asText() }
            "\"${row.path("said").asText()}\" was ${row.path("was").asText()}, is $got, wanted $want".takeIf { LABELS[got] !in want }
        }
        assertEquals(emptyList(), wrong)
        assertEquals(6, phrases.count { it.path("fix").asText() == "rule" })
    }

    @Test
    fun `nothing that was handled rightly in the session is handled differently now`() = runTest {
        val changed = phrases.filter { it.path("fix").asText() == "none" && it.path("moment").asText() != "speaking" }.mapNotNull { row ->
            val got = LABELS[replay(row)]
            // An order the judge was unsure of was offered then and is started now; the row says which of the two it allows.
            "\"${row.path("said").asText()}\" was ${row.path("was").asText()}, is $got".takeIf { got != row.path("was").asText() && got !in row.path("want").map { it.asText() } }
        }
        assertEquals(emptyList(), changed)
    }

    @Test
    fun `in the quiet-room session the orders are acted on or offered, the filler starts nothing, and the talk is still ignored`() = runTest {
        val session = ObjectMapper().readTree(File("../scripts/sessions/2026-12-17.json"))
        val apps = session.path("apps").map { it.asText() }
        val rows = session.path("events").filter { it.has("said") }
        val got = rows.map { LABELS[replay(it, apps)] }
        assertEquals(listOf("ignored", "request", "request", "offered", "ignored", "ignored", "ignored", "ignored"), got)
        assertEquals(emptyList(), rows.zip(got).filter { (row, label) -> label !in row.path("want").map { it.asText() } }.map { it.first.path("said").asText() })
        assertEquals(7, session.path("events").count { it.path("no_words").asBoolean() })
    }

    @Test
    fun `the session has the shape that was recorded`() {
        assertEquals(26, phrases.size)
        assertEquals(10, events.count { it.path("no_words").asBoolean() })
        assertEquals(15, phrases.count { it.path("was").asText() == "ignored" })
        assertTrue(events.zipWithNext().all { (a, b) -> a.path("end_s").asDouble() <= b.path("end_s").asDouble() })
    }

    private companion object {
        /** The fixture's words for what was done with a phrase, by the label the log gives it. */
        val LABELS = mapOf(
            "ignored" to "ignored", "offered" to "offered", "request" to "request", "answer" to "answer", "stop" to "stop",
            "pause" to "pause", "be quiet" to "quiet", "status" to "status", "passed to the task" to "passed",
        )
    }
}
