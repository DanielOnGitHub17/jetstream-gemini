package dev.jetstream.core.agent

import dev.jetstream.core.device.UiElement
import dev.jetstream.core.gesture.Point
import dev.jetstream.core.screen.CoordinateMapper

object ElementFormatter {
    private const val MAX_TEXT = 80

    /**
     * A compact, numbered list of the elements worth acting on, with centres in screenshot pixels.
     * Element text comes from other apps, so it is wrapped in a tag the system prompt marks as data.
     */
    fun format(elements: List<UiElement>, mapper: CoordinateMapper, max: Int): String {
        val lines = elements.asSequence()
            .filter { it.bounds.width > 0 && it.bounds.height > 0 }
            .filter { it.text.isNotBlank() || it.clickable || it.editable || it.scrollable || it.checkable }
            .filter { mapper.displayBounds.contains(Point(it.bounds.centerX, it.bounds.centerY)) }
            .distinctBy { Triple(it.role, it.text, it.bounds) }
            .sortedWith(compareByDescending<UiElement> { it.clickable || it.editable }.thenBy { it.bounds.top }.thenBy { it.bounds.left })
            .take(max)
            .sortedWith(compareBy<UiElement> { it.bounds.top }.thenBy { it.bounds.left })
            .map { line(it, mapper) }
            .toList()
        if (lines.isEmpty()) return "<screen_elements>\n(none reported; rely on the screenshot)\n</screen_elements>"
        return lines.joinToString("\n", prefix = "<screen_elements>\n", postfix = "\n</screen_elements>")
    }

    private fun line(e: UiElement, mapper: CoordinateMapper): String {
        val (x, y) = mapper.toImage(Point(e.bounds.centerX, e.bounds.centerY))
        val flags = buildList {
            if (e.clickable) add("clickable")
            if (e.editable) add("editable")
            if (e.password) add("password")
            if (e.scrollable) add("scrollable")
            if (e.checkable) add(if (e.checked) "checked" else "unchecked")
            if (e.focused) add("focused")
            if (!e.enabled) add("disabled")
        }
        val text = if (e.password) "" else e.text.replace(Regex("\\s+"), " ").trim().take(MAX_TEXT)
        return buildString {
            append(e.role)
            if (text.isNotEmpty()) append(" \"").append(text.replace("\"", "'")).append('"')
            append(" @ (").append(x).append(',').append(y).append(')')
            if (flags.isNotEmpty()) append(" [").append(flags.joinToString(",")).append(']')
        }
    }
}
