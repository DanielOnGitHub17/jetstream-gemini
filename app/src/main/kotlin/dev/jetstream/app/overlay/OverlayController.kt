package dev.jetstream.app.overlay

import android.accessibilityservice.AccessibilityService
import android.animation.TimeInterpolator
import android.annotation.SuppressLint
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import dev.jetstream.app.overlay.motion.Easing
import dev.jetstream.app.overlay.motion.Mode
import dev.jetstream.app.overlay.motion.OverlayMachine
import dev.jetstream.app.overlay.motion.Signals
import dev.jetstream.core.agent.PlanItem
import dev.jetstream.core.gesture.Bounds
import dev.jetstream.core.gesture.Gesture
import kotlinx.coroutines.delay
import kotlin.math.abs

/** Everything the overlay shows, as the runtime sees it this moment. */
data class OverlayScene(
    val signals: Signals,
    /** What the pill or the bar says; blank leaves the mode's own word. */
    val label: String,
    val steps: List<PlanItem> = emptyList(),
    val offer: String? = null,
)

/**
 * The indicator (voice bar, flower and pill), the Allow/Deny or No/Yes buttons under it, the plan
 * card, and the full-screen layer of touch marks. Both windows are accessibility overlays, so they
 * need no extra permission and disappear with the service. [OverlayMachine] turns each [OverlayScene]
 * into one [Mode]; the views animate to it from wherever they are.
 */
class OverlayController(
    private val service: AccessibilityService,
    private val onMic: () -> Unit,
    private val onStop: () -> Unit,
    private val onConfirm: (Boolean) -> Unit,
    private val onOffer: (Boolean) -> Unit,
) {
    private val windowManager = service.getSystemService(WindowManager::class.java)
    private val density = service.resources.displayMetrics.density
    private fun dp(value: Float) = (value * density).toInt()

    private var palette = Palette.of(service.resources)
    private val ripple = RippleView(service)
    private val indicator = IndicatorView(service)
    private val machine = OverlayMachine()
    private val handler = Handler(Looper.getMainLooper())
    private val recheck = Runnable { refresh() }
    private var scene = OverlayScene(Signals(), "")

    /** Allow/Deny while confirming, Yes/No for an offer: one row, so neither ever covers STOP. */
    private var choosing: Mode? = null
    private val no = choice(blue = false) { if (choosing == Mode.CONFIRMING) onConfirm(false) else onOffer(false) }
    private val yes = choice(blue = true) { if (choosing == Mode.CONFIRMING) onConfirm(true) else onOffer(true) }
    private val choices = LinearLayout(service).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        visibility = View.GONE
        addView(no, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48f)).apply { marginEnd = dp(10f) })
        addView(yes, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48f)))
    }

    /** The checklist, on a frosted card like the ones the reference lays over apps. */
    private val plan = TextView(service).apply {
        textSize = 15f
        setLineSpacing(dp(3f).toFloat(), 1f)
        background = GlassDrawable(density, 14f, palette)
        setTextColor(palette.text)
        setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
        maxWidth = dp(340f)
        visibility = View.GONE
    }

    private val panel = object : LinearLayout(service) {
        override fun onConfigurationChanged(newConfig: Configuration) {
            super.onConfigurationChanged(newConfig)
            restyle()
        }
    }.apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        clipChildren = false
        addView(indicator, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(choices, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(plan, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8f) })
    }

    private val panelParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        PANEL_FLAGS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        // Centred at the top, where the reference sits under the notch; dragging moves it from there.
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        x = 0
        y = dp(36f)
    }

    private val rippleParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    private var attached = false
    private var hidden = 0

    init {
        indicator.body.setOnClickListener { if (choosing != Mode.CONFIRMING) onMic() }
        indicator.stop.setOnClickListener { onStop() }
    }

    fun attach() {
        if (attached) return
        installDrag()
        windowManager.addView(ripple, rippleParams)
        windowManager.addView(panel, panelParams)
        attached = true
        refresh()
    }

    fun detach() {
        if (!attached) return
        handler.removeCallbacks(recheck)
        windowManager.removeView(panel)
        windowManager.removeView(ripple)
        attached = false
    }

    fun render(scene: OverlayScene) {
        this.scene = scene
        refresh()
    }

    /** The microphone's loudness as the recognizer reports it, for the waveform. */
    fun level(rmsDb: Float) = indicator.setLevel(rmsDb)

    /** False draws the glass the way Android 11 and 12 do; for checking that path on a newer device. */
    fun useShader(on: Boolean) = indicator.useShader(on)

    private fun refresh() {
        handler.removeCallbacks(recheck)
        val now = SystemClock.uptimeMillis()
        val s = scene.signals
        val mode = machine.update(s, now)
        machine.nextCheckAt()?.let { handler.postAtTime(recheck, it) }
        indicator.show(mode, scene.label, scene.offer, stopVisible = (s.busy || s.listening) && !s.confirming)
        showChoices(if (mode == Mode.CONFIRMING || mode == Mode.OFFER) mode else null)
        val steps = scene.steps.joinToString("\n")
        if (steps.isNotEmpty()) plan.text = steps
        reveal(plan, steps.isNotEmpty())
    }

    private fun showChoices(kind: Mode?) {
        if (kind != null && kind != choosing) {
            val confirming = kind == Mode.CONFIRMING
            no.text = if (confirming) "Deny" else "No"
            no.contentDescription = if (confirming) "Deny this action" else "No, ignore it"
            yes.text = if (confirming) "Allow" else "Yes"
            yes.contentDescription = if (confirming) "Allow this action" else "Yes, do it"
        }
        choosing = kind
        reveal(choices, kind != null)
    }

    /** Fades a row in from just under the indicator, or out and away; starts from wherever it is. */
    private fun reveal(view: View, shown: Boolean) {
        val animator = view.animate()
        if (shown) {
            if (view.visibility != View.VISIBLE) {
                view.visibility = View.VISIBLE
                view.alpha = 0f
                view.translationY = -dp(6f).toFloat()
                view.scaleX = .96f
                view.scaleY = .96f
            }
            animator.alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(REVEAL_MS).setInterpolator(SETTLE)
        } else if (view.visibility == View.VISIBLE) {
            animator.alpha(0f).translationY(-dp(4f).toFloat()).scaleX(.97f).scaleY(.97f).setDuration(HIDE_MS).setInterpolator(EASE)
                .withEndAction { view.visibility = View.GONE }
        }
        animator.start()
    }

    fun showTouches(gesture: Gesture) = ripple.show(gesture)

    /** Rings the place the user is asked to tap, until called with null. It takes no touches itself. */
    fun showSpot(spot: Bounds?) = ripple.spot(spot)

    /** While the agent's finger is down the panel must not swallow the touch. */
    fun setPassThrough(enabled: Boolean) {
        if (!attached) return
        panelParams.flags = if (enabled) PANEL_FLAGS or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else PANEL_FLAGS
        windowManager.updateViewLayout(panel, panelParams)
    }

    /**
     * Hides everything JetStream draws for the duration of [capture], so the model never sees or taps its
     * own controls or touch marks. Alpha on the two window roots only: nothing else ever sets it, so no
     * animation can bring the overlay back mid-capture, and the indicator stops drawing frames meanwhile.
     */
    suspend fun <T> hiddenDuring(capture: suspend () -> T): T {
        if (!attached) return capture()
        hidden++
        panel.alpha = 0f
        ripple.alpha = 0f
        indicator.suspended = true
        delay(HIDE_SETTLE_MS)
        try {
            return capture()
        } finally {
            if (--hidden == 0) {
                panel.alpha = 1f
                ripple.alpha = 1f
                indicator.suspended = false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun installDrag() {
        val slop = ViewConfiguration.get(service).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        indicator.body.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = panelParams.x
                    startY = panelParams.y
                    dragging = false
                    view.isPressed = true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (dragging || abs(dx) > slop || abs(dy) > slop) {
                        dragging = true
                        view.isPressed = false
                        panelParams.x = (startX + dx).toInt()
                        panelParams.y = (startY + dy).toInt().coerceAtLeast(0)
                        windowManager.updateViewLayout(panel, panelParams)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    view.isPressed = false
                    if (!dragging) view.performClick()
                }
                MotionEvent.ACTION_CANCEL -> view.isPressed = false
            }
            true
        }
    }

    private fun choice(blue: Boolean, onClick: () -> Unit) = TextView(service).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        typeface = Typeface.create(Typeface.SANS_SERIF, 500, false)
        gravity = Gravity.CENTER
        minWidth = dp(96f)
        setPadding(dp(22f), 0, dp(22f), 0)
        background = GlassDrawable(density, 24f, palette, blue)
        setTextColor(if (blue) ON_BLUE else palette.text)
        setOnClickListener { onClick() }
    }

    private fun restyle() {
        palette = Palette.of(service.resources)
        (no.background as GlassDrawable).setPalette(palette)
        (yes.background as GlassDrawable).setPalette(palette)
        no.setTextColor(palette.text)
        (plan.background as GlassDrawable).setPalette(palette)
        plan.setTextColor(palette.text)
    }

    private companion object {
        const val HIDE_SETTLE_MS = 80L
        const val REVEAL_MS = 300L
        const val HIDE_MS = 160L

        /** Navy on the flower's blue, like the arrow inside it; white there would not be readable. */
        const val ON_BLUE = 0xFF0A2350.toInt()

        private val settle = Easing.bezier(.25f, .767046f, .53f, 1f)
        val SETTLE = TimeInterpolator { settle(it) }
        val EASE = TimeInterpolator { Easing.Standard(it) }
        const val PANEL_FLAGS = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
    }
}
