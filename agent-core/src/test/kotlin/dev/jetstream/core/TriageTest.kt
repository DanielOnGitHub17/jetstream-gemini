package dev.jetstream.core

import com.fasterxml.jackson.databind.ObjectMapper
import dev.jetstream.core.agent.AgentEvent
import dev.jetstream.core.agent.AgentLoop
import dev.jetstream.core.agent.AgentOutcome
import dev.jetstream.core.agent.ModelErrorKind
import dev.jetstream.core.agent.ModelException
import dev.jetstream.core.agent.ModelSession
import dev.jetstream.core.agent.ModelTurn
import dev.jetstream.core.agent.Part
import dev.jetstream.core.agent.PlanItem
import dev.jetstream.core.agent.PlanStatus
import dev.jetstream.core.agent.SpeechKind
import dev.jetstream.core.agent.StopKind
import dev.jetstream.core.agent.TaskState
import dev.jetstream.core.agent.Triage
import dev.jetstream.core.agent.UserTurn
import dev.jetstream.core.agent.UtteranceJudge
import dev.jetstream.core.agent.Verdict
import dev.jetstream.core.tools.ToolCall
import dev.jetstream.core.triage.JevJudge
import dev.jetstream.core.triage.OpenAiJudge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TriageTest {
    private val state = TaskState("turn on dark theme", listOf(PlanItem("Dark theme", PlanStatus.IN_PROGRESS)), "Opening settings")

    @Test
    fun `murmurs and the spoken commands are settled without a model`() {
        assertEquals(SpeechKind.IGNORE, Triage.local("Mm-hmm."))
        assertEquals(SpeechKind.IGNORE, Triage.local("okay, cool"))
        assertEquals(SpeechKind.IGNORE, Triage.local("  "))
        assertEquals(SpeechKind.STOP, Triage.local("Stop!"))
        assertEquals(SpeechKind.PAUSE, Triage.local("hold on"))
        assertEquals(SpeechKind.RESUME, Triage.local("okay go on"))
        assertNull(Triage.local("okay turn it off"))
        assertNull(Triage.local("don't stop the music"))
    }

    @Test
    fun `the judge's reply is read leniently, and what cannot be read is unsure`() {
        assertEquals(SpeechKind.CORRECTION, Triage.parse("CORRECTION").kind)
        assertEquals(SpeechKind.NEW_GOAL, Triage.parse(" new_goal.\n").kind)
        assertEquals(Verdict(SpeechKind.QUESTION, "Turning on dark theme.", "judge"), Triage.parse("QUESTION\nTurning on dark theme."))
        assertEquals(SpeechKind.NEW_GOAL, Triage.parse("QUESTION\n?").kind, "a question it cannot answer goes to the task's model")
        assertEquals(SpeechKind.UNSURE, Triage.parse("I think this is background talk").kind)
        assertEquals(SpeechKind.UNSURE, Triage.parse("").kind)
    }

    @Test
    fun `the judge is told the task, the plan and what was heard`() {
        val text = Triage.describe(state, "not that one")
        assertTrue("turn on dark theme" in text && "[in_progress] Dark theme" in text && "Opening settings" in text)
        assertTrue(text.endsWith("Heard: \"not that one\""))
    }

    @Test
    fun `a judge that is missing, slow or broken never drops or interrupts`() = runTest {
        assertEquals(SpeechKind.UNSURE, Triage(null).classify("make it ten", state).kind)
        val slow = UtteranceJudge { _, _ -> delay(5000); Verdict(SpeechKind.IGNORE) }
        assertEquals("judge timed out", Triage(slow, timeoutMs = 1500).classify("make it ten", state).source)
        val broken = UtteranceJudge { _, _ -> throw ModelException(ModelErrorKind.NETWORK, "down") }
        assertEquals(SpeechKind.UNSURE, Triage(broken).classify("make it ten", state).kind)
        val fine = UtteranceJudge { _, _ -> Verdict(SpeechKind.CORRECTION, source = "judge") }
        assertEquals(SpeechKind.CORRECTION, Triage(fine).classify("make it ten", state).kind)
        var asked = false
        assertEquals(SpeechKind.IGNORE, Triage(UtteranceJudge { _, _ -> asked = true; Verdict(SpeechKind.STOP) }).classify("uh huh", state).kind)
        assertFalse(asked, "a murmur is not sent anywhere")
    }

    private val server = MockWebServer()

    @Test
    fun `Jev's answer needs to be confident before it drops or interrupts`() = runBlocking {
        fun answer(choice: String, sure: Double) =
            MockResponse().setBody("""{"answers":{"kind":{"type":"choice","choice":"$choice","probabilities":{"$choice":$sure},"confidence":$sure}}}""")
        listOf(answer("IGNORE", 0.97), answer("IGNORE", 0.6), answer("CORRECTION", 0.5), answer("NEW_GOAL", 0.55), answer("QUESTION", 0.9))
            .forEach(server::enqueue)
        val judge = JevJudge("k", "typesafe/jev-1.13", server.url("/api/v1/decisions").toString(), OkHttpClient())
        val kinds = (1..5).map { judge.judge("x", state).kind }
        assertEquals(listOf(SpeechKind.IGNORE, SpeechKind.UNSURE, SpeechKind.UNSURE, SpeechKind.NEW_GOAL, SpeechKind.NEW_GOAL), kinds)
        val sent = ObjectMapper().readTree(server.takeRequest().body.readUtf8())
        assertEquals(8, sent["questions"]["kind"]["criteria"].size())
        assertEquals("choice", sent["questions"]["kind"]["type"].asText())
        server.shutdown()
    }

    @Test
    fun `the OpenAI judge reads the label and the answer from the reply, and a refusal to serve is an error`() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"output":[{"type":"message","content":[{"type":"output_text","text":"QUESTION\nTwo left."}]}]}"""))
        server.enqueue(MockResponse().setResponseCode(429))
        val judge = OpenAiJudge("k", "gpt-6-luna", server.url("/v1/responses").toString(), OkHttpClient())
        assertEquals(Verdict(SpeechKind.QUESTION, "Two left.", "judge"), judge.judge("how many left", state))
        assertEquals(SpeechKind.UNSURE, Triage(judge).classify("how many left", state).kind)
        server.shutdown()
    }

    private val device = FakeDeviceController()
    private fun tap(id: String) = ToolCall(id, "tap", mapOf("x" to 100, "y" to 100))
    private fun tools(vararg calls: ToolCall) = ModelTurn("", calls.toList(), StopKind.TOOL_USE)
    private fun done(text: String) = ModelTurn(text, emptyList(), StopKind.END_TURN)
    private fun UserTurn.said() = (toolResults.flatMap { it.parts } + parts).filterIsInstance<Part.Text>()
        .filter { it.text.startsWith(AgentLoop.SPOKEN_PREFIX) }.map { it.text.removePrefix(AgentLoop.SPOKEN_PREFIX) }

    @Test
    fun `something more to do waits for the next request and throws no work away`() = runTest {
        val release = CompletableDeferred<Unit>()
        val started = mutableListOf<UserTurn>()
        val replies = ArrayDeque(listOf(tools(tap("a"), tap("b")), done("Both.")))
        val session = object : ModelSession {
            override suspend fun send(turn: UserTurn, onText: (String) -> Unit): ModelTurn {
                started += turn
                if (started.size == 1) release.await()
                return replies.removeFirst()
            }
        }
        val events = mutableListOf<AgentEvent>()
        val loop = AgentLoop(device, session, onEvent = { events += it })
        val task = async { loop.run("tap two things") }
        runCurrent()

        loop.inject("and then open the clock", spoken = true, interrupt = false)
        runCurrent()
        assertEquals(1, started.size, "the request in flight is left alone")

        release.complete(Unit)
        advanceUntilIdle()
        assertEquals(AgentOutcome.Completed("Both."), task.await())
        assertFalse(AgentEvent.ReplyDiscarded in events)
        assertEquals(2, device.gestures.size, "the whole batch ran")
        assertEquals(listOf("and then open the clock"), started[1].said())
        assertEquals(2, started.size)
    }
}
