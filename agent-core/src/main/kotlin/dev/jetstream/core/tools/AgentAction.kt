package dev.jetstream.core.tools

import dev.jetstream.core.agent.PlanItem

/** A tool call exactly as the model produced it. Input values are untrusted until parsed. */
data class ToolCall(val id: String, val name: String, val input: Map<String, Any?>)

enum class Key { BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, ENTER }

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
    data class UpdatePlan(val items: List<PlanItem>) : AgentAction
}
