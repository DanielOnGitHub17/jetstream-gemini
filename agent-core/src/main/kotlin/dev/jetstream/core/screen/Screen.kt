package dev.jetstream.core.screen

import dev.jetstream.core.gesture.Bounds
import dev.jetstream.core.gesture.Point
import kotlin.math.ceil
import kotlin.math.roundToInt

data class Size(val width: Int, val height: Int) {
    init {
        require(width > 0 && height > 0) { "size must be positive, got ${width}x$height" }
    }

    val longEdge: Int get() = maxOf(width, height)
}

object ScreenshotSizer {
    const val DEFAULT_LONG_EDGE = 1344
    const val MIN_LONG_EDGE = 640

    /** Limits of the model's high-resolution image tier; anything larger is resized server-side. */
    const val API_MAX_EDGE = 2576
    const val API_MAX_VISUAL_TOKENS = 4784
    private const val PATCH = 28

    /**
     * The size to downscale a screenshot to before sending. Never upscales, and never exceeds what
     * the API accepts without resizing, so model coordinates always refer to exactly this image.
     */
    fun targetSize(display: Size, maxLongEdge: Int = DEFAULT_LONG_EDGE): Size {
        var edge = minOf(maxLongEdge.coerceAtLeast(MIN_LONG_EDGE), display.longEdge, API_MAX_EDGE)
        while (true) {
            val candidate = scaleToLongEdge(display, edge)
            if (fitsApi(candidate) || edge <= PATCH) return candidate
            edge -= PATCH
        }
    }

    fun fitsApi(size: Size): Boolean {
        val cols = ceil(size.width / PATCH.toDouble()).toInt()
        val rows = ceil(size.height / PATCH.toDouble()).toInt()
        return cols * PATCH <= API_MAX_EDGE && rows * PATCH <= API_MAX_EDGE && cols * rows <= API_MAX_VISUAL_TOKENS
    }

    private fun scaleToLongEdge(display: Size, edge: Int): Size {
        val scale = edge.toDouble() / display.longEdge
        return Size(
            (display.width * scale).roundToInt().coerceAtLeast(1),
            (display.height * scale).roundToInt().coerceAtLeast(1),
        )
    }
}

/** Converts between pixels of the image the model saw and real display pixels. */
class CoordinateMapper(val image: Size, val display: Size) {
    private val sx = display.width.toFloat() / image.width
    private val sy = display.height.toFloat() / image.height

    val displayBounds: Bounds = Bounds(0f, 0f, display.width - 1f, display.height - 1f)

    fun inImage(x: Double, y: Double): Boolean =
        x >= 0 && y >= 0 && x <= image.width && y <= image.height

    fun toDisplay(x: Double, y: Double): Point = Point(
        ((x.toFloat() + 0f) * sx).coerceIn(0f, display.width - 1f),
        ((y.toFloat() + 0f) * sy).coerceIn(0f, display.height - 1f),
    )

    fun distanceToDisplay(d: Double): Float = d.toFloat() * (sx + sy) / 2f

    fun toImage(p: Point): Pair<Int, Int> = Pair(
        (p.x / sx).roundToInt().coerceIn(0, image.width),
        (p.y / sy).roundToInt().coerceIn(0, image.height),
    )
}
