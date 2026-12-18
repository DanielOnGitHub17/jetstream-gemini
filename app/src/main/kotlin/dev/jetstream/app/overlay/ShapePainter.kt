package dev.jetstream.app.overlay

import android.graphics.BlendMode
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.CornerPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.Build
import dev.jetstream.app.overlay.motion.Pose
import dev.jetstream.app.overlay.motion.lerp
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Draws the bar-or-flower shape with its shadow and the arrow inside. On Android 13 and later the glass
 * is one [GlassShader]; before that, and if the shader will not compile, it is built from Canvas paths
 * and gradients: the capsule fades out as the six-lobed outline, stretched to the same size, fades in.
 */
class ShapePainter(private val density: Float, allowShader: Boolean = true) {
    private val shader: GlassShader? = if (allowShader && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) GlassShader.create() else null
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** The outline at radius 1, made once; each frame it is stretched and turned into [flower]. */
    private val unitFlower = Path().apply {
        val halfSweep = Math.toDegrees(asin(.257 / LOBE_RADIUS) + Math.PI / 6).toFloat()
        val box = RectF()
        for (i in 0 until 6) {
            val a = Math.toRadians(i * 60.0)
            val cx = (LOBE_OFFSET * cos(a)).toFloat()
            val cy = (LOBE_OFFSET * sin(a)).toFloat()
            box.set(cx - LOBE_RADIUS, cy - LOBE_RADIUS, cx + LOBE_RADIUS, cy + LOBE_RADIUS)
            arcTo(box, i * 60f - halfSweep, 2f * halfSweep, i == 0)
        }
        close()
    }

    /** A rounded arrow pointing up and left, with the notch of a pointer, at radius 1. */
    private val unitCursor = Path().apply {
        moveTo(-.40f, -.42f)
        lineTo(.44f, -.08f)
        lineTo(.10f, .07f)
        lineTo(-.07f, .44f)
        close()
    }

    private val flower = Path()
    private val cursor = Path()
    private val capsule = RectF()
    private val matrix = Matrix()

    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glassFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glassRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val blueFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, -1f, 0f, 1f, Palette.SKY, Palette.BLUE, Shader.TileMode.CLAMP)
    }
    private val frostFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, -1f, 0f, 1f, FROST_TOP, FROST_BOTTOM, Shader.TileMode.CLAMP)
    }
    private val skyPool = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0f, 0f, 1f, Color.argb(150, 84, 223, 255), Color.argb(0, 84, 223, 255), Shader.TileMode.CLAMP)
    }
    private val milkLip = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Palette.MILK
    }
    private val sweep = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        blendMode = BlendMode.PLUS
        shader = SweepGradient(
            0f, 0f,
            intArrayOf(Color.argb(0, 255, 214, 170), Color.argb(150, 255, 214, 170), Color.argb(0, 255, 214, 170), Color.argb(0, 255, 214, 170)),
            floatArrayOf(0f, .09f, .2f, 1f),
        )
    }
    private val wall = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        // Darker where the edge runs up and down, paler along the top and bottom.
        shader = SweepGradient(
            0f, 0f,
            intArrayOf(Palette.WALL_SIDE, Palette.WALL_END, Palette.WALL_SIDE, Palette.WALL_END, Palette.WALL_SIDE),
            floatArrayOf(0f, .25f, .5f, .75f, 1f),
        )
    }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Palette.PETAL_RIM
    }
    private val seam = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Palette.SEAM
    }
    private val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.CURSOR }
    private var shadowBlur = -1
    private var lipBlur = -1
    private var cornerFor = -1f

    val usesShader: Boolean get() = shader != null

    /** [halfHeight] is the flower radius once open; [radius] is its fixed size, which sets stroke weights. */
    fun draw(canvas: Canvas, cx: Float, cy: Float, halfWidth: Float, halfHeight: Float, radius: Float, pose: Pose, palette: Palette, alpha: Float) {
        if (alpha <= 0f) return
        buildFlower(cx, cy, halfWidth, halfHeight, pose.angle)
        capsule.set(cx - halfWidth, cy - halfHeight, cx + halfWidth, cy + halfHeight)
        drawShadow(canvas, halfHeight, pose, palette, alpha)
        val glass = shader
        if (glass != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            glass.update(cx, cy, halfWidth, halfHeight, pose, palette, density)
            shaderPaint.shader = glass.runtimeShader
            shaderPaint.alpha = (alpha * 255).roundToInt()
            canvas.drawRect(capsule.left - 2f, capsule.top - 2f, capsule.right + 2f, capsule.bottom + 2f, shaderPaint)
        } else {
            drawWithCanvas(canvas, cx, cy, halfWidth, halfHeight, pose, palette, alpha)
        }
        drawCursor(canvas, cx, cy, radius, pose, alpha)
    }

    private fun buildFlower(cx: Float, cy: Float, halfWidth: Float, halfHeight: Float, angle: Float) {
        matrix.reset()
        matrix.setRotate(Math.toDegrees(angle.toDouble()).toFloat())
        matrix.postScale(halfWidth, halfHeight)
        matrix.postTranslate(cx, cy)
        unitFlower.transform(matrix, flower)
    }

    private fun drawShadow(canvas: Canvas, halfHeight: Float, pose: Pose, palette: Palette, alpha: Float) {
        val blur = (10f * density).roundToInt()
        if (blur != shadowBlur) {
            shadowBlur = blur
            shadow.maskFilter = BlurMaskFilter(blur.toFloat(), BlurMaskFilter.Blur.NORMAL)
        }
        shadow.color = palette.shadow
        val base = shadow.alpha
        canvas.save()
        canvas.translate(0f, 3f * density)
        shadow.alpha = (base * alpha * (1f - pose.petals)).roundToInt()
        if (shadow.alpha > 0) canvas.drawRoundRect(capsule, halfHeight, halfHeight, shadow)
        shadow.alpha = (base * alpha * pose.petals).roundToInt()
        if (shadow.alpha > 0) canvas.drawPath(flower, shadow)
        canvas.restore()
    }

    private fun drawWithCanvas(canvas: Canvas, cx: Float, cy: Float, halfWidth: Float, halfHeight: Float, pose: Pose, palette: Palette, alpha: Float) {
        val barShare = alpha * (1f - pose.petals)
        if (barShare > 0f) {
            glassFill.color = palette.glass
            glassFill.alpha = (Color.alpha(palette.glass) * barShare).roundToInt()
            canvas.drawRoundRect(capsule, halfHeight, halfHeight, glassFill)
            // Colour arrives a little ahead of the petals, so the capsule warms to blue before it splits.
            if (pose.tint > 0f) fillBlue(canvas, cy, halfHeight, barShare * pose.tint, pose.resting) { paint -> canvas.drawRoundRect(capsule, halfHeight, halfHeight, paint) }
            glassRim.color = palette.rim
            glassRim.alpha = (Color.alpha(palette.rim) * barShare * (1f - pose.tint)).roundToInt()
            glassRim.strokeWidth = 1.2f * density
            canvas.drawRoundRect(capsule, halfHeight, halfHeight, glassRim)
        }
        val share = alpha * pose.petals
        if (share <= 0f) return
        fillBlue(canvas, cy, halfHeight, share, pose.resting) { paint -> canvas.drawPath(flower, paint) }
        canvas.save()
        canvas.clipPath(flower)
        // A pool of sky blue high on the right, as if lit through the glass.
        matrix.setScale(halfHeight * .6f, halfHeight * .75f)
        matrix.postTranslate(cx + .29f * halfWidth, cy - .17f * halfHeight)
        skyPool.shader.setLocalMatrix(matrix)
        skyPool.alpha = (255 * share * (1f - pose.resting)).roundToInt()
        canvas.drawPath(flower, skyPool)
        // The milky lip: a soft band of light just inside the edge.
        val lip = (halfHeight * .2f).roundToInt().coerceAtLeast(1)
        if (lip != lipBlur) {
            lipBlur = lip
            milkLip.maskFilter = BlurMaskFilter(lip * .55f, BlurMaskFilter.Blur.NORMAL)
        }
        milkLip.strokeWidth = lip.toFloat()
        milkLip.alpha = (255 * share * lerp(.55f, .68f, pose.resting)).roundToInt()
        canvas.drawPath(flower, milkLip)
        // The sweeping light, brightest on the side of the rim facing it.
        val light = pose.flare * (1f + .64f * pose.fill)
        if (light > .01f) {
            matrix.setRotate(Math.toDegrees(pose.lightAngle.toDouble()).toFloat() - 32f)
            matrix.postTranslate(cx, cy)
            sweep.shader.setLocalMatrix(matrix)
            sweep.strokeWidth = halfHeight * .26f
            sweep.alpha = (255 * share * light.coerceAtMost(1f) * (1f - pose.resting * .6f)).roundToInt()
            canvas.drawPath(flower, sweep)
        }
        canvas.restore()
        // Edge: the darker wall, the pale rim on it, and a bright seam just inside.
        matrix.setTranslate(cx, cy)
        wall.shader.setLocalMatrix(matrix)
        wall.strokeWidth = 1.4f * density
        wall.alpha = (255 * share * (1f - .55f * pose.resting)).roundToInt()
        canvas.drawPath(flower, wall)
        rim.strokeWidth = 1.2f * density
        rim.alpha = (240 * share).roundToInt()
        canvas.drawPath(flower, rim)
        seam.strokeWidth = 1f * density
        seam.alpha = (190 * share).roundToInt()
        val inset = 1f - 2.2f * density / halfHeight
        canvas.save()
        canvas.scale(inset, inset, cx, cy)
        canvas.drawPath(flower, seam)
        canvas.restore()
    }

    private inline fun fillBlue(canvas: Canvas, cy: Float, halfHeight: Float, share: Float, resting: Float, draw: (Paint) -> Unit) {
        matrix.setScale(1f, halfHeight)
        matrix.postTranslate(0f, cy)
        blueFill.shader.setLocalMatrix(matrix)
        frostFill.shader.setLocalMatrix(matrix)
        blueFill.alpha = (255 * share).roundToInt()
        draw(blueFill)
        if (resting > 0f) {
            frostFill.alpha = (255 * share * resting).roundToInt()
            draw(frostFill)
        }
    }

    private fun drawCursor(canvas: Canvas, cx: Float, cy: Float, radius: Float, pose: Pose, alpha: Float) {
        if (pose.cursor <= 0f) return
        val size = radius * .68f * lerp(.88f, 1f, pose.cursor)
        if (size != cornerFor) {
            cornerFor = size
            arrow.pathEffect = CornerPathEffect(size * .22f)
        }
        matrix.setScale(size, size)
        matrix.postTranslate(cx, cy)
        unitCursor.transform(matrix, cursor)
        arrow.alpha = (Color.alpha(Palette.CURSOR) * alpha * pose.cursor * (1f - .35f * pose.resting)).roundToInt()
        canvas.drawPath(cursor, arrow)
    }

    private companion object {
        const val LOBE_OFFSET = .514
        const val LOBE_RADIUS = .486f

        // The frost the blue drains into: lilac-grey glass with a third of the blue kept, paler at the top.
        val FROST_TOP = Color.rgb(182, 210, 228)
        val FROST_BOTTOM = Color.rgb(152, 170, 208)
    }
}
