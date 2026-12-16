package dev.jetstream.core

import dev.jetstream.core.gesture.Point
import dev.jetstream.core.screen.CoordinateMapper
import dev.jetstream.core.screen.ScreenshotSizer
import dev.jetstream.core.screen.Size
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScreenTest {
    @Test
    fun `pixel tablet landscape is downscaled to the default long edge`() {
        assertEquals(Size(1344, 840), ScreenshotSizer.targetSize(Size(2560, 1600)))
    }

    @Test
    fun `galaxy s24 portrait keeps its aspect ratio`() {
        assertEquals(Size(620, 1344), ScreenshotSizer.targetSize(Size(1080, 2340)))
    }

    @Test
    fun `small displays are never upscaled`() {
        assertEquals(Size(800, 480), ScreenshotSizer.targetSize(Size(800, 480), 1344))
    }

    @Test
    fun `result always fits the API limits so it is not resized again`() {
        for (edge in listOf(640, 1000, 1344, 2000, 2576, 4000)) {
            for (display in listOf(Size(2560, 1600), Size(1600, 2560), Size(1080, 2340), Size(3120, 1440), Size(2000, 2000))) {
                val size = ScreenshotSizer.targetSize(display, edge)
                assertTrue(ScreenshotSizer.fitsApi(size), "$size from $display at $edge")
                assertTrue(size.longEdge <= maxOf(edge, ScreenshotSizer.MIN_LONG_EDGE))
            }
        }
        assertFalse(ScreenshotSizer.fitsApi(Size(2576, 2576)))
    }

    @Test
    fun `image coordinates scale to display pixels`() {
        val mapper = CoordinateMapper(Size(1344, 840), Size(2560, 1600))
        val p = mapper.toDisplay(672.0, 420.0)
        assertEquals(1280f, p.x, 0.01f)
        assertEquals(800f, p.y, 0.01f)
        assertEquals(Pair(672, 420), mapper.toImage(Point(1280f, 800f)))
    }

    @Test
    fun `edge coordinates are clamped onto the display`() {
        val mapper = CoordinateMapper(Size(620, 1344), Size(1080, 2340))
        assertEquals(Point(1079f, 2339f), mapper.toDisplay(620.0, 1344.0))
        assertEquals(Point(0f, 0f), mapper.toDisplay(0.0, 0.0))
    }

    @Test
    fun `distances scale with the image`() {
        val mapper = CoordinateMapper(Size(1344, 840), Size(2560, 1600))
        assertEquals(190.476f, mapper.distanceToDisplay(100.0), 0.01f)
    }
}
