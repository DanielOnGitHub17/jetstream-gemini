package dev.jetstream.core.agent

import dev.jetstream.core.device.AppMatcher
import dev.jetstream.core.device.DeviceController
import dev.jetstream.core.device.GlobalAction
import dev.jetstream.core.device.SetTextResult
import dev.jetstream.core.device.SettingsPage
import dev.jetstream.core.device.UiElement
import dev.jetstream.core.gesture.Bounds
import dev.jetstream.core.gesture.Gesture
import dev.jetstream.core.gesture.Gestures
import dev.jetstream.core.gesture.Point
import dev.jetstream.core.gesture.Stroke
import dev.jetstream.core.safety.RiskGate
import dev.jetstream.core.safety.RiskyTarget
import dev.jetstream.core.safety.SafetyPolicy
import dev.jetstream.core.screen.CoordinateMapper
import dev.jetstream.core.tools.AgentAction
import dev.jetstream.core.tools.ImagePoint
import dev.jetstream.core.tools.Key
import kotlinx.coroutines.delay

data class ToolOutcome(val message: String, val isError: Boolean = false)

/** Runs one validated action on the device, after the safety gate has had its say. */
class ToolExecutor(
    private val device: DeviceController,
    private val policy: SafetyPolicy,
    private val askUser: suspend (String) -> String?,
    private val riskGate: RiskGate? = null,
    private val confirm: suspend (RiskyTarget) -> Boolean = { false },
) {
    /** Where the last touch landed, which is the pane a bare "scroll down" most likely means. */
    private var lastTouched: Point? = null

    suspend fun execute(action: AgentAction, mapper: CoordinateMapper?): ToolOutcome {
        blockedReason(action)?.let { return ToolOutcome(it, isError = true) }
        deniedReason(action, mapper)?.let { return ToolOutcome(it, isError = true) }
        return when (action) {
            is AgentAction.Tap -> gesture(mapper) { Gestures.tap(it.point(action.at)) }
            is AgentAction.DoubleTap -> gesture(mapper) { Gestures.doubleTap(it.point(action.at)) }
            is AgentAction.LongPress -> gesture(mapper) { Gestures.longPress(it.point(action.at), action.durationMs) }
            is AgentAction.Swipe ->
                gesture(mapper) { Gestures.swipe(it.point(action.from), it.point(action.to), action.durationMs) }
            is AgentAction.Drag ->
                gesture(mapper) { Gestures.drag(it.point(action.from), it.point(action.to), action.holdMs) }
            is AgentAction.Pinch -> gesture(mapper) {
                Gestures.pinch(
                    it.point(action.center),
                    it.distanceToDisplay(action.startDistance),
                    it.distanceToDisplay(action.endDistance),
                    it.displayBounds,
                )
            }
            is AgentAction.MultiTouch -> gesture(mapper) { m ->
                Gesture(action.strokes.map { s -> Stroke(s.points.map { m.point(it) }, s.startMs, s.durationMs) })
            }
            is AgentAction.TypeText -> typeText(action)
            is AgentAction.PressKey -> pressKey(action.key)
            is AgentAction.OpenApp -> openApp(action.name)
            is AgentAction.Wait -> {
                delay(action.ms)
                ToolOutcome("Waited ${action.ms} ms.")
            }
            AgentAction.TakeScreenshot -> ToolOutcome("Screenshot attached.")
            is AgentAction.AskUser -> {
                val answer = askUser(action.question)?.trim()
                if (answer.isNullOrEmpty()) ToolOutcome("The user did not answer. Do not proceed with that step.", isError = true)
                else ToolOutcome("The user answered: $answer")
            }
            is AgentAction.UpdatePlan -> ToolOutcome("Plan shown to the user.")
            is AgentAction.TapText -> tapText(action)
            is AgentAction.SetToggle -> setToggle(action)
            is AgentAction.OpenSettings -> openSettings(action.page)
            is AgentAction.ScrollToText -> scrollToText(action)
            is AgentAction.Scroll -> scroll(action)
            is AgentAction.Finish -> ToolOutcome("Finished.")
            is AgentAction.SetTimer ->
                if (device.setTimer(action.seconds, action.label)) ToolOutcome("Timer started for ${action.seconds} seconds.")
                else ToolOutcome("No clock app on this device takes a timer directly. Open the clock app and set it there.", isError = true)
            is AgentAction.SetAlarm ->
                if (device.setAlarm(action.hour, action.minute, action.label)) {
                    ToolOutcome("Alarm set for %02d:%02d.".format(action.hour, action.minute))
                } else ToolOutcome("No clock app on this device takes an alarm directly. Open the clock app and set it there.", isError = true)
            is AgentAction.OpenUrl ->
                if (device.openUrl(action.url)) ToolOutcome("Opened the link.")
                else ToolOutcome("No app on this device opens that link.", isError = true)
            is AgentAction.SetSystem -> device.setSystem(action.setting, action.value).let {
                if (it.ok) ToolOutcome(it.state) else ToolOutcome("${it.state} Do it on screen instead.", isError = true)
            }
            is AgentAction.PressMediaKey ->
                if (device.mediaKey(action.key)) ToolOutcome("Pressed ${action.key.name.lowercase().replace('_', ' ')}.")
                else ToolOutcome("The media button could not be pressed. Use the player on screen instead.", isError = true)
            is AgentAction.StartIntent -> when {
                action.request.packageName.isNotEmpty() && policy.isBlocked(action.request.packageName) -> ToolOutcome(
                    "Refused: ${action.request.packageName} is a protected app and JetStream does not act inside it.", isError = true,
                )
                device.startIntent(action.request) -> ToolOutcome("Handed over. The app that took it is now on screen.")
                else -> ToolOutcome("No app on this device takes that request. Open the app and do it on screen instead.", isError = true)
            }
            is AgentAction.SetClipboard ->
                if (device.setClipboard(action.text)) ToolOutcome("Copied to the clipboard.")
                else ToolOutcome("The clipboard could not be set.", isError = true)
        }
    }

    /** Leaving a protected app, waiting and talking to the user stay possible; nothing else does. */
    private suspend fun blockedReason(action: AgentAction): String? {
        val allowedAnywhere = when (action) {
            is AgentAction.Wait, is AgentAction.AskUser, is AgentAction.OpenApp, is AgentAction.UpdatePlan,
            is AgentAction.OpenSettings, is AgentAction.Finish, is AgentAction.SetTimer, is AgentAction.SetAlarm,
            is AgentAction.OpenUrl, is AgentAction.SetSystem, is AgentAction.PressMediaKey, is AgentAction.StartIntent,
            is AgentAction.SetClipboard, AgentAction.TakeScreenshot -> true
            is AgentAction.PressKey -> action.key == Key.HOME || action.key == Key.BACK || action.key == Key.RECENTS
            else -> false
        }
        if (allowedAnywhere) return null
        val pkg = device.currentPackage()
        return if (policy.isBlocked(pkg)) {
            "Refused: $pkg is a protected app and JetStream does not act inside it. " +
                "Tell the user this part is theirs to do, or press home to leave."
        } else null
    }

    /** The hard stop before a tap or submit on a control labelled as sending, spending or destroying. */
    private suspend fun deniedReason(action: AgentAction, mapper: CoordinateMapper?): String? {
        val gate = riskGate ?: return null
        val target = when (action) {
            is AgentAction.Tap -> mapper?.let { gate.targetAt(it.point(action.at), device.uiTree()) }
            is AgentAction.DoubleTap -> mapper?.let { gate.targetAt(it.point(action.at), device.uiTree()) }
            is AgentAction.TypeText -> if (action.submit) gate.submitTarget(device.uiTree()) else null
            is AgentAction.PressKey -> if (action.key == Key.ENTER) gate.submitTarget(device.uiTree()) else null
            else -> null
        }
        return refusal(target)
    }

    private suspend fun refusal(target: RiskyTarget?): String? =
        if (target == null || confirm(target)) null
        else "The user did not allow this: \"${target.label}\" was not activated. Do not try it again unless they ask; tell them it is theirs to do."

    /** A page that was just asked for may still be sliding in, so a control that is missing gets a few more looks. */
    private suspend fun <T : Any> lookFor(find: (List<UiElement>) -> T?): Pair<T?, List<UiElement>> {
        val started = System.nanoTime()
        var tree = device.uiTree()
        repeat(LOOKS) {
            find(tree)?.let { return it to tree }
            // Reading a busy screen can take a few hundred milliseconds, so the looks are capped by time as well.
            if (System.nanoTime() - started > LOOK_BUDGET_NANOS) return null to tree
            delay(LOOK_AGAIN_MS)
            tree = device.uiTree()
        }
        return find(tree) to tree
    }

    private suspend fun tapOn(element: UiElement, tree: List<UiElement>): String? {
        val at = Point(element.bounds.centerX, element.bounds.centerY)
        refusal(riskGate?.let { it.target(element) ?: it.targetAt(at, tree) })?.let { return it }
        lastTouched = at
        return if (device.dispatch(Gestures.tap(at))) null else "The system did not perform the tap."
    }

    private suspend fun tapText(action: AgentAction.TapText): ToolOutcome {
        val (target, tree) = lookFor { ScreenFinder.labelled(it, action.text).getOrNull(action.nth - 1) }
        target ?: return ToolOutcome(
            "Nothing on screen is labelled \"${action.text}\"" + (if (action.nth > 1) " ${action.nth} times" else "") +
                ". If you can see it in the screenshot it has no readable label: use tap with coordinates. " +
                "Labels on this screen: ${ScreenFinder.summary(tree)}.",
            isError = true,
        )
        tapOn(target, tree)?.let { return ToolOutcome(it, isError = true) }
        return ToolOutcome("Tapped \"${ScreenFinder.normal(target.text).take(60)}\".")
    }

    private suspend fun setToggle(action: AgentAction.SetToggle): ToolOutcome {
        val wanted = if (action.on) "on" else "off"
        val (control, tree) = lookFor { ScreenFinder.toggle(it, action.label) }
        control ?: return ToolOutcome(
            "No switch labelled \"${action.label}\" is on this screen. Labels here: ${ScreenFinder.summary(tree)}.",
            isError = true,
        )
        if (control.checked == action.on) return ToolOutcome("${action.label} is already $wanted. Nothing was changed.")
        if (!control.enabled) return ToolOutcome("The ${action.label} switch is disabled and cannot be changed here.", isError = true)
        tapOn(control, tree)?.let { return ToolOutcome(it, isError = true) }
        repeat(LOOKS) {
            delay(LOOK_AGAIN_MS)
            if (ScreenFinder.toggle(device.uiTree(), action.label)?.checked == action.on) {
                return ToolOutcome("${action.label} is now $wanted.")
            }
        }
        return ToolOutcome(
            "Tapped the ${action.label} switch, but it does not read $wanted yet. Look at the screen: it may be asking something.",
            isError = true,
        )
    }

    private suspend fun openSettings(page: SettingsPage): ToolOutcome {
        val before = ScreenFinder.signature(device.uiTree())
        if (!device.openSettings(page.action)) {
            return ToolOutcome(
                "This device has no direct way to the ${page.label} settings page. Use open_settings with page main, then search or browse.",
                isError = true,
            )
        }
        repeat(PAGE_POLLS) {
            delay(PAGE_POLL_MS)
            if (ScreenFinder.signature(device.uiTree()) != before) return ToolOutcome("Opened ${page.label} settings.")
        }
        return ToolOutcome("Asked for ${page.label} settings, but the screen has not changed. Check the next screenshot.", isError = true)
    }

    private suspend fun scroll(action: AgentAction.Scroll): ToolOutcome {
        var tree = device.uiTree()
        val word = action.direction.name.lowercase()
        var moved = 0
        var where = ""
        repeat(action.pages) {
            val area = ScrollTargets.choose(tree, action.within, lastTouched, action.direction)
            val display = device.displaySize()
            // Some apps draw lists that do not say they scroll; the whole window is the best guess left.
            val bounds = area?.bounds ?: Bounds(0f, 0f, display.width.toFloat(), display.height.toFloat())
            if (area != null && where.isEmpty()) {
                where = ScrollTargets.holds(tree, area).joinToString(", ") { "\"$it\"" }.let { if (it.isEmpty()) "" else " in the part holding $it" }
            }
            val (from, to) = ScrollTargets.swipe(bounds, action.direction)
            if (!device.dispatch(Gestures.swipe(from, to, SCROLL_MS))) return ToolOutcome("The system did not perform the scroll.", isError = true)
            lastTouched = from
            device.awaitIdle(QUIET_MS, PAGE_SETTLE_MS)
            val next = device.uiTree()
            if (ScreenFinder.signature(next) == ScreenFinder.signature(tree)) {
                return if (moved == 0) {
                    ToolOutcome("Nothing moved when scrolling $word$where: it is already at the end, or that part does not scroll. Name text inside the part that should scroll.", isError = true)
                } else ToolOutcome("Scrolled $word $moved of ${action.pages} pages$where, then reached the end.")
            }
            tree = next
            moved++
        }
        return ToolOutcome("Scrolled $word ${if (moved == 1) "one page" else "$moved pages"}$where.")
    }

    private suspend fun scrollToText(action: AgentAction.ScrollToText): ToolOutcome {
        fun found(tree: List<UiElement>) = ScreenFinder.labelled(tree, action.text).firstOrNull()
        var tree = lookFor(::found).second
        repeat(MAX_SCROLLS) {
            found(tree)?.let { return ToolOutcome("\"${ScreenFinder.normal(it.text).take(60)}\" is on screen.") }
            val display = device.displaySize()
            val area = ScrollTargets.choose(tree, last = lastTouched)?.bounds
                ?: Bounds(0f, 0f, display.width.toFloat(), display.height.toFloat())
            val (from, to) = ScrollTargets.swipe(area, if (action.down) ScrollDirection.DOWN else ScrollDirection.UP)
            if (!device.dispatch(Gestures.swipe(from, to, SCROLL_MS))) {
                return ToolOutcome("The system did not perform the scroll.", isError = true)
            }
            device.awaitIdle(QUIET_MS, PAGE_SETTLE_MS)
            val next = device.uiTree()
            if (ScreenFinder.signature(next) == ScreenFinder.signature(tree)) {
                return ToolOutcome("Reached the end of the list without finding \"${action.text}\".", isError = true)
            }
            tree = next
        }
        found(tree)?.let { return ToolOutcome("\"${ScreenFinder.normal(it.text).take(60)}\" is on screen.") }
        return ToolOutcome("Scrolled $MAX_SCROLLS times without finding \"${action.text}\".", isError = true)
    }

    private suspend fun gesture(mapper: CoordinateMapper?, build: (CoordinateMapper) -> Gesture): ToolOutcome {
        if (mapper == null) return ToolOutcome("No screenshot has been taken yet, so coordinates mean nothing.", true)
        val gesture = try {
            build(mapper)
        } catch (e: IllegalArgumentException) {
            return ToolOutcome("Invalid gesture: ${e.message}", isError = true)
        }
        lastTouched = gesture.strokes.firstOrNull()?.points?.firstOrNull() ?: lastTouched
        return if (device.dispatch(gesture)) ToolOutcome("Done.")
        else ToolOutcome("The system did not perform the gesture.", isError = true)
    }

    private suspend fun typeText(action: AgentAction.TypeText): ToolOutcome {
        val focused = lookFor { tree -> tree.filter { it.focused && (it.editable || it.password) }.ifEmpty { null } }.first.orEmpty()
        if (focused.any { it.password }) return PASSWORD_REFUSAL
        return when (device.setText(action.text, action.replace)) {
            SetTextResult.PASSWORD_FIELD -> PASSWORD_REFUSAL
            SetTextResult.NO_FOCUSED_FIELD ->
                ToolOutcome("No text field has focus. Tap the field first, then type.", isError = true)
            SetTextResult.FAILED -> ToolOutcome("The field did not accept the text.", isError = true)
            SetTextResult.OK ->
                if (!action.submit) ToolOutcome("Typed.")
                else if (device.imeEnter()) ToolOutcome("Typed and submitted.")
                else ToolOutcome("Typed, but the enter key did nothing. Tap the search or send button instead.", true)
        }
    }

    private suspend fun pressKey(key: Key): ToolOutcome {
        val ok = when (key) {
            Key.BACK -> device.globalAction(GlobalAction.BACK)
            Key.HOME -> device.globalAction(GlobalAction.HOME)
            Key.RECENTS -> device.globalAction(GlobalAction.RECENTS)
            Key.NOTIFICATIONS -> device.globalAction(GlobalAction.NOTIFICATIONS)
            Key.QUICK_SETTINGS -> device.globalAction(GlobalAction.QUICK_SETTINGS)
            Key.ENTER -> device.imeEnter()
        }
        return if (ok) ToolOutcome("Pressed ${key.name.lowercase()}.")
        else ToolOutcome("Pressing ${key.name.lowercase()} had no effect.", isError = true)
    }

    private suspend fun openApp(name: String): ToolOutcome {
        val apps = device.launchableApps()
        val app = AppMatcher.best(name, apps)
            ?: return ToolOutcome("No installed app matches \"$name\".", isError = true)
        if (policy.isBlocked(app.packageName)) {
            return ToolOutcome(
                "Refused: ${app.label} is a protected app and JetStream does not open or act inside it. " +
                    "Tell the user this part is theirs to do.",
                isError = true,
            )
        }
        val before = device.currentPackage()
        if (!device.openApp(app.packageName)) return ToolOutcome("${app.label} could not be opened.", isError = true)
        return if (awaitForeground(app.packageName, before)) ToolOutcome("Opened ${app.label}.")
        else ToolOutcome("Asked the system to open ${app.label}, but it is not in front yet. Check the next screenshot.")
    }

    /**
     * A launch is asynchronous; without this the next screenshot can still show the previous app.
     * Some apps come up under a different package than their launcher entry, so a foreground
     * that has changed and stayed changed also counts.
     */
    private suspend fun awaitForeground(packageName: String, before: String?): Boolean {
        var changedPolls = 0
        repeat(FOREGROUND_POLLS) {
            val current = device.currentPackage()
            if (current == packageName) return true
            if (current != null && current != before && ++changedPolls >= SETTLED_POLLS) return true
            delay(FOREGROUND_POLL_MS)
        }
        return device.currentPackage() == packageName
    }

    private fun CoordinateMapper.point(p: ImagePoint) = toDisplay(p.x, p.y)

    private companion object {
        const val FOREGROUND_POLLS = 12
        const val FOREGROUND_POLL_MS = 250L
        const val SETTLED_POLLS = 3
        const val LOOKS = 8
        const val LOOK_AGAIN_MS = 150L
        const val LOOK_BUDGET_NANOS = 1_200_000_000L
        const val PAGE_POLLS = 30
        const val PAGE_POLL_MS = 100L
        const val QUIET_MS = 200L
        const val SETTLE_MS = 1200L

        /** A screen that never goes quiet, such as one playing video, would otherwise cost the full wait on every page. */
        const val PAGE_SETTLE_MS = 600L
        const val MAX_SCROLLS = 8
        const val SCROLL_MS = 250L

        val PASSWORD_REFUSAL = ToolOutcome(
            "Refused: the focused field is a password field. JetStream never types passwords; " +
                "ask the user to enter it themselves.",
            isError = true,
        )
    }
}
