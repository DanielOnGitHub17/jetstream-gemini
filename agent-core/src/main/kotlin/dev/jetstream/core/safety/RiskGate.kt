package dev.jetstream.core.safety

import dev.jetstream.core.device.UiElement
import dev.jetstream.core.gesture.Point

/** A control the agent is about to activate whose label matches one of the gate's terms. */
data class RiskyTarget(val label: String, val term: String)

/**
 * Finds labels such as "Delete" or "Uninstall" under a tap. Matching is on whole words,
 * case-insensitive, and English only: a button labelled in another language, or with an icon
 * and no accessible label, is not caught. The model is told to ask first for the same actions.
 */
class RiskGate(terms: List<String> = DEFAULT_TERMS) {
    val terms: List<String> = terms.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()

    // Longest first, so "confirm payment" is reported rather than a shorter term inside it.
    private val matchers = this.terms.sortedByDescending { it.length }.map { term ->
        term to Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(term).replace(" ", "\\E\\s+\\Q") + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
    }

    fun match(label: String): String? {
        if (label.isBlank() || label.length > MAX_LABEL) return null
        return matchers.firstOrNull { (_, regex) -> regex.containsMatchIn(label) }?.first
    }

    /**
     * The risky control at [at], if any, innermost first. Every labelled element there counts, not
     * only the smallest: a dialog's button sits over the screen behind it, whose smaller labels
     * (a timestamp, a list row) are still in the tree at the same point.
     */
    fun targetAt(at: Point, elements: List<UiElement>): RiskyTarget? = elements
        .filter { it.bounds.contains(at) && it.text.isNotBlank() && !it.editable }
        .sortedBy { it.bounds.width * it.bounds.height }
        .firstNotNullOfOrNull(::target)

    fun target(element: UiElement): RiskyTarget? = match(element.text)?.let { RiskyTarget(clean(element.text), it) }

    /**
     * Pressing enter in a field usually activates the screen's main button, so a risky button on
     * screen counts. Enter never deletes, and every keyboard has a Delete key, so those terms do not.
     */
    fun submitTarget(elements: List<UiElement>): RiskyTarget? = elements
        .filter { it.clickable && it.enabled && !it.editable }
        .firstNotNullOfOrNull { e -> match(e.text)?.takeIf { it !in DESTRUCTIVE }?.let { RiskyTarget(clean(e.text), it) } }

    private fun clean(label: String) = label.replace(Regex("\\s+"), " ").trim()

    companion object {
        /** Real button labels are short; long text that happens to contain a term is prose. */
        const val MAX_LABEL = 48

        /** Out of the box only destroying something stops for a yes; everything else goes ahead. */
        val DEFAULT_TERMS: List<String> = listOf(
            "delete", "remove", "erase", "clear all", "clear data", "clear storage", "uninstall", "factory reset", "empty trash",
        )

        private val DESTRUCTIVE = DEFAULT_TERMS.toSet()

        /** Added for people who also want a stop before anything is sent or paid for. */
        val STRICT_EXTRA_TERMS: List<String> = listOf(
            "send", "post", "publish", "reply all", "share",
            "pay", "buy", "order", "purchase", "checkout", "check out", "subscribe", "donate", "book now",
            "confirm payment", "transfer", "withdraw",
            "submit",
        )

        fun parse(text: String): List<String> = text.split('\n', ',').map { it.trim() }.filter { it.isNotEmpty() }
    }
}
