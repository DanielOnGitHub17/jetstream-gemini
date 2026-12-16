package dev.jetstream.core.agent

import dev.jetstream.core.device.AppMatcher
import dev.jetstream.core.device.Screenshot
import dev.jetstream.core.device.UiElement
import dev.jetstream.core.safety.SafetyPolicy
import dev.jetstream.core.tools.AgentAction
import dev.jetstream.core.tools.Key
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
    private val COMMAND = Regex(
        "^(open|launch|start|turn|switch|put|set|enable|disable|activate|deactivate|mute|unmute|play|pause|search|find|go to|navigate|show|" +
            "send|text|message|email|call|dial|create|add|make|take|record|close|clear|empty|delete|remove|cancel|share|post|" +
            "download|install|connect|disconnect|lock|join)\\b",
    )
    private val SAYS_NOTHING_MORE = Regex("\\b(on|off|up|down|in|out|to|for|the|a|an|my|me|all|some|something|anything|everything)\\b|\\W")
    private val REFERS_BACK = Regex(
        "\\b(it|its|it's|that|this|them|those|these|there|here|he|she|him|her|his|their|one|ones|other|others|both|same|again|too|also|" +
            "instead|more|else|first|second|third)\\b",
    )
    private val CLAUSE = Regex("[,;.]|\\b(and|then)\\b")
    private val ON_THE_WAY = Regex("^(open|launch|go to|navigate|show|find)\\b")
    private val COMPLAINT = Regex(
        "^\\W*(no|why)\\b|\\b(wrong|undo|try again|still|nothing|not|never|cannot|(did|does|do|is|was|has|have|are|were|ca|wo)n['\u2019]?t)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val ABOUT_THE_RUN = Regex("^\\W*(it|that|you)\\b", RegexOption.IGNORE_CASE)
    private val PLEASED = Regex("\\b(thanks|thank you|great|good|perfect|nice|work(s|ed))\\b", RegexOption.IGNORE_CASE)
    private val FELL_SHORT = Regex(
        "\\?|\\b(unable|cannot|fail\\w*|sorry|unfortunately|unavailable|however|but|error|(could|did|does|was|were|is|are|has|have|would) not|no such|" +
            "(could|ca|did|does|do|was|were|is|are|has|have|would|wo)n['\u2019]?t)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val NAMES_WITH_NOT = Regex("\\bdo not disturb\\b", RegexOption.IGNORE_CASE)
    private val NUMBER = Regex("\\d+")
    private const val MIN_OPENING_WORDS = 3

    /** Why [request] is never repeated from memory, or null when it may be: it has to mean the same whatever was said before it. */
    fun unrepeatable(request: String): String? = when {
        ASKS.containsMatchIn(request) -> "the request asks for an answer"
        DEPENDS_ON_THE_MOMENT.containsMatchIn(request) -> "what the request means depends on when it is made"
        !standsAlone(LocalCommands.plain(request)) -> "the request may not mean the same the next time"
        else -> null
    }

    /**
     * True for a command that names what it is about. "Go ahead", "both" and "Sam Miller" answer
     * something. "It" is fine once an earlier part of the same request has said what it is.
     */
    private fun standsAlone(request: String): Boolean {
        val verb = COMMAND.find(request) ?: return false
        if (request.substring(verb.range.last + 1).replace(SAYS_NOTHING_MORE, "").isEmpty()) return false
        val opening = request.split(CLAUSE).first().trim()
        return !REFERS_BACK.containsMatchIn(if (opening.split(" ").size >= MIN_OPENING_WORDS) opening else request)
    }

    /** How many things [request] asks to be done. "Open Settings and search for bluetooth" is one: opening something is on the way. */
    internal fun goals(request: String): Int =
        LocalCommands.plain(request).split(CLAUSE).map { it.trim() }.count { it.isNotEmpty() && !ON_THE_WAY.containsMatchIn(it) }.coerceAtLeast(1)

    /**
     * "That didn't work", "it's still off" and the like, said straight after a run. When in doubt it
     * is one: forgetting a good shortcut costs one run by the model.
     */
    fun isComplaint(message: String): Boolean {
        val words = message.replace(NAMES_WITH_NOT, "")
        return COMPLAINT.containsMatchIn(words) || ABOUT_THE_RUN.containsMatchIn(words) && !PLEASED.containsMatchIn(words)
    }

    /** True when the closing message asks something or says that some of it did not work out. */
    internal fun fellShort(reply: String): Boolean = FELL_SHORT.containsMatchIn(reply)

    /** True when [text] is something the user said in [request], not something the model made up or read off the screen. */
    internal fun quotes(request: String, text: String): Boolean =
        " ${AppMatcher.normalize(text)} " in " ${AppMatcher.normalize(request)} " || text.isBlank()

    /** A number the user did not mention means the reply reports something, which would be out of date next time. */
    internal fun reportsNumber(request: String, reply: String): Boolean = (numbers(reply) - numbers(request)).isNotEmpty()

    /** True when the length is a number from the request in seconds, minutes or hours, and so not worked out from the time of day. */
    internal fun saysDuration(request: String, seconds: Int): Boolean =
        numbers(request).any { n -> listOf(1L, 60L, 3600L).any { n * it == seconds.toLong() } }

    internal fun names(request: String, number: Int): Boolean = number.toLong() in numbers(request)

    private fun numbers(text: String): Set<Long> = NUMBER.findAll(text).mapNotNull { it.value.toLongOrNull() }.toSet()
}

/** One look at the screen between two requests to the model. */
internal class Seen(val app: String?, val elements: List<UiElement>, val shot: Screenshot)

/**
 * Follows one run made by the model and decides at the end whether it can be repeated without it.
 * The model saying that it finished is only one of the conditions; the rest are things the device showed.
 */
internal class ShortcutLearner(
    private val request: String, private val app: String?, private val strict: Boolean,
    private val policy: SafetyPolicy, private val match: ScreenMatch,
) {
    /** A touch, the screen it found and what was drawn under it. */
    private class Touch(val app: String?, val elements: List<UiElement>, val screen: Expected.Screen)

    private val steps = ArrayList<SavedStep>()
    private var didSomething = false

    /** How many steps were seen to change something. */
    private var changes = 0

    /** True while text that was typed is on the page in front, which also shows that something was done. */
    private var typed = false
    private var planOpen = false

    /** True while the saved steps are sure to have led to the page in front, whatever was open before them. */
    private var placed = false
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
        val need = Need.of(action)
        if (reason != null || need == Need.NOTHING_TO_REPEAT) return
        if (action is AgentAction.AskUser) return rule("the user was asked a question")
        if (policy.isBlocked(device.app)) return rule("a protected app was in front")
        if (device.touched || action is AgentAction.Wait) seen = null
        val tree = device.screen.orEmpty()
        if (tree.any { it.password }) return rule("a password field was on screen")
        if (device.screen != null) settle(device.app, tree, null)
        // A page that was already open reports an error too; the next step checks where that led.
        val harmless = !device.touched || action is AgentAction.OpenSettings
        if (outcome.isError && !harmless) return rule("an action only half worked")
        if (outcome.isError && !device.touched) return
        unsuitable(action)?.let { return rule(it) }

        if (need == Need.PIXELS && shot == null) return rule("it touched a place without a look since the step before")
        val patch = Need.touchPoint(action)?.let { at -> shot?.let { match.patch(it, at) } }
        val expected = match.expected(action, device.app, tree, patch, placed)
            ?: return rule("the screen before ${call.name} says too little to be recognised again")
        steps += SavedStep(call, expected)
        placed = leadsToAKnownPage(action)
        if (need == Need.SCREEN || need == Need.PIXELS) {
            latest = match.screen(device.app, tree, null, patch)?.let { Touch(device.app, tree, it) }
            unsettled = latest.takeIf { action !is AgentAction.PressKey && action !is AgentAction.TypeText }
        } else if (device.touched) {
            latest = null
        }
        when (action) {
            is AgentAction.SetToggle, is AgentAction.SetTimer, is AgentAction.SetSystem -> changes++
            is AgentAction.TypeText -> typed = true
            else -> Unit
        }
        didSomething = didSomething || changes > 0 || (need == Need.SCREEN || need == Need.PIXELS) && action !is AgentAction.PressKey
    }

    /**
     * Opening an app shows whatever was open in it last, and back leads to whatever came before, so
     * after those the page has to be recognised. After a touch it follows from the page touched.
     */
    private fun leadsToAKnownPage(action: AgentAction): Boolean = when (action) {
        is AgentAction.OpenSettings -> true
        is AgentAction.OpenApp -> false
        is AgentAction.PressKey -> action.key == Key.QUICK_SETTINGS || action.key == Key.ENTER
        is AgentAction.Wait, is AgentAction.SetToggle, is AgentAction.SetTimer, is AgentAction.SetSystem, is AgentAction.ScrollToText -> placed
        else -> true
    }

    /**
     * Reads what the latest touch did from the screen after it. One that shows no change at all has
     * hit something whose state cannot be checked, so repeating it could undo it.
     */
    private suspend fun settle(app: String?, elements: List<UiElement>, shot: Screenshot?) {
        val touch = unsettled ?: return
        unsettled = null
        when (if (app == touch.app) match.change(touch.elements, elements) else Change.ANOTHER_PAGE) {
            Change.NONE -> if (drawnDifferently(touch.screen.patch, shot)) changes++ else rule("a touch changed nothing that can be checked")
            Change.NUMBERS -> rule("a touch moved a number, which may start from another value the next time")
            Change.ON_THE_PAGE -> changes++
            Change.ANOTHER_PAGE -> typed = false
        }
    }

    private suspend fun drawnDifferently(before: Patch?, shot: Screenshot?): Boolean =
        before != null && shot != null && match.patch(shot, before.at)?.looksLike(before) == false

    private fun unsuitable(action: AgentAction): String? = when (action) {
        is AgentAction.TypeText -> "it typed text that is not in the request".takeUnless { ShortcutRules.quotes(request, action.text) }
        is AgentAction.SetTimer -> "its timer is not one the request names"
            .takeUnless { ShortcutRules.saysDuration(request, action.seconds) && ShortcutRules.quotes(request, action.label) }
        // "A bit brighter" was worked out from the level there was.
        is AgentAction.SetSystem -> "its level is not one the request names"
            .takeUnless { action.setting.isSwitch || ShortcutRules.names(request, action.value) }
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
            ShortcutRules.fellShort(reply) -> rule("the reply asks something or says that not all of it worked")
            ShortcutRules.reportsNumber(request, reply) -> rule("the reply reports a number")
            !confirmed && end == null -> rule("the final screen says too little to be recognised again")
            end != null && changedNothing(end) -> rule("the last action changed nothing on screen")
        }
        // Fewer changes than things asked for: one of them may have been so already, and need not be the next time.
        val proven = changes + (if (typed) 1 else 0) >= ShortcutRules.goals(request)
        return if (reason == null) SavedRun(request, app, strict, steps, end, proven) else null
    }

    private fun changedNothing(end: Expected.Screen): Boolean {
        val start = latest?.screen ?: return false
        return start.print == end.print && (start.patch == null || end.patch == null || start.patch.looksLike(end.patch))
    }

    private companion object {
        const val MAX_STEPS = 40
    }
}
