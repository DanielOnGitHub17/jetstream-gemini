package dev.jetstream.core

import dev.jetstream.core.agent.AgentLoop
import dev.jetstream.core.agent.ModelTurn
import dev.jetstream.core.agent.Part
import dev.jetstream.core.agent.PlanStatus
import dev.jetstream.core.agent.StopKind
import dev.jetstream.core.agent.ToolResult
import dev.jetstream.core.agent.UserTurn
import dev.jetstream.core.demo.PlanDemoSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PlanDemoSessionTest {
    private val session = PlanDemoSession(paceMs = 10)

    private fun screen(foreground: String, vararg lines: String) =
        "Screenshot 1344x840 px, foreground app $foreground. Element centres are in screenshot pixels.\n" +
            lines.joinToString("\n", prefix = "<screen_elements>\n", postfix = "\n</screen_elements>")

    private val home = screen("com.android.launcher", """text "Google" @ (700,400)""")

    private fun shade(rotate: String = "checked", extra: String = "") = screen(
        "com.android.systemui",
        """button @ (279,298) [clickable,unchecked]""",
        """text "Modes." @ (279,298)""",
        """button @ (187,382) [clickable,$rotate]""",
        """text "Auto-rotate screen" @ (187,382)""",
        """button @ (287,382) [clickable,unchecked]""",
        """text "Flashlight" @ (287,382)""",
        extra,
    )

    private val settings = screen("com.android.settings", """button @ (672,71) [clickable]""", """text "Search Settings" @ (153,71)""")
    private val searchOpen = screen("com.android.settings.intelligence", """input "Search settings" @ (668,63) [clickable,editable,focused]""")
    private fun results(state: String) = screen(
        "com.android.settings.intelligence",
        """input "dark theme" @ (668,63) [clickable,editable,focused]""",
        """switch "Dark theme" @ (1283,181) [clickable,$state]""",
        """text "Dark theme" @ (78,169)""",
    )

    private fun first(observation: String) = UserTurn(parts = listOf(Part.Text(PlanDemoSession.REQUEST), Part.Text(observation)))

    private fun after(reply: ModelTurn, observation: String, said: String? = null, notRun: Boolean = false) = UserTurn(
        toolResults = reply.toolCalls.mapIndexed { i, call ->
            val text = if (notRun) AgentLoop.SKIPPED_FOR_SPEECH else "Done."
            ToolResult(call.id, listOf(Part.Text(text)) + if (i == reply.toolCalls.lastIndex) listOf(Part.Text(observation)) else emptyList(), notRun)
        },
        parts = listOfNotNull(said?.let { Part.Text(AgentLoop.SPOKEN_PREFIX + it) }),
    )

    private fun ModelTurn.names() = toolCalls.map { it.name }
    private fun ModelTurn.acts() = toolCalls.filter { it.name != "update_plan" }.map { call -> call.name + call.input.values.joinToString(",", "(", ")") }
    private fun statuses() = session.plan.map { it.status }

    /** Walks the first goal through Quick Settings (no tile) and Settings search, ending on the home step. */
    private suspend fun darkThemeViaSearch(initial: String, afterTap: String): ModelTurn {
        var reply = session.send(first(home))
        assertEquals(listOf("update_plan", "press_key"), reply.names())
        reply = session.send(after(reply, shade()))
        assertTrue("falling back" in reply.text, reply.text)
        assertEquals(listOf("press_key(home)", "open_app(Settings)"), reply.acts())
        reply = session.send(after(reply, settings))
        assertEquals(listOf("tap(153,71)"), reply.acts())
        reply = session.send(after(reply, searchOpen))
        assertEquals(listOf("type_text(dark theme,true,false)"), reply.acts())
        reply = session.send(after(reply, results(initial)))
        if (initial == "unchecked") {
            assertEquals(listOf("tap(1283,181)"), reply.acts())
            reply = session.send(after(reply, afterTap))
        }
        return reply
    }

    @Test
    fun `falls back to Settings search when there is no tile, and only counts the change once the switch shows it`() = runTest {
        var reply = darkThemeViaSearch("unchecked", afterTap = results("unchecked"))
        assertEquals(listOf("wait(800)"), reply.acts(), "the switch still reads off, so look again before claiming success")
        assertEquals(PlanStatus.IN_PROGRESS, statuses()[0])

        reply = session.send(after(reply, results("checked")))
        assertTrue("is on now" in reply.text, reply.text)
        assertEquals(PlanStatus.DONE, statuses()[0])
        assertEquals(listOf("press_key(back)"), reply.acts())
    }

    @Test
    fun `a setting that is already on is left alone and reported as such`() = runTest {
        val reply = darkThemeViaSearch("checked", afterTap = "")
        assertTrue("already on" in reply.text, reply.text)
        assertEquals(PlanStatus.DONE, statuses()[0])
        assertTrue(reply.toolCalls.none { it.name == "tap" })
    }

    @Test
    fun `a spoken correction skips the goal in hand and the demo carries on with the next`() = runTest {
        var reply = darkThemeViaSearch("checked", afterTap = "")
        reply = session.send(after(reply, home))
        assertEquals(listOf("press_key(home)"), reply.acts())
        reply = session.send(after(reply, home))
        assertEquals(listOf(PlanStatus.DONE, PlanStatus.IN_PROGRESS, PlanStatus.PENDING), statuses())
        assertEquals(listOf("press_key(quick_settings)"), reply.acts())

        reply = session.send(after(reply, shade(), said = PlanDemoSession.INTERRUPTION))

        assertTrue(reply.text.startsWith("Okay, I'll leave Do Not Disturb alone."), reply.text)
        assertTrue("already on" in reply.text, "auto-rotate reads as on in the same shade: ${reply.text}")
        assertEquals(listOf(PlanStatus.DONE, PlanStatus.SKIPPED, PlanStatus.DONE), statuses())
        assertEquals(listOf("press_key(home)"), reply.acts(), "the Do Not Disturb tile was never tapped")

        val last = session.send(after(reply, home))
        assertEquals(StopKind.END_TURN, last.stop)
        assertTrue("Do Not Disturb: left alone, as you asked." in last.text, last.text)
        assertTrue(last.text.endsWith(PlanDemoSession.CLOSING))
    }

    @Test
    fun `a tile that is off is tapped and then checked`() = runTest {
        var reply = darkThemeViaSearch("checked", afterTap = "")
        reply = session.send(after(reply, home))
        reply = session.send(after(reply, home))
        reply = session.send(after(reply, shade(rotate = "unchecked"), said = "skip do not disturb"))
        assertEquals(listOf("tap(187,382)"), reply.acts())
        reply = session.send(after(reply, shade(rotate = "checked")))
        assertEquals(listOf(PlanStatus.DONE, PlanStatus.SKIPPED, PlanStatus.DONE), statuses())
        assertTrue("is on now" in reply.text, reply.text)
    }

    @Test
    fun `a remark can name a goal that has not started yet`() = runTest {
        var reply = session.send(first(home))
        reply = session.send(after(reply, shade(), said = "actually leave the auto-rotate one"))
        assertEquals(listOf(PlanStatus.IN_PROGRESS, PlanStatus.PENDING, PlanStatus.SKIPPED), statuses())
        assertTrue(reply.text.startsWith("Okay, I'll leave auto-rotate alone."), reply.text)
        assertEquals(listOf("press_key(home)", "open_app(Settings)"), reply.acts(), "the goal in hand continues")
    }

    @Test
    fun `talk that is not a correction changes nothing, and actions it displaced are sent again`() = runTest {
        val opening = session.send(first(home))
        val reply = session.send(after(opening, home, said = "what do you want for dinner", notRun = true))
        assertEquals(listOf(PlanStatus.IN_PROGRESS, PlanStatus.PENDING, PlanStatus.PENDING), statuses())
        assertEquals(opening.acts(), reply.acts())
        assertEquals(opening.names(), reply.names())

        val asked = session.send(after(reply, shade(), said = "turn on do not disturb too please"))
        assertEquals(PlanStatus.PENDING, statuses()[1], "the words do not disturb are not a refusal")
        assertTrue("falling back" in asked.text)
    }

    @Test
    fun `a request cancelled before it answered leaves the script where it was`() = runTest {
        val cancelled = async { session.send(first(home)) }
        advanceTimeBy(5)
        cancelled.cancelAndJoin()
        assertEquals(listOf(PlanStatus.PENDING, PlanStatus.PENDING, PlanStatus.PENDING), statuses())

        val reply = session.send(first(home))
        assertEquals(listOf("update_plan", "press_key"), reply.names())
    }
}
