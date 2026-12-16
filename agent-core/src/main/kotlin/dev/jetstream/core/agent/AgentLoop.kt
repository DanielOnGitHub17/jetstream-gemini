package dev.jetstream.core.agent

import dev.jetstream.core.device.DeviceController
import dev.jetstream.core.safety.RiskGate
import dev.jetstream.core.safety.RiskyTarget
import dev.jetstream.core.safety.SafetyPolicy
import dev.jetstream.core.screen.CoordinateMapper
import dev.jetstream.core.screen.ScreenshotSizer
import dev.jetstream.core.screen.Size
import dev.jetstream.core.tools.AgentAction
import dev.jetstream.core.tools.ParseResult
import dev.jetstream.core.tools.ToolCall
import dev.jetstream.core.tools.ToolCatalog
import dev.jetstream.core.tools.ToolInputParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import java.util.concurrent.ConcurrentLinkedQueue

sealed interface AgentOutcome {
    data class Completed(val text: String) : AgentOutcome
    data class StepLimit(val steps: Int) : AgentOutcome
    data class Refused(val message: String) : AgentOutcome
    data class Failed(val message: String) : AgentOutcome
}

sealed interface AgentEvent {
    data class Thinking(val step: Int) : AgentEvent
    data class AssistantText(val text: String) : AgentEvent
    data class ToolStarted(val call: ToolCall) : AgentEvent
    data class ToolFinished(val call: ToolCall, val outcome: ToolOutcome) : AgentEvent
    /** An action the model asked for that was not started because the user spoke first. */
    data class ToolSkipped(val call: ToolCall) : AgentEvent
    /** Tokens one model request used. Refused and cut-off requests are billed too, so they report as well. */
    data class Used(val usage: Usage) : AgentEvent
    data class PlanUpdated(val items: List<PlanItem>) : AgentEvent
    /** The reply that was streaming was thrown away because the user spoke; its text must not be kept. */
    data object ReplyDiscarded : AgentEvent
    data class Paused(val paused: Boolean) : AgentEvent
    /** The next step is being held back because the user has started to say something. */
    data object HeldForSpeech : AgentEvent
    data class Observed(val image: Size, val display: Size, val elements: Int, val foreground: String?) : AgentEvent
    data class StepTimed(val timing: StepTiming) : AgentEvent
}

/** What [AgentLoop.heard] did with an utterance. */
enum class Heard { DELIVERED, STOPPED, PAUSED, RESUMED }

/**
 * The agent loop: request -> model -> tool calls in order -> one fresh screenshot and element
 * list on the tool results -> model, until the model stops calling tools or the step cap is hit.
 *
 * The user can talk while a task runs. [userSpeaking] holds the next action back, and a finished
 * utterance ([heard], [inject]) reaches the model at once: a reply that is still streaming is
 * cancelled and the turn is sent again with the utterance added, and actions of a batch that have
 * not started are skipped. The task itself is never restarted.
 *
 * Cancel by cancelling the coroutine that called [run]. Tool calls the model made but never got
 * an answer to are answered at the start of the next [run], so the history stays well-formed.
 */
class AgentLoop(
    private val device: DeviceController,
    private val session: ModelSession,
    private val config: AgentConfig = AgentConfig(),
    private val policy: SafetyPolicy = SafetyPolicy(),
    askUser: suspend (String) -> String? = { null },
    riskGate: RiskGate? = null,
    confirm: suspend (RiskyTarget) -> Boolean = { false },
    private val onEvent: (AgentEvent) -> Unit = {},
) {
    private val executor = ToolExecutor(device, policy, askUser, riskGate, confirm)
    private val running = Mutex()
    private class Said(val text: String, val spoken: Boolean)

    private val injected = ConcurrentLinkedQueue<Said>()
    private val arrivals = MutableStateFlow(0)
    private val speaking = MutableStateFlow(false)
    private val paused = MutableStateFlow(false)
    @Volatile
    private var runJob: Job? = null
    private var owed: List<ToolResult> = emptyList()
    private var mapper: CoordinateMapper? = null
    private var observeMs = 0L

    /** True while a message that should stop the actions in hand is waiting to be read. */
    @Volatile
    private var urgent = false

    private fun clock(): Long = System.nanoTime() / 1_000_000

    /**
     * Adds a user message to the running task. [spoken] marks it as heard through the microphone
     * mid-task. With [interrupt] a reply that is on its way is thrown away and asked for again with
     * the message; without it the message waits for the next request and nothing in flight is lost.
     */
    fun inject(text: String, spoken: Boolean = false, interrupt: Boolean = true) {
        if (text.isBlank()) return
        injected += Said(text.trim(), spoken)
        if (interrupt) {
            urgent = true
            arrivals.update { it + 1 }
        }
    }

    fun pause() = setPaused(true)

    fun resume() = setPaused(false)

    val isPaused: Boolean get() = paused.value

    /** True from the moment the recognizer hears speech until the final transcript is in. */
    fun userSpeaking(active: Boolean) {
        speaking.value = active
    }

    /**
     * A finished utterance heard during a task. Stop, wait and go on act here and never reach the
     * model; everything else is delivered to it, and what it means is the model's call.
     */
    fun heard(utterance: String): Heard = try {
        when (SpokenCommand.of(utterance)) {
            SpokenCommand.STOP -> {
                runJob?.cancel()
                Heard.STOPPED
            }
            SpokenCommand.PAUSE -> {
                setPaused(true)
                Heard.PAUSED
            }
            SpokenCommand.RESUME -> if (paused.value) {
                setPaused(false)
                Heard.RESUMED
            } else {
                inject(utterance, spoken = true)
                Heard.DELIVERED
            }
            null -> {
                inject(utterance, spoken = true)
                Heard.DELIVERED
            }
        }
    } finally {
        // Last, because releasing the hold can run the loop on the spot, and it must find the utterance waiting.
        speaking.value = false
    }

    private fun setPaused(value: Boolean) {
        if (paused.value == value) return
        paused.value = value
        onEvent(AgentEvent.Paused(value))
    }

    suspend fun run(request: String): AgentOutcome {
        check(running.tryLock()) { "a task is already running" }
        try {
            injected.clear()
            speaking.value = false
            paused.value = false
            runJob = currentCoroutineContext()[Job]
            return loop(UserTurn(owed.map(::withoutImages), listOf(Part.Text(request)) + observe()))
        } finally {
            runJob = null
            paused.value = false
            running.unlock()
        }
    }

    /** Waits out a pause, and gives a user who has started talking a moment to finish the sentence. */
    private suspend fun hold() {
        while (true) {
            paused.first { !it }
            if (!speaking.value || config.speechHoldMs <= 0) return
            onEvent(AgentEvent.HeldForSpeech)
            if (withTimeoutOrNull(config.speechHoldMs) { speaking.first { !it } } == null) speaking.value = false
            if (!paused.value) return
        }
    }

    /** Null when the user finished saying something while the reply was on its way. */
    private suspend fun sendUnlessInterrupted(turn: UserTurn): ModelTurn? = coroutineScope {
        val before = arrivals.value
        val request = async { session.send(turn) { onEvent(AgentEvent.AssistantText(it)) } }
        val watcher = launch {
            arrivals.first { it != before }
            request.cancel()
        }
        try {
            request.await()
        } catch (e: CancellationException) {
            ensureActive()
            null
        } finally {
            watcher.cancel()
        }
    }

    private suspend fun loop(first: UserTurn): AgentOutcome {
        var turn = first
        var steps = 0
        var round = 0
        while (true) {
            owed = turn.toolResults
            hold()
            turn = turn.copy(parts = turn.parts + drainInjected())
            onEvent(AgentEvent.Thinking(steps + 1))
            val reply = try {
                sendUnlessInterrupted(turn)
            } catch (e: ModelException) {
                return AgentOutcome.Failed(e.userMessage)
            }
            if (reply == null) {
                onEvent(AgentEvent.ReplyDiscarded)
                continue
            }
            if (!reply.usage.isEmpty) onEvent(AgentEvent.Used(reply.usage))
            round++
            val fed = observeMs
            observeMs = 0
            fun timed(actMs: Long, settleMs: Long) = onEvent(
                AgentEvent.StepTimed(
                    StepTiming(round, fed, reply.timing.firstByteMs, reply.timing.totalMs, actMs, settleMs, reply.toolCalls.map { it.name }, reply.usage)
                )
            )
            when (reply.stop) {
                StopKind.REFUSAL -> return AgentOutcome.Refused(
                    "Claude declined this request" + (reply.stopDetail?.let { " ($it)." } ?: ".")
                )
                StopKind.MAX_TOKENS -> return AgentOutcome.Failed("The reply was cut off before it finished. Try again.")
                else -> owed = emptyList()
            }

            if (reply.toolCalls.isEmpty()) {
                timed(0, 0)
                val redirect = drainInjected()
                if (redirect.isEmpty()) return AgentOutcome.Completed(reply.text)
                turn = UserTurn(parts = redirect + observe())
                continue
            }

            steps++
            val actStart = clock()
            val results = executeAll(reply.toolCalls)
            val actMs = clock() - actStart
            if (steps >= config.stepCap) {
                owed = results
                timed(actMs, 0)
                return AgentOutcome.StepLimit(steps)
            }
            // Something said meanwhile is still waiting to be dealt with, so this is not the end.
            if (injected.isEmpty()) finished(reply.toolCalls, results)?.let {
                owed = results
                timed(actMs, 0)
                return AgentOutcome.Completed(it)
            }
            device.awaitIdle(config.quietMs, config.settleMs)
            timed(actMs, clock() - actStart - actMs)
            val observation = try {
                observe()
            } catch (e: CancellationException) {
                owed = results
                throw e
            }
            val last = results.last()
            turn = UserTurn(
                toolResults = results.dropLast(1) + last.copy(parts = last.parts + observation),
                parts = drainInjected(),
            )
        }
    }

    /** The closing message when a turn ended with finish and everything before it confirmed its own success. */
    private fun finished(calls: List<ToolCall>, results: List<ToolResult>): String? {
        if (calls.lastOrNull()?.name != ToolCatalog.FINISH || results.size != calls.size || injected.isNotEmpty()) return null
        if (results.any { it.isError } || !confirmsItself(calls.dropLast(1))) return null
        return (calls.last().input["message"] as? String)?.takeIf { it.isNotBlank() }
    }

    private suspend fun executeAll(calls: List<ToolCall>): List<ToolResult> {
        val results = ArrayList<ToolResult>(calls.size)
        try {
            for ((index, call) in calls.withIndex()) {
                if (index > 0) device.awaitIdle(BETWEEN_TOOLS_QUIET_MS, BETWEEN_TOOLS_MAX_MS)
                hold()
                val skip = when {
                    urgent -> SKIPPED_FOR_SPEECH
                    // The later actions were chosen for a screen the failed one never produced.
                    results.any { it.isError } && call.name !in RUN_AFTER_FAILURE -> SKIPPED_AFTER_FAILURE
                    else -> null
                }
                if (skip != null) {
                    results += calls.drop(index).map {
                        onEvent(AgentEvent.ToolSkipped(it))
                        ToolResult(it.id, listOf(Part.Text(skip)), isError = true)
                    }
                    break
                }
                onEvent(AgentEvent.ToolStarted(call))
                val outcome = if (call.name == ToolCatalog.FINISH && !mayFinish(calls, results)) NOT_FINISHED else executeOne(call)
                onEvent(AgentEvent.ToolFinished(call, outcome))
                results += ToolResult(call.id, listOf(Part.Text(outcome.message)), outcome.isError)
            }
        } catch (e: CancellationException) {
            owed = results + calls.drop(results.size).map {
                ToolResult(it.id, listOf(Part.Text("Stopped by the user before this finished.")), isError = true)
            }
            throw e
        }
        return results
    }

    private fun mayFinish(calls: List<ToolCall>, soFar: List<ToolResult>): Boolean =
        calls.last().name == ToolCatalog.FINISH && soFar.size == calls.size - 1 && soFar.none { it.isError } &&
            confirmsItself(calls.dropLast(1))

    /** A turn that did nothing but tick its own checklist has confirmed nothing. */
    private fun confirmsItself(calls: List<ToolCall>): Boolean =
        calls.all { it.name in SELF_CONFIRMING } && calls.any { it.name != ToolCatalog.UPDATE_PLAN }

    private suspend fun executeOne(call: ToolCall): ToolOutcome {
        val size = mapper?.image ?: ScreenshotSizer.targetSize(device.displaySize(), config.screenshotLongEdge)
        return when (val parsed = ToolInputParser(size).parse(call)) {
            is ParseResult.Invalid -> ToolOutcome("Invalid input: ${parsed.reason}", isError = true)
            is ParseResult.Ok -> try {
                executor.execute(parsed.action, mapper).also {
                    if (parsed.action is AgentAction.UpdatePlan) onEvent(AgentEvent.PlanUpdated(parsed.action.items))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ToolOutcome("The action failed: ${e.message ?: e.javaClass.simpleName}", isError = true)
            }
        }
    }

    /** One screenshot plus the element list, or a notice when a protected app is in front. */
    private suspend fun observe(): List<Part> {
        val start = clock()
        return look().also { observeMs += clock() - start }
    }

    private suspend fun look(): List<Part> {
        val pkg = device.currentPackage()
        if (policy.isBlocked(pkg)) {
            mapper = null
            return listOf(
                Part.Text(
                    "Screen not captured: the protected app $pkg is in the foreground. JetStream does not " +
                        "look at or act inside it. Press home to leave, or tell the user this part is theirs."
                )
            )
        }
        val display = device.displaySize()
        val shot = try {
            device.screenshot(ScreenshotSizer.targetSize(display, config.screenshotLongEdge), config.jpegQuality)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return listOf(Part.Text("The screenshot failed (${e.message ?: e.javaClass.simpleName}). Call screenshot to try again."))
        }
        val current = CoordinateMapper(shot.imageSize, shot.displaySize)
        mapper = current
        val header = "Screenshot ${shot.imageSize.width}x${shot.imageSize.height} px" +
            (pkg?.let { ", foreground app $it" } ?: "") + ". Element centres are in screenshot pixels."
        val elements = device.uiTree()
        onEvent(AgentEvent.Observed(shot.imageSize, shot.displaySize, elements.size, pkg))
        return listOf(
            Part.Image(shot.jpeg),
            Part.Text(header + "\n" + ElementFormatter.format(elements, current, config.maxElements)),
        )
    }

    private fun drainInjected(): List<Part> = buildList {
        urgent = false
        while (true) {
            val said = injected.poll() ?: break
            add(Part.Text((if (said.spoken) SPOKEN_PREFIX else TYPED_PREFIX) + said.text))
        }
    }

    private fun withoutImages(result: ToolResult) = result.copy(parts = result.parts.filterIsInstance<Part.Text>())

    companion object {
        private const val BETWEEN_TOOLS_QUIET_MS = 120L
        private const val BETWEEN_TOOLS_MAX_MS = 400L
        private val SELF_CONFIRMING = setOf(
            ToolCatalog.OPEN_APP, ToolCatalog.OPEN_SETTINGS, ToolCatalog.SET_TOGGLE, ToolCatalog.SET_TIMER,
            ToolCatalog.SET_ALARM, ToolCatalog.PRESS_KEY, ToolCatalog.SET_SYSTEM, ToolCatalog.MEDIA_KEY, ToolCatalog.SET_CLIPBOARD,
            ToolCatalog.WAIT, ToolCatalog.UPDATE_PLAN,
        )
        private val RUN_AFTER_FAILURE = setOf(ToolCatalog.UPDATE_PLAN, ToolCatalog.FINISH)
        const val SKIPPED_AFTER_FAILURE =
            "Not run: an earlier action in this turn failed, so the screen is not the one this was chosen for. Look, then decide again."
        private val NOT_FINISHED = ToolOutcome(
            "Not finished. finish only ends a turn whose other actions all succeeded and confirm their own result. " +
                "Look at the screen: if the request is fully done, say so in a sentence without calling a tool; if not, carry on."
        )
        private const val TYPED_PREFIX = "The user says: "
        const val SPOKEN_PREFIX = "The user said aloud while you were working: "
        const val SKIPPED_FOR_SPEECH =
            "Not run: the user spoke before this action started. Read what they said, look at the screen, then decide again."
    }
}
