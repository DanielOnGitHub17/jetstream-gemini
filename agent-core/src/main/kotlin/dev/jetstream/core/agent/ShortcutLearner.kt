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
    /** How far the run shows by itself that it did something. Text that was typed only shows it until the page changes. */
    private enum class Proof { NONE, TYPED, CHANGED }

    /** A touch, the screen it found and what was drawn under it. */
    private class Touch(val action: AgentAction, val elements: List<UiElement>, val screen: Expected.Screen)

    private val steps = ArrayList<SavedStep>()
    private var didSomething = false
    private var proof = Proof.NONE
    private var planOpen = false
    private var seen: Seen? = null

    /** The latest step that acted on what was in front of it, to tell whether it changed anything. */
    private var latest: Touch? = null

    /** The same, until the screen after it has been read. */
    private var unsettled: Touch? = null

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
        reason == null && (Need.of(action) in setOf(Need.CONTROL, Need.SCREEN, Need.PIXELS) || unsettled != null)

    /** The screen came to rest and was read. */
    suspend fun looked(now: Seen) {
        seen = now
        if (reason != null) return
        if (now.elements.any { it.password }) return rule("a password field was on screen")
        settle(now.app, now.elements, now.shot)
    }

    /** The screenshot the model is aiming with, or null when the screen may have changed since. */
    val aimedWith: Screenshot? get() = seen?.shot

    suspend fun acted(call: ToolCall, action: AgentAction, outcome: ToolOutcome, device: WatchedDevice, shot: Screenshot?) {
        if (action is AgentAction.UpdatePlan) planOpen = action.items.any { it.status != PlanStatus.DONE }
        if (reason != null || Need.of(action) == Need.NOTHING_TO_REPEAT) return
        if (device.touched || action is AgentAction.Wait) seen = null
        val tree = device.screen.orEmpty()
        if (tree.any { it.password }) return rule("a password field was on screen")
        if (tree.isNotEmpty()) settle(device.app, tree, null)
        // A page that was already open reports an error too; the next step checks where that led.
        val harmless = !device.touched || action is AgentAction.OpenSettings
        if (outcome.isError && !harmless) return rule("an action only half worked")
        if (outcome.isError && !device.touched) return
        unsuitable(action)?.let { return rule(it) }

        val patch = Need.touchPoint(action)?.let { at -> shot?.let { match.patch(it, at) } }
        val expected = match.expected(action, device.app, tree, patch)
            ?: return rule("the screen before ${call.name} says too little to be recognised again")
        steps += SavedStep(call, expected)
        latest = if (expected is Expected.Screen) match.screen(device.app, tree, null, patch)?.let { Touch(action, tree, it) } else null
        unsettled = latest.takeIf { action !is AgentAction.PressKey && action !is AgentAction.TypeText }
        when (action) {
            is AgentAction.SetToggle, is AgentAction.SetTimer -> proof = Proof.CHANGED
            is AgentAction.TypeText -> if (proof == Proof.NONE) proof = Proof.TYPED
            else -> Unit
        }
        didSomething = didSomething || proof != Proof.NONE || Need.of(action) in setOf(Need.SCREEN, Need.PIXELS) && action !is AgentAction.PressKey
    }

    /**
     * Reads what the latest touch did from the screen after it: changed something on the page, or
     * led to another page. A tap by label that shows no change at all has hit something whose state
     * cannot be checked, so repeating it could undo it.
     */
    private suspend fun settle(app: String?, elements: List<UiElement>, shot: Screenshot?) {
        val touch = unsettled ?: return
        unsettled = null
        val unchanged = match.screen(app, elements, null, null)?.print == touch.screen.print
        val patch = touch.screen.patch
        when {
            unchanged && touch.action is AgentAction.TapText -> rule("a tap by label changed nothing that can be checked")
            unchanged -> if (patch != null && shot != null && match.patch(shot, patch.at)?.looksLike(patch) == false) proof = Proof.CHANGED
            match.samePage(touch.elements, elements) -> proof = Proof.CHANGED
            proof == Proof.TYPED -> proof = Proof.NONE
        }
    }

    private fun unsuitable(action: AgentAction): String? = when (action) {
        is AgentAction.AskUser -> "the user was asked a question"
        is AgentAction.TypeText -> "it typed text that is not in the request".takeUnless { ShortcutRules.quotes(request, action.text) }
        is AgentAction.SetTimer -> "its timer is not one the request names"
            .takeUnless { ShortcutRules.saysDuration(request, action.seconds) && ShortcutRules.quotes(request, action.label) }
        else -> "it used an action that is not repeated".takeIf { Need.of(action) == Need.NEVER }
    }

    /** The run as it can be repeated, or null with [reason] set. */
    suspend fun finish(reply: String): SavedRun? {
        val end = if (confirmed) null else seen?.let { now ->
            match.screen(now.app, now.elements, null, latest?.screen?.patch?.let { match.patch(now.shot, it.at) })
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
        return if (reason == null) SavedRun(request, steps, end, proven = proof != Proof.NONE) else null
    }

    private fun changedNothing(end: Expected.Screen): Boolean {
        val start = latest?.screen ?: return false
        return start.print == end.print && (start.patch == null || end.patch == null || start.patch.looksLike(end.patch))
    }

    private companion object {
        const val MAX_STEPS = 40
    }
}
