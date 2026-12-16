package dev.jetstream.core.demo

import dev.jetstream.core.agent.ModelSession
import dev.jetstream.core.agent.ModelTurn
import dev.jetstream.core.agent.Part
import dev.jetstream.core.agent.StopKind
import dev.jetstream.core.agent.UserTurn
import dev.jetstream.core.tools.ToolCall
import dev.jetstream.core.tools.ToolCatalog
import kotlinx.coroutines.delay

/** What the demo read from one observation: the same text a model would be given. */
class DemoScreen(val width: Int, val height: Int, val foreground: String?, val elements: List<Element>) {
    data class Element(val role: String, val text: String, val x: Int, val y: Int, val flags: Set<String>) {
        fun has(flag: String) = flag in flags
    }

    fun first(predicate: (Element) -> Boolean): Element? = elements.firstOrNull(predicate)

    companion object {
        private val HEADER = Regex("""Screenshot (\d+)x(\d+) px""")
        private val FOREGROUND = Regex("""foreground app (\S+)\. Element""")
        private val LINE = Regex("""^(\S+)(?: "(.*)")? @ \((\d+),(\d+)\)(?: \[(.*)])?$""")

        /** Null when the turn carries no screenshot, for example while a protected app is in front. */
        fun parse(turn: UserTurn): DemoScreen? {
            val text = (turn.toolResults.flatMap { it.parts } + turn.parts)
                .filterIsInstance<Part.Text>()
                .lastOrNull { HEADER.containsMatchIn(it.text) }?.text ?: return null
            val (width, height) = HEADER.find(text)!!.destructured
            val elements = text.lineSequence().mapNotNull { LINE.matchEntire(it.trim()) }.map { m ->
                Element(
                    role = m.groupValues[1],
                    text = m.groupValues[2],
                    x = m.groupValues[3].toInt(),
                    y = m.groupValues[4].toInt(),
                    flags = m.groupValues[5].split(',').filter { it.isNotEmpty() }.toSet(),
                )
            }.toList()
            return DemoScreen(width.toInt(), height.toInt(), FOREGROUND.find(text)?.groupValues?.get(1), elements)
        }
    }
}

/**
 * A scripted stand-in for the model, so the app can show itself working without an API key.
 * There is no AI here: the steps are fixed. What is real is everything below it, because each
 * step reads the same screenshot description a model would get and answers with ordinary tool
 * calls, located from the live element list and never from hard-coded pixels.
 */
class DemoModelSession(private val paceMs: Long = 900) : ModelSession {
    private enum class Phase { OPEN, REACH_FIRST_PAGE, SCROLL_DOWN, SCROLL_UP, TAP_SEARCH, TYPE, SETTLE, REPORT, LEAVE_SEARCH, HOME, DONE }

    private class Reply(val say: String, vararg val calls: Pair<String, Map<String, Any?>>)

    private var phase = Phase.OPEN
    private var calls = 0
    private var backs = 0
    private var reopened = false
    private var waitsForField = 0

    override suspend fun send(turn: UserTurn, onText: (String) -> Unit): ModelTurn {
        // Nothing is decided before this delay, so a request cancelled because the user spoke leaves no trace.
        delay(paceMs)
        val screen = DemoScreen.parse(turn)
        while (phase != Phase.DONE) {
            val reply = act(screen) ?: continue
            onText(reply.say)
            return ModelTurn(
                text = reply.say,
                toolCalls = reply.calls.map { (name, input) -> ToolCall("demo-${++calls}", name, input) },
                stop = StopKind.TOOL_USE,
            )
        }
        onText(CLOSING)
        return ModelTurn(CLOSING, emptyList(), StopKind.END_TURN)
    }

    /** One step of the script: a reply to send, or null after moving on to the next phase. */
    private fun act(screen: DemoScreen?): Reply? = when (phase) {
        Phase.OPEN -> {
            phase = Phase.REACH_FIRST_PAGE
            Reply("This is a scripted demo, with no AI model involved. First, Settings.", OPEN_SETTINGS)
        }
        // Settings reopens wherever it was left, and only its first page has the search box.
        Phase.REACH_FIRST_PAGE -> when {
            screen == null -> skipTo(Phase.HOME)
            onFirstPage(screen) -> skipTo(Phase.SCROLL_DOWN)
            "settings" !in screen.foreground.orEmpty() && !reopened -> {
                reopened = true
                Reply("That left Settings, so I'm opening it again.", OPEN_SETTINGS)
            }
            backs++ < MAX_BACKS -> Reply("Settings was left on another page, so I'm going back.", BACK)
            else -> skipTo(Phase.HOME)
        }
        Phase.SCROLL_DOWN -> {
            phase = Phase.SCROLL_UP
            screen?.let { Reply("Scrolling down the list.", scroll(it, up = true)) }
        }
        Phase.SCROLL_UP -> {
            phase = Phase.TAP_SEARCH
            screen?.let { Reply("And back to the top.", scroll(it, up = false)) }
        }
        Phase.TAP_SEARCH -> {
            val box = screen?.let(::searchBox)
            phase = if (box == null) Phase.HOME else Phase.TYPE
            box?.let { Reply("I found the search box by reading the screen. Tapping it.", tap(it)) }
        }
        Phase.TYPE -> {
            val field = screen?.first { it.has("editable") && !it.has("password") }
            when {
                // The search screen can take longer to open than the loop waits before looking again.
                field == null && screen?.elements.orEmpty().none { it.has("password") } && waitsForField++ < MAX_FIELD_WAITS ->
                    Reply("Waiting for search to open.", ToolCatalog.WAIT to mapOf("ms" to 1000))
                field == null -> skipTo(Phase.LEAVE_SEARCH)
                else -> {
                    phase = Phase.SETTLE
                    if (field.has("focused")) Reply("Typing \"$QUERY\".", TYPE_QUERY) else Reply("Typing \"$QUERY\".", tap(field), TYPE_QUERY)
                }
            }
        }
        Phase.SETTLE -> {
            phase = Phase.REPORT
            Reply("Giving the results a moment.", ToolCatalog.WAIT to mapOf("ms" to 1200))
        }
        Phase.REPORT -> {
            phase = Phase.LEAVE_SEARCH
            backs = 0
            val matches = screen?.elements.orEmpty().count { QUERY in it.text.lowercase() && !it.has("editable") }
            val seen = when (matches) {
                0 -> "I don't see a result yet."
                1 -> "I can see one entry that mentions $QUERY."
                else -> "I can see $matches entries that mention $QUERY."
            }
            Reply("$seen Closing search.", BACK)
        }
        // The first back only hides the keyboard, so keep going until the field is gone.
        Phase.LEAVE_SEARCH ->
            if (screen != null && screen.elements.any { it.has("editable") } && backs++ < MAX_BACKS) Reply("Leaving search.", BACK)
            else skipTo(Phase.HOME)
        Phase.HOME -> {
            phase = Phase.DONE
            Reply("Going home.", ToolCatalog.PRESS_KEY to mapOf("key" to "home"))
        }
        Phase.DONE -> null
    }

    private fun skipTo(next: Phase): Reply? {
        phase = next
        return null
    }

    companion object {
        const val REQUEST = "Show me the scripted demo."
        const val QUERY = "dark"
        const val CLOSING =
            "That was the scripted demo. Add an Anthropic API key and Claude decides the steps itself from what you ask."
        private const val MAX_BACKS = 3
        private const val MAX_FIELD_WAITS = 3

        private val OPEN_SETTINGS = ToolCatalog.OPEN_APP to mapOf<String, Any?>("name" to "Settings")
        private val BACK = ToolCatalog.PRESS_KEY to mapOf<String, Any?>("key" to "back")
        private val TYPE_QUERY = ToolCatalog.TYPE_TEXT to mapOf<String, Any?>("text" to QUERY, "replace" to true, "submit" to false)

        /** A swipe over an open keyboard would glide-type, so scrolling only happens here. */
        private fun onFirstPage(screen: DemoScreen) =
            searchBox(screen) != null && screen.elements.none { it.has("editable") }

        /** The label is often a plain text view inside a clickable box, so an unclickable match will do. */
        private fun searchBox(screen: DemoScreen): DemoScreen.Element? {
            val labelled = screen.elements.filter { "search" in it.text.lowercase() }
            return labelled.firstOrNull { it.has("clickable") || it.has("editable") } ?: labelled.firstOrNull()
        }

        private fun scroll(screen: DemoScreen, up: Boolean): Pair<String, Map<String, Any?>> {
            val x = screen.first { it.has("scrollable") }?.x ?: (screen.width / 2)
            val low = (screen.height * 0.72).toInt()
            val high = (screen.height * 0.30).toInt()
            return ToolCatalog.SWIPE to mapOf(
                "x1" to x, "y1" to if (up) low else high, "x2" to x, "y2" to if (up) high else low, "duration_ms" to 350,
            )
        }

        private fun tap(e: DemoScreen.Element) = ToolCatalog.TAP to mapOf<String, Any?>("x" to e.x, "y" to e.y)
    }
}
