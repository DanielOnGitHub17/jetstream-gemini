package dev.jetstream.core.agent

import dev.jetstream.core.device.DeviceController
import dev.jetstream.core.device.PixelArea
import dev.jetstream.core.device.Screenshot
import dev.jetstream.core.device.SetTextResult
import dev.jetstream.core.device.UiElement
import dev.jetstream.core.device.GlobalAction
import dev.jetstream.core.gesture.Gesture
import dev.jetstream.core.safety.SafetyPolicy
import dev.jetstream.core.screen.Size
import dev.jetstream.core.tools.AgentAction
import dev.jetstream.core.tools.ImagePoint
import dev.jetstream.core.tools.Key
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.security.MessageDigest
import kotlin.math.abs

/**
 * What is drawn around [at] in a screenshot of size [image], as the brightness of small square cells.
 * It stands in for the element list where that list is silent: a button missing from it, or one that
 * is listed without saying whether it is on.
 */
class Patch(val image: Size, val at: ImagePoint, val cells: ByteArray) {

    /** True when the same thing is drawn, allowing for what JPEG compression does to it. */
    fun looksLike(other: Patch): Boolean {
        if (image != other.image || cells.size != other.cells.size) return false
        val changed = cells.indices.count { abs((cells[it].toInt() and 0xff) - (other.cells[it].toInt() and 0xff)) > TOLERANCE }
        return changed <= cells.size / CELLS_PER_ALLOWED_CHANGE
    }

    companion object {
        private const val WIDTH = 256
        private const val HEIGHT = 96
        private const val CELL = 4

        // Rendered in a test, "Turn on now" and "Turn off now" differ by more than 12 in 38 of 1536 cells,
        // and one button captured twice in none, even at half the JPEG quality.
        private const val TOLERANCE = 12
        private const val CELLS_PER_ALLOWED_CHANGE = 500

        fun area(image: Size, at: ImagePoint): PixelArea {
            val width = minOf(WIDTH, image.width)
            val height = minOf(HEIGHT, image.height)
            return PixelArea(
                (at.x.toInt() - width / 2).coerceIn(0, image.width - width),
                (at.y.toInt() - height / 2).coerceIn(0, image.height - height),
                width, height,
            )
        }

        fun of(image: Size, at: ImagePoint, area: PixelArea, argb: IntArray): Patch {
            val columns = area.width / CELL
            val rows = area.height / CELL
            return Patch(image, at, ByteArray(columns * rows) { cell ->
                val left = cell % columns * CELL
                val top = cell / columns * CELL
                var sum = 0
                for (y in top until top + CELL) for (x in left until left + CELL) {
                    val c = argb[y * area.width + x]
                    sum += ((c shr 16 and 0xff) * 299 + (c shr 8 and 0xff) * 587 + (c and 0xff) * 114) / 1000
                }
                (sum / (CELL * CELL)).toByte()
            })
        }
    }
}

/** What an action needs to find before it can be repeated without the model looking first. */
internal enum class Need {
    /** Never reaches the device: the checklist, a screenshot, the closing message. */
    NOTHING_TO_REPEAT,
    ANYTHING, CONTROL, SCREEN, PIXELS,

    /** Not repeated in this version: the user was asked, or the input cannot be checked against the request. */
    NEVER;

    companion object {
        fun of(action: AgentAction): Need = when (action) {
            AgentAction.TakeScreenshot, is AgentAction.UpdatePlan, is AgentAction.Finish -> NOTHING_TO_REPEAT
            is AgentAction.OpenApp, is AgentAction.OpenSettings, is AgentAction.SetTimer, is AgentAction.Wait -> ANYTHING
            is AgentAction.SetToggle, is AgentAction.ScrollToText -> CONTROL
            is AgentAction.TapText, is AgentAction.TypeText -> SCREEN
            is AgentAction.PressKey -> when (action.key) {
                Key.HOME, Key.NOTIFICATIONS, Key.QUICK_SETTINGS -> ANYTHING
                Key.BACK, Key.RECENTS, Key.ENTER -> SCREEN
            }
            is AgentAction.Tap, is AgentAction.DoubleTap, is AgentAction.LongPress, is AgentAction.Swipe -> PIXELS
            is AgentAction.Drag, is AgentAction.Pinch, is AgentAction.MultiTouch,
            is AgentAction.SetAlarm, is AgentAction.OpenUrl, is AgentAction.AskUser -> NEVER
        }

        /** Where a bare-coordinates touch lands first. */
        fun touchPoint(action: AgentAction): ImagePoint? = when (action) {
            is AgentAction.Tap -> action.at
            is AgentAction.DoubleTap -> action.at
            is AgentAction.LongPress -> action.at
            is AgentAction.Swipe -> action.from
            else -> null
        }
    }
}

/** Describes screens in a form that can be stored and compared without keeping what was on them. */
internal class ScreenMatch(private val device: DeviceController, private val policy: SafetyPolicy, private val jpegQuality: Int) {

    /** What [action] relied on when it found [tree] in [app]. Null when the screen says too little to be recognised again. */
    suspend fun expected(action: AgentAction, app: String?, tree: List<UiElement>, patch: Patch?): Expected? = when (Need.of(action)) {
        Need.ANYTHING -> Expected.Anything
        Need.CONTROL -> app?.let {
            when (action) {
                is AgentAction.SetToggle -> toggleName(tree, action.label)?.let { name -> Expected.InApp(app, digest(name)) }
                else -> Expected.InApp(app, null)
            }
        }
        Need.SCREEN -> screen(app, tree, (action as? AgentAction.TapText)?.let { ScreenFinder.labelled(tree, it.text).getOrNull(it.nth - 1) ?: return null }, null)
        Need.PIXELS -> patch?.let { screen(app, tree, null, it) }
        Need.NOTHING_TO_REPEAT, Need.NEVER -> null
    }

    /**
     * The whole screen as it is for the user. Digits are left out because clocks, percentages and
     * counts move on their own, except in [target], the element about to be touched.
     */
    suspend fun screen(app: String?, tree: List<UiElement>, target: UiElement?, patch: Patch?): Expected.Screen? {
        val facts = facts(tree)
        if (app == null || facts.isEmpty()) return null
        val display = device.displaySize()
        val aim = target?.let { fact(it, ScreenFinder.normal(it.text)) }
        return Expected.Screen(digest((listOf(app, "${display.width}x${display.height}", "$aim") + facts).joinToString("\n")), facts.size, patch)
    }

    /** True when at least half of what was listed is still there, so that something changed on the page and not the page itself. */
    fun samePage(before: List<UiElement>, after: List<UiElement>): Boolean {
        val left = facts(after).toMutableList()
        val most = maxOf(left.size, facts(before).size)
        return facts(before).count(left::remove) * 2 >= most
    }

    private fun facts(tree: List<UiElement>): List<String> =
        tree.filter { it.inUse }.ifEmpty { tree }.map { fact(it, ScreenFinder.normal(it.text).replace(DIGITS, "#")) }

    suspend fun patch(shot: Screenshot, at: ImagePoint): Patch? {
        val area = Patch.area(shot.imageSize, at)
        return device.pixels(shot, area)?.let { Patch.of(shot.imageSize, at, area, it) }
    }

    /**
     * Waits for the screen to be the one [expected] describes. With [patient] it keeps looking for a
     * few seconds, for a page that is still arriving. Null when it matches, else what is different.
     */
    suspend fun mismatch(expected: Expected, action: AgentAction?, patient: Boolean): String? {
        if (expected == Expected.Anything) return null
        val started = System.nanoTime()
        var difference: String?
        var looks = 0
        while (true) {
            difference = look(expected, action) ?: return null
            if (!patient || ++looks >= LOOKS || System.nanoTime() - started > LOOK_BUDGET_NANOS) return difference
            delay(LOOK_AGAIN_MS)
        }
    }

    private suspend fun look(expected: Expected, action: AgentAction?): String? {
        val app = device.currentPackage()
        if (policy.isBlocked(app)) return "a protected app is in front"
        val tree = device.uiTree()
        return when (expected) {
            Expected.Anything -> null
            is Expected.InApp -> "the control or the app is not the same".takeIf { action == null || expected(action, app, tree, null) != expected }
            is Expected.Screen -> {
                val target = (action as? AgentAction.TapText)?.let { ScreenFinder.labelled(tree, it.text).getOrNull(it.nth - 1) }
                val now = screen(app, tree, target, null)
                when {
                    now?.print != expected.print -> "the screen is different (${now?.elements ?: 0} elements, ${expected.elements} expected)"
                    expected.patch != null && !drawnAs(expected.patch) -> "what is drawn at the place to touch is different"
                    else -> null
                }
            }
        }
    }

    private suspend fun drawnAs(wanted: Patch): Boolean {
        val shot = try {
            device.screenshot(wanted.image, jpegQuality)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
        return patch(shot, wanted.at)?.looksLike(wanted) == true
    }

    /** The label that led to the switch, so that a similar label on another page is not taken for it. */
    private fun toggleName(tree: List<UiElement>, label: String): String? {
        val control = ScreenFinder.toggle(tree, label) ?: return null
        return ScreenFinder.normal(control.text).ifEmpty { ScreenFinder.labelled(tree, label).firstOrNull()?.let { ScreenFinder.normal(it.text) } }
    }

    private fun fact(e: UiElement, label: String) = listOf(
        e.role, label, if (e.checkable) "${e.checked}" else "", ScreenFinder.normal(e.state), "${e.enabled}", "${e.editable && e.focused}",
    ).joinToString("|")

    private fun digest(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        val DIGITS = Regex("\\d+")
        const val LOOKS = 15
        const val LOOK_AGAIN_MS = 200L
        const val LOOK_BUDGET_NANOS = 3_000_000_000L
    }
}

/**
 * Passes everything through and remembers the screen each action found: the element list the
 * executor itself read last before it touched anything. So learning a run costs no extra look at
 * the screen, except before the few actions that act without reading it.
 */
internal class WatchedDevice(private val device: DeviceController) : DeviceController by device {
    private var read: List<UiElement>? = null
    private var found: List<UiElement>? = null
    private var mustRead = false

    /** True once the current action has had an effect on the device. */
    var touched = false
        private set
    var app: String? = null
        private set
    val screen: List<UiElement>? get() = found ?: read

    fun startAction(readScreen: Boolean) {
        read = null
        found = null
        app = null
        touched = false
        mustRead = readScreen
    }

    override suspend fun uiTree(): List<UiElement> = device.uiTree().also { read = it }

    override suspend fun currentPackage(): String? = device.currentPackage().also { if (app == null) app = it }

    private suspend fun <T> touching(worked: (T) -> Boolean, act: suspend () -> T): T {
        if (mustRead && found == null) {
            found = read ?: device.uiTree()
            if (app == null) app = device.currentPackage()
        }
        val before = touched
        // Assumed until it returns: an action that throws may still have done something.
        touched = true
        return act().also { touched = before || worked(it) }
    }

    private suspend fun touching(act: suspend () -> Boolean): Boolean = touching({ it }, act)

    override suspend fun dispatch(gesture: Gesture) = touching { device.dispatch(gesture) }
    override suspend fun setText(text: String, replace: Boolean) = touching({ it == SetTextResult.OK }) { device.setText(text, replace) }
    override suspend fun imeEnter() = touching { device.imeEnter() }
    override suspend fun globalAction(action: GlobalAction) = touching { device.globalAction(action) }
    override suspend fun openApp(packageName: String) = touching { device.openApp(packageName) }
    override suspend fun openSettings(action: String) = touching { device.openSettings(action) }
    override suspend fun setTimer(seconds: Int, label: String) = touching { device.setTimer(seconds, label) }
    override suspend fun setAlarm(hour: Int, minute: Int, label: String) = touching { device.setAlarm(hour, minute, label) }
    override suspend fun openUrl(url: String) = touching { device.openUrl(url) }
}
