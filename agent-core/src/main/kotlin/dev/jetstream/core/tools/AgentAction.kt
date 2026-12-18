package dev.jetstream.core.tools

import dev.jetstream.core.agent.PlanItem
import dev.jetstream.core.agent.ScrollDirection
import dev.jetstream.core.device.IntentRequest
import dev.jetstream.core.device.MediaKey
import dev.jetstream.core.device.SettingsPage
import dev.jetstream.core.device.SystemSetting

/** A tool call exactly as the model produced it. Input values are untrusted until parsed. */
data class ToolCall(val id: String, val name: String, val input: Map<String, Any?>)

enum class Key { BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, ENTER, DPAD_UP, DPAD_DOWN, DPAD_LEFT, DPAD_RIGHT, DPAD_CENTER }

data class ImagePoint(val x: Double, val y: Double)

data class StrokeSpec(val points: List<ImagePoint>, val startMs: Long, val durationMs: Long)

/** A validated tool call. Coordinates are still pixels of the screenshot the model was sent. */
sealed interface AgentAction {
    data class Tap(val at: ImagePoint) : AgentAction
    data class DoubleTap(val at: ImagePoint) : AgentAction
    data class LongPress(val at: ImagePoint, val durationMs: Long) : AgentAction
    data class Swipe(val from: ImagePoint, val to: ImagePoint, val durationMs: Long) : AgentAction
    data class Drag(val from: ImagePoint, val to: ImagePoint, val holdMs: Long) : AgentAction
    data class Pinch(val center: ImagePoint, val startDistance: Double, val endDistance: Double) : AgentAction
    data class MultiTouch(val strokes: List<StrokeSpec>) : AgentAction
    data class TypeText(val text: String, val replace: Boolean, val submit: Boolean) : AgentAction
    data class PressKey(val key: Key) : AgentAction
    data class OpenApp(val name: String) : AgentAction
    data class Wait(val ms: Long) : AgentAction
    data object TakeScreenshot : AgentAction
    data class AskUser(val question: String) : AgentAction

    /** The user is asked to tap [label] themselves, at [at] when known, and the task waits until the screen changes. */
    data class AskUserToTap(val label: String, val at: ImagePoint?) : AgentAction
    data class UpdatePlan(val items: List<PlanItem>) : AgentAction
    data class TapText(val text: String, val nth: Int) : AgentAction
    data class SetToggle(val label: String, val on: Boolean) : AgentAction
    data class OpenSettings(val page: SettingsPage) : AgentAction
    data class ScrollToText(val text: String, val down: Boolean) : AgentAction
    data class Scroll(val direction: ScrollDirection, val within: String, val pages: Int) : AgentAction
    data class Finish(val message: String) : AgentAction
    data class SetTimer(val seconds: Int, val label: String) : AgentAction
    data class SetAlarm(val hour: Int, val minute: Int, val label: String) : AgentAction
    data class OpenUrl(val url: String) : AgentAction
    data class SetSystem(val setting: SystemSetting, val value: Int) : AgentAction
    data class PressMediaKey(val key: MediaKey) : AgentAction
    data class StartIntent(val request: IntentRequest) : AgentAction
    data class SetClipboard(val text: String) : AgentAction
}
