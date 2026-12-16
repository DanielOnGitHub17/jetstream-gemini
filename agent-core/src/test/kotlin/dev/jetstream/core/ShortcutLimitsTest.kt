package dev.jetstream.core

import dev.jetstream.core.agent.AgentConfig
import dev.jetstream.core.agent.AgentEvent
import dev.jetstream.core.agent.AgentLoop
import dev.jetstream.core.agent.AgentOutcome
import dev.jetstream.core.agent.ModelErrorKind
import dev.jetstream.core.agent.ModelException
import dev.jetstream.core.agent.ModelSession
import dev.jetstream.core.agent.ModelTurn
import dev.jetstream.core.agent.Part
import dev.jetstream.core.agent.ShortcutRules
import dev.jetstream.core.agent.Shortcuts
import dev.jetstream.core.agent.StopKind
import dev.jetstream.core.agent.UserTurn
import dev.jetstream.core.device.AppInfo
import dev.jetstream.core.device.DeviceController
import dev.jetstream.core.device.DirectResult
import dev.jetstream.core.device.GlobalAction
import dev.jetstream.core.device.MediaKey
import dev.jetstream.core.device.PixelArea
import dev.jetstream.core.device.Screenshot
import dev.jetstream.core.device.SetTextResult
import dev.jetstream.core.device.SystemSetting
import dev.jetstream.core.device.UiElement
import dev.jetstream.core.gesture.Bounds
import dev.jetstream.core.gesture.Gesture
import dev.jetstream.core.gesture.Point
import dev.jetstream.core.safety.RiskGate
import dev.jetstream.core.safety.SafetyPolicy
import dev.jetstream.core.screen.Size
import dev.jetstream.core.tools.ToolCall
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A device each test draws for itself. Screenshots are as large as the display, so both share coordinates. */
private class SketchDevice : DeviceController {
    var app = "com.example.app"
    var display = Size(1344, 840)
    var tree: () -> List<UiElement> = { emptyList() }
    var onTap: (Point) -> Unit = {}
    var onKey: (GlobalAction) -> Unit = {}
    var onSettings: () -> Unit = {}

    /** Where the picture is black at the moment it is taken; the rest is white. */
    var black: () -> Bounds? = { null }
    var picturesFail = false
    var screenshots = 0
    val taps = mutableListOf<Point>()
    val readIn = mutableListOf<String>()
    private val taken = mutableListOf<Bounds?>()

    override suspend fun displaySize() = display
    override suspend fun uiTree() = tree().also { readIn += app }
    override suspend fun currentPackage() = app
    override suspend fun awaitIdle(quietMs: Long, maxMs: Long) = Unit

    override suspend fun screenshot(target: Size, jpegQuality: Int): Screenshot {
        screenshots++
        taken += black()
        return Screenshot(byteArrayOf((taken.size - 1).toByte()), target, display)
    }

    override suspend fun pixels(shot: Screenshot, area: PixelArea): IntArray {
        check(!picturesFail) { "the picture does not open" }
        val black = taken[shot.jpeg[0].toInt()]
        return IntArray(area.width * area.height) {
            val at = Point((area.left + it % area.width).toFloat(), (area.top + it / area.width).toFloat())
            if (black?.contains(at) == true) 0 else -1
        }
    }

    override suspend fun dispatch(gesture: Gesture): Boolean {
        val at = gesture.strokes.first().points.first()
        taps += at
        onTap(at)
        return true
    }

    override suspend fun globalAction(action: GlobalAction): Boolean {
        onKey(action)
        return true
    }

    override suspend fun openSettings(action: String): Boolean {
        onSettings()
        return true
    }

    val system = mutableMapOf<SystemSetting, Int>()
    override suspend fun setSystem(setting: SystemSetting, value: Int): DirectResult {
        system[setting] = value
        return DirectResult(true, "${setting.title} is at $value.")
    }

    override suspend fun mediaKey(key: MediaKey) = true
    override suspend fun setText(text: String, replace: Boolean) = SetTextResult.OK
    override suspend fun imeEnter() = true
    override suspend fun launchableApps() = listOf(AppInfo("Chat", "com.example.chat"))
    override suspend fun openApp(packageName: String): Boolean {
        app = packageName
        return true
    }
}

/** Cases in which repeating a run would do something other than what was asked. */
@OptIn(ExperimentalCoroutinesApi::class)
class ShortcutLimitsTest {
    private val device = SketchDevice()
    private val events = mutableListOf<AgentEvent>()
    private val shortcuts = Shortcuts()

    private class Model(private val replies: List<Any>) : ModelSession {
        val received = mutableListOf<UserTurn>()
        override suspend fun send(turn: UserTurn, onText: (String) -> Unit): ModelTurn {
            received += turn
            return when (val reply = replies.getOrNull(received.size - 1)) {
                is ModelTurn -> reply
                is Exception -> throw reply
                else -> error("the model was asked ${received.size} times")
            }
        }

        fun text(request: Int) = received[request - 1].parts.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
    }

    private fun turn(vararg calls: ToolCall) = ModelTurn("", calls.toList(), StopKind.TOOL_USE)
    private fun says(text: String) = ModelTurn(text, emptyList(), StopKind.END_TURN)
    private fun call(name: String, vararg input: Pair<String, Any?>) = ToolCall("id", name, mapOf(*input))
    private fun label(text: String) = call("tap_text", "text" to text, "nth" to 1)
    private fun tap(x: Int, y: Int) = call("tap", "x" to x, "y" to y)
    private fun back() = call("press_key", "key" to "back")
    private fun toggle(label: String, on: Boolean) = call("set_toggle", "label" to label, "on" to on)
    private fun finish(text: String) = call("finish", "message" to text)

    private fun row(text: String, top: Float, checked: Boolean? = null, left: Float = 50f, right: Float = 600f, inUse: Boolean = true) = UiElement(
        if (checked == null) "button" else "switch", text, Bounds(left, top, right, top + 60f),
        clickable = true, checkable = checked != null, checked = checked == true, inUse = inUse,
    )

    private fun loop(model: ModelSession, config: AgentConfig = AgentConfig(), policy: SafetyPolicy = SafetyPolicy()) =
        AgentLoop(device, model, config, policy, shortcuts = shortcuts) { events += it }

    private suspend fun ask(request: String, vararg replies: ModelTurn, config: AgentConfig = AgentConfig()): Model {
        events.clear()
        device.taps.clear()
        return Model(replies.toList()).also { assertIs<AgentOutcome.Completed>(loop(it, config).run(request)) }
    }

    private fun assertSaved() = assertEquals(1, shortcuts.count.value, notes().toString())
    private fun assertNotSaved(why: String) {
        assertEquals(0, shortcuts.count.value)
        assertTrue(why in notes().single(), notes().toString())
    }

    private fun notes() = events.filterIsInstance<AgentEvent.ShortcutNote>().map { it.text }

    /** A switch listed without its state, which a second tap would turn off again. */
    @Test
    fun `a tap that shows no effect is not saved, whatever comes after it`() = runTest {
        device.tree = { listOf(row("Quiet mode", 200f), row("Other", 300f)) }
        val wait = call("wait", "ms" to 500)
        for (run in listOf(arrayOf(turn(label("Quiet mode"))), arrayOf(turn(label("Quiet mode"), wait)), arrayOf(turn(tap(300, 230)), turn(wait)))) {
            ask("turn on quiet mode", *run, says("Quiet mode is on."))
            assertNotSaved("changed nothing")
        }
    }

    /** The state is drawn at the far end of the row, outside the picture that is compared. */
    @Test
    fun `leaving the page does not hide that a bare tap showed no effect`() = runTest {
        var on = false
        var page = "Sound"
        device.tree = { listOf(row(page, 20f)) }
        device.black = { if (on) Bounds(1200f, 380f, 1300f, 440f) else null }
        device.onTap = { on = !on }
        device.onKey = { page = "Settings" }
        ask("turn on quiet mode", turn(tap(200, 410)), turn(back()), says("Quiet mode is on."))
        assertNotSaved("changed nothing")
    }

    @Test
    fun `a button that moves a number is not saved`() = runTest {
        var degrees = 19
        var page = "Thermostat"
        device.tree = { listOf(row(page, 20f), row("Schedule", 120f), row("$degrees degrees", 220f), row("Save", 700f)) }
        device.onTap = { if (it.y < 600) degrees++ else page = "Saved" }
        ask("set the thermostat to twenty", turn(tap(1000, 430)), turn(label("Save")), says("It is set."))
        assertEquals(20, degrees)
        assertNotSaved("moved a number")
    }

    /** "83%" beside the touch is noise for one request and the whole point of another. */
    @Test
    fun `numbers count on the row that is touched and when the request names one`() = runTest {
        var page = 0
        var battery = 83
        var alarm = "7:00"
        device.tree = {
            if (page == 0) listOf(row("Battery $battery%", 20f), row("Alarm $alarm", 200f), row("Details", 200f, left = 700f, right = 900f), row("Clock", 400f))
            else listOf(row("Alarm details", 20f), row("Delete", 200f))
        }
        device.onTap = { page = 1 }
        suspend fun requestsFor(request: String, change: () -> Unit): Int {
            page = 0
            battery = 83
            alarm = "7:00"
            shortcuts.clear()
            ask(request, turn(label("Details")), says("Here it is."))
            assertSaved()
            page = 0
            change()
            return ask(request, says("Here is what I see.")).received.size
        }
        // The run only led to a page, so one request is spent on checking it. What tells is whether the tap was repeated.
        requestsFor("show the alarm details") { battery = 82 }
        assertEquals(1, device.taps.size)
        requestsFor("show the alarm details") { alarm = "6:00" }
        assertEquals(0, device.taps.size)
        requestsFor("show the 7 o'clock alarm details") { battery = 82 }
        assertEquals(0, device.taps.size)
    }

    @Test
    fun `a switch found by label is only trusted on a page the steps led to`() = runTest {
        var chat = "Alice"
        val muted = mutableMapOf("Alice" to false, "Bob" to false)
        device.tree = { listOf(row(chat, 20f), row("Mute notifications", 300f, muted[chat])) }
        device.onTap = { muted[chat] = !muted.getValue(chat) }
        for (way in listOf(emptyList(), listOf(call("open_app", "name" to "Chat")))) {
            shortcuts.clear()
            device.app = "com.example.app"
            chat = "Alice"
            muted["Alice"] = false
            ask("mute Alice", turn(*way.toTypedArray(), toggle("Mute notifications", true), finish("Alice is muted.")))
            assertSaved()

            device.app = "com.example.app"
            chat = "Bob"
            assertEquals(1, ask("mute Alice", says("Bob's chat is open.")).received.size)
            assertEquals(false, muted["Bob"])
        }
    }

    @Test
    fun `the same words in another app are another request`() = runTest {
        var dark = false
        device.tree = { if (device.app == "com.android.settings") listOf(row("Dark theme", 100f, dark)) else listOf(row("Library", 20f)) }
        device.onTap = { dark = !dark }
        device.onSettings = { device.app = "com.android.settings" }
        ask("turn on the dark look", turn(call("open_settings", "page" to "display"), toggle("Dark theme", true), finish("Dark theme is on.")))
        assertSaved()

        device.app = "com.example.reader"
        assertEquals(1, ask("turn on the dark look", says("The reader is dark.")).received.size)
        device.app = "com.example.app"
        assertEquals(0, ask("turn on the dark look").received.size)
        assertTrue(shortcuts.forget("Turn on the dark look."))
        assertEquals(0, shortcuts.count.value)
    }

    @Test
    fun `a request that leans on what was said before is never repeated`() {
        for (said in listOf(
            "go ahead", "do it", "proceed", "yes", "both", "the first", "Sam Miller", "turn it on", "turn on", "send", "delete all", "send it to Sam and open notes",
            "open notes and delete it", "put both on", "turn on the lights here", "mach das Licht an",
        )) assertNotNull(ShortcutRules.unrepeatable(said), said)
        for (said in listOf(
            "turn on do not disturb", "please mute Alice", "open Settings and search for bluetooth", "turn on dark theme, then turn it off again",
            "empty the bin in my notes", "set a timer for 5 minutes",
        )) assertNull(ShortcutRules.unrepeatable(said), said)
    }

    private var page = 0

    /** Two taps on two pages, learned and ready to be repeated from the first. */
    private suspend fun learnToSend() {
        device.tree = { listOf(row("Page ${"x".repeat(page)}", 20f), row("Send", 200f), row("Next", 300f)) }
        device.onTap = { page++ }
        ask("send the report", turn(label("Send")), turn(label("Next")), says("The report is sent."))
        assertSaved()
        device.taps.clear()
        page = 0
    }

    @Test
    fun `a run that ended in a question or fell short is not saved`() = runTest {
        for (reply in listOf("I couldn’t find a hotspot switch.", "Which Sam do you mean?", "It is on, but Bluetooth did not connect.", "Sorry, that is not available.")) {
            page = 0
            device.tree = { listOf(row("Page ${"x".repeat(page)}", 20f), row("Network", 200f)) }
            device.onTap = { page++ }
            ask("turn on the hotspot", turn(label("Network")), says(reply))
            assertNotSaved("the reply")
        }
    }

    @Test
    fun `a question the user left unanswered counts as a question`() = runTest {
        var dark = false
        device.tree = { listOf(row("Dark theme", 100f, dark)) }
        device.onTap = { dark = !dark }
        ask("turn on the dark look", turn(call("ask_user", "question" to "Really?")), turn(toggle("Dark theme", true), finish("Done.")))
        assertNotSaved("asked a question")
    }

    @Test
    fun `the model hears what was repeated even when its first answer is lost`() = runTest {
        learnToSend()
        device.onTap = { page = 7 }
        val model = Model(listOf(ModelException(ModelErrorKind.NETWORK, "no network"), says("It was already sent."), says("Hello.")))
        val loop = loop(model)
        assertIs<AgentOutcome.Failed>(loop.run("send the report"))
        assertEquals(1, device.taps.size)
        loop.run("did the report go out")
        assertTrue("For the request \"send the report\"" in model.text(2) && "Tapped \"send\"" in model.text(2), model.text(2))
        loop.run("say hello")
        assertFalse("send the report" in model.text(3), "once it has been told, it is in the conversation")
    }

    @Test
    fun `the model hears what was repeated before the user said stop`() = runTest {
        learnToSend()
        val model = Model(listOf(says("It was sent.")))
        val loop = loop(model)
        device.onTap = { page++; loop.heard("stop") }
        val task = async { loop.run("send the report") }
        advanceUntilIdle()
        assertTrue(task.isCancelled)
        assertEquals(1, device.taps.size)
        device.onTap = {}
        loop.run("did the report go out")
        assertTrue("the user stopped it" in model.text(1) && "Tapped \"send\"" in model.text(1), model.text(1))
    }

    @Test
    fun `a last step that leads somewhere else is not reported as done`() = runTest {
        learnToSend()
        device.onTap = { page = if (page == 0) 1 else 9 }
        val model = ask("send the report", says("It could not be sent."))
        assertEquals(2, device.taps.size)
        assertEquals(1, model.received.size)
        assertEquals(0, shortcuts.count.value)
    }

    @Test
    fun `asking first before sending is not skipped by what was learned without it`() = runTest {
        learnToSend()
        val strict = AgentConfig(strictApprovals = true)
        assertEquals(1, ask("send the report", says("Shall I send it?"), config = strict).received.size)
        assertTrue(device.taps.isEmpty())
        assertEquals(0, ask("send the report").received.size)
    }

    @Test
    fun `the same label in a window the user is not using is not tapped`() = runTest {
        var other = false
        device.tree = {
            listOf(row("Chat ${"x".repeat(page)}", 120f), row("Reply", 400f)) +
                if (other) listOf(row("Reply", 50f, left = 700f, right = 1300f, inUse = false)) else emptyList()
        }
        device.onTap = { page++ }
        ask("open the reply box", turn(label("Reply")), says("It is open."))
        assertSaved()
        page = 0
        other = true
        ask("open the reply box", says("Two of them are open."))
        assertTrue(device.taps.isEmpty())
    }

    @Test
    fun `a protected app is not read, neither while learning nor while repeating`() = runTest {
        device.tree = { listOf(row("Open bank", 20f), row("Balance", 100f)) }
        val bank = SafetyPolicy(listOf("com.example.bank"))
        device.onTap = { device.app = "com.example.bank" }
        device.onKey = { device.app = "com.example.app" }
        loop(Model(listOf(turn(label("Open bank"), back()), says("Back again."))), policy = bank).run("open the bank and close the bank")
        assertNotSaved("protected app")
        assertFalse("com.example.bank" in device.readIn)

        device.app = "com.example.app"
        learnToSend()
        device.readIn.clear()
        loop(Model(listOf(says("That app is off limits."))), policy = SafetyPolicy(listOf("com.example.*"))).run("send the report")
        assertTrue(device.readIn.isEmpty())
        assertTrue(device.taps.isEmpty())
    }

    @Test
    fun `the same list on a display of another size is another screen`() = runTest {
        learnToSend()
        device.display = Size(840, 1344)
        assertEquals(1, ask("send the report", says("The display was turned.")).received.size)
        assertTrue(device.taps.isEmpty())
    }

    @Test
    fun `learning takes no extra screenshot and cannot break the task`() = runTest {
        device.tree = { listOf(row("Keypad ${"x".repeat(page)}", 20f)) }
        device.onTap = { page++ }
        ask("enter the code for the door", turn(tap(300, 300), tap(400, 300), tap(500, 300)), says("The door is open."))
        assertEquals(2, device.screenshots)
        assertEquals(0, shortcuts.count.value)

        ask("open the front door", turn(tap(300, 300), tap(400, 300)), says("The door is open."))
        assertNotSaved("without a look")

        device.picturesFail = true
        ask("open the front door", turn(tap(300, 300)), says("The door is open."))
        assertEquals(1, device.taps.size)
        assertNotSaved("could not be followed")
    }

    @Test
    fun `a screen that cannot be read half way goes to the model`() = runTest {
        learnToSend()
        val read = device.tree
        var failures = 0
        device.tree = { if (page == 1 && failures++ == 0) error("the window is gone") else read() }
        val model = ask("send the report", says("I checked, it was sent."))
        assertEquals(1, device.taps.size)
        assertTrue("could not be read" in model.text(1))
        assertEquals(0, shortcuts.count.value)
    }

    /** One of two things was already so, and the model had no reason to touch it. The next time it may not be. */
    @Test
    fun `a request for two things of which only one was done has the model check the result`() = runTest {
        val on = mutableMapOf("Dark theme" to true, "Night Light" to false)
        device.tree = { if (device.app == "com.android.settings") on.entries.mapIndexed { i, (name, state) -> row(name, 100f + 100 * i, state) } else listOf(row("Library", 20f)) }
        device.onTap = { at -> on.keys.toList()[((at.y - 100) / 100).toInt()].let { on[it] = !on.getValue(it) } }
        device.onSettings = { device.app = "com.android.settings" }
        val request = "turn on dark theme and night light"
        val display = call("open_settings", "page" to "display")
        ask(request, turn(display, toggle("Night Light", true), finish("Both are on.")))
        assertSaved()

        device.app = "com.example.app"
        on["Dark theme"] = false
        on["Night Light"] = false
        ask(request, turn(toggle("Dark theme", true)), says("Both are on."))
        assertEquals(mapOf("Dark theme" to true, "Night Light" to true), on.toMap())
        assertEquals(0, shortcuts.count.value, "the model had to add something, so the steps were not enough")

        device.app = "com.example.app"
        on.keys.forEach { on[it] = false }
        ask(request, turn(display, toggle("Dark theme", true), toggle("Night Light", true), finish("Both are on.")))
        device.app = "com.example.app"
        on.keys.forEach { on[it] = false }
        assertEquals(0, ask(request).received.size, "both were done, so there is nothing to check")
        assertEquals(mapOf("Dark theme" to true, "Night Light" to true), on.toMap())
    }

    @Test
    fun `a run that picks up where an unfinished one left off is not saved`() = runTest {
        device.tree = { listOf(row("Page ${"x".repeat(page)}", 20f), row("Send", 200f), row("Next", 300f)) }
        device.onTap = { page++ }
        val model = Model(listOf(turn(label("Send")), ModelException(ModelErrorKind.NETWORK, "no network"), turn(label("Next")), says("The report is sent.")))
        val loop = loop(model)
        assertIs<AgentOutcome.Failed>(loop.run("send the report"))
        assertIs<AgentOutcome.Completed>(loop.run("send the report"))
        assertNotSaved("did not finish")
    }

    @Test
    fun `an allowed risky step is not saved, and a refused one ends the repeat`() = runTest {
        var dark = false
        device.tree = {
            if (device.app == "com.android.settings") listOf(row("Dark theme", 100f, dark))
            else listOf(row("Draft ${"x".repeat(page)}", 20f), row("Delete", 200f))
        }
        device.onTap = { if (device.app == "com.android.settings") dark = !dark else page++ }
        device.onSettings = { device.app = "com.android.settings" }
        val request = "delete the draft and turn on dark theme"
        val rest = turn(call("open_settings", "page" to "display"), toggle("Dark theme", true), finish("Both are done."))
        suspend fun run(gate: RiskGate?, allow: Boolean, vararg replies: ModelTurn): Model {
            events.clear()
            device.taps.clear()
            device.app = "com.example.app"
            page = 0
            dark = false
            return Model(replies.toList()).also {
                AgentLoop(device, it, riskGate = gate, confirm = { allow }, shortcuts = shortcuts) { e -> events += e }.run(request)
            }
        }
        run(RiskGate(), allow = true, turn(label("Delete")), rest)
        assertEquals(1, page)
        assertNotSaved("asked to allow")

        run(null, allow = false, turn(label("Delete")), rest)
        assertSaved()
        assertEquals(1, run(RiskGate(), allow = false, says("I left the draft alone.")).received.size)
        assertEquals(0, page)
        assertFalse(dark, "nothing after the refused step was done")
    }

    @Test
    fun `a direct command is repeated when the request names its value`() = runTest {
        device.tree = { listOf(row("Library", 20f)) }
        fun system(setting: String, value: Int) = call("set_system", "setting" to setting, "value" to value)
        val request = "turn on Do Not Disturb and set the brightness to 30 percent"
        ask(request, turn(system("do_not_disturb", 100), system("brightness", 30), finish("Both are set.")))
        assertSaved()
        device.system.clear()
        assertEquals(0, ask(request).received.size)
        assertEquals(mapOf(SystemSetting.DO_NOT_DISTURB to 100, SystemSetting.BRIGHTNESS to 30), device.system.toMap())

        shortcuts.clear()
        ask("turn the brightness up a bit", turn(system("brightness", 60), finish("It is brighter.")))
        assertNotSaved("not one the request names")
        ask("play some music", turn(call("media_key", "key" to "play_pause"), finish("Playing.")))
        assertNotSaved("not repeated")
    }

    /** With the hold switched off, talking must not keep the repeat waiting. */
    @Test
    fun `without a hold for speech a repeat goes on until there is a message`() = runTest {
        learnToSend()
        val loop = loop(Model(emptyList()), AgentConfig(speechHoldMs = 0))
        device.onTap = { page++; loop.userSpeaking(true) }
        assertIs<AgentOutcome.Completed>(loop.run("send the report"))
        assertEquals(2, device.taps.size)

        page = 0
        device.taps.clear()
        val model = Model(listOf(says("I left it there.")))
        val other = loop(model)
        device.onTap = { page++; other.inject("and open notes", spoken = true, interrupt = false) }
        other.run("send the report")
        assertEquals(1, device.taps.size, "even a message that need not interrupt is for the model to read")
        assertTrue("and open notes" in model.text(1))
    }
}
