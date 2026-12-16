package dev.jetstream.core.tools

import dev.jetstream.core.agent.PlanStatus

/** A tool definition: name, description and a strict JSON schema, as plain maps. */
data class ToolSpec(val name: String, val description: String, val inputSchema: Map<String, Any>)

object ToolCatalog {
    const val TAP = "tap"
    const val DOUBLE_TAP = "double_tap"
    const val LONG_PRESS = "long_press"
    const val SWIPE = "swipe"
    const val DRAG = "drag"
    const val PINCH = "pinch"
    const val MULTI_TOUCH = "multi_touch"
    const val TYPE_TEXT = "type_text"
    const val PRESS_KEY = "press_key"
    const val OPEN_APP = "open_app"
    const val WAIT = "wait"
    const val SCREENSHOT = "screenshot"
    const val ASK_USER = "ask_user"
    const val UPDATE_PLAN = "update_plan"

    val KEYS: List<String> = Key.entries.map { it.name.lowercase() }
    val PLAN_STATUSES: List<String> = PlanStatus.entries.map { it.wire }
    const val MAX_PLAN_ITEMS = 12

    private val number = mapOf("type" to "number")
    private val integer = mapOf("type" to "integer")
    private val string = mapOf("type" to "string")
    private val boolean = mapOf("type" to "boolean")

    private fun described(base: Map<String, Any>, description: String) = base + ("description" to description)

    private fun obj(vararg properties: Pair<String, Map<String, Any>>): Map<String, Any> = mapOf(
        "type" to "object",
        "properties" to linkedMapOf(*properties),
        "required" to properties.map { it.first },
        "additionalProperties" to false,
    )

    private const val PX = "in pixels of the latest screenshot"

    val all: List<ToolSpec> = listOf(
        ToolSpec(
            TAP,
            "Tap once at a point. Use for buttons, links, list items and focusing text fields.",
            obj("x" to described(number, "X $PX"), "y" to described(number, "Y $PX")),
        ),
        ToolSpec(
            DOUBLE_TAP,
            "Tap twice quickly at a point, e.g. to zoom a map or photo or select a word.",
            obj("x" to described(number, "X $PX"), "y" to described(number, "Y $PX")),
        ),
        ToolSpec(
            LONG_PRESS,
            "Press and hold at a point, e.g. to open a context menu or start a selection.",
            obj(
                "x" to described(number, "X $PX"),
                "y" to described(number, "Y $PX"),
                "duration_ms" to described(integer, "Hold time in milliseconds, 300 to 5000. Use 700 if unsure."),
            ),
        ),
        ToolSpec(
            SWIPE,
            "Slide one finger from a start point to an end point. Use for scrolling (swipe up to scroll " +
                "down), paging and flicks. A short duration is a flick, a long one a slow scroll.",
            obj(
                "x1" to described(number, "Start X $PX"),
                "y1" to described(number, "Start Y $PX"),
                "x2" to described(number, "End X $PX"),
                "y2" to described(number, "End Y $PX"),
                "duration_ms" to described(integer, "Travel time in milliseconds, 50 to 5000. Use 300 if unsure."),
            ),
        ),
        ToolSpec(
            DRAG,
            "Press and hold at a start point, then move to an end point and release. Use to move icons, " +
                "reorder lists and drag sliders, where a plain swipe would scroll instead.",
            obj(
                "x1" to described(number, "Start X $PX"),
                "y1" to described(number, "Start Y $PX"),
                "x2" to described(number, "End X $PX"),
                "y2" to described(number, "End Y $PX"),
                "hold_ms" to described(integer, "Hold time before moving, 0 to 5000 ms. Use 600 to pick up an item."),
            ),
        ),
        ToolSpec(
            PINCH,
            "Two-finger pinch around a centre point. end_distance larger than start_distance zooms in; " +
                "smaller zooms out.",
            obj(
                "center_x" to described(number, "Centre X $PX"),
                "center_y" to described(number, "Centre Y $PX"),
                "start_distance" to described(number, "Distance between the fingers at the start, $PX"),
                "end_distance" to described(number, "Distance between the fingers at the end, $PX"),
            ),
        ),
        ToolSpec(
            MULTI_TOUCH,
            "Generic multi-finger gesture for anything the other tools cannot express (rotation, " +
                "three-finger swipes). Each stroke is one finger following its points in order.",
            obj(
                "strokes" to mapOf(
                    "type" to "array",
                    "description" to "1 to 10 simultaneous finger paths",
                    "items" to obj(
                        "points" to mapOf(
                            "type" to "array",
                            "description" to "Path of this finger, 1 to 50 points $PX",
                            "items" to obj("x" to number, "y" to number),
                        ),
                        "start_ms" to described(integer, "When this finger touches down, ms from gesture start"),
                        "duration_ms" to described(integer, "How long this finger takes to travel its path, ms"),
                    ),
                ),
            ),
        ),
        ToolSpec(
            TYPE_TEXT,
            "Type into the text field that currently has focus. Tap the field first if nothing is " +
                "focused. Typing into password fields is refused.",
            obj(
                "text" to described(string, "The text to enter"),
                "replace" to described(boolean, "true replaces the field's content; false appends to it"),
                "submit" to described(boolean, "true presses the keyboard's enter/search/send key afterwards"),
            ),
        ),
        ToolSpec(
            PRESS_KEY,
            "Press a system key. back and home navigate; recents shows open apps; notifications and " +
                "quick_settings open the shade; enter presses the keyboard action key.",
            obj("key" to mapOf("type" to "string", "enum" to KEYS)),
        ),
        ToolSpec(
            OPEN_APP,
            "Open an installed app by its name, e.g. \"Settings\" or \"YouTube\". Prefer this over " +
                "hunting for the icon on the home screen.",
            obj("name" to described(string, "App name as shown under its icon")),
        ),
        ToolSpec(
            WAIT,
            "Wait for the screen to finish loading or animating before the next screenshot.",
            obj("ms" to described(integer, "Milliseconds to wait, 100 to 10000")),
        ),
        ToolSpec(
            SCREENSHOT,
            "Look at the screen again without doing anything. A fresh screenshot already follows " +
                "every action, so this is only needed to re-check a screen that changes on its own.",
            obj(),
        ),
        ToolSpec(
            ASK_USER,
            "Ask the user a question and wait for the spoken or typed answer. Call this to confirm " +
                "before sending a message, buying, deleting or sharing personal data, and when the " +
                "request is ambiguous.",
            obj("question" to described(string, "One short question, read aloud to the user")),
        ),
        ToolSpec(
            UPDATE_PLAN,
            "Show the user your checklist for this request, replacing the previous one. Use it when the " +
                "request has more than one goal or needs more than a few steps, and call it again whenever " +
                "an item changes status. Send it in the same turn as your next action.",
            obj(
                "items" to mapOf(
                    "type" to "array",
                    "description" to "The whole checklist in order, 1 to $MAX_PLAN_ITEMS items",
                    "items" to obj(
                        "title" to described(string, "A few words naming the goal, e.g. \"Turn on dark theme\""),
                        "status" to mapOf("type" to "string", "enum" to PLAN_STATUSES),
                    ),
                ),
            ),
        ),
    )

    val names: Set<String> = all.map { it.name }.toSet()
}
