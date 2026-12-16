package dev.jetstream.core.agent

import dev.jetstream.core.device.UiElement
import dev.jetstream.core.gesture.Bounds
import dev.jetstream.core.gesture.Point

enum class ScrollDirection { DOWN, UP, LEFT, RIGHT }

/**
 * Picks the part of the screen a scroll belongs in. On a screen with several panes the middle of
 * the display is often a part that does not scroll at all.
 */
object ScrollTargets {
    /** The parts of the window in use that scroll, largest first. */
    fun areas(tree: List<UiElement>): List<UiElement> = tree
        .filter { it.scrollable && it.inUse && it.bounds.width > 0 && it.bounds.height > 0 }
        .distinctBy { it.bounds }
        .sortedByDescending { size(it.bounds) }

    /**
     * The area that holds an element labelled [within]; failing that the one around [last], the
     * point last touched; failing that the largest. Null when nothing on screen says it scrolls.
     */
    fun choose(tree: List<UiElement>, within: String = "", last: Point? = null, direction: ScrollDirection = ScrollDirection.DOWN): UiElement? {
        val areas = areas(tree)
        if (areas.isEmpty()) return null
        val longest = areas.maxOf { along(it.bounds, direction) }
        // A row of chips inside a list also scrolls, and is not what a scroll down its list is after.
        fun around(p: Point) = areas.filter { it.bounds.contains(p) }.let { holding ->
            holding.filter { along(it.bounds, direction) >= longest / 3 }.minByOrNull { size(it.bounds) } ?: holding.minByOrNull { size(it.bounds) }
        }
        if (within.isNotBlank()) {
            ScreenFinder.labelled(tree, within).firstNotNullOfOrNull { around(Point(it.bounds.centerX, it.bounds.centerY)) }?.let { return it }
        }
        last?.let(::around)?.let { return it }
        return areas.first()
    }

    /** The first few things written inside [area], which tell one pane from another. */
    fun holds(tree: List<UiElement>, area: UiElement, count: Int = 3): List<String> = tree.asSequence()
        .filter { it !== area && it.text.isNotBlank() && !it.password && area.bounds.contains(Point(it.bounds.centerX, it.bounds.centerY)) }
        .sortedWith(compareBy<UiElement> { it.bounds.top }.thenBy { it.bounds.left })
        .map { it.text.replace(Regex("\\s+"), " ").trim().take(30) }
        .distinct()
        .take(count)
        .toList()

    /** A swipe inside [area] that moves its content one page [direction]. */
    fun swipe(area: Bounds, direction: ScrollDirection): Pair<Point, Point> {
        val vertical = direction == ScrollDirection.DOWN || direction == ScrollDirection.UP
        val forward = direction == ScrollDirection.DOWN || direction == ScrollDirection.RIGHT
        val length = if (vertical) area.height else area.width
        val origin = if (vertical) area.top else area.left
        val from = origin + length * (if (forward) 0.75f else 0.25f)
        val to = origin + length * (if (forward) 0.25f else 0.75f)
        return if (vertical) Point(area.centerX, from) to Point(area.centerX, to) else Point(from, area.centerY) to Point(to, area.centerY)
    }

    private fun size(b: Bounds) = b.width * b.height

    private fun along(b: Bounds, direction: ScrollDirection) =
        if (direction == ScrollDirection.DOWN || direction == ScrollDirection.UP) b.height else b.width
}
