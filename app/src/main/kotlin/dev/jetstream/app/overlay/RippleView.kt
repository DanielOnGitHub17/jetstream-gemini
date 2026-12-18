package dev.jetstream.app.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.CornerPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator
import dev.jetstream.app.overlay.motion.Easing
import dev.jetstream.app.overlay.motion.clamp01
import dev.jetstream.app.overlay.motion.lerp
import dev.jetstream.core.gesture.Bounds
import dev.jetstream.core.gesture.Gesture
import dev.jetstream.core.gesture.Point
import dev.jetstream.core.gesture.Stroke
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Where the agent touches, drawn like the indicator's own pointer: a dark arrow with a white edge
 * lands on the point with a ring of blue glass spreading under it, follows a swipe along a soft blue
 * trail, and fades. The spot the user is asked to tap gets a breathing ring of the same glass.
 */
class RippleView(context: Context) : View(context) {
    private class Mark(val stroke: Stroke, val totalMs: Float, var elapsedMs: Float = 0f)

    private val marks = ArrayList<Mark>()
    private val density = resources.displayMetrics.density
    private val origin = IntArray(2)

    private val ringFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.SKY }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = Palette.BLUE
    }
    private val trail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 7f * density
        color = Palette.SKY
    }
    private val trailCore = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 2f * density
        color = Palette.MILK
    }
    private val cursorEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 3.2f * density
        color = 0xFFFFFFFF.toInt()
        setShadowLayer(4f * density, 0f, 2f * density, 0x55000000)
    }
    private val cursorFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.CURSOR }

    /** A rounded pointer with its tip at the origin, about 22 dp across. */
    private val unitCursor = Path().apply {
        moveTo(0f, 0f)
        lineTo(.84f, .34f)
        lineTo(.50f, .49f)
        lineTo(.33f, .86f)
        close()
    }
    private val cursor = Path()
    private val trailPath = Path()
    private val matrix = Matrix()
    private val box = RectF()

    private var spot: Bounds? = null
    private var pulse: ValueAnimator? = null
    private var spotPhase = .35f
    private val spotRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
    }
    private val spotGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f * density
        color = Palette.SKY
        maskFilter = BlurMaskFilter(6f * density, BlurMaskFilter.Blur.NORMAL)
    }

    init {
        val corner = CornerPathEffect(.16f * CURSOR_DP * density)
        cursorEdge.pathEffect = corner
        cursorFill.pathEffect = corner
    }

    /** A breathing ring around [bounds], or none when it is null. Still, at a fixed size, with animations off. */
    fun spot(bounds: Bounds?) {
        spot = bounds
        pulse?.cancel()
        pulse = null
        spotPhase = .35f
        if (bounds != null) {
            spotRing.shader = LinearGradient(0f, bounds.top, 0f, bounds.bottom, Palette.SKY, Palette.BLUE, Shader.TileMode.CLAMP)
            if (ValueAnimator.areAnimatorsEnabled()) {
                pulse = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = PULSE_MS
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener { a ->
                        spotPhase = a.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }
        }
        invalidate()
    }

    fun show(gesture: Gesture) {
        gesture.strokes.forEach { stroke ->
            val travelMs = (stroke.holdMs + stroke.durationMs).toFloat()
            val mark = Mark(stroke, (travelMs + FADE_MS).coerceAtMost(MAX_MS))
            marks += mark
            ValueAnimator.ofFloat(0f, mark.totalMs).apply {
                duration = mark.totalMs.toLong()
                startDelay = stroke.startMs
                interpolator = LinearInterpolator()
                addUpdateListener {
                    mark.elapsedMs = it.animatedValue as Float
                    if (it.animatedFraction >= 1f) marks.remove(mark)
                    invalidate()
                }
                start()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(origin)
        canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
        spot?.let { drawSpot(canvas, it) }
        for (mark in marks) drawMark(canvas, mark)
    }

    private fun drawSpot(canvas: Canvas, b: Bounds) {
        val breath = (1f - kotlin.math.cos(spotPhase * 2f * Math.PI.toFloat())) / 2f
        val grow = (6f + 6f * breath) * density
        val radius = 16f * density + grow
        box.set(b.left - grow, b.top - grow, b.right + grow, b.bottom + grow)
        spotGlow.alpha = (90 + 80 * breath).roundToInt()
        canvas.drawRoundRect(box, radius, radius, spotGlow)
        spotRing.alpha = 255
        canvas.drawRoundRect(box, radius, radius, spotRing)
    }

    private fun drawMark(canvas: Canvas, mark: Mark) {
        val stroke = mark.stroke
        val t = mark.elapsedMs
        val travelMs = (stroke.holdMs + stroke.durationMs).toFloat()
        val fadeOut = 1f - clamp01((t - travelMs) / FADE_MS)
        val down = stroke.points.first()

        // The press: blue glass spreading from the point, gone in under half a second.
        val press = clamp01(t / PRESS_MS)
        if (press < 1f) {
            val r = lerp(10f, 34f, SPREAD(press)) * density
            ringFill.alpha = (70 * (1f - press)).roundToInt()
            ring.alpha = (220 * (1f - press)).roundToInt()
            canvas.drawCircle(down.x, down.y, r, ringFill)
            canvas.drawCircle(down.x, down.y, r, ring)
        }

        // Where the finger has got to along the path, holding first if the stroke holds.
        val travel = clamp01((t - stroke.holdMs) / stroke.durationMs.coerceAtLeast(1L))
        val at = pointAlong(stroke.points, travel)
        if (stroke.points.size > 1 && travel > 0f) {
            buildTrail(stroke.points, travel, at)
            trail.alpha = (110 * fadeOut).roundToInt()
            trailCore.alpha = (170 * fadeOut).roundToInt()
            canvas.drawPath(trailPath, trail)
            canvas.drawPath(trailPath, trailCore)
        }

        val appear = clamp01(t / APPEAR_MS)
        val alpha = appear * fadeOut
        if (alpha <= 0f) return
        val size = CURSOR_DP * density * lerp(.88f, 1f, Easing.Standard(appear))
        matrix.setScale(size, size)
        matrix.postTranslate(at.x, at.y)
        unitCursor.transform(matrix, cursor)
        cursorEdge.alpha = (255 * alpha).roundToInt()
        cursorFill.alpha = (0xA8 * alpha).roundToInt()
        canvas.drawPath(cursor, cursorEdge)
        canvas.drawPath(cursor, cursorFill)
    }

    private fun buildTrail(points: List<Point>, travel: Float, end: Point) {
        trailPath.reset()
        trailPath.moveTo(points[0].x, points[0].y)
        val total = length(points)
        var left = total * travel
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            val leg = hypot(b.x - a.x, b.y - a.y)
            if (leg >= left) break
            trailPath.lineTo(b.x, b.y)
            left -= leg
        }
        trailPath.lineTo(end.x, end.y)
    }

    private fun pointAlong(points: List<Point>, travel: Float): Point {
        if (points.size == 1 || travel <= 0f) return points.first()
        var left = length(points) * travel
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            val leg = hypot(b.x - a.x, b.y - a.y)
            if (leg >= left && leg > 0f) {
                val f = left / leg
                return Point(lerp(a.x, b.x, f), lerp(a.y, b.y, f))
            }
            left -= leg
        }
        return points.last()
    }

    private fun length(points: List<Point>): Float {
        var sum = 0f
        for (i in 1 until points.size) sum += hypot(points[i].x - points[i - 1].x, points[i].y - points[i - 1].y)
        return sum
    }

    private companion object {
        const val FADE_MS = 450f
        const val MAX_MS = 4000f
        const val PULSE_MS = 2200L
        const val PRESS_MS = 450f
        const val APPEAR_MS = 120f
        const val CURSOR_DP = 22f
        val SPREAD = Easing.bezier(.25f, .767046f, .53f, 1f)
    }
}
