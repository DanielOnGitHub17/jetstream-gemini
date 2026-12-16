package dev.jetstream.app.agent

import android.os.SystemClock
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import dev.jetstream.app.service.JetStreamAccessibilityService
import dev.jetstream.app.settings.AppSettings
import dev.jetstream.app.settings.Engine
import dev.jetstream.app.settings.SettingsStore
import dev.jetstream.app.settings.VoiceEngine
import dev.jetstream.app.voice.LiveVoice
import dev.jetstream.app.voice.VoiceInput
import dev.jetstream.app.voice.VoiceOutput
import dev.jetstream.core.agent.AgentEvent
import dev.jetstream.core.agent.AgentLoop
import dev.jetstream.core.agent.AgentOutcome
import dev.jetstream.core.agent.Heard
import dev.jetstream.core.agent.PlanItem
import dev.jetstream.core.agent.PlanStatus
import dev.jetstream.core.agent.ModelSession
import dev.jetstream.core.agent.Pricing
import dev.jetstream.core.agent.LocalCommands
import dev.jetstream.core.agent.Shortcuts
import dev.jetstream.core.agent.SpokenCommand
import dev.jetstream.core.agent.StepTiming
import dev.jetstream.core.agent.Usage
import dev.jetstream.core.agent.ModelSessions
import dev.jetstream.core.agent.Provider
import dev.jetstream.core.openai.OpenAiModelSession
import dev.jetstream.core.agent.SpeechKind
import dev.jetstream.core.agent.TaskState
import dev.jetstream.core.agent.Triage
import dev.jetstream.core.triage.JudgeChoice
import dev.jetstream.core.triage.Judges
import dev.jetstream.app.settings.SpeechSorting
import dev.jetstream.core.claude.ClaudeModelSession
import dev.jetstream.core.demo.DemoModelSession
import dev.jetstream.core.demo.PlanDemoSession
import dev.jetstream.core.device.DeviceController
import dev.jetstream.core.safety.RiskyTarget
import dev.jetstream.core.tools.ToolCall
import dev.jetstream.core.tools.ToolCatalog
import dev.jetstream.core.voice.ListeningWatch
import dev.jetstream.app.bridge.BridgeServer
import dev.jetstream.core.bridge.PcBridge
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale

/** [PLAN] is three settings with a spoken correction midway; [SEARCH] is the shorter tour of Settings search. */
enum class DemoScenario { PLAN, SEARCH }

enum class Phase { IDLE, LISTENING, THINKING, ACTING, ASKING }

enum class Speaker { USER, ASSISTANT, SYSTEM }

/** [essential] lines are shown even when text is hidden: questions, confirmations and errors. */
data class Line(val speaker: Speaker, val text: String, val essential: Boolean = false)

data class RuntimeState(
    val phase: Phase = Phase.IDLE,
    val status: String = "",
    val transcript: List<Line> = emptyList(),
    /** Set while a risky action is waiting for Allow or Deny. */
    val confirming: String? = null,
    /** The checklist the model is keeping for the task in hand. */
    val plan: List<PlanItem> = emptyList(),
    /** True while the microphone is open during a task. */
    val hearing: Boolean = false,
    val paused: Boolean = false,
    /** False hides what was heard, the replies and the checklist; questions, confirmations and errors still show. */
    val showText: Boolean = false,
    /** The last error, kept on the pill until the next task starts. */
    val alert: String? = null,
    /** A reply to a request that needed no action. With speech off the pill is the only place it can go. */
    val answer: String? = null,
    /** True from the moment the recognizer hears a voice until the sentence is taken. */
    val voiced: Boolean = false,
    /** True while an agent on a PC is acting through the bridge. */
    val remote: Boolean = false,
    /** True once the recognizer has said the microphone is open, so "Listening" is never shown on its word alone. */
    val micLive: Boolean = false,
) {
    val busy: Boolean get() = phase == Phase.THINKING || phase == Phase.ACTING || phase == Phase.ASKING

    /** What the pill says. With text hidden it names the state and nothing that was said. */
    val pillText: String
        get() = when {
            showText || phase == Phase.ASKING -> status
            alert != null -> alert
            paused -> "Paused"
            remote -> "PC in control"
            busy -> "Working"
            voiced -> "Hearing you"
            answer != null -> answer
            phase == Phase.LISTENING && !micLive -> "Starting mic"
            phase == Phase.LISTENING || hearing -> "Listening"
            else -> ""
        }

}

/**
 * Glue between the UI, voice, the accessibility service and the core agent loop. Everything here
 * runs on the main thread; the core does its own dispatching for network and device work.
 */
class AgentRuntime(private val context: Context, private val settings: SettingsStore, private val shortcuts: Shortcuts) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val voiceIn = VoiceInput(context, { settings.settings.value.onDeviceSpeech }) { settings.settings.value.speechSettleMs.toLong() }
    private val speaker = lazy { VoiceOutput(context) }
    private val voiceOut by speaker

    private val mutableState = MutableStateFlow(RuntimeState())
    val state: StateFlow<RuntimeState> get() = mutableState

    private var loop: AgentLoop? = null
    private var loopSettings: AppSettings? = null
    private var task: Job? = null
    private var listening: Job? = null
    private var question: CompletableDeferred<String?>? = null
    private var confirmation: CompletableDeferred<Boolean>? = null
    private var taskUsage = Usage()
    private val taskSteps = ArrayList<StepTiming>()

    /** Listening sessions in a row that were refused or hung. */
    private var troubles = 0
    private var taskRepeated: AgentEvent.Repeated? = null
    private var taskStartedAt = 0L
    private var toolStartedAt = 0L
    private var heardAt = 0L
    private var voiceArmed = false
    @Volatile
    private var streamingLine = false
    private var loopDevice: DeviceController? = null
    private var running: AgentLoop? = null
    private var duplex: Job? = null
    private val speakingAloud = MutableStateFlow(false)
    private var demoVoicePending = false
    private var triage: Triage? = null
    private var request = ""
    private var live: LiveVoice? = null

    init {
        scope.launch {
            state.collect { s ->
                JetStreamAccessibilityService.connected.value?.overlay
                    ?.render(s.pillText, s.busy, s.phase == Phase.LISTENING || s.hearing, s.confirming != null, if (s.showText) s.plan else emptyList())
            }
        }
        scope.launch { settings.settings.collect { current -> mutableState.update { it.copy(showText = current.showText) } } }
    }

    /** A typed or spoken message: an answer to a pending question, a redirect, or a new task. */
    fun submit(text: String, spoken: Boolean = false) {
        val message = text.trim()
        if (message.isEmpty()) return
        append(Speaker.USER, message)
        confirmation?.let {
            it.complete(message.lowercase().trim(' ', '.', '!') in YES_WORDS)
            return
        }
        question?.let {
            it.complete(message)
            return
        }
        if (task?.isActive == true) {
            running?.inject(message)
            setStatus("Got it")
            return
        }
        val device = JetStreamAccessibilityService.connected.value
        if (device == null) {
            fail("Turn on the JetStream accessibility service first.")
            return
        }
        val current = settings.settings.value
        if (current.engine == Engine.DEMO) {
            demoVoicePending = true
            start(demoLoop(device, current, PlanDemoSession()), message)
            return
        }
        if (current.instantCommands && LocalCommands.parse(message) != null) startLocal(device, current, message)
        else {
            // GPT-Live says its own "on it" as it hands the request over.
            if (spoken && current.acknowledge && live == null) scope.launch { say(ACKNOWLEDGEMENT) }
            startModel(device, current, message)
        }
    }

    /** The judge for speech heard mid-task, from the keys that are saved; null when sorting is off or no key fits. */
    private fun sorter(current: AppSettings): Triage? {
        if (current.speechSorting == SpeechSorting.OFF) return null
        val choices = listOfNotNull(
            JudgeChoice.JEV.takeIf { current.speechSorting == SpeechSorting.JEV },
            JudgeChoice.LUNA.takeIf { current.provider == Provider.OPENAI },
            JudgeChoice.HAIKU,
            JudgeChoice.LUNA,
        )
        val judge = choices.firstNotNullOfOrNull { choice -> settings.apiKey(choice.provider)?.let { Judges.create(choice, it) } }
        return Triage(judge)
    }

    private fun startModel(device: DeviceController, current: AppSettings, message: String) {
        val key = settings.apiKey()
        if (key == null) {
            fail("Add your ${current.provider.label} API key in JetStream first.")
            return
        }
        val agent = loop?.takeIf { loopSettings == current && loopDevice === device }
            ?: newLoop(device, ModelSessions.create(key, current.agentConfig()), current)
        triage = sorter(current)
        request = message
        start(agent, message)
    }

    /** Tries the request on the device alone, and hands it to the model if that does not work out. */
    private fun startLocal(device: DeviceController, current: AppSettings, message: String) {
        task = scope.launch {
            val started = SystemClock.elapsedRealtime()
            mutableState.update { it.copy(phase = Phase.ACTING, status = "On it", plan = emptyList(), paused = false) }
            val done = try {
                LocalCommands(device, current.safetyPolicy(), current.riskGate(), ::confirm).run(message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "local command failed", e)
                null
            }
            if (done == null) {
                Log.i(TAG, "local command did not apply; asking the model")
                startModel(device, current, message)
                return@launch
            }
            val took = SystemClock.elapsedRealtime() - started
            Log.i(TAG, "task ended: Completed")
            Log.i(TAG, "timing: task total=$took requests=0 actions=1 model=0 screen=0 act=$took settle=0 other=0")
            append(Speaker.ASSISTANT, done)
            append(Speaker.SYSTEM, String.format(Locale.US, "Took %.1f s on the device, with no model request.", took / 1000.0))
            mutableState.update { it.copy(phase = Phase.IDLE, status = done) }
            scope.launch { say(done) }
        }.also { it.invokeOnCompletion { resumeListening() } }
    }

    /**
     * Runs a scripted demo whatever engine is selected. Returns false when it could not start.
     * With [simulateVoice] the plan demo interrupts itself once through the speech path, since a
     * demo cannot count on someone talking at the right moment.
     */
    fun runDemo(scenario: DemoScenario = DemoScenario.PLAN, simulateVoice: Boolean = true): Boolean {
        val device = JetStreamAccessibilityService.connected.value
        if (device == null) {
            fail("Turn on the JetStream accessibility service first.")
            return false
        }
        if (task?.isActive == true) return false
        val (session, request) = when (scenario) {
            DemoScenario.PLAN -> PlanDemoSession() to PlanDemoSession.REQUEST
            DemoScenario.SEARCH -> DemoModelSession() to DemoModelSession.REQUEST
        }
        demoVoicePending = scenario == DemoScenario.PLAN && simulateVoice
        append(Speaker.USER, request)
        start(demoLoop(device, settings.settings.value, session), request)
        return true
    }

    private fun demoLoop(device: DeviceController, current: AppSettings, session: ModelSession) =
        AgentLoop(device, session, current.agentConfig(), current.safetyPolicy(), ::askUser, current.riskGate(), ::confirm, onEvent = ::handle)

    /** Runs fixed model turns through the real loop and device. Used by the debug self-test. */
    fun runScripted(session: ModelSession, request: String, onEvent: (AgentEvent) -> Unit, onDone: (AgentOutcome?) -> Unit) {
        val device = JetStreamAccessibilityService.connected.value
        if (device == null || task?.isActive == true) {
            onDone(null)
            return
        }
        val current = settings.settings.value
        val agent = AgentLoop(device, session, current.agentConfig(), current.safetyPolicy(), ::askUser, current.riskGate(), ::confirm) {
            onEvent(it)
            handle(it)
        }
        append(Speaker.USER, request)
        start(agent, request, onDone)
    }

    /** The recognizer heard the start of speech. Real recognition and the debug hook both come through here. */
    fun speechBegan() {
        if (task?.isActive != true) return
        running?.userSpeaking(true)
        setStatus("Listening…")
    }

    fun speechPartial(text: String) {
        if (task?.isActive != true) return
        running?.userSpeaking(true)
        if (text.isNotBlank()) setStatus(text)
    }

    /** A finished utterance, or null when the recognizer gave up without one. */
    fun speechFinal(text: String?) {
        val agent = running
        val said = text?.trim().orEmpty()
        if (said.isEmpty()) {
            agent?.userSpeaking(false)
            return
        }
        val answering = question != null || confirmation != null
        if (agent == null || task?.isActive != true || answering) {
            // With nothing running, stop, wait and go on are not requests to start something.
            when {
                answering || SpokenCommand.of(said) == null -> submit(said, spoken = true)
                SpokenCommand.of(said) == SpokenCommand.STOP -> stop(endVoice = false)
            }
            agent?.userSpeaking(false)
            return
        }
        val sorter = triage
        if (sorter == null) {
            append(Speaker.USER, said)
            val result = agent.heard(said)
            Log.i(TAG, "heard mid-task: \"$said\" -> ${result.name.lowercase()}")
            when (result) {
                Heard.STOPPED -> stop(endVoice = false)
                Heard.PAUSED -> Unit
                Heard.RESUMED -> setStatus("Going on")
                Heard.DELIVERED -> setStatus("Heard: \"$said\"")
            }
            return
        }
        agent.userSpeaking(false)
        val state = TaskState(request, mutableState.value.plan, mutableState.value.status)
        scope.launch {
            val verdict = sorter.classify(said, state)
            Log.i(TAG, "triage: ${verdict.kind.name.lowercase()} in ${verdict.ms} ms (${verdict.source}) for \"$said\"")
            if (running !== agent || task?.isActive != true) {
                // The task ended while this was being sorted; an instruction becomes a request of its own.
                if (verdict.kind in setOf(SpeechKind.NEW_GOAL, SpeechKind.CORRECTION, SpeechKind.UNSURE)) submit(said, spoken = true)
                return@launch
            }
            if (verdict.kind != SpeechKind.IGNORE) append(Speaker.USER, said)
            when (verdict.kind) {
                SpeechKind.IGNORE -> Unit
                SpeechKind.STOP -> stop(endVoice = false)
                SpeechKind.PAUSE -> agent.pause()
                SpeechKind.RESUME -> if (agent.isPaused) agent.resume()
                SpeechKind.QUESTION -> verdict.answer?.let {
                    append(Speaker.ASSISTANT, it)
                    say(it)
                }
                SpeechKind.CORRECTION -> {
                    agent.inject(said, spoken = true, interrupt = true)
                    setStatus("Heard: \"$said\"")
                }
                SpeechKind.NEW_GOAL, SpeechKind.UNSURE -> agent.inject(said, spoken = true, interrupt = false)
            }
        }
    }

    /** Plays an utterance through the same path as the recognizer: speech starts, a partial, then the final text. */
    fun simulateSpeech(text: String, speakingMs: Long = 600) {
        scope.launch {
            Log.i(TAG, "simulated speech: \"$text\" over $speakingMs ms")
            speechBegan()
            delay(speakingMs / 2)
            speechPartial(text.substringBeforeLast(' '))
            delay(speakingMs / 2)
            speechFinal(text)
        }
    }

    fun stop(endVoice: Boolean = true) {
        if (endVoice) live?.stop()
        // Saying "stop" ends the task, not the listening: only the mic button and STOP do that.
        if (endVoice) voiceArmed = false
        duplex?.cancel()
        listening?.cancel()
        question?.complete(null)
        confirmation?.complete(false)
        quiet()
        if (task?.isActive == true) {
            task?.cancel()
            append(Speaker.SYSTEM, "Stopped.")
        }
        mutableState.update { it.copy(phase = Phase.IDLE, status = "Stopped", confirming = null, hearing = false, paused = false) }
    }

    /** Allow or Deny from the pill or the app, for the risky action that is waiting. */
    fun answerConfirmation(allow: Boolean) {
        confirmation?.complete(allow)
    }

    /** Gets the connection and the prompt cache ready while the user is still talking. */
    fun warmUp() {
        val current = settings.settings.value
        if (current.engine != Engine.CLAUDE) return
        val key = settings.apiKey() ?: return
        scope.launch {
            if (current.provider == Provider.OPENAI) OpenAiModelSession.warm(key, current.agentConfig())
            else ClaudeModelSession.warm(key, current.agentConfig())
        }
    }

    fun newConversation() {
        stop()
        loop = null
        mutableState.value = RuntimeState()
    }

    fun micPressed() {
        if (live != null) {
            live?.stop()
            return
        }
        if (settings.settings.value.voiceEngine == VoiceEngine.GPT_LIVE) {
            startLive()
            return
        }
        if (duplex?.isActive == true) {
            voiceArmed = false
            duplex?.cancel()
            return
        }
        if (listening?.isActive == true) {
            voiceArmed = false
            listening?.cancel()
            mutableState.update { it.copy(phase = if (it.phase == Phase.LISTENING) Phase.IDLE else it.phase, status = "") }
            return
        }
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            fail("Allow the microphone in the JetStream app to talk to it.")
            return
        }
        if (!voiceIn.available) {
            fail("No speech recognizer is installed on this device.")
            return
        }
        voiceArmed = true
        quiet()
        warmUp()
        if (task?.isActive == true && settings.settings.value.keepListening) keepListening() else listen()
    }

    /**
     * Keeps the microphone open for the length of the task. Recognition is shut while JetStream
     * itself is talking, so it never hears its own voice as the user.
     */
    private fun keepListening() {
        if (duplex?.isActive == true || !voiceIn.available) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        listening?.cancel()
        duplex = scope.launch {
            mutableState.update { it.copy(hearing = true) }
            try {
                while (task?.isActive == true) {
                    speakingAloud.first { !it }
                    coroutineScope {
                        val session = launch { voiceIn.listenContinuously(::speechBegan, ::speechPartial, ::speechFinal) }
                        val guard = launch {
                            speakingAloud.first { it }
                            session.cancel()
                        }
                        session.join()
                        guard.cancel()
                    }
                    running?.userSpeaking(false)
                    if (voiceIn.languageUnavailable) break
                    delay(RELISTEN_DELAY_MS)
                }
            } finally {
                running?.userSpeaking(false)
                mutableState.update { it.copy(hearing = false) }
            }
        }
    }

    /** Opens a GPT-Live session, which then listens until the mic is pressed again or STOP is. */
    fun startLive(): LiveVoice? {
        live?.let { return it }
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            fail("Allow the microphone in the JetStream app to talk to it.")
            return null
        }
        val key = settings.apiKey(Provider.OPENAI)
        if (key == null) {
            fail("GPT-Live needs an OpenAI key. Add one in Settings, or switch the voice engine back to Android's own.")
            return null
        }
        quiet()
        warmUp()
        val session = LiveVoice(
            key,
            onRequest = { said ->
                scope.launch {
                    heardAt = SystemClock.elapsedRealtime()
                    speechFinal(said)
                }
            },
            onError = { message -> scope.launch { fail(message) } },
            onClosed = {
                scope.launch {
                    live = null
                    mutableState.update { it.copy(hearing = false, status = if (it.busy) it.status else "") }
                }
            },
        )
        live = session
        mutableState.update { it.copy(hearing = true, status = if (it.busy) it.status else "Listening…") }
        session.start()
        return session
    }

    private val timings = File(context.filesDir, "timings.log")

    /**
     * Timing lines go to a small file as well as the log, because a device's log keeps only the
     * last minute or so. They hold numbers and tool names, never what was said or seen.
     */
    private fun journal(line: String) {
        Log.i(TAG, line)
        runCatching {
            if (timings.length() > JOURNAL_BYTES) timings.writeText(timings.readLines().takeLast(JOURNAL_LINES).joinToString("\n", postfix = "\n"))
            timings.appendText("${java.time.Instant.now()} ${settings.settings.value.provider.name.lowercase()} $line\n")
        }
    }

    private var bridge: PcBridge? = null
    private var bridgeFor: Pair<DeviceController, AppSettings>? = null
    private var bridgeHeldUntil = 0L

    fun bridgeTools() = PcBridge.TOOLS

    /**
     * Runs one request from the PC as the task in hand, so that STOP ends it like any other. After
     * a stop the PC is turned away for a while, with words that tell its agent to ask the user.
     */
    suspend fun bridged(what: String, block: suspend (PcBridge) -> JSONObject): JSONObject {
        val device = JetStreamAccessibilityService.connected.value ?: return BridgeServer.error("JetStream's accessibility service is off on the device.")
        if (SystemClock.elapsedRealtime() < bridgeHeldUntil) return BridgeServer.error(STOPPED_ON_DEVICE)
        if (task?.isActive == true) return BridgeServer.error("JetStream is busy with a task started on the device. Wait for it to end.")
        val current = settings.settings.value
        val active = bridge?.takeIf { bridgeFor == device to current }
            ?: PcBridge(device, current.safetyPolicy(), current.riskGate(), ::confirm, current.agentConfig()).also {
                bridge = it
                bridgeFor = device to current
            }
        val job = scope.async {
            mutableState.update { it.copy(phase = Phase.ACTING, status = "PC: $what", remote = true, alert = null) }
            try {
                block(active)
            } finally {
                mutableState.update { it.copy(phase = Phase.IDLE, status = "", remote = false) }
            }
        }
        task = job
        return try {
            job.await()
        } catch (e: CancellationException) {
            bridgeHeldUntil = SystemClock.elapsedRealtime() + BRIDGE_HOLD_MS
            BridgeServer.error(STOPPED_ON_DEVICE)
        }
    }

    /** Cuts speech short, without starting the speech engine just to tell it to be quiet. */
    private fun quiet() {
        if (speaker.isInitialized()) voiceOut.stop()
    }

    private suspend fun say(text: String) {
        live?.let {
            it.say(text)
            return
        }
        if (!settings.settings.value.speakReplies) return
        speakingAloud.value = true
        try {
            voiceOut.speak(text)
        } finally {
            speakingAloud.value = false
        }
    }

    private fun newLoop(device: DeviceController, session: ModelSession, current: AppSettings): AgentLoop =
        AgentLoop(
            device, session, current.agentConfig(), current.safetyPolicy(), ::askUser, current.riskGate(), ::confirm,
            shortcuts.takeIf { current.learnedShortcuts }, ::handle,
        ).also {
            loop = it
            loopSettings = current
            loopDevice = device
        }

    private fun start(agent: AgentLoop, request: String, onDone: (AgentOutcome?) -> Unit = {}) {
        task = scope.launch {
            var outcome: AgentOutcome? = null
            taskUsage = Usage()
            taskSteps.clear()
            taskRepeated = null
            taskStartedAt = SystemClock.elapsedRealtime()
            running = agent
            mutableState.update { it.copy(plan = emptyList(), paused = false, alert = null, answer = null, voiced = false) }
            try {
                outcome = agent.run(request)
                running = null
                duplex?.cancel()
                Log.i(TAG, "task ended: " + describe(outcome))
                // A conversation the provider has rejected would fail the same way on every later request.
                if (outcome is AgentOutcome.Failed && loop === agent) loop = null
                val spoken = report(outcome)
                val acted = taskSteps.any { it.tools.isNotEmpty() } || taskRepeated != null
                reportTiming()
                reportUsage()
                val problem = spoken.take(120).takeIf { outcome !is AgentOutcome.Completed }
                val answer = spoken.take(ANSWER_CHARS).takeIf { outcome is AgentOutcome.Completed && !acted }
                mutableState.update { it.copy(phase = Phase.IDLE, status = spoken.take(120), alert = problem, answer = answer) }
                if (answer != null) {
                    scope.launch {
                        delay(ANSWER_SHOWN_MS)
                        mutableState.update { if (it.answer == answer) it.copy(answer = null) else it }
                    }
                }
                // Outside the task, so that the task is over, and the next request is a new one, before the sentence is.
                scope.launch { say(spoken) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "task failed", e)
                fail("Something went wrong: ${e.message ?: e.javaClass.simpleName}")
            } finally {
                if (running === agent) running = null
                duplex?.cancel()
                onDone(outcome)
            }
        }.also { it.invokeOnCompletion { resumeListening() } }
        if (voiceArmed && settings.settings.value.keepListening) keepListening()
    }

    /** Spelled out because class names do not survive minification. */
    private fun describe(outcome: AgentOutcome): String = when (outcome) {
        is AgentOutcome.Completed -> "Completed"
        is AgentOutcome.StepLimit -> "StepLimit after ${outcome.steps} steps"
        is AgentOutcome.Refused -> "Refused"
        is AgentOutcome.Failed -> "Failed, ${outcome.message}"
    }

    private fun report(outcome: AgentOutcome): String = when (outcome) {
        is AgentOutcome.Completed -> outcome.text.ifBlank { "Done." }.also { if (outcome.text.isBlank()) append(Speaker.ASSISTANT, it) }
        is AgentOutcome.StepLimit ->
            "I stopped after ${outcome.steps} steps. Say continue if you want me to keep going.".also { append(Speaker.SYSTEM, it) }
        is AgentOutcome.Refused -> outcome.message.also { append(Speaker.SYSTEM, it, essential = true) }
        is AgentOutcome.Failed -> outcome.message.also { append(Speaker.SYSTEM, it, essential = true) }
    }

    private fun handle(event: AgentEvent) {
        when (event) {
            is AgentEvent.Thinking -> {
                streamingLine = false
                mutableState.update { it.copy(phase = Phase.THINKING, status = "Thinking…") }
            }
            is AgentEvent.AssistantText -> appendStreaming(event.text)
            is AgentEvent.ToolStarted -> {
                toolStartedAt = SystemClock.elapsedRealtime()
                heardAt.takeIf { it != 0L }?.let { Log.i(TAG, "voice: final transcript to first action ${toolStartedAt - it} ms") }
                heardAt = 0
                mutableState.update { it.copy(phase = Phase.ACTING, status = describe(event.call)) }
            }
            is AgentEvent.ToolFinished -> Log.i(
                TAG,
                "${event.call.name} (${SystemClock.elapsedRealtime() - toolStartedAt} ms) -> " +
                    "${if (event.outcome.isError) "error: " else ""}${event.outcome.message}",
            )
            is AgentEvent.ToolSkipped -> Log.i(TAG, "${event.call.name} -> not run")
            is AgentEvent.Used -> taskUsage += event.usage
            is AgentEvent.PlanUpdated -> showPlan(event.items)
            AgentEvent.ReplyDiscarded -> {
                Log.i(TAG, "the user spoke while the reply was on its way: reply discarded, turn sent again with what they said")
                dropStreamingLine()
            }
            AgentEvent.HeldForSpeech -> Log.i(TAG, "holding the next step while the user is speaking")
            is AgentEvent.Paused -> {
                mutableState.update {
                    it.copy(paused = event.paused, status = if (event.paused) "Paused. Say go on to continue." else "Going on")
                }
                Log.i(TAG, if (event.paused) "paused by voice" else "resumed by voice")
            }
            is AgentEvent.Repeated -> {
                taskRepeated = event
                Log.i(
                    TAG,
                    "shortcut: repeated ${event.actions} actions in ${event.tookMs} ms, " +
                        (event.stopped?.let { "then stopped: $it; asking the model" } ?: "finished"),
                )
            }
            is AgentEvent.ShortcutNote -> Log.i(TAG, "shortcut: ${event.text}")
            is AgentEvent.Observed -> Unit
            is AgentEvent.StepTimed -> {
                val t = event.timing
                taskSteps += t
                journal(
                    "timing: step ${t.step} observe=${t.observeMs} first_byte=${t.firstByteMs} reply=${t.replyMs} act=${t.actMs} " +
                        "settle=${t.settleMs} in=${t.usage.totalInputTokens} cached=${t.usage.cacheReadTokens} " +
                        "out=${t.usage.outputTokens} tools=${t.tools.joinToString("+").ifEmpty { "none" }}",
                )
            }
        }
    }

    /** Updates the checklist, and notes in the transcript each item that has just been settled. */
    private fun showPlan(items: List<PlanItem>) {
        val before = state.value.plan.associate { it.title to it.status }
        mutableState.update { it.copy(plan = items) }
        Log.i(TAG, "plan: " + items.joinToString(" | "))
        if (demoVoicePending && items.getOrNull(1)?.status == PlanStatus.IN_PROGRESS) {
            demoVoicePending = false
            scope.launch {
                delay(DEMO_VOICE_DELAY_MS)
                append(Speaker.SYSTEM, "Simulated voice, part of the demo:")
                simulateSpeech(PlanDemoSession.INTERRUPTION, DEMO_VOICE_MS)
            }
        }
        items.filter { it.status != before[it.title] }.forEach { item ->
            when (item.status) {
                PlanStatus.DONE -> append(Speaker.SYSTEM, "✓ ${item.title}")
                PlanStatus.SKIPPED -> append(Speaker.SYSTEM, "Skipped: ${item.title}")
                PlanStatus.FAILED -> append(Speaker.SYSTEM, "Could not do: ${item.title}")
                PlanStatus.PENDING, PlanStatus.IN_PROGRESS -> Unit
            }
        }
    }

    /** Where the task's time went, so a slow task can be told apart from a slow model or a slow screen. */
    private fun reportTiming() {
        val repeated = taskRepeated
        if (taskSteps.isEmpty() && repeated == null) return
        val total = SystemClock.elapsedRealtime() - taskStartedAt
        val model = taskSteps.sumOf { it.replyMs }
        val screen = taskSteps.sumOf { it.observeMs }
        val acting = taskSteps.sumOf { it.actMs }
        val settling = taskSteps.sumOf { it.settleMs }
        val actions = taskSteps.sumOf { it.tools.size } + (repeated?.actions ?: 0)
        val repeating = repeated?.tookMs ?: 0
        journal(
            "timing: task total=$total requests=${taskSteps.size} actions=$actions model=$model screen=$screen " +
                "act=$acting settle=$settling repeat=$repeating other=${total - model - screen - acting - settling - repeating}",
        )
        fun s(ms: Long) = String.format(Locale.US, "%.1f s", ms / 1000.0)
        if (taskSteps.isEmpty()) {
            append(Speaker.SYSTEM, "Took ${s(total)} on the device, repeating $actions steps from last time, with no model request.")
            return
        }
        append(
            Speaker.SYSTEM,
            "Took ${s(total)} over ${taskSteps.size} requests: model ${s(model)}, reading the screen ${s(screen)}, " +
                "acting ${s(acting)}, waiting for the screen ${s(settling)}" +
                (if (repeated != null) ", trying the steps from last time ${s(repeating)}" else "") + ".",
        )
    }

    /** One quiet line per task: what it used and roughly what that costs at list prices. */
    private fun reportUsage() {
        val usage = taskUsage
        if (usage.isEmpty) return
        val current = settings.settings.value
        val reported = usage.costUsd
        val cost = (reported ?: Pricing.estimateUsd(current.activeModel, current.fastMode, usage))
            ?.let { if (it < 0.01) ", under 1 cent" else String.format(Locale.US, ", about $%.2f", it) }.orEmpty()
        val basis = when {
            reported != null -> " Cost as reported by ${current.provider.label}."
            cost.isNotEmpty() -> " Estimate only."
            else -> ""
        }
        val cached = if (usage.cacheReadTokens > 0) " (${count(usage.cacheReadTokens)} from cache)" else ""
        val line = "Used ${count(usage.totalInputTokens)} input tokens$cached and ${count(usage.outputTokens)} output$cost.$basis"
        Log.i(TAG, "usage: $line")
        append(Speaker.SYSTEM, line)
    }

    private fun count(tokens: Long): String =
        if (tokens < 1000) tokens.toString() else String.format(Locale.US, "%.1fk", tokens / 1000.0)

    private suspend fun askUser(questionText: String): String? {
        val answer = CompletableDeferred<String?>()
        question = answer
        append(Speaker.ASSISTANT, questionText, essential = true)
        mutableState.update { it.copy(phase = Phase.ASKING, status = questionText) }
        try {
            say(questionText)
            if (voiceArmed && listening?.isActive != true && duplex?.isActive != true) listen()
            return withTimeoutOrNull(ANSWER_TIMEOUT_MS) { answer.await() }
        } finally {
            question = null
        }
    }

    /** Pauses the task until the user allows or denies a risky tap. No answer in time counts as no. */
    private suspend fun confirm(target: RiskyTarget): Boolean {
        val answer = CompletableDeferred<Boolean>()
        confirmation = answer
        val prompt = "Allow JetStream to press \"${target.label}\"?"
        append(Speaker.ASSISTANT, prompt, essential = true)
        mutableState.update { it.copy(phase = Phase.ASKING, status = prompt, confirming = prompt) }
        Log.i(TAG, "confirm: waiting for Allow or Deny on \"${target.label}\" (matched \"${target.term}\")")
        try {
            say(prompt)
            if (voiceArmed && listening?.isActive != true && duplex?.isActive != true) listen()
            val allowed = withTimeoutOrNull(ANSWER_TIMEOUT_MS) { answer.await() } ?: false
            Log.i(TAG, "confirm: ${if (allowed) "allowed" else "denied"}")
            append(Speaker.SYSTEM, if (allowed) "Allowed." else "Denied.")
            return allowed
        } finally {
            confirmation = null
            mutableState.update { it.copy(confirming = null) }
        }
    }

    private fun listen() {
        listening?.cancel()
        listening = scope.launch {
            mutableState.update { it.copy(phase = if (it.busy) it.phase else Phase.LISTENING, status = "Listening…") }
            val began = SystemClock.elapsedRealtime()
            val heard = try {
                voiceIn.listen(
                    onBegin = {
                        mutableState.update { it.copy(voiced = true, answer = null) }
                        // Listening can go on for a long time; the cache from the mic press may have gone cold.
                        if (task?.isActive != true) warmUp()
                    },
                    onReady = { mutableState.update { it.copy(micLive = true) } },
                    onPartial = ::setStatus,
                )
            } finally {
                mutableState.update { it.copy(voiced = false, micLive = false) }
            }
            val ended = SystemClock.elapsedRealtime()
            if (heard != null) {
                troubles = 0
                heardAt = SystemClock.elapsedRealtime()
                // Shown before anything else happens, so that it is plain the sentence was taken.
                if (task?.isActive != true && question == null && confirmation == null) {
                    mutableState.update { it.copy(phase = Phase.THINKING, status = "On it") }
                }
                submit(heard)
                // A request that started a task is picked up again when the task ends; anything else, here.
                scope.launch { resumeListening() }
                return@launch
            }
            val idleHandsFree = settings.settings.value.handsFree && task?.isActive != true
            val again = voiceArmed && !voiceIn.languageUnavailable && (question != null || confirmation != null || idleHandsFree)
            if (!again) mutableState.update { it.copy(phase = if (it.phase == Phase.LISTENING) Phase.IDLE else it.phase, status = "") }
            if (voiceIn.languageUnavailable) {
                voiceArmed = false
                fail("Speech recognition is not set up for this device's language. Install a speech language pack, or type instead.")
                return@launch
            }
            if (again) {
                // A session that ended at once was refused, usually because the recognizer was still busy.
                val refused = ended - began < REFUSED_WITHIN_MS
                troubles = if (refused || voiceIn.troubled) troubles + 1 else 0
                delay(ListeningWatch.retryDelay(troubles))
                Log.i(TAG, "voice: listening again ${SystemClock.elapsedRealtime() - ended} ms after the last session ended")
                listen()
            }
        }
    }

    /** Opens the microphone again after anything that closed it, for as long as the user has not paused it. */
    private fun resumeListening() {
        scope.launch {
            // While JetStream itself is talking the recognizer would hear it.
            speakingAloud.first { !it }
            val idle = task?.isActive != true && listening?.isActive != true && duplex?.isActive != true
            if (voiceArmed && live == null && idle && settings.settings.value.handsFree) listen()
        }
    }

    private fun describe(call: ToolCall): String = when (call.name) {
        ToolCatalog.TAP -> "Tapping"
        ToolCatalog.DOUBLE_TAP -> "Double-tapping"
        ToolCatalog.LONG_PRESS -> "Pressing and holding"
        ToolCatalog.SWIPE -> "Swiping"
        ToolCatalog.SCROLL -> "Scrolling"
        ToolCatalog.DRAG -> "Dragging"
        ToolCatalog.PINCH -> "Pinching"
        ToolCatalog.MULTI_TOUCH -> "Multi-touch gesture"
        ToolCatalog.TYPE_TEXT -> "Typing"
        ToolCatalog.PRESS_KEY -> "Pressing ${call.input["key"] ?: "a key"}"
        ToolCatalog.OPEN_APP -> "Opening ${call.input["name"] ?: "an app"}"
        ToolCatalog.WAIT -> "Waiting"
        ToolCatalog.SCREENSHOT -> "Looking at the screen"
        ToolCatalog.ASK_USER -> "Asking you"
        ToolCatalog.UPDATE_PLAN -> "Updating the plan"
        else -> call.name
    }

    private fun appendStreaming(delta: String) {
        if (delta.isEmpty()) return
        mutableState.update { s ->
            val last = s.transcript.lastOrNull()
            val transcript = if (streamingLine && last?.speaker == Speaker.ASSISTANT) {
                s.transcript.dropLast(1) + last.copy(text = last.text + delta)
            } else {
                s.transcript + Line(Speaker.ASSISTANT, delta)
            }
            s.copy(transcript = transcript.takeLast(MAX_LINES), status = transcript.last().text.takeLast(120))
        }
        streamingLine = true
    }

    private fun dropStreamingLine() {
        if (!streamingLine) return
        streamingLine = false
        mutableState.update { s ->
            if (s.transcript.lastOrNull()?.speaker == Speaker.ASSISTANT) s.copy(transcript = s.transcript.dropLast(1)) else s
        }
    }

    private fun append(speaker: Speaker, text: String, essential: Boolean = false) {
        streamingLine = false
        mutableState.update { it.copy(transcript = (it.transcript + Line(speaker, text, essential)).takeLast(MAX_LINES)) }
    }

    private fun setStatus(text: String) = mutableState.update { it.copy(status = text) }

    private fun fail(message: String) {
        append(Speaker.SYSTEM, message, essential = true)
        mutableState.update { it.copy(phase = Phase.IDLE, status = message, alert = message) }
        scope.launch { say(message) }
        resumeListening()
    }

    private companion object {
        const val TAG = "JetStream"
        const val MAX_LINES = 200
        const val ANSWER_TIMEOUT_MS = 90_000L
        const val RELISTEN_DELAY_MS = 500L
        const val ANSWER_CHARS = 160
        const val BRIDGE_HOLD_MS = 15_000L
        const val JOURNAL_BYTES = 64 * 1024L
        const val JOURNAL_LINES = 200
        const val STOPPED_ON_DEVICE = "The user pressed STOP on the device. Do not send more actions; ask them what they want."
        const val ANSWER_SHOWN_MS = 12_000L
        const val REFUSED_WITHIN_MS = 300L
        const val ACKNOWLEDGEMENT = "On it."
        const val DEMO_VOICE_DELAY_MS = 400L
        const val DEMO_VOICE_MS = 1200L
        val YES_WORDS = setOf("yes", "yeah", "yep", "allow", "allow it", "ok", "okay", "go ahead", "do it", "sure", "confirm")
    }
}
