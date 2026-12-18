package dev.jetstream.core.agent

import dev.jetstream.core.device.UiElement
import kotlin.math.abs

/** Finds controls on the live screen by what they are labelled, so the model does not have to aim. */
object ScreenFinder {
    /** The smallest labelled element in the window in use that holds [point]. */
    fun at(elements: List<UiElement>, point: dev.jetstream.core.gesture.Point): UiElement? =
        elements.filter { it.inUse && it.text.isNotBlank() && it.bounds.contains(point) }.minByOrNull { it.bounds.width * it.bounds.height }

    fun normal(text: String): String = text.lowercase().replace(Regex("\\s+"), " ").trim()

    /** Elements labelled [text] in reading order: exact matches if there are any, else labels starting with it, else containing it. */
    fun labelled(elements: List<UiElement>, text: String): List<UiElement> {
        val wanted = normal(text)
        if (wanted.isEmpty()) return emptyList()
        val visible = elements
            .filter { it.enabled && !it.password && it.text.isNotBlank() && it.bounds.width > 0 && it.bounds.height > 0 }
            .distinctBy { normal(it.text) to it.bounds }
            .sortedWith(compareBy<UiElement> { it.bounds.top }.thenBy { it.bounds.left })
        val tiers = listOf<(String) -> Boolean>({ it == wanted }, { it.startsWith(wanted) }, { wanted in it })
        return tiers.firstNotNullOfOrNull { matches -> visible.filter { matches(normal(it.text)) }.ifEmpty { null } }.orEmpty()
    }

    /**
     * The switch or checkbox that [label] names: one carrying the label itself, the smallest one
     * wrapped around the label, or the nearest one on the label's row.
     */
    fun toggle(elements: List<UiElement>, label: String): UiElement? {
        val controls = elements.filter { it.checkable && it.bounds.width > 0 && it.bounds.height > 0 }
        if (controls.isEmpty()) return null
        labelled(controls, label).firstOrNull()?.let { return it }
        for (name in labelled(elements.filter { !it.checkable }, label)) {
            val x = name.bounds.centerX
            val y = name.bounds.centerY
            controls.filter { it.bounds.left <= x && x <= it.bounds.right && it.bounds.top <= y && y <= it.bounds.bottom }
                .minByOrNull { it.bounds.width * it.bounds.height }
                ?.let { return it }
            controls.filter { abs(it.bounds.centerY - y) <= maxOf(name.bounds.height, it.bounds.height) * ROW_SLACK }
                .minByOrNull { abs(it.bounds.centerX - x) }
                ?.let { return it }
        }
        return null
    }

    /** A short list of the labels on screen, for the message that says one was not found. */
    fun summary(elements: List<UiElement>, only: (UiElement) -> Boolean = { true }): String =
        elements.filter { only(it) && it.text.isNotBlank() && !it.password }
            .map { it.text.replace(Regex("\\s+"), " ").trim().take(MAX_LABEL) }
            .distinct()
            .take(MAX_LISTED)
            .joinToString("; ")
            .ifEmpty { "nothing labelled" }

    fun signature(elements: List<UiElement>): Int = elements.map { Triple(it.text, it.bounds.top, it.checked) }.hashCode()

    private const val ROW_SLACK = 1.2f
    private const val MAX_LABEL = 40
    private const val MAX_LISTED = 24
}
