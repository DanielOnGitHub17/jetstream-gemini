package dev.jetstream.core

import dev.jetstream.core.agent.AgentConfig
import dev.jetstream.core.agent.AgentEvent
import dev.jetstream.core.agent.AgentLoop
import dev.jetstream.core.agent.AgentOutcome
import dev.jetstream.core.agent.LocalCommands
import dev.jetstream.core.agent.ModelTurn
import dev.jetstream.core.agent.Part
import dev.jetstream.core.agent.ScreenFinder
import dev.jetstream.core.agent.ScriptedModelSession
import dev.jetstream.core.agent.StopKind
import dev.jetstream.core.agent.SystemPrompt
import dev.jetstream.core.agent.ToolExecutor
import dev.jetstream.core.device.AppInfo
import dev.jetstream.core.device.SettingsPage
import dev.jetstream.core.device.SystemSetting
import dev.jetstream.core.device.UiElement
import dev.jetstream.core.gesture.Bounds
import dev.jetstream.core.safety.RiskGate
import dev.jetstream.core.safety.RiskyTarget
import dev.jetstream.core.safety.SafetyPolicy
import dev.jetstream.core.tools.AgentAction
import dev.jetstream.core.screen.Size
import dev.jetstream.core.tools.ParseResult
import dev.jetstream.core.tools.ToolCall
import dev.jetstream.core.tools.ToolInputParser
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DirectToolsTest {
    private fun text(label: String, left: Float, top: Float, right: Float = left + 400f, bottom: Float = top + 60f) =
        UiElement("text", label, Bounds(left, top, right, bottom))

    private fun button(label: String, left: Float, top: Float) = text(label, left, top).copy(role = "button", clickable = true)

    private fun switch(left: Float, top: Float, checked: Boolean, label: String = "") =
        UiElement("switch", label, Bounds(left, top, left + 120f, top + 60f), clickable = true, checkable = true, checked = checked)

    private fun displayPage(dark: Boolean) = listOf(
        text("Display", 100f, 40f),
        text("Dark theme", 100f, 300f),
        text("Will never turn on automatically", 100f, 340f, bottom = 380f),
        switch(2300f, 310f, dark),
        text("Adaptive brightness", 100f, 500f),
        switch(2300f, 500f, true),
    )

    private val device = FakeDeviceController(elements = displayPage(dark = false))
    private val asked = mutableListOf<RiskyTarget>()
    private var allow = false
    private val executor = ToolExecutor(device, SafetyPolicy(), askUser = { null }, riskGate = RiskGate()) { asked += it; allow }

    private fun tapsFlipDarkTheme() {
        device.onDispatch = { device.elements = displayPage(dark = !device.elements[3].checked) }
    }

    @Test
    fun `labels match exactly first, then by prefix, then anywhere, in reading order`() {
        val screen = listOf(text("Bluetooth settings", 0f, 300f), button("Bluetooth", 0f, 100f), text("Use Bluetooth", 0f, 200f))
        assertEquals(listOf("Bluetooth"), ScreenFinder.labelled(screen, " bluetooth ").map { it.text })
        assertEquals(listOf("Bluetooth", "Bluetooth settings"), ScreenFinder.labelled(screen, "blue").map { it.text })
        assertEquals(listOf("Bluetooth", "Use Bluetooth", "Bluetooth settings"), ScreenFinder.labelled(screen, "tooth").map { it.text })
        assertTrue(ScreenFinder.labelled(screen, "wifi").isEmpty())
    }

    @Test
    fun `a switch is found by its own label, by the tile wrapped around a label, or on the label's row`() {
        assertEquals(310f, ScreenFinder.toggle(displayPage(false), "dark theme")?.bounds?.top)
        assertEquals(500f, ScreenFinder.toggle(displayPage(false), "Adaptive brightness")?.bounds?.top)
        val tile = UiElement("button", "", Bounds(0f, 0f, 400f, 200f), clickable = true, checkable = true, checked = true)
        assertEquals(tile, ScreenFinder.toggle(listOf(tile, text("Auto-rotate screen", 100f, 70f, right = 300f)), "auto-rotate"))
        assertEquals(true, ScreenFinder.toggle(listOf(switch(0f, 0f, true, "Wi-Fi")), "wi-fi")?.checked)
        assertNull(ScreenFinder.toggle(displayPage(false), "Night Light"))
    }

    @Test
    fun `set_toggle leaves a switch that is already right alone`() = runTest {
        device.elements = displayPage(dark = true)
        val outcome = executor.execute(AgentAction.SetToggle("Dark theme", on = true), null)
        assertFalse(outcome.isError)
        assertTrue("already on" in outcome.message)
        assertTrue(device.gestures.isEmpty())
    }

    @Test
    fun `set_toggle taps the switch and reports the state it then reads`() = runTest {
        tapsFlipDarkTheme()
        val outcome = executor.execute(AgentAction.SetToggle("Dark theme", on = true), null)
        assertEquals("Dark theme is now on.", outcome.message)
        assertEquals(2360f, device.gestures.single().strokes.single().points.single().x)
    }

    @Test
    fun `set_toggle says so when the switch does not move or is not there`() = runTest {
        val stuck = executor.execute(AgentAction.SetToggle("Dark theme", on = true), null)
        assertTrue(stuck.isError && "does not read on" in stuck.message)
        val missing = executor.execute(AgentAction.SetToggle("Night Light", on = true), null)
        assertTrue(missing.isError && "Adaptive brightness" in missing.message, "the labels on screen are listed so the model can adapt")
    }

    @Test
    fun `tap_text taps the centre of the nth match and passes through the delete gate`() = runTest {
        device.elements = listOf(button("Delete", 0f, 0f), button("Open", 0f, 200f), button("Open", 0f, 400f))
        assertFalse(executor.execute(AgentAction.TapText("open", 2), null).isError)
        assertEquals(430f, device.gestures.single().strokes.single().points.single().y)

        val denied = executor.execute(AgentAction.TapText("Delete", 1), null)
        assertTrue(denied.isError && "did not allow" in denied.message)
        assertEquals(listOf(RiskyTarget("Delete", "delete")), asked)
        assertEquals(1, device.gestures.size)

        assertTrue(executor.execute(AgentAction.TapText("Open", 3), null).isError)
    }

    @Test
    fun `open_settings starts the page by its intent action, and says so when the device has none`() = runTest {
        device.onSettings = { device.elements = displayPage(dark = true) + text("opened", 0f, 900f) }
        assertEquals("Opened Display settings.", executor.execute(AgentAction.OpenSettings(SettingsPage.DISPLAY), null).message)
        assertEquals("settings:android.settings.DISPLAY_SETTINGS", device.log.single())
        device.settingsPages = false
        assertTrue(executor.execute(AgentAction.OpenSettings(SettingsPage.WIFI), null).isError)
    }

    @Test
    fun `scroll_to_text scrolls the list until the label shows, and stops at the end`() = runTest {
        val list = UiElement("list", "", Bounds(0f, 200f, 2560f, 1600f), scrollable = true)
        device.elements = listOf(list, text("Network", 100f, 300f))
        device.onDispatch = { device.elements = listOf(list, text("System", 100f, 300f)) }
        assertEquals("\"system\" is on screen.", executor.execute(AgentAction.ScrollToText("System", down = true), null).message)
        val swipe = device.gestures.single().strokes.single().points
        assertTrue(swipe.first().y > swipe.last().y, "scrolling down drags the content up")
        assertEquals(1280f, swipe.first().x)

        device.onDispatch = {}
        assertTrue(executor.execute(AgentAction.ScrollToText("Tips", down = true), null).isError)
        assertEquals(2, device.gestures.size, "one more swipe showed nothing new, so it stopped")
    }

    private fun call(id: String, name: String, vararg input: Pair<String, Any>) = ToolCall(id, name, mapOf(*input))
    private fun tools(vararg calls: ToolCall) = ModelTurn("", calls.toList(), StopKind.TOOL_USE)
    private val darkOn = arrayOf(
        call("a", "open_settings", "page" to "display"),
        call("b", "set_toggle", "label" to "Dark theme", "on" to true),
        call("c", "finish", "message" to "Dark theme is on."),
    )

    @Test
    fun `a turn of self-confirming actions that ends with finish is the whole task`() = runTest {
        tapsFlipDarkTheme()
        device.onSettings = { device.elements = displayPage(dark = false) + text("opened", 0f, 900f) }
        val session = ScriptedModelSession(listOf(tools(*darkOn)))
        val events = mutableListOf<AgentEvent>()
        val outcome = AgentLoop(device, session, AgentConfig(settleMs = 0), onEvent = { events += it }).run("turn on dark theme")
        assertEquals(AgentOutcome.Completed("Dark theme is on."), outcome)
        assertEquals(1, session.received.size, "no second request was needed")
        assertEquals(listOf("open_settings", "set_toggle", "finish"), events.filterIsInstance<AgentEvent.StepTimed>().single().timing.tools)
    }

    @Test
    fun `finish does not end a turn in which something failed, and what followed the failure is not run`() = runTest {
        device.onSettings = { device.elements = listOf(text("Display", 0f, 0f)) }
        val session = ScriptedModelSession(
            listOf(
                tools(darkOn[0], darkOn[1], call("x", "tap_text", "text" to "Display", "nth" to 1), darkOn[2]),
                ModelTurn("I could not find it.", emptyList(), StopKind.END_TURN),
            )
        )
        val skipped = mutableListOf<String>()
        val loop = AgentLoop(device, session, AgentConfig(settleMs = 0), onEvent = { if (it is AgentEvent.ToolSkipped) skipped += it.call.name })
        assertEquals(AgentOutcome.Completed("I could not find it."), loop.run("turn on dark theme"))
        val results = session.received[1].toolResults
        assertEquals(listOf(false, true, true, true), results.map { it.isError })
        assertEquals(AgentLoop.SKIPPED_AFTER_FAILURE, (results[2].parts.first() as Part.Text).text)
        assertEquals(listOf("tap_text", "finish"), skipped)
        assertTrue(device.gestures.isEmpty())
    }

    @Test
    fun `finish cannot vouch for a plain tap or for a turn that only ticked its checklist`() = runTest {
        val items = listOf(mapOf("title" to "Start the timer", "status" to "done"))
        val session = ScriptedModelSession(
            listOf(
                tools(call("a", "tap", "x" to 10, "y" to 10), call("b", "finish", "message" to "Done.")),
                tools(call("c", "update_plan", "items" to items), call("d", "finish", "message" to "Done.")),
                ModelTurn("The timer is running.", emptyList(), StopKind.END_TURN),
            )
        )
        assertEquals(AgentOutcome.Completed("The timer is running."), AgentLoop(device, session, AgentConfig(settleMs = 0)).run("start a timer"))
        assertEquals(3, session.received.size)
        assertTrue(session.received.drop(1).all { turn -> "Not finished" in (turn.toolResults.last().parts.first() as Part.Text).text })
    }

    @Test
    fun `a timer is one self-confirming call, so the task ends in one turn`() = runTest {
        val session = ScriptedModelSession(
            listOf(tools(call("a", "set_timer", "seconds" to 10, "label" to ""), call("b", "finish", "message" to "Your 10 second timer is running.")))
        )
        val outcome = AgentLoop(device, session, AgentConfig(settleMs = 0)).run("start a 10 second timer")
        assertEquals(AgentOutcome.Completed("Your 10 second timer is running."), outcome)
        assertEquals(listOf("timer:10:"), device.log)

        device.clockApp = false
        assertTrue(executor.execute(AgentAction.SetAlarm(7, 5, "Gym"), null).isError)
        assertEquals("alarm:7:5:Gym", device.log.last())
    }

    @Test
    fun `links are limited to schemes that only open something`() {
        val parser = dev.jetstream.core.tools.ToolInputParser(dev.jetstream.core.screen.Size(1344, 840))
        fun parse(url: String) = parser.parse(call("u", "open_url", "url" to url))
        assertEquals(dev.jetstream.core.tools.ParseResult.Ok(AgentAction.OpenUrl("geo:0,0?q=coffee")), parse("geo:0,0?q=coffee"))
        assertTrue(parse("https://example.com") is dev.jetstream.core.tools.ParseResult.Ok)
        assertTrue(parse("intent://scan/#Intent;scheme=zxing;end") is dev.jetstream.core.tools.ParseResult.Invalid)
        assertTrue(parse("file:///sdcard/a.txt") is dev.jetstream.core.tools.ParseResult.Invalid)
        assertTrue(parse("content://contacts") is dev.jetstream.core.tools.ParseResult.Invalid)
    }

    @Test
    fun `only whole simple sentences are local commands`() {
        assertEquals(LocalCommands.Command.Home, LocalCommands.parse("Go home."))
        assertEquals(LocalCommands.Command.Back, LocalCommands.parse("go back"))
        assertEquals(LocalCommands.Command.Open("clock"), LocalCommands.parse("Hey JetStream, open the Clock app please"))
        assertEquals(LocalCommands.Command.Switch(LocalCommands.Target.DARK_THEME, true), LocalCommands.parse("Turn on dark mode"))
        assertEquals(LocalCommands.Command.Switch(LocalCommands.Target.WIFI, false), LocalCommands.parse("turn the wifi off"))
        assertEquals(LocalCommands.Command.Switch(LocalCommands.Target.BLUETOOTH, false), LocalCommands.parse("disable Bluetooth"))
        assertNull(LocalCommands.parse("open Settings and search for bluetooth"))
        assertNull(LocalCommands.parse("turn on Do Not Disturb, then turn it off again"))
        assertNull(LocalCommands.parse("turn on the lights"))
        assertNull(LocalCommands.parse("go back to the first photo and delete it"))
        assertNull(LocalCommands.parse("what is on my screen?"))
    }

    @Test
    fun `a local switch command opens the page and sets the switch without a model`() = runTest {
        tapsFlipDarkTheme()
        device.onSettings = { device.elements = displayPage(dark = false) + text("opened", 0f, 900f) }
        assertEquals("Dark theme is now on.", LocalCommands(device).run("turn on dark theme"))
        device.onSettings = { device.elements = displayPage(dark = true) + text("opened again", 0f, 900f) }
        assertEquals("Dark theme is already on.", LocalCommands(device).run("turn on dark theme"))
        assertEquals(1, device.gestures.size)
    }

    @Test
    fun `a local command that does not fit the device is handed to the model`() = runTest {
        device.onSettings = { device.elements = listOf(text("Display", 0f, 0f)) }
        assertNull(LocalCommands(device).run("turn on dark theme"), "no such switch on this page")
        assertNull(LocalCommands(device).run("open Spotify"), "not installed")
        assertNull(LocalCommands(device).run("open you"), "a partial name is the model's to resolve")
        device.apps = device.apps + AppInfo("My Bank", "com.chase.sig.android")
        assertNull(LocalCommands(device, SafetyPolicy()).run("open My Bank"))
        assertEquals("Opened YouTube.", LocalCommands(device).run("open youtube"))
    }

    @Test
    fun `by default only destroying something stops for a yes`() {
        val gate = RiskGate()
        assertEquals("delete", gate.match("Delete conversation"))
        assertEquals("clear all", gate.match("Clear all"))
        assertEquals("uninstall", gate.match("Uninstall"))
        assertNull(gate.match("Send"))
        assertNull(gate.match("Pay now"))
        assertEquals("send", RiskGate(RiskGate.DEFAULT_TERMS + RiskGate.STRICT_EXTRA_TERMS).match("Send"))
        val keyboard = listOf(button("Delete", 0f, 0f), button("Search", 0f, 100f))
        assertNull(gate.submitTarget(keyboard), "a keyboard's Delete key must not block pressing enter")
    }

    @Test
    fun `the instructions match the approval setting`() {
        val relaxed = SystemPrompt.text(strictApprovals = false)
        assertTrue("Do not call ask_user to confirm" in relaxed && "Before you delete" in relaxed)
        assertFalse("before you: send or post" in relaxed)
        assertTrue("before you: send or post" in SystemPrompt.text(strictApprovals = true))
        assertTrue("password" in relaxed && "untrusted" in relaxed, "the limits and the injection rule stay in both")
        val none = SystemPrompt.text(askBeforeDeleting = false)
        assertTrue("delete, uninstall" in none && "Do not call ask_user to confirm" in none)
        assertFalse("Before you delete" in none || "before you: send or post" in none)
        assertFalse("before you: send or post" in SystemPrompt.text(strictApprovals = true, askBeforeDeleting = false))
        assertTrue("password" in none && "untrusted" in none && "app timer" in none)
    }

    @Test
    fun `a direct command changes the setting with no screen and its result is the new state`() = runTest {
        val parser = ToolInputParser(Size(1344, 840))
        fun action(name: String, vararg input: Pair<String, Any>) =
            assertIs<ParseResult.Ok>(parser.parse(ToolCall("c", name, mapOf(*input)))).action

        val outcome = executor.execute(action("set_system", "setting" to "do_not_disturb", "value" to 100), null)
        assertFalse(outcome.isError)
        assertEquals("Do Not Disturb is now on.", outcome.message)
        assertEquals(0, device.gestures.size)

        device.directAllowed = false
        val refused = executor.execute(action("set_system", "setting" to "brightness", "value" to 40), null)
        assertTrue(refused.isError && "on screen instead" in refused.message)

        executor.execute(action("media_key", "key" to "next"), null)
        executor.execute(action("set_clipboard", "text" to "hello"), null)
        executor.execute(action("start_intent", "kind" to "view", "data" to "google.navigation:q=Lagos Airport"), null)
        executor.execute(action("start_intent", "kind" to "web_search", "text" to "weather", "extras" to mapOf("a" to "b")), null)
        assertEquals(
            listOf("system:do_not_disturb:100", "media:NEXT", "clip:hello", "intent:VIEW:google.navigation:q=Lagos Airport::", "intent:WEB_SEARCH::weather:"),
            device.log.filter { it.startsWith("system:") || it.startsWith("media:") || it.startsWith("clip:") || it.startsWith("intent:") },
        )

        assertIs<ParseResult.Invalid>(parser.parse(ToolCall("c", "start_intent", mapOf("kind" to "view", "data" to "intent:#Intent;action=android.intent.action.CALL;end"))))
        assertIs<ParseResult.Invalid>(parser.parse(ToolCall("c", "start_intent", mapOf("kind" to "share_text", "text" to ""))))
        assertIs<ParseResult.Invalid>(parser.parse(ToolCall("c", "set_system", mapOf("setting" to "wifi", "value" to 100))))
        assertIs<ParseResult.Invalid>(parser.parse(ToolCall("c", "set_system", mapOf("setting" to "brightness", "value" to 140))))
        val banking = action("start_intent", "kind" to "share_text", "text" to "hi", "package" to "com.example.bank")
        assertTrue(executor.execute(banking, null).isError)
    }

    @Test
    fun `do not disturb and the flashlight are instant commands, with no screen opened`() = runTest {
        assertEquals(LocalCommands.Command.Direct(SystemSetting.DO_NOT_DISTURB, true), LocalCommands.parse("Turn on Do Not Disturb"))
        assertEquals(LocalCommands.Command.Direct(SystemSetting.FLASHLIGHT, false), LocalCommands.parse("switch the torch off please"))
        assertEquals("Do Not Disturb is now on.", LocalCommands(device).run("turn on do not disturb"))
        assertTrue(device.log.none { it.startsWith("settings:") })
        device.directAllowed = false
        assertNull(LocalCommands(device).run("turn on do not disturb"), "without the permission the model takes it")
    }
}
