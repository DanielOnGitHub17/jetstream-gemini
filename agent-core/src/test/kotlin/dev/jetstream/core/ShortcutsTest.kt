package dev.jetstream.core

import dev.jetstream.core.agent.AgentConfig
import dev.jetstream.core.agent.AgentEvent
import dev.jetstream.core.agent.AgentLoop
import dev.jetstream.core.agent.AgentOutcome
import dev.jetstream.core.agent.ModelSession
import dev.jetstream.core.agent.ModelTurn
import dev.jetstream.core.agent.Part
import dev.jetstream.core.agent.Patch
import dev.jetstream.core.agent.ShortcutRules
import dev.jetstream.core.agent.Shortcuts
import dev.jetstream.core.agent.StopKind
import dev.jetstream.core.agent.UserTurn
import dev.jetstream.core.device.DeviceController
import dev.jetstream.core.device.GlobalAction
import dev.jetstream.core.device.PixelArea
import dev.jetstream.core.device.Screenshot
import dev.jetstream.core.device.SetTextResult
import dev.jetstream.core.device.UiElement
import dev.jetstream.core.gesture.Bounds
import dev.jetstream.core.gesture.Gesture
import dev.jetstream.core.gesture.Point
import dev.jetstream.core.safety.RiskGate
import dev.jetstream.core.safety.SafetyPolicy
import dev.jetstream.core.screen.CoordinateMapper
import dev.jetstream.core.screen.ScreenshotSizer
import dev.jetstream.core.screen.Size
import dev.jetstream.core.tools.ImagePoint
import dev.jetstream.core.tools.ToolCall
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A small Settings app. Its Do Not Disturb page has a button that the element list leaves out and
 * that only the picture shows, as on the real tablet. Screenshots are real JPEGs with real text.
 */
private class SettingsDevice : DeviceController {
    enum class Page { HOME, MAIN, MODES, DND, DISPLAY, SEARCH, NOTES, DIALOG, LOGIN }

    var page = Page.HOME
    var dnd = false
    var dark = false
    var nightLight = false
    var clock = "10:41"
    var banner: String? = null
    var display = Size(2560, 1600)
    var query = ""
    var font = Font(Font.SANS_SERIF, Font.PLAIN, 28)
    var focused = false
    var notes = 0
    var package_ = mapOf(Page.HOME to "com.android.launcher", Page.NOTES to "com.example.notes", Page.DIALOG to "com.example.notes")
    val log = mutableListOf<String>()
    var screenshots = 0
    var onTouch: () -> Unit = {}

    private fun row(label: String, top: Float, role: String = "button", checked: Boolean? = null) = UiElement(
        role, label, Bounds(100f, top, 2000f, top + 80f), clickable = true, checkable = checked != null, checked = checked == true,
    )

    override suspend fun uiTree(): List<UiElement> = listOf(row(clock, 0f, "text").copy(inUse = false)) +
        listOfNotNull(banner?.let { row(it, 1500f, "text") }) + when (page) {
            Page.HOME -> listOf(row("Phone", 200f), row("Camera", 300f))
            Page.MAIN -> listOf(row("Search settings", 100f), row("Modes", 300f), row("Battery 83%", 400f), row("Display", 500f))
            Page.MODES -> listOf(row("Modes", 100f, "text"), row("Do Not Disturb", 300f), row("Bedtime", 400f))
            Page.DND -> listOf(row("Do Not Disturb", 100f, "text"), row("Notification filters", 900f), row("Schedules", 1000f))
            Page.DISPLAY -> listOf(row("Dark theme", 300f, "switch", dark), row("Night Light", 500f, "switch", nightLight))
            Page.SEARCH -> listOf(
                UiElement("input", query.ifEmpty { "Search settings" }, Bounds(100f, 100f, 2000f, 180f), editable = true, focused = focused),
            ) + if (query.isEmpty()) emptyList() else listOf(row("Results for $query", 300f))
            Page.NOTES -> listOf(row("Notes", 100f, "text"), row("Empty bin", 300f), row("$notes saved", 400f, "text"))
            Page.DIALOG -> listOf(row("Empty the bin?", 600f, "text"), row("Cancel", 800f), row("Discard", 900f))
            Page.LOGIN -> listOf(UiElement("input", "", Bounds(100f, 300f, 2000f, 380f), editable = true, password = true))
        }

    override suspend fun dispatch(gesture: Gesture): Boolean {
        onTouch()
        val at = gesture.strokes.first().points.first()
        log += "tap ${at.x.toInt()},${at.y.toInt()}"
        val hit = uiTree().lastOrNull { it.inUse && it.bounds.contains(at) }?.text
        when {
            page == Page.DND && BUTTON.contains(at) -> dnd = !dnd
            page == Page.MAIN && hit == "Modes" -> page = Page.MODES
            page == Page.MAIN && hit == "Search settings" -> { page = Page.SEARCH; focused = true }
            page == Page.MODES && hit == "Do Not Disturb" -> page = Page.DND
            page == Page.DISPLAY && hit == "Dark theme" -> dark = !dark
            page == Page.DISPLAY && hit == "Night Light" -> nightLight = !nightLight
            page == Page.NOTES && hit == "Empty bin" -> page = Page.DIALOG
            page == Page.DIALOG && hit == "Discard" -> { notes = 0; page = Page.NOTES }
        }
        return true
    }

    private fun picture(size: Size): BufferedImage = BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB).also { image ->
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.color = Color.WHITE
        g.fillRect(0, 0, size.width, size.height)
        g.scale(size.width / display.width.toDouble(), size.height / display.height.toDouble())
        g.font = font
        if (page == Page.DND) {
            g.color = Color(0xE3, 0xE3, 0xF1)
            g.fillRoundRect(BUTTON.left.toInt(), BUTTON.top.toInt(), BUTTON.width.toInt(), BUTTON.height.toInt(), 60, 60)
            g.color = Color(0x1B, 0x1B, 0x21)
            val label = if (dnd) "Turn off now" else "Turn on now"
            g.drawString(label, BUTTON.centerX - g.fontMetrics.stringWidth(label) / 2f, BUTTON.centerY + 10f)
        }
        g.color = Color.BLACK
        g.drawString(clock, 20f, 40f)
        g.dispose()
    }

    fun jpeg(size: Size, quality: Float): ByteArray {
        val writer = ImageIO.getImageWritersByFormatName("jpg").next()
        val bytes = ByteArrayOutputStream()
        writer.output = ImageIO.createImageOutputStream(bytes)
        val how = writer.defaultWriteParam.apply { compressionMode = ImageWriteParam.MODE_EXPLICIT; compressionQuality = quality }
        writer.write(null, IIOImage(picture(size), null, null), how)
        writer.dispose()
        return bytes.toByteArray()
    }

    override suspend fun screenshot(target: Size, jpegQuality: Int): Screenshot {
        screenshots++
        return Screenshot(jpeg(target, jpegQuality / 100f), target, display)
    }

    override suspend fun pixels(shot: Screenshot, area: PixelArea): IntArray =
        ImageIO.read(ByteArrayInputStream(shot.jpeg)).getRGB(area.left, area.top, area.width, area.height, null, 0, area.width)

    override suspend fun openSettings(action: String): Boolean {
        log += "settings $action"
        page = if ("DISPLAY" in action) Page.DISPLAY else Page.MAIN
        query = ""
        focused = false
        return true
    }

    override suspend fun setText(text: String, replace: Boolean): SetTextResult {
        log += "type"
        query = text
        return SetTextResult.OK
    }

    override suspend fun globalAction(action: GlobalAction): Boolean {
        log += "key $action"
        if (action == GlobalAction.HOME) page = Page.HOME
        if (action == GlobalAction.BACK) page = if (page == Page.DND) Page.MODES else Page.MAIN
        return true
    }

    override suspend fun setTimer(seconds: Int, label: String): Boolean {
        log += "timer $seconds"
        return true
    }

    override suspend fun setAlarm(hour: Int, minute: Int, label: String) = true
    override suspend fun displaySize() = display
    override suspend fun imeEnter() = true
    override suspend fun launchableApps() = emptyList<dev.jetstream.core.device.AppInfo>()
    override suspend fun openApp(packageName: String) = true
    override suspend fun currentPackage() = package_[page] ?: "com.android.settings"
    override suspend fun awaitIdle(quietMs: Long, maxMs: Long) = Unit

    companion object {
        val BUTTON = Bounds(800f, 400f, 1200f, 500f)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ShortcutsTest {
    private val device = SettingsDevice()
    private val events = mutableListOf<AgentEvent>()
    private var stored: String? = null
    private val shortcuts = Shortcuts { stored = it }
    private val asked = mutableListOf<String>()
    private var gate: RiskGate? = RiskGate()
    private var policy = SafetyPolicy()

    /** Answers from a list and counts the requests, which is what a shortcut is meant to save. */
    private class Model(private val replies: List<ModelTurn>, private val onRequest: (Int) -> Unit = {}) : ModelSession {
        val received = mutableListOf<UserTurn>()
        val requests get() = received.size
        override suspend fun send(turn: UserTurn, onText: (String) -> Unit): ModelTurn {
            received += turn
            onRequest(received.size)
            return replies.getOrNull(received.size - 1) ?: error("the model was asked ${received.size} times")
        }

        fun text(request: Int) = (received[request - 1].parts + received[request - 1].toolResults.flatMap { it.parts })
            .filterIsInstance<Part.Text>().joinToString("\n") { it.text }
    }

    private fun turn(vararg calls: ToolCall) = ModelTurn("", calls.toList(), StopKind.TOOL_USE)
    private fun says(text: String) = ModelTurn(text, emptyList(), StopKind.END_TURN)
    private fun call(name: String, vararg input: Pair<String, Any?>) = ToolCall("id", name, mapOf(*input))
    private fun settings(page: String) = call("open_settings", "page" to page)
    private fun label(text: String) = call("tap_text", "text" to text, "nth" to 1)
    private fun toggle(label: String, on: Boolean) = call("set_toggle", "label" to label, "on" to on)
    private fun finish(text: String) = call("finish", "message" to text)
    private fun type(text: String) = call("type_text", "text" to text, "replace" to true, "submit" to false)

    /** The middle of the unlisted button, in pixels of the 1344x840 screenshot. */
    private fun button() = call("tap", "x" to 525, "y" to 236)

    private fun loop(model: ModelSession, device: DeviceController = this.device) = AgentLoop(
        device, model, AgentConfig(), policy, askUser = { asked += it; "yes" }, riskGate = gate,
        confirm = { asked += it.label; false }, shortcuts = shortcuts,
    ) { events += it }

    private suspend fun ask(request: String, vararg replies: ModelTurn): Model =
        Model(replies.toList()).also { assertIs<AgentOutcome.Completed>(loop(it).run(request)) }

    private fun notes() = events.filterIsInstance<AgentEvent.ShortcutNote>().map { it.text }

    private fun startAgain() {
        device.page = SettingsDevice.Page.HOME
        device.log.clear()
        events.clear()
    }

    private val dndOn = "Turn on Do Not Disturb"
    private suspend fun learnDnd() {
        ask(dndOn, turn(settings("main"), label("Modes"), label("Do Not Disturb")), turn(button()), says("Do Not Disturb is on."))
        assertTrue(device.dnd)
        assertEquals(1, shortcuts.count.value, notes().toString())
    }

    @Test
    fun `a ten request task makes no request the second time`() = runTest {
        val request = "turn on Do Not Disturb, then turn it off again, and turn on dark theme"
        val first = ask(
            request,
            turn(settings("main")), turn(label("Modes")), turn(label("Do Not Disturb")),
            // The button has no label, so looking for one fails and leaves nothing behind to repeat.
            turn(label("Turn on now")),
            turn(button()), turn(button()),
            turn(call("press_key", "key" to "back")), turn(settings("display")), turn(toggle("Dark theme", true)),
            says("Do Not Disturb went on and off again, and dark theme is on."),
        )
        val touches = device.log.toList()
        assertFalse(device.dnd)
        assertTrue(device.dark)

        startAgain()
        device.dark = false
        device.clock = "23:07"
        val second = ask(request)

        println("10-request task: ${first.requests} model requests the first time, ${second.requests} the second time")
        assertEquals(10, first.requests)
        assertEquals(0, second.requests)
        assertEquals(touches, device.log, "the same touches in the same order")
        assertTrue(device.dark)
        assertEquals(8, events.filterIsInstance<AgentEvent.Repeated>().single().actions)
    }

    @Test
    fun `wording that only differs in politeness and case is the same request`() = runTest {
        learnDnd()
        startAgain()
        device.dnd = false
        assertEquals(0, ask("please turn on do not disturb.").requests)
        assertTrue(device.dnd)
    }

    @Test
    fun `a different request does not use the shortcut`() = runTest {
        learnDnd()
        startAgain()
        assertEquals(1, ask("turn off Do Not Disturb", says("I left it.")).requests)
        assertTrue(device.log.isEmpty())
    }

    /** The element list is the same either way on this page; only the picture tells on from off. */
    @Test
    fun `an unlisted button that now says the opposite is not tapped`() = runTest {
        learnDnd()
        startAgain()
        val model = ask(dndOn, says("It is already on."))
        assertTrue(device.dnd, "repeating the tap would have turned it off")
        assertEquals(1, model.requests)
        assertEquals(3, device.log.size, "only the way to the page was repeated")
        assertTrue("finish the request from here" in model.text(1) && "Opened Settings" in model.text(1))
        assertEquals(0, shortcuts.count.value, "the shortcut that failed is gone")
        assertTrue(notes().any { it.startsWith("dropped") })
    }

    @Test
    fun `a changed screen goes to the model without a tap on it`() = runTest {
        learnDnd()
        startAgain()
        device.dnd = false
        device.banner = "Software update ready"
        val model = ask(dndOn, says("There is a banner in the way."))
        assertEquals(1, model.requests)
        assertEquals(listOf("settings android.settings.SETTINGS"), device.log)
        assertFalse(device.dnd)
    }

    @Test
    fun `a turned display or a missing picture goes to the model`() = runTest {
        learnDnd()
        startAgain()
        device.dnd = false
        device.display = Size(1600, 2560)
        assertEquals(1, ask(dndOn, says("ok")).requests)
        assertFalse(device.dnd)

        device.display = Size(2560, 1600)
        device.page = SettingsDevice.Page.HOME
        learnDnd()
        startAgain()
        device.dnd = false
        val blind = object : DeviceController by device {
            override suspend fun pixels(shot: Screenshot, area: PixelArea): IntArray? = null
        }
        val model = Model(listOf(says("ok")))
        loop(model, blind).run(dndOn)
        assertEquals(1, model.requests)
        assertFalse(device.dnd)
    }

    @Test
    fun `set_toggle in a shortcut leaves a switch that is already right alone`() = runTest {
        val request = "turn on dark theme at the display page"
        ask(request, turn(settings("display"), toggle("Dark theme", true), finish("Dark theme is on.")))
        startAgain()
        device.nightLight = true
        assertEquals(0, ask(request).requests)
        assertTrue(device.dark)
        assertTrue(device.log.none { it.startsWith("tap") })

        startAgain()
        device.dark = false
        assertEquals(0, ask(request).requests)
        assertTrue(device.dark)
    }

    @Test
    fun `a tap on a switch is not repeated when the switch is already on`() = runTest {
        val request = "turn on dark theme at the display page"
        val bare = call("tap", "x" to 500, "y" to 178)
        for (tap in listOf(label("Dark theme"), bare)) {
            device.dark = false
            startAgain()
            ask(request, turn(settings("display")), turn(tap), says("Dark theme is on."))
            assertTrue(device.dark)
            assertEquals(1, shortcuts.count.value, notes().toString())

            startAgain()
            assertEquals(1, ask(request, says("It is already on.")).requests)
            assertTrue(device.dark)
            assertTrue(device.log.none { it.startsWith("tap") })
        }
    }

    @Test
    fun `a risky step in a shortcut still asks`() = runTest {
        val request = "empty the bin in my notes"
        device.page = SettingsDevice.Page.NOTES
        device.notes = 3
        ask(request, turn(label("Empty bin")), turn(label("Discard")), says("The bin is empty."))
        assertEquals(1, shortcuts.count.value, notes().toString())
        assertTrue(asked.isEmpty())

        startAgain()
        device.page = SettingsDevice.Page.NOTES
        device.notes = 5
        gate = RiskGate(listOf("discard"))
        val model = ask(request, says("I left the bin alone."))
        assertEquals(listOf("Discard"), asked)
        assertEquals(5, device.notes, "no was the answer, so nothing was thrown away")
        assertTrue("did not allow" in model.text(1))
    }

    @Test
    fun `an app that has been blocked since is not looked at or touched`() = runTest {
        val request = "empty the bin in my notes"
        device.page = SettingsDevice.Page.NOTES
        ask(request, turn(label("Empty bin")), turn(label("Discard")), says("The bin is empty."))
        assertEquals(1, shortcuts.count.value, notes().toString())
        startAgain()
        device.page = SettingsDevice.Page.NOTES
        device.screenshots = 0
        policy = SafetyPolicy(listOf("com.example.*"))
        assertEquals(1, ask(request, says("That app is off limits.")).requests)
        assertTrue(device.log.isEmpty())
        assertEquals(0, device.screenshots)
    }

    @Test
    fun `runs that must not be saved are not`() = runTest {
        suspend fun refused(why: String, request: String, vararg replies: ModelTurn) {
            startAgain()
            device.dark = false
            device.dnd = false
            ask(request, *replies)
            assertEquals(0, shortcuts.count.value, request)
            assertTrue(notes().single().let { it.startsWith("not saved") && why in it }, "$request: ${notes()}")
        }
        val on = arrayOf(turn(settings("display")), turn(toggle("Dark theme", true)))
        refused("asked a question", "make the display dark", turn(call("ask_user", "question" to "Dark theme?")), *on, says("Done."))
        refused("asks for an answer", "what is the theme", *on, says("Dark."))
        refused("depends on when", "turn on dark theme for tonight", *on, says("Done."))
        refused("reports a number", "turn on the dark look", *on, says("Done. 42 GB are free."))
        refused("only opened things", "turn on do not disturb", turn(settings("do_not_disturb")), says("Do Not Disturb is on."))
        refused("no action", "turn on dark theme at once", says("Dark theme is on."))
        refused("not in the request", "search settings for something", turn(settings("main"), label("Search settings")), turn(type("wallpaper")), says("Done."))
        refused("not one the request names", "set a timer until 5", turn(call("set_timer", "seconds" to 4980, "label" to ""), finish("Done.")))
        refused("not repeated", "set my usual alarm", turn(call("set_alarm", "hour" to 7, "minute" to 0, "label" to "")), says("Done."))
        refused("changed nothing", "open the schedules", turn(settings("main"), label("Modes"), label("Do Not Disturb")), turn(label("Schedules")), says("Done."))
        refused(
            "checklist", "turn on dark theme and bluetooth",
            turn(settings("display"), toggle("Dark theme", true)),
            turn(call("update_plan", "items" to listOf(mapOf("title" to "Bluetooth", "status" to "failed")))),
            says("Dark theme is on."),
        )
        device.page = SettingsDevice.Page.LOGIN
        Model(listOf(*on, says("Done."))).also { loop(it).run("open the login and turn on dark theme") }
        assertEquals(0, shortcuts.count.value)
        assertTrue("password" in notes().last())
    }

    @Test
    fun `a run the user talked into is not saved`() = runTest {
        lateinit var loop: AgentLoop
        val model = Model(listOf(turn(settings("display"), toggle("Dark theme", true)), turn(toggle("Night Light", true)), says("Both are on."))) {
            if (it == 1) loop.heard("night light as well")
        }
        loop = loop(model)
        loop.run("turn on dark theme")
        assertEquals(0, shortcuts.count.value)
        assertEquals(listOf("not saved: the user said more while it ran"), notes())
    }

    @Test
    fun `typed text is repeated when the user said it, and never shows up in a note`() = runTest {
        val request = "open Settings and search for bluetooth"
        ask(request, turn(settings("main"), label("Search settings"), type("bluetooth")), says("Here are the results."))
        startAgain()
        assertEquals(0, ask(request).requests)
        assertEquals("bluetooth", device.query)
        assertTrue(notes().none { "bluetooth" in it })
    }

    @Test
    fun `stop ends a repeat at once and drops it`() = runTest {
        learnDnd()
        startAgain()
        device.dnd = false
        val loop = loop(Model(emptyList()))
        device.onTouch = { loop.heard("stop") }
        val task = async { loop.run(dndOn) }
        advanceUntilIdle()
        assertTrue(task.isCancelled)
        assertFalse(device.dnd)
        assertEquals(0, shortcuts.count.value)
    }

    @Test
    fun `wait holds a repeat until go on`() = runTest {
        learnDnd()
        startAgain()
        device.dnd = false
        val loop = loop(Model(emptyList()))
        var touches = 0
        device.onTouch = { if (++touches == 1) loop.heard("wait") }
        val task = async { loop.run(dndOn) }
        advanceTimeBy(60_000)
        assertEquals(2, device.log.size)
        loop.heard("go on")
        advanceUntilIdle()
        assertIs<AgentOutcome.Completed>(task.await())
        assertTrue(device.dnd)
    }

    @Test
    fun `speaking during a repeat holds it and hands what was said to the model`() = runTest {
        learnDnd()
        startAgain()
        device.dnd = false
        val model = Model(listOf(says("Left it off.")))
        val loop = loop(model)
        var touches = 0
        device.onTouch = { if (++touches == 1) loop.userSpeaking(true) }
        val task = async { loop.run(dndOn) }
        advanceTimeBy(3000)
        assertEquals(2, device.log.size, "nothing new starts while the user is speaking")
        loop.heard("actually leave it off")
        advanceUntilIdle()
        assertIs<AgentOutcome.Completed>(task.await())
        assertEquals(1, model.requests)
        assertTrue("actually leave it off" in model.text(1))
        assertFalse(device.dnd)
        assertEquals(2, device.log.size)
    }

    @Test
    fun `a complaint right after a repeat drops it and tells the model what happened`() = runTest {
        learnDnd()
        startAgain()
        device.dnd = false
        val model = Model(listOf(says("Sorry, what should I change?")))
        val loop = loop(model)
        loop.run(dndOn)
        assertEquals(0, model.requests)
        loop.run("that didn't work")
        assertEquals(0, shortcuts.count.value)
        assertTrue(dndOn in model.text(1))
    }

    @Test
    fun `complaints are told from ordinary requests`() {
        for (said in listOf("No, the other one", "that's wrong", "That didn't work", "it doesn't work", "not what I asked for", "undo that", "try again",
            "it's still off", "that’s not it", "you turned it off", "that was the other one", "nothing changed")) {
            assertTrue(ShortcutRules.isComplaint(said), said)
        }
        for (said in listOf("turn on do not disturb", "open notes", "go to my work calendar", "turn it off again", "that's great, thanks", "it worked")) {
            assertFalse(ShortcutRules.isComplaint(said), said)
        }
    }

    @Test
    fun `a first screen that does not fit costs nothing and keeps the shortcut`() = runTest {
        val request = "empty the bin in my notes"
        device.page = SettingsDevice.Page.NOTES
        ask(request, turn(label("Empty bin")), turn(label("Discard")), says("The bin is empty."))
        startAgain()
        device.page = SettingsDevice.Page.NOTES
        device.banner = "Storage is nearly full"
        val model = ask(request, says("There is a banner in the way."))
        assertEquals(1, model.requests)
        assertFalse("repeated these steps" in model.text(1))
        assertTrue(device.log.isEmpty())
        assertEquals(1, shortcuts.count.value)
    }

    @Test
    fun `shortcuts survive a restart, and text that does not read back counts as none`() = runTest {
        learnDnd()
        val text = checkNotNull(stored)
        assertFalse("Notification filters" in text, "what was merely on screen is not stored in words")
        val restarted = Shortcuts(text)
        startAgain()
        device.dnd = false
        val model = Model(emptyList())
        AgentLoop(device, model, shortcuts = restarted).run(dndOn)
        assertTrue(device.dnd)
        assertEquals(0, model.requests)

        for (broken in listOf("", "{", "[]", """{"version":99,"runs":[]}""", text.replace("\"tool\"", "\"t\""))) {
            assertEquals(0, Shortcuts(broken).count.value)
        }
        shortcuts.clear()
        assertNull(stored)
        assertNull(shortcuts.find(dndOn, "com.android.launcher", strict = false))
    }

    @Test
    fun `without shortcuts nothing is saved or repeated`() = runTest {
        val plan = listOf(turn(settings("display"), toggle("Dark theme", true), finish("Dark theme is on.")))
        repeat(2) {
            startAgain()
            val model = Model(plan)
            AgentLoop(device, model) { events += it }.run("turn on dark theme")
            assertEquals(1, model.requests)
        }
        assertTrue(notes().isEmpty())
    }

    /** The first run only looked, because there was nothing to change. That must not become "done" when there is. */
    @Test
    fun `a run that ended by opening a page has the model check the result`() = runTest {
        device.dnd = true
        val way = turn(settings("main"), label("Modes"), label("Do Not Disturb"))
        ask(dndOn, way, says("It was already on."))
        assertEquals(1, shortcuts.count.value, notes().toString())

        startAgain()
        val same = ask(dndOn, says("It is still on."))
        assertEquals(1, same.requests, "one look instead of two requests")
        assertEquals(1, shortcuts.count.value, "nothing went wrong, so it is kept")

        startAgain()
        device.dnd = false
        val model = ask(dndOn, turn(button()), says("Do Not Disturb is on."))
        assertTrue(device.dnd)
        assertEquals(2, model.requests)
        assertEquals(0, shortcuts.count.value, "the model had to act, so the saved steps were not enough")
    }

    /** open_settings reports an error when the page it opens was already there. */
    @Test
    fun `a request repeated while its page is still open makes no request`() = runTest {
        val request = "turn on dark theme at the display page"
        device.page = SettingsDevice.Page.MAIN
        ask(request, turn(settings("display"), toggle("Dark theme", true), finish("Dark theme is on.")))
        device.dark = false
        assertEquals(SettingsDevice.Page.DISPLAY, device.page)
        assertEquals(0, ask(request).requests)
        assertTrue(device.dark)
    }

    /** Fonts and sizes vary by machine and device, and how much "on" differs from "off" varies with them. */
    @Test
    fun `the picture check tells one word from another but not one capture from the next`() = runTest {
        device.page = SettingsDevice.Page.DND
        for (edge in listOf(ScreenshotSizer.DEFAULT_LONG_EDGE, ScreenshotSizer.MIN_LONG_EDGE)) {
            val size = ScreenshotSizer.targetSize(device.display, edge)
            val at = CoordinateMapper(size, device.display).toImage(Point(1000f, 450f)).let { (x, y) -> ImagePoint(x.toDouble(), y.toDouble()) }
            suspend fun patch(): Patch {
                val area = Patch.area(size, at)
                return Patch.of(size, at, area, device.pixels(device.screenshot(size, 80), area))
            }
            for (family in listOf(Font.SANS_SERIF, Font.SERIF, Font.MONOSPACED, Font.DIALOG, "Arial", "Roboto")) for (points in listOf(24, 28, 36)) {
                device.font = Font(family, Font.PLAIN, points)
                device.dnd = false
                device.clock = "10:41"
                val off = patch()
                device.clock = "23:59"
                assertTrue(patch().looksLike(off), "one button captured twice, $family $points at $edge px")
                device.dnd = true
                assertFalse(patch().looksLike(off), "Turn off now is not Turn on now, $family $points at $edge px")
            }
        }
    }
}
