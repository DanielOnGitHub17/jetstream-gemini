package dev.jetstream.core.agent

import dev.jetstream.core.device.AppMatcher
import dev.jetstream.core.device.Screenshot
import dev.jetstream.core.device.UiElement
import dev.jetstream.core.tools.AgentAction
import dev.jetstream.core.tools.ToolCall

/** What can be told from the words alone. The word lists are English only; the checks on the screen are not. */
object ShortcutRules {
    private val ASKS = Regex(
        "\\?|\\b(what|what's|how|who|who's|whose|when|where|which|why|whether|tell me|let me know|read|check|summari[sz]e|describe)\\b" +
            "|^\\W*(is|are|am|was|were|does|did|has|have|do (i|you|we|they))\\b", RegexOption.IGNORE_CASE,
    )
    private val DEPENDS_ON_THE_MOMENT = Regex(
        "\\b(next|previous|last|latest|newest|oldest|recent|current|today|tonight|tomorrow|yesterday|another|different|random)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val REFERS_BACK = Regex(
        "\\b(it|its|it's|that|this|them|those|these|there|he|she|him|her|his|their|one|ones|other|same|again|too|also|instead|more|else|" +
            "continue|keep going|carry on|go on|yes|yeah|no|ok|okay|sure)\\b", RegexOption.IGNORE_CASE,
    )
    private val COMPLAINT = Regex(
        "^\\W*no\\b|\\b(wrong|undo|try again|nothing happened|(not|never|(did|does|is|was|has)n'?t) (right|what i|work\\w*|do (it|that|anything)|happen\\w*))\\b",
        RegexOption.IGNORE_CASE,
    )
    private val NUMBER = Regex("\\d+")

    /** Why [request] is never repeated from memory, or null when it may be. [followsOn] is true when the conversation had earlier requests. */
    fun unrepeatable(request: String, followsOn: Boolean): String? = when {
        LocalCommands.plain(request).isEmpty() -> "it is empty"
        ASKS.containsMatchIn(request) -> "the request asks for an answer"
        DEPENDS_ON_THE_MOMENT.containsMatchIn(request) -> "what the request means depends on when it is made"
        followsOn && REFERS_BACK.containsMatchIn(request) -> "the request may refer to an earlier one"
        else -> null
    }

    /** "That didn't work" and the like, said straight after a run. */
    fun isComplaint(message: String): Boolean = COMPLAINT.containsMatchIn(message)

    /** True when [text] is something the user said in [request], not something the model made up or read off the screen. */
    internal fun quotes(request: String, text: String): Boolean =
        " ${AppMatcher.normalize(text)} " in " ${AppMatcher.normalize(request)} " || text.isBlank()

    /** A number the user did not mention means the reply reports something, which would be out of date next time. */
    internal fun reportsNumber(request: String, reply: String): Boolean = (numbers(reply) - numbers(request)).isNotEmpty()

    /** True when the length is a number from the request in seconds, minutes or hours, and so not worked out from the time of day. */
    internal fun saysDuration(request: String, seconds: Int): Boolean =
        numbers(request).any { n -> listOf(1L, 60L, 3600L).any { n * it == seconds.toLong() } }

    private fun numbers(text: String): Set<Long> = NUMBER.findAll(text).mapNotNull { it.value.toLongOrNull() }.toSet()
}

/** One look at the screen between two requests to the model. */
internal class Seen(val app: String?, val elements: List<UiElement>, val shot: Screenshot)

/**
 * Follows one run made by the model and decides at the end whether it can be repeated without it.
 * The model saying that it finished is only one of the conditions; the rest are things the device showed.
 */
internal class ShortcutLearner(private val request: String, private val match: ScreenMatch) {
    private val steps = ArrayList<SavedStep>()
    private var didSomething = false
    private var planOpen = false
    private var seen: Seen? = null

    /** The screen and the pixels the latest step acted on, to tell whether it changed anything. */
    private var before: Expected.Screen? = null

    /** The screen before a tap by label, until something later shows that the tap changed it. */
    private var unproven: Expected.Screen? = null

    /** Why this run will not be saved, once that is certain. */
    var reason: String? = null
        private set

    /** Set when every closing action reported its own result, the only way to end without a last look at the screen. */
    var confirmed = false

    fun rule(out: String) {
        if (reason == null) reason = out
    }

    /** True when the next action has to be preceded by a look at the screen. */
    fun needsScreen(action: AgentAction): Boolean =
        reason == null && (Need.of(action) in setOf(Need.CONTROL, Need.SCREEN, Need.PIXELS) || unproven != null)

    /** The screen came to rest and was read. */
    suspend fun looked(now: Seen) {
        seen = now
        if (reason != null) return
        if (now.elements.any { it.password }) return rule("a password field was on screen")
        proveLabelTap(now.app, now.elements)
    }

    /** The screenshot the model is aiming with, or null when the screen may have changed since. */
    val aimedWith: Screenshot? get() = seen?.shot

    suspend fun acted(call: ToolCall, action: AgentAction, outcome: ToolOutcome, device: WatchedDevice, shot: Screenshot?) {
        if (action is AgentAction.UpdatePlan) planOpen = action.items.any { it.status != PlanStatus.DONE }
        if (reason != null || Need.of(action) == Need.NOTHING_TO_REPEAT) return
        if (device.touched || action is AgentAction.Wait) seen = null
        val tree = device.screen.orEmpty()
        if (tree.any { it.password }) return rule("a password field was on screen")
        if (tree.isNotEmpty()) proveLabelTap(device.app, tree)
        // A page that was already open reports an error too; the next step checks where that led.
        val harmless = !device.touched || action is AgentAction.OpenSettings
        if (outcome.isError && !harmless) return rule("an action only half worked")
        if (outcome.isError && !device.touched) return
        unsuitable(action)?.let { return rule(it) }

        val patch = Need.touchPoint(action)?.let { at -> shot?.let { match.patch(it, at) } }
        val expected = match.expected(action, device.app, tree, patch)
            ?: return rule("the screen before ${call.name} says too little to be recognised again")
        steps += SavedStep(call, expected)
        before = if (expected is Expected.Screen) match.screen(device.app, tree, null, patch) else null
        unproven = before.takeIf { action is AgentAction.TapText }
        didSomething = didSomething || when (Need.of(action)) {
            Need.SCREEN -> action !is AgentAction.PressKey
            Need.PIXELS -> true
            else -> action is AgentAction.SetToggle || action is AgentAction.SetTimer
        }
    }

    private fun unsuitable(action: AgentAction): String? = when (action) {
        is AgentAction.AskUser -> "the user was asked a question"
        is AgentAction.TypeText -> "it typed text that is not in the request".takeUnless { ShortcutRules.quotes(request, action.text) }
        is AgentAction.SetTimer -> "its timer is not one the request names"
            .takeUnless { ShortcutRules.saysDuration(request, action.seconds) && ShortcutRules.quotes(request, action.label) }
        else -> "it used an action that is not repeated".takeIf { Need.of(action) == Need.NEVER }
    }

    /**
     * A switch that is tapped by its label and shows no change in the element list has a state that
     * cannot be checked, so repeating the tap could undo it.
     */
    private suspend fun proveLabelTap(app: String?, elements: List<UiElement>) {
        val untouched = unproven ?: return
        unproven = null
        if (match.screen(app, elements, null, null)?.print == untouched.print) rule("a tap by label changed nothing that can be checked")
    }

    /** The run as it can be repeated, or null with [reason] set. */
    suspend fun finish(reply: String): SavedRun? {
        val end = if (confirmed) null else seen?.let { now ->
            match.screen(now.app, now.elements, null, before?.patch?.let { match.patch(now.shot, it.at) })
        }
        when {
            reason != null -> Unit
            steps.isEmpty() -> rule("it took no action")
            !didSomething -> rule("it only opened things, which does not show that the request was carried out")
            steps.size > MAX_STEPS -> rule("it took too many steps")
            planOpen -> rule("the model's own checklist has items that are not done")
            ShortcutRules.reportsNumber(request, reply) -> rule("the reply reports a number")
            !confirmed && end == null -> rule("the final screen says too little to be recognised again")
            end != null && changedNothing(end) -> rule("the last action changed nothing on screen")
        }
        return if (reason == null) SavedRun(request, steps, end) else null
    }

    private fun changedNothing(end: Expected.Screen): Boolean {
        val start = before ?: return false
        return start.print == end.print && (start.patch == null || end.patch == null || start.patch.looksLike(end.patch))
    }

    private companion object {
        const val MAX_STEPS = 40
    }
}
