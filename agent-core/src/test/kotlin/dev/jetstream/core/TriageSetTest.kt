package dev.jetstream.core

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import dev.jetstream.core.agent.PlanItem
import dev.jetstream.core.agent.PlanStatus
import dev.jetstream.core.agent.SpeechKind
import dev.jetstream.core.agent.Triage
import dev.jetstream.core.agent.UtteranceJudge
import dev.jetstream.core.agent.Verdict
import dev.jetstream.core.attention.Attention
import dev.jetstream.core.attention.Hearing
import dev.jetstream.core.attention.Moment
import dev.jetstream.core.attention.Utterance
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Puts the labelled speech that `scripts/triage_eval.py` scores models with through the decision itself, with a perfect judge and with none. */
class TriageSetTest {
    private class Row(val said: String, val expect: Set<SpeechKind>, val moment: Moment)

    private val rows: List<Row> = ObjectMapper().readTree(File("../scripts/triage_set.json")).let { set ->
        set["utterances"].map { row ->
            Row(row["said"].asText(), row["expect"].map { SpeechKind.valueOf(it.asText()) }.toSet(), moment(set["tasks"][row["task"].asText()]))
        }
    }

    private fun moment(task: JsonNode): Moment = when (task.path("moment").asText("working")) {
        "idle" -> Moment.Idle
        "asking" -> Moment.Asking(task["question"].asText())
        else -> Moment.Working(
            task["request"].asText(), task["plan"].map { PlanItem(it[1].asText(), PlanStatus.valueOf(it[0].asText().uppercase())) }, task["doing"].asText(),
        )
    }

    private val apps = listOf("Settings", "Spotify", "WhatsApp", "Calendar", "Maps", "YouTube", "Gmail")

    @Test
    fun `no labelled side talk acts by itself, whatever the judge is able to say`() = runTest {
        val noJudge = Attention({ Triage(null) }, { apps })
        for (row in rows.filter { SpeechKind.IGNORE in it.expect }) {
            when (val hearing = noJudge.hear(Utterance(row.said)) { row.moment }) {
                Hearing.Ignore, is Hearing.Offer, is Hearing.Add -> Unit
                else -> throw AssertionError("\"${row.said}\" while ${row.moment::class.simpleName}: $hearing")
            }
        }
    }

    @Test
    fun `with a judge that is always right, what is meant for JetStream is done and side talk is not`() = runTest {
        for (row in rows.filter { it.expect.size == 1 }) {
            val kind = row.expect.single()
            val attention = Attention({ Triage(UtteranceJudge { _, _ -> Verdict(kind) }) }, { apps })
            val hearing = attention.hear(Utterance(row.said)) { row.moment }
            val wanted = when (kind) {
                SpeechKind.IGNORE -> Hearing.Ignore
                SpeechKind.STOP -> Hearing.Stop
                SpeechKind.PAUSE -> Hearing.Pause
                SpeechKind.RESUME -> Hearing.Resume
                SpeechKind.CORRECTION -> Hearing.Correct(row.said)
                SpeechKind.REQUEST -> Hearing.Start(row.said)
                SpeechKind.ANSWER -> Hearing.Answer(row.said)
                SpeechKind.UNSURE -> if (row.moment is Moment.Working) Hearing.Add(row.said, sure = false) else Hearing.Offer(row.said)
                SpeechKind.QUESTION, SpeechKind.NEW_GOAL -> Hearing.Add(row.said, sure = true)
            }
            assertEquals(wanted, hearing, "\"${row.said}\" while ${row.moment::class.simpleName}")
        }
        assertTrue(rows.count { it.moment == Moment.Idle } > 40)
    }
}
