package dev.jetstream.app.overlay.motion

import kotlin.math.PI
import kotlin.math.min

/**
 * One frame of the indicator, read off the channels. The shape is given as blends rather than sizes,
 * so the view can lay the reference's proportions over its own dp sizes:
 * half-width = lerp(flower radius, bar half-width, [widthBlend]), half-height = lerp(bar half-height, flower radius, [heightBlend]).
 */
class Pose {
    /** The morph on the reference's 220 (bar) to 244 (flower) scale that its pose tables are keyed on. */
    var stage = 220f
    var widthBlend = 1f
    var heightBlend = 0f

    /** 0 while the outline is a capsule, 1 once it is the flower; drives what scales with the open flower. */
    var opened = 0f
    var petals = 0f

    /** 0 is the clear glass of the bar, 1 the coloured glass of the flower. */
    var tint = 0f
    var resting = 0f
    var cursor = 0f

    /** How much of the bar's own label and controls show. */
    var content = 1f

    /** Blur on the bar's content as it fades, in reference units. */
    var contentBlur = 0f
    var softness = 0f
    var angle = 0f
    var flare = 1f
    var drift = 1f
    var lightAngle = 0f
    var fill = 0f
    var glint = 0f

    /** Breathing and landing bounce, as fractions of the flower radius and the bar half-width. */
    var breath = 0f
    var bounce = 0f
    var listening = 0f
    var mic = 1f
    var stopOpacity = 0f
    var stopScale = .46f
    var pill = 0f
    var pillStop = 0f

    companion object {
        // The reference's pose tables over the morph stage: they put the capsule's squeeze, the petals,
        // the colour and the content each at their own point of the 688 ms morph.
        private val halfWidthTable = MonotoneCurve(
            221f to 547f, 223f to 531f, 225f to 486f, 228f to 400f, 230f to 350f, 232f to 311f, 235f to 270f, 239f to 243f, 244f to 244f,
        )
        private val halfHeightTable = MonotoneCurve(
            222f to 82f, 224f to 88f, 225f to 101f, 227f to 141f, 229f to 191f, 231f to 224f, 234f to 245f, 240f to 251f, 244f to 251f,
        )
        private val petalTable = MonotoneCurve(228f to 0f, 230f to .25f, 232f to .72f, 237f to 1f)
        private val tintTable = MonotoneCurve(228f to 0f, 230f to .29f, 231f to .64f, 233f to .97f, 235f to 1f)
        private val cursorTable = MonotoneCurve(225f to 0f, 227f to .18f, 229f to .51f, 232f to .9f, 235f to 1f)
        private val contentTable = MonotoneCurve(221f to 1f, 223f to .96f, 225f to .65f, 227f to .24f, 229f to 0f)
        private val blurTable = MonotoneCurve(221f to 0f, 223f to 3f, 225f to 9f, 227f to 18f)

        const val BAR_HALF_HEIGHT = 82f
        const val FLOWER_HALF_HEIGHT = 251f

        fun stageOf(morph: Float) = lerp(220f, 244f, clamp01(morph))

        fun halfWidthAt(stage: Float) = halfWidthTable(stage)
        fun halfHeightAt(stage: Float) = halfHeightTable(stage)
        fun petalsAt(stage: Float) = petalTable(stage)
        fun tintAt(stage: Float) = tintTable(stage)
        fun contentAt(stage: Float) = contentTable(stage)
    }

    fun read(c: Choreography) {
        val g = stageOf(c.morph.value)
        stage = g
        val open = smoothstep(221f, 244f, g)
        opened = open
        widthBlend = (halfWidthTable(g) - Timeline.FLOWER_RADIUS) / (Timeline.BAR_HALF_WIDTH - Timeline.FLOWER_RADIUS)
        heightBlend = (halfHeightTable(g) - BAR_HALF_HEIGHT) / (FLOWER_HALF_HEIGHT - BAR_HALF_HEIGHT)
        petals = min(c.unfold.value, petalTable(g))
        tint = tintTable(g)
        // Mid-morph the coloured glass is still milky; resting frosts the whole open flower.
        resting = maxOf(1f - smoothstep(229.5f, 234f, g), clamp01(c.rest.value))
        cursor = cursorTable(g)
        content = contentTable(g)
        contentBlur = blurTable(g)
        softness = smoothstep(222f, 229f, g) * (1f - smoothstep(229f, 236f, g))
        angle = ((Timeline.FLOWER_ANGLE_DEGREES + c.turn.value * Timeline.TURN_DEGREES) * PI / 180.0).toFloat()
        flare = c.flare.value
        drift = c.drift.value
        lightAngle = (c.lightAngle.value * PI / 180.0).toFloat()
        fill = c.fill.value
        glint = clamp01(c.glint.value)
        breath = c.breathe.value / Timeline.FLOWER_RADIUS * open
        bounce = .72f * c.bounce.value / Timeline.BAR_HALF_WIDTH
        listening = clamp01(c.listening.value)
        mic = clamp01(c.mic.value)
        stopOpacity = smoothstep(.08f, .88f, listening)
        stopScale = lerp(.46f, 1f, listening)
        pill = clamp01(c.pill.value)
        pillStop = clamp01(c.pillStop.value)
    }
}
