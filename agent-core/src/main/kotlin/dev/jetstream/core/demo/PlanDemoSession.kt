package dev.jetstream.core.demo

import dev.jetstream.core.agent.AgentLoop
import dev.jetstream.core.agent.ModelSession
import dev.jetstream.core.agent.ModelTurn
import dev.jetstream.core.agent.Part
import dev.jetstream.core.agent.PlanItem
import dev.jetstream.core.agent.PlanStatus
import dev.jetstream.core.agent.StopKind
import dev.jetstream.core.agent.UserTurn
import dev.jetstream.core.tools.ToolCall
import dev.jetstream.core.tools.ToolCatalog
import kotlinx.coroutines.delay

/**
 * The second scripted scenario: three settings to switch on, kept as a visible plan. Like
 * [DemoModelSession] it involves no AI. The order of work and the sentences are fixed, and a
 * spoken remark is matched against a few English words rather than understood. What is real is
 * that every decision is read off the live screen: whether a setting is already on, whether
 * Quick Settings has a tile for it or Settings search is needed, and whether a tap took effect.
 */
class PlanDemoSession(private val paceMs: Long = 900) : ModelSession {
    private class Goal(val title: String, val name: String, val aliases: List<String>, val keyword: String) {
        var status = PlanStatus.PENDING
        var result = ""
        val open: Boolean get() = status == PlanStatus.PENDING || status == PlanStatus.IN_PROGRESS
    }

    private enum class Stage { START, QUICK_SETTINGS, VERIFY_TILE, OPEN_SETTINGS, FIRST_PAGE, TYPE, RESULTS, VERIFY_SWITCH, LEAVE }

    private class Step(val say: String, vararg val calls: Pair<String, Map<String, Any?>>)

    private val goals = listOf(
        Goal("Turn on dark theme", "dark theme", listOf("dark theme", "dark mode"), "dark"),
        Goal("Turn on Do Not Disturb", "Do Not Disturb", listOf("do not disturb", "modes"), "disturb"),
        Goal("Turn on auto-rotate", "auto-rotate", listOf("auto-rotate", "auto rotate"), "rotat"),
    )
    private var current: Goal? = goals.first()
    private var stage = Stage.START
    private var planDirty = false
    private var waits = 0
    private var backs = 0
    private var reopened = false
    private var wentHome = false
    private var calls = 0
    private var lastCalls: Map<String, Pair<String, Map<String, Any?>>> = emptyMap()
    private var pendingSay = ""

    override suspend fun send(turn: UserTurn, onText: (String) -> Unit): ModelTurn {
        // Nothing is decided before this delay, so a request cancelled because the user spoke leaves no trace.
        delay(paceMs)
        val screen = DemoScreen.parse(turn)
        val before = current
        val remark = spoken(turn).mapNotNull(::correction).lastOrNull()
        val notRun = turn.toolResults
            .filter { result -> result.parts.any { it is Part.Text && it.text == AgentLoop.SKIPPED_FOR_SPEECH } }
            .mapNotNull { lastCalls[it.toolUseId] }

        val reply = if (notRun.isNotEmpty() && current === before && before?.open == true) {
            reply("Carrying on.", *notRun.toTypedArray())
        } else {
            var next: Step? = null
            while (next == null && !(current == null && wentHome)) next = act(screen)
            next
        }
        if (reply == null) {
            val closing = listOfNotNull(remark, closing()).joinToString(" ")
            onText(closing)
            return ModelTurn(closing, emptyList(), StopKind.END_TURN)
        }

        val plan = if (planDirty) listOf(planCall()) else emptyList()
        planDirty = false
        val toolCalls = (plan + reply.calls).map { (name, input) -> ToolCall("plan-demo-${++calls}", name, input) }
        lastCalls = toolCalls.associate { it.id to (it.name to it.input) }
        val say = listOfNotNull(remark, reply.say.takeIf { it.isNotEmpty() }).joinToString(" ")
        if (say.isNotEmpty()) onText(say)
        return ModelTurn(say, toolCalls, StopKind.TOOL_USE)
    }

    private fun spoken(turn: UserTurn): List<String> = (turn.toolResults.flatMap { it.parts } + turn.parts)
        .filterIsInstance<Part.Text>()
        .filter { it.text.startsWith(AgentLoop.SPOKEN_PREFIX) }
        .map { it.text.removePrefix(AgentLoop.SPOKEN_PREFIX) }

    /**
     * The whole of this demo's "understanding": a remark that says not to do something drops the
     * goal it names, or the one in hand when it says "that one". Anything else is treated as talk
     * that was not meant for the assistant. Returns what to say, or null when nothing changed.
     */
    private fun correction(utterance: String): String? {
        val said = utterance.lowercase().replace("do not disturb", "disturb").replace('’', '\'')
        if (NEGATIONS.none { it in said }) return null
        val target = goals.firstOrNull { it.open && it.keyword in said }
            ?: current?.takeIf { POINTERS.any { word -> Regex("\\b$word\\b").containsMatchIn(said) } }
            ?: return null
        target.status = PlanStatus.SKIPPED
        target.result = "left alone, as you asked"
        planDirty = true
        if (target === current) {
            if (stage >= Stage.FIRST_PAGE) leave() else advance()
        }
        return "Okay, I'll leave ${target.name} alone."
    }

    /** One step: a reply to send, or null after moving to the next stage or goal. */
    private fun act(screen: DemoScreen?): Step? {
        val goal = current ?: return finish()
        return when (stage) {
            Stage.START -> {
                goal.status = PlanStatus.IN_PROGRESS
                planDirty = true
                stage = Stage.QUICK_SETTINGS
                waits = 0
                if (screen != null && shadeOpen(screen)) null
                else reply("${goal.title}. Checking Quick Settings first.", QUICK_SETTINGS)
            }
            Stage.QUICK_SETTINGS -> {
                val tile = screen?.let { toggle(it, goal.aliases) }
                when {
                    screen != null && tile == null && !shadeOpen(screen) && waits++ < MAX_WAITS -> reply("", pause())
                    tile == null -> move(Stage.OPEN_SETTINGS)
                    tile.has(ON) -> settle(goal, PlanStatus.DONE, "was already on", "${goal.name.cap()} is already on, so there is nothing to do.")
                    else -> {
                        stage = Stage.VERIFY_TILE
                        waits = 0
                        reply("The ${goal.name} tile is off. Tapping it.", tap(tile))
                    }
                }
            }
            Stage.VERIFY_TILE -> verify(goal, screen, leaveAfter = false)
            Stage.OPEN_SETTINGS -> {
                stage = Stage.FIRST_PAGE
                backs = 0
                reopened = false
                reply("There is no ${goal.name} tile in Quick Settings here, so I'm falling back to Settings search.", HOME, OPEN_SETTINGS)
            }
            // Settings reopens wherever it was left, and only its first page has the search box.
            Stage.FIRST_PAGE -> {
                val box = screen?.let(::searchBox)
                when {
                    screen == null -> giveUp(goal, "Settings could not be read")
                    box != null && screen.elements.none { it.has("editable") } -> {
                        stage = Stage.TYPE
                        waits = 0
                        reply("Tapping the search box.", tap(box))
                    }
                    "settings" !in screen.foreground.orEmpty() && !reopened -> {
                        reopened = true
                        reply("Opening Settings again.", OPEN_SETTINGS)
                    }
                    backs++ < MAX_BACKS -> reply("Going back to the first page of Settings.", BACK)
                    else -> giveUp(goal, "the Settings search box was not found")
                }
            }
            Stage.TYPE -> {
                val field = screen?.first { it.has("editable") && !it.has("password") }
                when {
                    field == null && waits++ < MAX_WAITS -> reply("", pause())
                    field == null -> giveUp(goal, "search did not open")
                    else -> {
                        stage = Stage.RESULTS
                        waits = 0
                        val type = ToolCatalog.TYPE_TEXT to mapOf<String, Any?>("text" to goal.aliases.first(), "replace" to true, "submit" to false)
                        if (field.has("focused")) reply("Searching for ${goal.name}.", type) else reply("Searching for ${goal.name}.", tap(field), type)
                    }
                }
            }
            Stage.RESULTS -> {
                val switch = screen?.let { toggle(it, goal.aliases) }
                when {
                    switch == null && waits++ < MAX_WAITS -> reply("", pause())
                    switch == null -> giveUp(goal, "no switch for it in the search results")
                    switch.has(ON) -> settle(goal, PlanStatus.DONE, "was already on", "${goal.name.cap()} is already on, so I'm leaving it.", leaveAfter = true)
                    else -> {
                        stage = Stage.VERIFY_SWITCH
                        waits = 0
                        reply("Found the ${goal.name} switch and it is off. Turning it on.", tap(switch))
                    }
                }
            }
            Stage.VERIFY_SWITCH -> verify(goal, screen, leaveAfter = true)
            // The first back only hides the keyboard, so keep going until the field is gone.
            Stage.LEAVE ->
                if (screen != null && screen.elements.any { it.has("editable") } && backs++ < MAX_BACKS) reply("Closing search.", BACK)
                else {
                    advance()
                    reply("", HOME)
                }
        }
    }

    /** A change only counts once the screen shows it. */
    private fun verify(goal: Goal, screen: DemoScreen?, leaveAfter: Boolean): Step? {
        val control = screen?.let { toggle(it, goal.aliases) }
        return when {
            control?.has(ON) == true -> settle(goal, PlanStatus.DONE, "turned on", "${goal.name.cap()} is on now; I checked.", leaveAfter)
            waits++ < MAX_WAITS -> reply("", pause())
            else -> settle(goal, PlanStatus.FAILED, "could not be confirmed", "I could not confirm that ${goal.name} changed.", leaveAfter)
        }
    }

    private fun settle(goal: Goal, status: PlanStatus, result: String, say: String, leaveAfter: Boolean = false): Step? {
        goal.status = status
        goal.result = result
        planDirty = true
        pendingSay = say
        if (leaveAfter) leave() else advance()
        return null
    }

    private fun giveUp(goal: Goal, why: String): Step? =
        settle(goal, PlanStatus.FAILED, "failed: $why", "I could not do ${goal.name}: $why.", leaveAfter = true)

    private fun move(next: Stage): Step? {
        stage = next
        return null
    }

    private fun leave() {
        stage = Stage.LEAVE
        backs = 0
    }

    private fun advance() {
        current = goals.firstOrNull { it.status == PlanStatus.PENDING }
        stage = Stage.START
    }

    private fun finish(): Step? {
        if (wentHome) return null
        wentHome = true
        return reply("", HOME)
    }

    private fun closing(): String {
        val summary = goals.joinToString(" ") { "${it.name.cap()}: ${it.result.ifEmpty { "not reached" }}." }
        return "$summary $CLOSING"
    }

    private fun planCall() = ToolCatalog.UPDATE_PLAN to mapOf<String, Any?>(
        "items" to goals.map { mapOf("title" to it.title, "status" to it.status.wire) },
    )

    /** The checklist as it stands, for tests. */
    val plan: List<PlanItem> get() = goals.map { PlanItem(it.title, it.status) }

    private fun String.cap() = replaceFirstChar { it.uppercase() }

    /** Builds a step, putting whatever was just concluded about the previous goal in front of [say]. */
    private fun reply(say: String, vararg calls: Pair<String, Map<String, Any?>>): Step {
        val full = listOf(pendingSay, say).filter { it.isNotEmpty() }.joinToString(" ")
        pendingSay = ""
        return Step(full, *calls)
    }

    companion object {
        const val REQUEST = "Turn on dark theme, turn on Do Not Disturb, and turn on auto-rotate."
        const val INTERRUPTION = "Okay, don't change that one."
        const val CLOSING = "That was the scripted demo. With an Anthropic API key, Claude does the planning and the listening itself."

        private const val ON = "checked"
        private const val OFF = "unchecked"
        private const val MAX_WAITS = 3
        private const val MAX_BACKS = 3
        private const val SAME_ROW_PX = 14

        private val NEGATIONS = listOf("don't", "dont", "do not", "skip", "leave", "never mind", "forget")
        private val POINTERS = listOf("that", "this", "it", "one")

        private val QUICK_SETTINGS = ToolCatalog.PRESS_KEY to mapOf<String, Any?>("key" to "quick_settings")
        private val HOME = ToolCatalog.PRESS_KEY to mapOf<String, Any?>("key" to "home")
        private val BACK = ToolCatalog.PRESS_KEY to mapOf<String, Any?>("key" to "back")
        private val OPEN_SETTINGS = ToolCatalog.OPEN_APP to mapOf<String, Any?>("name" to "Settings")

        private fun pause() = ToolCatalog.WAIT to mapOf<String, Any?>("ms" to 800)

        private fun tap(e: DemoScreen.Element) = ToolCatalog.TAP to mapOf<String, Any?>("x" to e.x, "y" to e.y)

        private fun shadeOpen(screen: DemoScreen) = "systemui" in screen.foreground.orEmpty()

        private fun searchBox(screen: DemoScreen): DemoScreen.Element? {
            val labelled = screen.elements.filter { "search" in it.text.lowercase() }
            return labelled.firstOrNull { it.has("clickable") || it.has("editable") } ?: labelled.firstOrNull()
        }

        /**
         * The on/off control for a setting: an element that reports a checked state and either
         * carries the label itself or sits on the same row as the nearest text that does.
         */
        internal fun toggle(screen: DemoScreen, aliases: List<String>): DemoScreen.Element? {
            val controls = screen.elements.filter { it.has(ON) || it.has(OFF) }
            fun named(e: DemoScreen.Element) = aliases.any { it in e.text.lowercase() }
            controls.firstOrNull(::named)?.let { return it }
            return screen.elements.filter(::named).flatMap { label ->
                controls.filter { kotlin.math.abs(it.y - label.y) <= SAME_ROW_PX }.map { it to kotlin.math.abs(it.x - label.x) }
            }.minByOrNull { it.second }?.first
        }
    }
}
