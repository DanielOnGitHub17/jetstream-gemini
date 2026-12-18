package dev.jetstream.app.overlay

import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * The indicator's colours. The reference's bar is 15% grey glass over a blurred desktop; a phone
 * overlay gets no backdrop blur it can rely on, so the frost here is nearly opaque to keep the label
 * readable over any app, with the reference's label, waveform, button and rim colours on top.
 */
class Palette(val dark: Boolean) {
    val glass = if (dark) 0xEB2B2C2F.toInt() else 0xF0F5F6F7.toInt()
    val rim = if (dark) 0x38FFFFFF else 0x8CFFFFFF.toInt()

    /** A hairline just outside the rim, so pale glass still has an edge over a white app. */
    val outline = if (dark) 0x66000000 else 0x1A000000
    val label = if (dark) 0xFFC6C7C8.toInt() else 0xFF6D6E6E.toInt()

    /** Text that has to be read in full, such as the plan and the confirmation question. */
    val text = if (dark) 0xFFECEDEE.toInt() else 0xFF2A2B2D.toInt()
    val wave = if (dark) 0xFFE8E8E9.toInt() else 0xFF242424.toInt()
    val button = if (dark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
    val stopGlyph = if (dark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    val shadow = if (dark) 0x59000000 else 0x29000000

    companion object {
        const val SKY = 0xFF54DFFF.toInt()
        const val BLUE = 0xFF3285F8.toInt()
        const val PETAL_RIM = 0xFFB1DDFF.toInt()
        const val MILK = 0xFFEDF4FF.toInt()
        const val WALL_SIDE = 0xFF6C85BB.toInt()
        const val WALL_END = 0xFFC6D0E7.toInt()
        const val SEAM = 0xFFE8F9FF.toInt()

        /** The arrow inside the flower: black at 66% over the blue reads as the reference's navy. */
        const val CURSOR = 0xA8000000.toInt()

        fun of(resources: Resources) =
            Palette(resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
    }
}

/** A capsule or card of frosted glass, or of the flower's blue for the button that says yes. */
class GlassDrawable(
    private val density: Float,
    private val radiusDp: Float,
    private var palette: Palette,
    private val blue: Boolean = false,
) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()

    fun setPalette(palette: Palette) {
        this.palette = palette
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val radius = minOf(radiusDp * density, b.height() / 2f)
        val stroke = 1f * density
        rect.set(b.left + stroke, b.top + stroke, b.right - stroke, b.bottom - stroke)
        if (blue) {
            fill.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, Palette.SKY, Palette.BLUE, Shader.TileMode.CLAMP)
            rim.color = Palette.PETAL_RIM
        } else {
            fill.shader = null
            fill.color = palette.glass
            rim.color = palette.rim
        }
        canvas.drawRoundRect(rect, radius, radius, fill)
        rim.strokeWidth = stroke
        canvas.drawRoundRect(rect, radius, radius, rim)
        outline.color = palette.outline
        outline.strokeWidth = stroke * .5f
        rect.inset(-stroke * .75f, -stroke * .75f)
        canvas.drawRoundRect(rect, radius + stroke * .75f, radius + stroke * .75f, outline)
    }

    override fun setAlpha(alpha: Int) {
        fill.alpha = alpha
        rim.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fill.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
