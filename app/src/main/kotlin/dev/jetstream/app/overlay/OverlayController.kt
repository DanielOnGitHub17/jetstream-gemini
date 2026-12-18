package dev.jetstream.app.overlay

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import dev.jetstream.app.R
import dev.jetstream.core.agent.PlanItem
import dev.jetstream.core.gesture.Bounds
import dev.jetstream.core.gesture.Gesture
import kotlinx.coroutines.delay
import kotlin.math.abs

/**
 * The floating pill (mic, status line, STOP), under it what may have been meant for JetStream and the plan checklist, and the full-screen touch-ripple layer. Both are
 * accessibility overlays, so they need no extra permission and disappear with the service.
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
    private fun dp(value: Int) = (value * density).toInt()

    private val ripple = RippleView(service)
    private val status = TextView(service).apply {
        setTextColor(0xFFE2E8F0.toInt())
        textSize = 14f
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = dp(260)
        minWidth = dp(96)
        setPadding(dp(12), 0, dp(12), 0)
        text = IDLE_TEXT
    }
    private val mic = ImageButton(service).apply {
        setImageResource(R.drawable.ic_mic)
        contentDescription = "Talk to JetStream"
        background = circle(MIC_IDLE)
        setOnClickListener { onMic() }
    }
    private val stop = TextView(service).apply {
        text = "STOP"
        contentDescription = "Stop JetStream"
        setTextColor(0xFFFFFFFF.toInt())
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat()
            setColor(0xFFDC2626.toInt())
        }
        setPadding(dp(22), 0, dp(22), 0)
        visibility = View.GONE
        setOnClickListener { onStop() }
    }
    private val deny = choice("Deny", 0xFF475569.toInt()) { onConfirm(false) }
    private val allow = choice("Allow", 0xFF16A34A.toInt()) { onConfirm(true) }
    private val pill = LinearLayout(service).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(36).toFloat()
            setColor(0xF20B1220.toInt())
            setStroke(dp(1), 0xFF334155.toInt())
        }
        setPadding(dp(8), dp(8), dp(8), dp(8))
        elevation = dp(6).toFloat()
        addView(mic, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(status, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(stop, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(56)))
        addView(deny, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(56)).apply { marginEnd = dp(8) })
        addView(allow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(56)))
    }

    private val plan = TextView(service).apply {
        setTextColor(0xFFE2E8F0.toInt())
        textSize = 16f
        setLineSpacing(dp(3).toFloat(), 1f)
        background = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            setColor(0xF20B1220.toInt())
            setStroke(dp(1), 0xFF334155.toInt())
        }
        setPadding(dp(16), dp(10), dp(16), dp(10))
        maxWidth = dp(360)
        visibility = View.GONE
    }
    private val offered = TextView(service).apply {
        setTextColor(0xFFE2E8F0.toInt())
        textSize = 16f
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        maxWidth = dp(260)
    }

    /** A row of its own, so that it never takes the place of STOP. */
    private val offer = LinearLayout(service).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat()
            setColor(0xF20B1220.toInt())
            setStroke(dp(1), 0xFF334155.toInt())
        }
        setPadding(dp(16), dp(8), dp(8), dp(8))
        visibility = View.GONE
        val words = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(service).apply {
                text = "Was that for me?"
                setTextColor(0xFF94A3B8.toInt())
                textSize = 12f
            })
            addView(offered)
        }
        addView(words, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(16) })
        val no = choice("No", 0xFF475569.toInt(), "No, ignore it", View.VISIBLE) { onOffer(false) }
        addView(no, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)).apply { marginEnd = dp(8) })
        val yes = choice("Yes", MIC_IDLE, "Yes, do it", View.VISIBLE) { onOffer(true) }
        addView(yes, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48)))
    }
    private val panel = LinearLayout(service).apply {
        orientation = LinearLayout.VERTICAL
        addView(pill, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        addView(
            offer,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) },
        )
        addView(
            plan,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) },
        )
    }

    private val pillParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        PILL_FLAGS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = dp(16)
        y = dp(96)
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

    fun attach() {
        if (attached) return
        installDrag()
        windowManager.addView(ripple, rippleParams)
        windowManager.addView(panel, pillParams)
        attached = true
    }

    fun detach() {
        if (!attached) return
        windowManager.removeView(panel)
        windowManager.removeView(ripple)
        attached = false
    }

    /** While [confirming], Allow and Deny take the place of the mic and STOP so neither is hit by mistake. */
    fun render(text: String, busy: Boolean, listening: Boolean, confirming: Boolean, steps: List<PlanItem>, offer: String?) {
        status.text = text.ifBlank { IDLE_TEXT }
        plan.text = steps.joinToString("\n")
        offer?.let { offered.text = it }
        this.offer.visibility = if (offer == null) View.GONE else View.VISIBLE
        plan.visibility = if (steps.isEmpty()) View.GONE else View.VISIBLE
        stop.visibility = if (busy && !confirming) View.VISIBLE else View.GONE
        mic.visibility = if (confirming) View.GONE else View.VISIBLE
        deny.visibility = if (confirming) View.VISIBLE else View.GONE
        allow.visibility = if (confirming) View.VISIBLE else View.GONE
        mic.background = circle(if (listening) MIC_LISTENING else MIC_IDLE)
    }

    fun showTouches(gesture: Gesture) = ripple.show(gesture)

    /** Rings the place the user is asked to tap, until called with null. It takes no touches itself. */
    fun showSpot(spot: Bounds?) = ripple.spot(spot)

    /** While the agent's finger is down the pill must not swallow the touch. */
    fun setPassThrough(enabled: Boolean) {
        if (!attached) return
        pillParams.flags = if (enabled) PILL_FLAGS or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else PILL_FLAGS
        windowManager.updateViewLayout(panel, pillParams)
    }

    /** Hides the pill for the duration of [capture] so the model never sees or taps its own controls. */
    suspend fun <T> hiddenDuring(capture: suspend () -> T): T {
        if (!attached) return capture()
        panel.alpha = 0f
        delay(HIDE_SETTLE_MS)
        try {
            return capture()
        } finally {
            panel.alpha = 1f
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
        status.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = pillParams.x
                    startY = pillParams.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (dragging || abs(dx) > slop || abs(dy) > slop) {
                        dragging = true
                        pillParams.x = (startX + dx).toInt().coerceAtLeast(0)
                        pillParams.y = (startY + dy).toInt().coerceAtLeast(0)
                        windowManager.updateViewLayout(panel, pillParams)
                    }
                }
            }
            true
        }
    }

    private fun choice(
        label: String,
        color: Int,
        description: String = "$label this action",
        shown: Int = View.GONE,
        onClick: () -> Unit,
    ) = TextView(service).apply {
        text = label
        contentDescription = description
        setTextColor(0xFFFFFFFF.toInt())
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat()
            setColor(color)
        }
        setPadding(dp(18), 0, dp(18), 0)
        visibility = shown
        setOnClickListener { onClick() }
    }

    private fun circle(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private companion object {
        const val IDLE_TEXT = "Tap the mic and ask"
        const val MIC_IDLE = 0xFF2563EB.toInt()
        const val MIC_LISTENING = 0xFF16A34A.toInt()
        const val HIDE_SETTLE_MS = 80L
        const val PILL_FLAGS = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
    }
}
