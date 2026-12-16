package dev.jetstream.app.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.animation.DecelerateInterpolator
import dev.jetstream.core.gesture.Gesture
import dev.jetstream.core.gesture.Point

/** Draws where the agent touches: a ripple at each finger-down point and a trail along its path. */
class RippleView(context: Context) : View(context) {
    private class Mark(val points: List<Point>, var progress: Float = 0f)

    private val marks = ArrayList<Mark>()
    private val density = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF38BDF8.toInt() }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val trail = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF38BDF8.toInt()
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 6f * density
    }
    private val origin = IntArray(2)

    fun show(gesture: Gesture) {
        gesture.strokes.forEach { stroke ->
            val mark = Mark(stroke.points)
            marks += mark
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = (stroke.endMs + FADE_MS).coerceAtMost(MAX_MS)
                startDelay = stroke.startMs
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    mark.progress = it.animatedValue as Float
                    if (mark.progress >= 1f) marks.remove(mark)
                    invalidate()
                }
                start()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(origin)
        canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
        for (mark in marks) {
            val alpha = ((1f - mark.progress) * 200).toInt().coerceIn(0, 255)
            val first = mark.points.first()
            if (mark.points.size > 1) {
                trail.alpha = alpha / 2
                mark.points.zipWithNext { a, b -> canvas.drawLine(a.x, a.y, b.x, b.y, trail) }
            }
            val radius = (14f + 30f * mark.progress) * density
            fill.alpha = alpha / 2
            ring.alpha = alpha
            canvas.drawCircle(first.x, first.y, radius, fill)
            canvas.drawCircle(first.x, first.y, radius, ring)
            if (mark.points.size > 1) {
                val last = mark.points.last()
                canvas.drawCircle(last.x, last.y, 10f * density, fill)
            }
        }
    }

    private companion object {
        const val FADE_MS = 450L
        const val MAX_MS = 4000L
    }
}
