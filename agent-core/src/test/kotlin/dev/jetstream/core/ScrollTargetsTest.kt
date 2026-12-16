package dev.jetstream.core

import dev.jetstream.core.agent.ElementFormatter
import dev.jetstream.core.agent.ScrollDirection
import dev.jetstream.core.agent.ScrollTargets
import dev.jetstream.core.device.UiElement
import dev.jetstream.core.gesture.Bounds
import dev.jetstream.core.gesture.Point
import dev.jetstream.core.screen.CoordinateMapper
import dev.jetstream.core.screen.Size
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScrollTargetsTest {
    private fun text(label: String, left: Float, top: Float) = UiElement("text", label, Bounds(left, top, left + 300f, top + 60f))
    private fun list(left: Float, top: Float, right: Float, bottom: Float) =
        UiElement("list", "", Bounds(left, top, right, bottom), scrollable = true)

    /** A rail, a list taking a third of the width, and an empty pane across the middle of a 2560 x 1600 display. */
    private val leftList = list(150f, 0f, 1024f, 1600f)
    private val twoPane = listOf(
        leftList,
        text("Status", 200f, 200f),
        text("Channels", 200f, 900f),
        text("Nothing selected", 1500f, 780f),
    )

    private val detail = list(1024f, 0f, 2560f, 1600f)
    private val bothScroll = listOf(leftList, detail, text("Network", 200f, 300f), text("Hotspot", 1300f, 400f))

    @Test
    fun `a bare scroll goes to the only pane that scrolls, not the middle of the display`() {
        val area = ScrollTargets.choose(twoPane)!!
        assertEquals(leftList, area)
        val (from, to) = ScrollTargets.swipe(area.bounds, ScrollDirection.DOWN)
        assertEquals(587f, from.x)
        assertTrue(from.x < 1024f && to.x < 1024f)
        assertTrue(from.y > to.y)
    }

    @Test
    fun `named text picks the pane that holds it`() {
        assertEquals(leftList, ScrollTargets.choose(bothScroll, within = "network"))
        assertEquals(detail, ScrollTargets.choose(bothScroll, within = "Hotspot"))
    }

    @Test
    fun `with nothing named the pane last touched wins over the largest`() {
        assertEquals(detail, ScrollTargets.choose(bothScroll))
        assertEquals(leftList, ScrollTargets.choose(bothScroll, last = Point(400f, 500f)))
        assertEquals(detail, ScrollTargets.choose(bothScroll, within = "no such text"))
    }

    @Test
    fun `a row of chips inside a list is not the target of a scroll down the list`() {
        val chips = list(150f, 100f, 1024f, 180f)
        val tree = listOf(leftList, chips, text("All", 200f, 110f))
        assertEquals(leftList, ScrollTargets.choose(tree, within = "All", direction = ScrollDirection.DOWN))
        assertEquals(chips, ScrollTargets.choose(tree, within = "All", direction = ScrollDirection.RIGHT))
    }

    @Test
    fun `what lies behind the window in use and a screen with no list give no target`() {
        assertNull(ScrollTargets.choose(listOf(leftList.copy(inUse = false), text("Status", 200f, 200f))))
        assertNull(ScrollTargets.choose(listOf(text("Status", 200f, 200f))))
    }

    @Test
    fun `swipes run the right way for each direction`() {
        val b = Bounds(0f, 0f, 1000f, 2000f)
        assertEquals(Point(500f, 500f) to Point(500f, 1500f), ScrollTargets.swipe(b, ScrollDirection.UP))
        assertEquals(Point(750f, 1000f) to Point(250f, 1000f), ScrollTargets.swipe(b, ScrollDirection.RIGHT))
        assertEquals(Point(250f, 1000f) to Point(750f, 1000f), ScrollTargets.swipe(b, ScrollDirection.LEFT))
    }

    @Test
    fun `the screen description says which parts scroll and what they hold`() {
        val mapper = CoordinateMapper(Size(1280, 800), Size(2560, 1600))
        val described = ElementFormatter.format(twoPane, mapper, 40)
        assertTrue("scrolls: x 75-512, y 0-800, holds \"Status\", \"Channels\"" in described, described)
    }
}
