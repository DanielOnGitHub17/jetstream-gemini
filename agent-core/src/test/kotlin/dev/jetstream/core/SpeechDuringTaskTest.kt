package dev.jetstream.core

import dev.jetstream.core.agent.AgentConfig
import dev.jetstream.core.agent.AgentEvent
import dev.jetstream.core.agent.AgentLoop
import dev.jetstream.core.agent.AgentOutcome
import dev.jetstream.core.agent.Heard
import dev.jetstream.core.agent.ModelSession
import dev.jetstream.core.agent.ModelTurn
import dev.jetstream.core.agent.Part
import dev.jetstream.core.agent.PlanItem
import dev.jetstream.core.agent.PlanStatus
import dev.jetstream.core.agent.SpokenCommand
import dev.jetstream.core.agent.StopKind
import dev.jetstream.core.agent.UserTurn
import dev.jetstream.core.screen.Size
import dev.jetstream.core.tools.AgentAction
import dev.jetstream.core.tools.ParseResult
import dev.jetstream.core.tools.ToolCall
import dev.jetstream.core.tools.ToolInputParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SpeechDuringTaskTest {
    private val device = FakeDeviceController()
    private val events = mutableListOf<AgentEvent>()

    private fun tap(id: String) = ToolCall(id, "tap", mapOf("x" to 100, "y" to 100))
    private fun plan(id: String, vararg items: Pair<String, String>) =
        ToolCall(id, "update_plan", mapOf("items" to items.map { mapOf("title" to it.first, "status" to it.second) }))
    private fun tools(vararg calls: ToolCall) = ModelTurn("", calls.toList(), StopKind.TOOL_USE)
    private fun done(text: String) = ModelTurn(text, emptyList(), StopKind.END_TURN)

    private fun UserTurn.texts() = (toolResults.flatMap { it.parts } + parts).filterIsInstance<Part.Text>().map { it.text }
    private fun UserTurn.said() = texts().filter { it.startsWith(AgentLoop.SPOKEN_PREFIX) }.map { it.removePrefix(AgentLoop.SPOKEN_PREFIX) }

    /** Answers from a list; [before] runs inside each request, which is where a user would be talking. */
    private class StepSession(private val replies: List<ModelTurn>, private val before: (Int) -> Unit = {}) : ModelSession {
        val received = mutableListOf<UserTurn>()
        override suspend fun send(turn: UserTurn, onText: (String) -> Unit): ModelTurn {
            received += turn
            before(received.size)
            return replies[received.size - 1]
        }
    }

    /** A request that stays in flight until [release] is completed, like a reply that is still streaming. */
    private class SlowSession(private val replies: ArrayDeque<ModelTurn>) : ModelSession {
        val started = mutableListOf<UserTurn>()
        val committed = mutableListOf<UserTurn>()
        val release = CompletableDeferred<Unit>()
        override suspend fun send(turn: UserTurn, onText: (String) -> Unit): ModelTurn {
            started += turn
            onText("I'll change ")
            release.await()
            committed += turn
            return replies.removeFirst()
        }
    }

    private fun loop(session: ModelSession) = AgentLoop(device, session, AgentConfig(speechHoldMs = 4000)) { events += it }

    @Test
    fun `the next action waits while the user is speaking and goes ahead when they finish`() = runTest {
        lateinit var loop: AgentLoop
        loop = loop(StepSession(listOf(tools(tap("a")), done("Done."))) { if (it == 1) loop.userSpeaking(true) })
        val task = async { loop.run("tap it") }

        advanceTimeBy(3000)
        assertEquals(0, device.gestures.size)
        assertTrue(AgentEvent.HeldForSpeech in events)
        loop.userSpeaking(false)
        advanceUntilIdle()

        assertEquals(1, device.gestures.size)
        assertEquals(AgentOutcome.Completed("Done."), task.await())
    }

    /** On a phone the loop runs on the main thread and resumes in place, inside the call that ends the hold. */
    @Test
    fun `the utterance that ends a hold is already waiting when the loop moves on`() = runTest {
        lateinit var loop: AgentLoop
        val session = StepSession(listOf(tools(tap("a"), tap("b")), done("Left them."))) { if (it == 1) loop.userSpeaking(true) }
        loop = loop(session)
        val task = async(Dispatchers.Unconfined) { loop.run("tap two things") }

        assertEquals(Heard.DELIVERED, loop.heard("leave those"))

        assertEquals(AgentOutcome.Completed("Left them."), task.await())
        assertEquals(0, device.gestures.size, "a loop resumed in place must not act before it has the utterance")
        assertEquals(listOf("leave those"), session.received[1].said())
    }

    @Test
    fun `speech that never produces a transcript only holds the task for a short time`() = runTest {
        lateinit var loop: AgentLoop
        loop = loop(StepSession(listOf(tools(tap("a")), done("Done."))) { if (it == 1) loop.userSpeaking(true) })
        val task = async { loop.run("tap it") }

        advanceTimeBy(3999)
        assertEquals(0, device.gestures.size)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(1, device.gestures.size)
        advanceUntilIdle()
        assertIs<AgentOutcome.Completed>(task.await())
    }

    /** Music or talk that never pauses keeps the recognizer busy; once it has held one step, it holds no more. */
    @Test
    fun `sound that goes on without end holds the task once, not at every step`() = runTest {
        lateinit var loop: AgentLoop
        loop = loop(StepSession(listOf(tools(tap("a")), tools(tap("b")), tools(tap("c")), done("Done."))) { loop.userSpeaking(true) })
        val task = async { loop.run("tap three things") }

        advanceTimeBy(4001)
        runCurrent()
        assertEquals(3, device.gestures.size, "after the first hold ran out the later steps went ahead at once")
        assertEquals(1, events.count { it == AgentEvent.HeldForSpeech })
        advanceUntilIdle()
        assertIs<AgentOutcome.Completed>(task.await())
    }

    @Test
    fun `a protest heard in sound that goes on holds one more step, and never for good`() = runTest {
        lateinit var loop: AgentLoop
        var steps = 0
        loop = loop(StepSession(listOf(tools(tap("a")), tools(tap("b")), tools(tap("c")), done("Done."))) {
            if (++steps == 1) loop.userSpeaking(true) else if (steps == 2) loop.holdForProtest()
        })
        val task = async { loop.run("tap three things") }

        advanceTimeBy(4001)
        runCurrent()
        assertEquals(1, device.gestures.size, "the protest held the step after it")
        advanceTimeBy(4001)
        runCurrent()
        assertEquals(3, device.gestures.size, "and once that hold ran out, nothing more held")
        assertEquals(2, events.count { it == AgentEvent.HeldForSpeech })
        advanceUntilIdle()
        assertIs<AgentOutcome.Completed>(task.await())
    }

    @Test
    fun `an utterance cancels the reply that is streaming and the same turn is sent again with it`() = runTest {
        val session = SlowSession(ArrayDeque(listOf(tools(tap("a")), done("Left it alone."))))
        val loop = loop(session)
        val task = async { loop.run("change the wallpaper") }
        runCurrent()
        assertEquals(1, session.started.size)

        assertEquals(Heard.DELIVERED, loop.heard("don't change that one"))
        runCurrent()

        assertEquals(2, session.started.size)
        assertTrue(session.committed.isEmpty(), "the cancelled request must not be committed")
        assertTrue(AgentEvent.ReplyDiscarded in events)
        assertEquals(0, device.gestures.size)
        val resent = session.started[1]
        assertEquals(session.started[0].texts(), resent.texts().dropLast(1))
        assertEquals(listOf("don't change that one"), resent.said())

        session.release.complete(Unit)
        advanceUntilIdle()
        assertEquals(AgentOutcome.Completed("Left it alone."), task.await())
        assertEquals(1, session.committed.count { it.texts().first() == "change the wallpaper" }, "the task was not restarted")
    }

    @Test
    fun `speech during a batch lets the gesture in flight finish and skips the rest`() = runTest {
        val session = StepSession(listOf(tools(tap("a"), tap("b"), tap("c")), done("Stopped after the first.")))
        val loop = loop(session)
        device.onDispatch = { if (device.gestures.isEmpty()) loop.heard("leave the other two") }

        val outcome = loop.run("tap three things")

        assertEquals(AgentOutcome.Completed("Stopped after the first."), outcome)
        assertEquals(1, device.gestures.size)
        val results = session.received[1].toolResults
        assertEquals(listOf(false, true, true), results.map { it.isError })
        assertTrue(results.drop(1).all { (it.parts.first() as Part.Text).text == AgentLoop.SKIPPED_FOR_SPEECH })
        assertEquals(listOf("leave the other two"), session.received[1].said())
        assertEquals(1, events.count { it is AgentEvent.ToolStarted })
        assertEquals(listOf("b", "c"), events.filterIsInstance<AgentEvent.ToolSkipped>().map { it.call.id })
    }

    @Test
    fun `stop, wait and go on are recognised only as whole utterances`() {
        assertEquals(SpokenCommand.STOP, SpokenCommand.of("Stop."))
        assertEquals(SpokenCommand.STOP, SpokenCommand.of("okay cancel that"))
        assertEquals(SpokenCommand.PAUSE, SpokenCommand.of("Wait!"))
        assertEquals(SpokenCommand.PAUSE, SpokenCommand.of("hold on please"))
        assertEquals(SpokenCommand.RESUME, SpokenCommand.of("Go on"))
        assertEquals(SpokenCommand.RESUME, SpokenCommand.of("continue"))
        assertNull(SpokenCommand.of("don't stop the music"))
        assertNull(SpokenCommand.of("wait for the page to load then tap it"))
        assertNull(SpokenCommand.of("don't change that one"))
    }

    @Test
    fun `saying stop ends the task at once without a model round trip`() = runTest {
        val session = SlowSession(ArrayDeque(listOf(tools(tap("a")))))
        val loop = loop(session)
        val task = async { loop.run("do something") }
        runCurrent()

        assertEquals(Heard.STOPPED, loop.heard("stop"))
        runCurrent()

        assertTrue(task.isCancelled)
        assertEquals(1, session.started.size)
        assertTrue(session.committed.isEmpty())
        assertEquals(0, device.gestures.size)
    }

    @Test
    fun `saying wait pauses the task until go on, and neither reaches the model`() = runTest {
        lateinit var loop: AgentLoop
        val session = StepSession(listOf(tools(tap("a")), done("Done."))) { if (it == 1) assertEquals(Heard.PAUSED, loop.heard("wait")) }
        loop = loop(session)
        val task = async { loop.run("tap it") }

        advanceTimeBy(60_000)
        assertEquals(0, device.gestures.size)
        assertFalse(task.isCompleted)

        assertEquals(Heard.RESUMED, loop.heard("go on"))
        advanceUntilIdle()

        assertEquals(1, device.gestures.size)
        assertEquals(AgentOutcome.Completed("Done."), task.await())
        assertTrue(session.received.all { it.said().isEmpty() })
        assertEquals(listOf(true, false), events.filterIsInstance<AgentEvent.Paused>().map { it.paused })
    }

    @Test
    fun `go on with nothing paused is an ordinary message for the model`() = runTest {
        lateinit var loop: AgentLoop
        val session = StepSession(listOf(tools(tap("a")), done("Done."))) { if (it == 1) assertEquals(Heard.DELIVERED, loop.heard("continue")) }
        loop = loop(session)
        loop.run("tap it")
        assertEquals(listOf("continue"), session.received[1].said())
    }

    @Test
    fun `a spoken correction lets the model skip one plan item and carry on with the next`() = runTest {
        lateinit var loop: AgentLoop
        val session = StepSession(
            listOf(
                tools(plan("p1", "Dark theme" to "in_progress", "Do Not Disturb" to "pending", "Auto-rotate" to "pending"), tap("a")),
                tools(plan("p2", "Dark theme" to "done", "Do Not Disturb" to "in_progress", "Auto-rotate" to "pending"), tap("b")),
                tools(plan("p3", "Dark theme" to "done", "Do Not Disturb" to "skipped", "Auto-rotate" to "in_progress"), tap("c")),
                tools(plan("p4", "Dark theme" to "done", "Do Not Disturb" to "skipped", "Auto-rotate" to "done")),
                done("Dark theme and auto-rotate are on. I left Do Not Disturb alone."),
            )
        ) { if (it == 2) loop.heard("okay, don't change that one") }
        loop = loop(session)

        val outcome = loop.run("turn on dark theme, do not disturb and auto-rotate")

        assertIs<AgentOutcome.Completed>(outcome)
        assertEquals(2, device.gestures.size, "the tap for the skipped item never ran")
        assertEquals(listOf("okay, don't change that one"), session.received[2].said())
        assertTrue(session.received[2].toolResults.all { it.isError })
        val plans = events.filterIsInstance<AgentEvent.PlanUpdated>().map { it.items }
        assertEquals(3, plans.size, "the plan sent with the skipped batch was not shown")
        assertEquals(
            listOf(PlanItem("Dark theme", PlanStatus.DONE), PlanItem("Do Not Disturb", PlanStatus.SKIPPED), PlanItem("Auto-rotate", PlanStatus.DONE)),
            plans.last(),
        )
        assertEquals(1, session.received.count { "turn on dark theme" in it.texts().first() }, "the task was not restarted")
    }

    @Test
    fun `talk that is not for the assistant reaches the model and the task simply continues`() = runTest {
        lateinit var loop: AgentLoop
        val session = StepSession(listOf(tools(tap("a")), tools(tap("b")), done("Both done."))) {
            if (it == 2) loop.heard("what do you want for dinner")
        }
        loop = loop(session)

        val outcome = loop.run("tap two things")

        assertEquals(AgentOutcome.Completed("Both done."), outcome)
        assertEquals(listOf("what do you want for dinner"), session.received[2].said())
        assertEquals(1, device.gestures.size, "the batch in hand is skipped so the model can read the remark first")
        assertFalse(AgentEvent.ReplyDiscarded in events)
    }

    @Test
    fun `update_plan input is validated`() {
        val parser = ToolInputParser(Size(1344, 840))
        val ok = parser.parse(plan("p", "Dark theme" to "in_progress", "Brightness" to "pending"))
        assertEquals(
            AgentAction.UpdatePlan(listOf(PlanItem("Dark theme", PlanStatus.IN_PROGRESS), PlanItem("Brightness", PlanStatus.PENDING))),
            assertIs<ParseResult.Ok>(ok).action,
        )
        assertIs<ParseResult.Invalid>(parser.parse(plan("p", "Dark theme" to "started")))
        assertIs<ParseResult.Invalid>(parser.parse(ToolCall("p", "update_plan", mapOf("items" to emptyList<Any>()))))
        assertIs<ParseResult.Invalid>(parser.parse(plan("p", " " to "done")))
    }
}
