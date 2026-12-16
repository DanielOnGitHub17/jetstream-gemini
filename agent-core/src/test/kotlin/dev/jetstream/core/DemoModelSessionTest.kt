package dev.jetstream.core

import dev.jetstream.core.agent.AgentConfig
import dev.jetstream.core.agent.AgentEvent
import dev.jetstream.core.agent.AgentLoop
import dev.jetstream.core.agent.AgentOutcome
import dev.jetstream.core.agent.Part
import dev.jetstream.core.agent.UserTurn
import dev.jetstream.core.demo.DemoModelSession
import dev.jetstream.core.demo.DemoScreen
import dev.jetstream.core.device.UiElement
import dev.jetstream.core.gesture.Bounds
import dev.jetstream.core.screen.Size
import dev.jetstream.core.tools.ToolCall
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DemoModelSessionTest {
    private fun element(text: String, left: Float, top: Float, right: Float, bottom: Float, role: String = "text") =
        UiElement(role, text, Bounds(left, top, right, bottom))

    private fun settings(display: Size): List<UiElement> {
        val w = display.width.toFloat()
        val h = display.height.toFloat()
        return listOf(
            element("Search Settings", w * 0.1f, h * 0.1f, w * 0.9f, h * 0.16f, "button").copy(clickable = true),
            element("", 0f, h * 0.2f, w, h, "list").copy(scrollable = true),
            element("Display", 0f, h * 0.3f, w, h * 0.36f).copy(clickable = true),
        )
    }

    private fun results(display: Size): List<UiElement> {
        val w = display.width.toFloat()
        val h = display.height.toFloat()
        return listOf(
            element("dark", 0f, 0f, w, h * 0.08f, "input").copy(editable = true, focused = true),
            element("Dark theme", 0f, h * 0.1f, w, h * 0.16f).copy(clickable = true),
            element("Extra dim, darker screen", 0f, h * 0.2f, w, h * 0.26f).copy(clickable = true),
        )
    }

    /** Runs the demo against a fake whose screen changes the way Settings does. */
    private fun runDemo(
        device: FakeDeviceController,
        afterTap: List<UiElement>?,
        afterBack: List<UiElement>? = null,
        onCall: (ToolCall) -> Unit = {},
    ): Pair<AgentOutcome, List<String>> = runBlocking {
        val calls = mutableListOf<String>()
        val loop = AgentLoop(device, DemoModelSession(paceMs = 0), AgentConfig(settleMs = 0)) { event ->
            if (event is AgentEvent.ToolFinished) {
                calls += event.call.name + (event.call.input["key"]?.let { ":$it" } ?: "")
                if (event.call.name == "tap" && afterTap != null) device.elements = afterTap
                if (event.call.input["key"] == "back" && afterBack != null) device.elements = afterBack
                onCall(event.call)
            }
        }
        loop.run(DemoModelSession.REQUEST) to calls
    }

    private fun onSettings(display: Size) =
        FakeDeviceController(display = display, foreground = "com.android.settings", elements = settings(display))

    @Test
    fun `the demo finds its targets on a tablet and on a phone`() {
        for (display in listOf(Size(2560, 1600), Size(1080, 2400))) {
            val device = onSettings(display)
            val (outcome, calls) = runDemo(device, afterTap = results(display), afterBack = settings(display))

            assertEquals(AgentOutcome.Completed(DemoModelSession.CLOSING), outcome)
            assertEquals(
                listOf("open_app", "swipe", "swipe", "tap", "type_text", "wait", "press_key:back", "press_key:home"),
                calls,
                "display $display",
            )
            assertTrue("setText:dark:true" in device.log)

            val search = device.gestures[2].strokes.single().points.first()
            assertEquals(display.width * 0.5f, search.x, display.width * 0.01f)
            assertEquals(display.height * 0.13f, search.y, display.height * 0.01f)
        }
    }

    @Test
    fun `back is pressed until the search field is gone`() {
        val display = Size(1080, 2400)
        var backs = 0
        val device = onSettings(display)
        val (_, calls) = runDemo(device, afterTap = results(display)) { call ->
            if (call.input["key"] == "back" && ++backs == 2) device.elements = settings(display)
        }
        assertEquals(listOf("press_key:back", "press_key:back", "press_key:home"), calls.takeLast(3))
    }

    @Test
    fun `without a search box it gives up politely and goes home`() {
        val display = Size(1080, 2400)
        val device = FakeDeviceController(display = display, foreground = "com.android.settings", elements = settings(display).drop(1))
        val (outcome, calls) = runDemo(device, afterTap = null)
        assertEquals(AgentOutcome.Completed(DemoModelSession.CLOSING), outcome)
        assertEquals(listOf("open_app", "press_key:back", "press_key:back", "press_key:back", "press_key:home"), calls)
    }

    @Test
    fun `it never swipes while a text field is on screen`() {
        val display = Size(1080, 2400)
        val device = FakeDeviceController(display = display, foreground = "com.android.settings", elements = results(display))
        val (_, calls) = runDemo(device, afterTap = results(display), afterBack = settings(display))
        assertEquals(listOf("open_app", "press_key:back", "swipe", "swipe", "tap", "type_text"), calls.take(6))
    }

    @Test
    fun `it reopens Settings once if going back left the app`() {
        val display = Size(1080, 2400)
        val device = FakeDeviceController(display = display, foreground = "com.android.settings", elements = results(display))
        val (_, calls) = runDemo(device, afterTap = null) { call ->
            if (call.input["key"] == "back") {
                device.foreground = "com.android.launcher"
                device.elements = emptyList()
            }
        }
        assertEquals(listOf("open_app", "press_key:back", "open_app"), calls.take(3))
        assertEquals("press_key:home", calls.last())
    }

    @Test
    fun `it taps an unfocused field before typing and never types into a password field`() {
        val display = Size(1080, 2400)
        val unfocused = results(display).map { if (it.editable) it.copy(focused = false) else it }
        val (_, calls) = runDemo(onSettings(display), afterTap = unfocused, afterBack = settings(display))
        assertEquals(listOf("tap", "tap", "type_text"), calls.subList(3, 6))

        val password = results(display).map { if (it.editable) it.copy(password = true) else it }
        val (_, guarded) = runDemo(onSettings(display), afterTap = password, afterBack = settings(display))
        assertTrue(guarded.none { it == "type_text" })
    }

    @Test
    fun `it waits for a search field that is slow to appear, but not forever`() {
        val display = Size(1080, 2400)
        val device = onSettings(display)
        var waits = 0
        val (_, calls) = runDemo(device, afterTap = null, afterBack = settings(display)) { call ->
            if (call.name == "wait" && ++waits == 2) device.elements = results(display)
        }
        assertEquals(listOf("tap", "wait", "wait", "type_text", "wait", "press_key:back", "press_key:home"), calls.drop(3))

        val (_, never) = runDemo(onSettings(display), afterTap = null)
        assertEquals(listOf("tap", "wait", "wait", "wait", "press_key:home"), never.drop(3))
    }

    @Test
    fun `a search label that is not itself clickable is still found`() {
        val display = Size(1080, 2400)
        val plain = settings(display).map { if (it.text.startsWith("Search")) it.copy(role = "text", clickable = false) else it }
        val device = FakeDeviceController(display = display, foreground = "com.android.settings", elements = plain)
        val (_, calls) = runDemo(device, afterTap = results(display), afterBack = plain)
        assertTrue("type_text" in calls)
    }

    @Test
    fun `the screen parser reads what the element formatter writes`() {
        val text = """
            Screenshot 1344x840 px, foreground app com.android.settings. Element centres are in screenshot pixels.
            <screen_elements>
            button "Search 'Settings'" @ (672,109) [clickable]
            list @ (672,504) [scrollable]
            input "dark" @ (10,20) [clickable,editable,focused]
            </screen_elements>
        """.trimIndent()
        val screen = assertNotNull(DemoScreen.parse(UserTurn(parts = listOf(Part.Image(byteArrayOf(1)), Part.Text(text)))))
        assertEquals(1344 to 840, screen.width to screen.height)
        assertEquals("com.android.settings", screen.foreground)
        assertEquals(3, screen.elements.size)
        assertEquals("Search 'Settings'", screen.elements[0].text)
        assertEquals("", screen.elements[1].text)
        assertEquals(setOf("clickable", "editable", "focused"), screen.elements[2].flags)
        assertNull(DemoScreen.parse(UserTurn(parts = listOf(Part.Text("Screen not captured: protected app")))))
    }
}
