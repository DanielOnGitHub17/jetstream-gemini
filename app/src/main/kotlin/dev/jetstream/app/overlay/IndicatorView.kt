package dev.jetstream.app.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.View
import android.widget.FrameLayout
import dev.jetstream.app.overlay.motion.Channel
import dev.jetstream.app.overlay.motion.Choreography
import dev.jetstream.app.overlay.motion.Mode
import dev.jetstream.app.overlay.motion.Pose
import dev.jetstream.app.overlay.motion.Segment
import dev.jetstream.app.overlay.motion.Spring
import dev.jetstream.app.overlay.motion.Timeline
import dev.jetstream.app.overlay.motion.Track
import dev.jetstream.app.overlay.motion.clamp01
import dev.jetstream.app.overlay.motion.lerp
import dev.jetstream.app.overlay.motion.smoothstep
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The indicator: the voice bar, the flower it opens into and the label pill under the flower, all
 * drawn here so the bar can turn into the flower in one piece. Two transparent children, [body] and
 * [stop], take the touches and carry what TalkBack reads; they sit where the shapes will settle.
 *
 * Frames run only while something moves: a transition, the flower breathing while it listens or
 * works, or the waveform following the voice. Resting, idle, hidden for a screenshot or with
 * animations turned off in the system, it draws nothing new.
 */
class IndicatorView(context: Context) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density

    private var palette = Palette.of(resources)
    private var painter = ShapePainter(density)
    private val choreography = Choreography()
    private val pose = Pose()

    /** Talk to JetStream: the bar, or the flower. Drags move the whole overlay. */
    val body = View(context).apply {
        isClickable = true
        isFocusable = true
        contentDescription = "Talk to JetStream"
    }

    /** The pill under the flower: all of it stops, so the target stays large while JetStream is acting. */
    val stop = View(context).apply {
        isClickable = true
        isFocusable = true
        contentDescription = "Stop JetStream"
        visibility = GONE
    }

    private var mode = Mode.IDLE
    private var shown = false
    private var stopShown = false

    private val labelPaint = textPaint(15f, 500)
    private val pillPaint = textPaint(14f, 500)
    private val captionPaint = textPaint(12f, 500)
    private val barLabel = FadingLabel(labelPaint, MAX_LABEL_DP, maxLines = 2)
    private val pillLabel = FadingLabel(pillPaint, MAX_LABEL_DP, maxLines = 2)
    private val caption = StaticLayout.Builder.obtain(OFFER_CAPTION, 0, OFFER_CAPTION.length, captionPaint, dp(MAX_LABEL_DP).toInt()).build()

    private val barHalfWidth = Spring(dp(MIN_BAR_DP / 2), stiffness = 380f, dampingRatio = .82f, precision = .25f)
    private val barHalfHeight = Spring(dp(BAR_DP / 2), stiffness = 380f, dampingRatio = .9f, precision = .25f)
    private val pillWidth = Spring(dp(96f), stiffness = 420f, dampingRatio = .86f, precision = .25f)
    private val pillHeight = Spring(dp(PILL_DP), stiffness = 420f, dampingRatio = .9f, precision = .25f)
    private val pillPresent = Spring(0f, stiffness = 300f, dampingRatio = 1f)
    private val waveShown = Spring(0f, stiffness = 300f, dampingRatio = 1f)
    private val voice = Spring(0f, stiffness = 260f, dampingRatio = .85f)
    private val bars = Array(4) { Spring(REST_BAR, stiffness = 900f, dampingRatio = .55f, precision = .05f) }
    private var levelTarget = 0f

    /** Set while a screenshot is being taken: the overlay is invisible then, so nothing needs drawing. */
    var suspended = false
        set(value) {
            field = value
            if (!value) schedule()
        }

    private var scheduled = false
    private var lastFrame = 0L
    private val frame = Choreographer.FrameCallback { tick() }

    init {
        setWillNotDraw(false)
        clipChildren = false
        addView(body)
        addView(stop)
    }

    /** Takes a new state. Every part moves from where it is now, so calls can come at any moment. */
    fun show(next: Mode, label: String, offer: String?, stopVisible: Boolean) {
        val now = SystemClock.uptimeMillis()
        val animate = animating()
        lastFrame = if (scheduled) lastFrame else now
        if (next != mode) {
            choreography.go(next, now, animate)
            mode = next
        }
        val stopNow = stopVisible && next.flower
        if (stopNow != stopShown) {
            stopShown = stopNow
            choreography.showStop(stopNow, now, animate)
        }
        val barText = if (next == Mode.OFFER) offer.orEmpty() else label.ifBlank { IDLE_LABEL }
        val pillText = if (next.flower) label else ""
        barLabel.set(barText, now, animate)
        pillLabel.set(pillText, now, animate && pillPresent.value > .05f)

        // The bar grows to fit two lines of a long message, or the offer under its caption.
        val textHeight = barLabel.height + if (next == Mode.OFFER) caption.height else 0
        barHalfHeight.target = if (next.flower) dp(BAR_DP) / 2f else max(dp(BAR_DP), textHeight + dp(16f)) / 2f
        val barWidth = dp(BAR_LEFT_DP) + max(barLabel.width, if (next == Mode.OFFER) caption.getLineWidth(0) else 0f) + dp(10f) + barHalfHeight.target * 2f
        barHalfWidth.target = barWidth.coerceIn(dp(MIN_BAR_DP), dp(MAX_BAR_DP)) / 2f
        pillPresent.target = if (pillText.isBlank() && !stopNow) 0f else 1f
        waveShown.target = if (next == Mode.LISTENING) 1f else 0f
        if (next != Mode.LISTENING) levelTarget = 0f
        // A pill on its way out keeps its size and fades as it is, rather than closing over its last word.
        if (pillPresent.target > 0f) {
            pillHeight.target = max(dp(PILL_DP), pillLabel.height + dp(14f))
            pillWidth.target = pillWidthFor(pillHeight.target)
        }
        // The first state is simply there; after that everything moves.
        if (!animate || !shown) snapSprings()
        shown = true

        body.contentDescription = if (next.flower) "Talk to JetStream" else "Talk to JetStream. ${barText.ifBlank { IDLE_LABEL }}"
        body.stateDescription = when (next) {
            Mode.IDLE, Mode.OFFER -> null
            else -> label.ifBlank { next.name.lowercase().replaceFirstChar { it.uppercase() } }
        }
        stop.visibility = if (stopNow) VISIBLE else GONE
        requestLayout()
        schedule()
    }

    /** Draws with the Canvas painter of Android 11 and 12 instead of the shader, so one device can show both. */
    fun useShader(on: Boolean) {
        painter = ShapePainter(density, allowShader = on)
        invalidate()
    }

    /** The recognizer's loudness in dB, roughly -2 for silence to 10 for loud speech. */
    fun setLevel(rmsDb: Float) {
        if (mode != Mode.LISTENING) return
        val level = clamp01((rmsDb - QUIET_DB) / (LOUD_DB - QUIET_DB))
        val next = if (level < .08f) 0f else level
        if (!animating() && abs(next - levelTarget) < .02f) return
        levelTarget = next
        if (animating()) schedule() else { stepSprings(0f, SystemClock.uptimeMillis()); invalidate() }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        palette = Palette.of(resources)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = desiredWidth().roundToInt()
        val height = desiredHeight().roundToInt()
        setMeasuredDimension(width, height)
        measureChildren(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val cx = width / 2f
        val cy = shapeCenterY()
        val minTarget = dp(MIN_TARGET_DP) / 2f
        if (mode.flower) {
            val half = max(dp(FLOWER_DP), minTarget)
            place(body, cx - half, cy - half, cx + half, cy + half)
        } else {
            val hh = max(barHalfHeight.target, minTarget)
            place(body, cx - barHalfWidth.target, cy - hh, cx + barHalfWidth.target, cy + hh)
        }
        val pillMid = pillTop() + pillHeight.target / 2f
        val pillHalf = max(pillHeight.target, dp(MIN_TARGET_DP)) / 2f
        place(stop, cx - pillWidth.target / 2f, pillMid - pillHalf, cx + pillWidth.target / 2f, pillMid + pillHalf)
    }

    private fun place(view: View, l: Float, t: Float, r: Float, b: Float) {
        view.measure(MeasureSpec.makeMeasureSpec((r - l).roundToInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((b - t).roundToInt(), MeasureSpec.EXACTLY))
        view.layout(l.roundToInt(), t.roundToInt(), r.roundToInt(), b.roundToInt())
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        schedule()
    }

    override fun onDetachedFromWindow() {
        Choreographer.getInstance().removeFrameCallback(frame)
        scheduled = false
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) schedule()
    }

    private fun animating() = ValueAnimator.areAnimatorsEnabled()

    private fun schedule() {
        if (scheduled || suspended || !isAttachedToWindow || windowVisibility != VISIBLE) return
        if (!wantsFrame()) {
            invalidate()
            return
        }
        scheduled = true
        if (SystemClock.uptimeMillis() - lastFrame > 100L) lastFrame = SystemClock.uptimeMillis()
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun tick() {
        scheduled = false
        val now = SystemClock.uptimeMillis()
        val dt = (now - lastFrame).coerceIn(0L, 64L).toFloat()
        lastFrame = now
        val breathe = animating() && (mode == Mode.LISTENING || mode == Mode.WORKING || mode == Mode.CONFIRMING)
        choreography.breathing(now, breathe)
        choreography.update(now)
        stepSprings(dt, now)
        if (abs(measuredWidth - desiredWidth()) > 1f || abs(measuredHeight - desiredHeight()) > 1f) requestLayout()
        invalidate()
        if (wantsFrame()) schedule()
    }

    private fun wantsFrame(): Boolean {
        if (choreography.transitioning || choreography.breathe.moving) return true
        if (barHalfWidth.moving || barHalfHeight.moving || pillWidth.moving || pillHeight.moving || pillPresent.moving || waveShown.moving) return true
        if (barLabel.moving || pillLabel.moving) return true
        // With animations off the bars only show loudness, so a new level asks for its one frame itself.
        if (!animating()) return false
        if (voice.moving || levelTarget > 0f || bars.any { it.moving }) return waveShown.value > 0f || mode == Mode.LISTENING
        return false
    }

    private fun stepSprings(dt: Float, now: Long) {
        barHalfWidth.step(dt)
        barHalfHeight.step(dt)
        if (pillPresent.target > 0f) pillWidth.target = pillWidthFor(pillHeight.target)
        pillWidth.step(dt)
        pillHeight.step(dt)
        pillPresent.step(dt)
        waveShown.step(dt)
        barLabel.update(now)
        pillLabel.update(now)
        val moving = animating()
        voice.target = levelTarget
        if (moving) voice.step(dt) else voice.snap(levelTarget)
        for (i in bars.indices) {
            // Each bar sways on its own period so the four never move as one; with no voice they all rest.
            // With animations off they hold still at the height the loudness gives them.
            val sway = if (moving) .72f + .28f * sin((now / WAVE_PERIODS[i] * 2.0 * PI + i * 1.3).toFloat()) else 1f
            bars[i].target = REST_BAR + (PEAK_BARS[i] - REST_BAR) * voice.value * sway
            if (moving) bars[i].step(dt) else bars[i].snap(bars[i].target)
        }
    }

    private fun snapSprings() {
        for (spring in listOf(barHalfWidth, barHalfHeight, pillWidth, pillHeight, pillPresent, waveShown)) spring.snap(spring.target)
    }

    override fun onDraw(canvas: Canvas) {
        pose.read(choreography)
        val cx = width / 2f
        val cy = shapeCenterY()
        val radius = dp(FLOWER_DP)
        val barHw = barHalfWidth.value * (1f + pose.bounce)
        val barHh = barHalfHeight.value
        val swell = 1f + pose.breath
        val hw = lerp(radius, barHw, pose.widthBlend) * swell
        val hh = lerp(barHh, radius, pose.heightBlend) * swell
        painter.draw(canvas, cx, cy, hw, hh, radius, pose, palette, 1f)
        if (pose.content > 0f) drawBarContent(canvas, cx, cy, barHalfWidth.value, barHh, pose.content)
        val pillAlpha = pose.pill * pillPresent.value
        if (pillAlpha > 0f) drawPill(canvas, cx, pillAlpha)
    }

    // The bar: label on the left; on the right the microphone, which gives way to the waveform as the
    // stop button grows in. Laid out on the bar's resting size so nothing slides while it morphs.
    private fun drawBarContent(canvas: Canvas, cx: Float, cy: Float, halfWidth: Float, halfHeight: Float, alpha: Float) {
        val left = cx - halfWidth
        val controlX = cx + halfWidth - halfHeight
        val unit = halfHeight / Pose.BAR_HALF_HEIGHT
        labelPaint.color = palette.label
        if (mode == Mode.OFFER) {
            captionPaint.color = palette.label
            captionPaint.alpha = (255 * alpha).roundToInt()
            val textTop = cy - (caption.height + barLabel.height) / 2f
            canvas.save()
            canvas.translate(left + dp(BAR_LEFT_DP), textTop)
            caption.draw(canvas)
            canvas.restore()
            labelPaint.color = palette.text
            barLabel.draw(canvas, left + dp(BAR_LEFT_DP), textTop + caption.height + barLabel.height / 2f, alpha)
        } else {
            // The waveform slides over where the label sits, so the label gives way to it.
            barLabel.draw(canvas, left + dp(BAR_LEFT_DP), cy, alpha * (1f - pose.listening))
        }
        val groupX = controlX - 137f * unit * pose.listening
        if (pose.mic > 0f) drawMic(canvas, groupX, cy, unit, alpha * pose.mic)
        if (pose.mic < 1f) drawWave(canvas, groupX, cy, unit, alpha * (1f - pose.mic))
        if (pose.stopOpacity > 0f) drawStop(canvas, controlX, cy, 55f * unit * pose.stopScale, alpha * pose.stopOpacity)
    }

    private val micPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val micPath = Path()
    private val box = RectF()

    private fun drawMic(canvas: Canvas, x: Float, y: Float, unit: Float, alpha: Float) {
        micPaint.color = palette.label
        micPaint.alpha = (255 * alpha).roundToInt()
        micPaint.strokeWidth = 5.5f * unit
        box.set(x - 12f * unit, y - 30f * unit, x + 12f * unit, y + 8f * unit)
        canvas.drawRoundRect(box, 12f * unit, 12f * unit, micPaint)
        micPath.reset()
        micPath.moveTo(x - 22f * unit, y + 5f * unit)
        micPath.quadTo(x, y + 37f * unit, x + 22f * unit, y + 5f * unit)
        micPath.moveTo(x, y + 21f * unit)
        micPath.lineTo(x, y + 30f * unit)
        canvas.drawPath(micPath, micPaint)
    }

    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Four rounded bars, 6.8 wide and 18.3 apart in reference units, 14 tall at rest. */
    private fun drawWave(canvas: Canvas, x: Float, y: Float, unit: Float, alpha: Float) {
        wavePaint.color = palette.wave
        wavePaint.alpha = (255 * alpha).roundToInt()
        val half = 3.4f * unit
        for (i in bars.indices) {
            val bx = x + (i - 1.5f) * 18.3f * unit
            val h = max(bars[i].value, REST_BAR) * unit / 2f
            box.set(bx - half, y - h, bx + half, y + h)
            canvas.drawRoundRect(box, half, half, wavePaint)
        }
    }

    private val stopPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** A round button with a rounded square: 55 and 36.6 in reference units at full size. */
    private fun drawStop(canvas: Canvas, x: Float, y: Float, radius: Float, alpha: Float) {
        stopPaint.color = palette.button
        stopPaint.alpha = (255 * alpha).roundToInt()
        canvas.drawCircle(x, y, radius, stopPaint)
        val half = radius * 18.3f / 55f
        val corner = radius * 6.5f / 55f
        stopPaint.color = palette.stopGlyph
        stopPaint.alpha = (255 * alpha).roundToInt()
        box.set(x - half, y - half, x + half, y + half)
        canvas.drawRoundRect(box, corner, corner, stopPaint)
    }

    private val pillFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pillShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { maskFilter = BlurMaskFilter(6f * density, BlurMaskFilter.Blur.NORMAL) }

    // The pill: label, the waveform while listening, the stop button in the right-hand cap. It drops in
    // from just under the flower as the bar's own content fades.
    private fun drawPill(canvas: Canvas, cx: Float, alpha: Float) {
        val w = pillWidth.value
        val h = pillHeight.value
        val top = pillTop() + lerp(-dp(8f), 0f, pose.pill)
        val scale = lerp(.92f, 1f, pose.pill)
        canvas.save()
        canvas.scale(scale, scale, cx, top + h / 2f)
        box.set(cx - w / 2f, top, cx + w / 2f, top + h)
        val r = minOf(h / 2f, dp(PILL_DP) / 2f)
        pillShadow.color = palette.shadow
        pillShadow.alpha = (pillShadow.alpha * alpha).roundToInt()
        canvas.save()
        canvas.translate(0f, dp(2f))
        canvas.drawRoundRect(box, r, r, pillShadow)
        canvas.restore()
        pillFill.color = palette.glass
        pillFill.alpha = (pillFill.alpha * alpha).roundToInt()
        canvas.drawRoundRect(box, r, r, pillFill)
        pillRim.color = palette.rim
        pillRim.alpha = (pillRim.alpha * alpha).roundToInt()
        pillRim.strokeWidth = dp(1f)
        canvas.drawRoundRect(box, r, r, pillRim)
        pillRim.color = palette.outline
        pillRim.alpha = (pillRim.alpha * alpha).roundToInt()
        pillRim.strokeWidth = dp(.5f)
        box.inset(-dp(.75f), -dp(.75f))
        canvas.drawRoundRect(box, r + dp(.75f), r + dp(.75f), pillRim)
        box.inset(dp(.75f), dp(.75f))

        val mid = top + h / 2f
        pillPaint.color = palette.label
        canvas.save()
        canvas.clipRect(box.left + dp(6f), top, box.right - dp(6f), top + h)
        pillLabel.draw(canvas, box.left + dp(PILL_LEFT_DP), mid, alpha)
        canvas.restore()
        val stopCenter = box.right - h / 2f
        val stopLevel = pose.pillStop
        val waveRight = if (stopLevel > 0f) stopCenter - dp(STOP_DP) / 2f - dp(8f) else box.right - dp(PILL_LEFT_DP)
        if (waveShown.value > 0f) {
            val unit = dp(WAVE_UNIT_DP)
            drawWave(canvas, waveRight - WAVE_SPAN / 2f * unit, mid, unit, alpha * waveShown.value)
        }
        if (stopLevel > 0f) {
            drawStop(canvas, stopCenter, mid, dp(STOP_DP) / 2f * lerp(.46f, 1f, stopLevel), alpha * smoothstep(.08f, .88f, stopLevel))
        }
        canvas.restore()
    }

    private fun pillWidthFor(height: Float): Float {
        val wave = if (waveShown.target > 0f) WAVE_SPAN * dp(WAVE_UNIT_DP) + dp(10f) else 0f
        val end = if (stopShown) height else dp(PILL_LEFT_DP)
        return dp(PILL_LEFT_DP) + pillLabel.width + dp(10f) + wave + end
    }

    /** Room above and below the shape's middle: the breathing flower, or a bar grown for two lines. */
    private fun shapeHalfSpace() = max(dp(FLOWER_DP) * 1.04f, barHalfHeight.value)

    private fun shapeCenterY() = dp(PAD_DP) + shapeHalfSpace()

    private fun pillTop() = shapeCenterY() + dp(FLOWER_DP) * 1.04f + dp(PILL_GAP_DP)

    private fun desiredWidth(): Float {
        var content = dp(FLOWER_DP) * 2.1f
        if (!mode.flower || choreography.morph.value < 1f) content = max(content, 2f * max(barHalfWidth.target, barHalfWidth.value) * 1.04f)
        if (mode.flower || choreography.pill.value > 0f) content = max(content, max(pillWidth.target, pillWidth.value) + dp(4f))
        return content + 2f * dp(PAD_DP)
    }

    private fun desiredHeight(): Float {
        val pill = mode.flower || choreography.pill.value > 0f
        val bottom = if (pill) pillTop() + max(pillHeight.target, max(pillHeight.value, dp(MIN_TARGET_DP))) else shapeCenterY() + shapeHalfSpace()
        return bottom + dp(PAD_DP)
    }

    private fun textPaint(sp: Float, weight: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        typeface = Typeface.create(Typeface.SANS_SERIF, weight, false)
    }

    /**
     * Text that changes by fading the old words out and the new ones in, the way the reference's label
     * goes from Listening to Working. A change that comes mid-fade carries on from the current opacity.
     */
    private inner class FadingLabel(private val paint: TextPaint, private val maxWidthDp: Float, private val maxLines: Int) {
        private var previous: StaticLayout? = null
        private var current: StaticLayout? = null
        private var text = ""

        /** 0 to 1 fades [previous] out, 1 to 2 fades [current] in; 2 is settled. */
        private val phase = Channel(2f)

        var width = 0f
            private set
        val height: Float get() = (current?.height ?: 0).toFloat()
        val moving: Boolean get() = phase.moving

        fun set(next: String, now: Long, animate: Boolean) {
            if (next == text) return
            text = next
            val layout = if (next.isBlank()) null else layout(next)
            width = layout?.let { l -> (0 until l.lineCount).maxOf { l.getLineWidth(it) } }?.let { ceil(it) } ?: 0f
            if (!animate || current == null) {
                previous = null
                current = layout
                phase.snap(2f)
                return
            }
            val at = phase.value
            if (at >= 1f) {
                // The new words were coming in: they become the ones fading out, from their current opacity.
                previous = current
                phase.snap(2f - at)
            }
            current = layout
            val from = phase.value
            phase.play(
                Track(from, listOf(Segment(1f, Timeline.LABEL_OUT_MS * (1f - from)), Segment(2f, Timeline.LABEL_IN_MS))),
                now,
            )
        }

        fun update(now: Long) {
            phase.update(now)
        }

        fun draw(canvas: Canvas, x: Float, centerY: Float, alpha: Float) {
            val at = phase.value
            val base = paint.color
            previous?.takeIf { at < 1f }?.let { drawOne(canvas, it, x, centerY, alpha * (1f - at), base) }
            current?.let { drawOne(canvas, it, x, centerY, alpha * clamp01(at - 1f), base) }
            paint.color = base
        }

        private fun drawOne(canvas: Canvas, layout: StaticLayout, x: Float, centerY: Float, alpha: Float, base: Int) {
            if (alpha <= 0f) return
            paint.color = base
            paint.alpha = (android.graphics.Color.alpha(base) * alpha).roundToInt()
            canvas.save()
            canvas.translate(x, centerY - layout.height / 2f)
            layout.draw(canvas)
            canvas.restore()
        }

        private fun layout(value: String): StaticLayout {
            val max = dp(maxWidthDp).toInt()
            val wanted = ceil(StaticLayout.getDesiredWidth(value, paint)).toInt().coerceIn(1, max)
            return StaticLayout.Builder.obtain(value, 0, value.length, paint, wanted)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(maxLines)
                .setEllipsize(TextUtils.TruncateAt.END)
                .setIncludePad(false)
                .build()
        }
    }

    private companion object {
        const val IDLE_LABEL = "Ask JetStream"
        const val OFFER_CAPTION = "Was that for me?"

        const val PAD_DP = 12f
        const val FLOWER_DP = 30f
        const val BAR_DP = 48f
        const val MIN_BAR_DP = 176f
        const val MAX_BAR_DP = 320f
        const val BAR_LEFT_DP = 20f
        const val PILL_DP = 34f
        const val PILL_GAP_DP = 1f
        const val PILL_LEFT_DP = 14f
        const val STOP_DP = 24f
        const val MAX_LABEL_DP = 232f
        const val MIN_TARGET_DP = 48f

        /** The pill's waveform is drawn at the bar's scale, where one reference unit is about 0.3 dp. */
        const val WAVE_UNIT_DP = .3f
        const val WAVE_SPAN = 3f * 18.3f + 6.8f

        const val REST_BAR = 14f

        /** The tallest each bar gets in the reference, so the second is always the most lively. */
        val PEAK_BARS = floatArrayOf(36f, 52f, 46f, 30f)
        val WAVE_PERIODS = doubleArrayOf(310.0, 370.0, 290.0, 410.0)

        const val QUIET_DB = -1f
        const val LOUD_DB = 9f
    }
}
