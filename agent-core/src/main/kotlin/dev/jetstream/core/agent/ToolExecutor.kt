package dev.jetstream.core.agent

import dev.jetstream.core.device.AppMatcher
import dev.jetstream.core.device.DeviceController
import dev.jetstream.core.device.GlobalAction
import dev.jetstream.core.device.SetTextResult
import dev.jetstream.core.gesture.Gesture
import dev.jetstream.core.gesture.Gestures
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
        }
    }

    /** Leaving a protected app, waiting and talking to the user stay possible; nothing else does. */
    private suspend fun blockedReason(action: AgentAction): String? {
        val allowedAnywhere = when (action) {
            is AgentAction.Wait, is AgentAction.AskUser, is AgentAction.OpenApp, is AgentAction.UpdatePlan,
            AgentAction.TakeScreenshot -> true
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
        } ?: return null
        return if (confirm(target)) null
        else "The user did not allow this: \"${target.label}\" was not activated. Do not try it again unless they ask; tell them it is theirs to do."
    }

    private suspend fun gesture(mapper: CoordinateMapper?, build: (CoordinateMapper) -> Gesture): ToolOutcome {
        if (mapper == null) return ToolOutcome("No screenshot has been taken yet, so coordinates mean nothing.", true)
        val gesture = try {
            build(mapper)
        } catch (e: IllegalArgumentException) {
            return ToolOutcome("Invalid gesture: ${e.message}", isError = true)
        }
        return if (device.dispatch(gesture)) ToolOutcome("Done.")
        else ToolOutcome("The system did not perform the gesture.", isError = true)
    }

    private suspend fun typeText(action: AgentAction.TypeText): ToolOutcome {
        val focused = device.uiTree().filter { it.focused && (it.editable || it.password) }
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

        val PASSWORD_REFUSAL = ToolOutcome(
            "Refused: the focused field is a password field. JetStream never types passwords; " +
                "ask the user to enter it themselves.",
            isError = true,
        )
    }
}
