package dev.jetstream.app.overlay.motion

import dev.jetstream.app.overlay.motion.Easing.Companion.bezier
import dev.jetstream.app.overlay.motion.Easing.Companion.timed

/**
 * The indicator's moves, measured from Skydive's own animation. Times are milliseconds, offsets are from
 * the start of the transition they belong to. Sizes are in the reference's units, where the voice bar
 * is 1094 x 164 and the flower about 500 across; [Pose] turns them into proportions.
 */
object Timeline {
    // Listening in: the microphone blurs away, the waveform takes its place and the stop button grows in.
    private val listenSnap = timed(0f, .555556f)
    val listenIn = Track(0f, listOf(Segment(.648f, 220f, listenSnap), Segment(1f, 275f, bezier(.25f, .767046f, .53f, 1f))))
    val micOut = Track.to(1f, 0f, 275f, delayMs = 45f)

    // Listening out mirrors it; the microphone comes back a little behind.
    val listenOut = Track(1f, listOf(Segment(.352f, 220f, listenSnap), Segment(0f, 275f, bezier(.25f, .767046f, .53f, 1f))))
    val micIn = Track(0f, listOf(Segment(.47354f, 136.666667f, timed(0f, .491329f)), Segment(1f, 275f, bezier(.25f, .690494f, .53f, 1f))), delayMs = 83.333333f)

    // Bar to flower: the outline morphs evenly in time (the pose tables shape it) and the petals unfold behind it.
    val morphIn = Track.to(0f, 1f, 688.333333f, Easing.Linear)
    val unfold = Track.to(0f, 1f, 488.333333f, delayMs = 200f)

    /** The light sweeping across the glass as the flower arrives. */
    val flare = Track(
        1f,
        listOf(
            Segment(.94f, 200f, timed(0f, .391586f)),
            Segment(0f, 300f, timed(.058252f, 1f)),
            Segment(.03f, 166.666667f, timed(0f, .383057f)),
            Segment(.7f, 300f, timed(.049724f, .76699f)),
            Segment(1f, 250f, timed(.433657f, 1f)),
            Segment(.95f, 166.666667f, timed(0f, .413712f)),
            Segment(.33f, 283.333333f, timed(.080378f, .776983f)),
            Segment(0f, 300f, timed(.443649f, 1f)),
        ),
        delayMs = 166.666667f,
    )
    val drift = Track(
        1f,
        listOf(Segment(-.55f, 433.333333f), Segment(.8f, 400f), Segment(-.55f, 450f), Segment(.4f, 300f), Segment(0f, 433.333334f)),
        delayMs = 233.333333f,
    )

    /** Degrees; the direction the sweeping light comes from. */
    val lightAngle = Track(
        67f,
        listOf(
            Segment(-18f, 416.666667f, timed(0f, .949969f)),
            Segment(-26f, 483.333333f, timed(.616635f, 1f)),
            Segment(13f, 316.666667f, timed(0f, .675214f)),
            Segment(52f, 333.333333f, timed(.34188f, 1f)),
        ),
        delayMs = 333.333333f,
    )
    val fill = Track(
        0f,
        listOf(
            Segment(.31f, 416.666667f, timed(0f, .522358f)),
            Segment(.78f, 250f, timed(.189024f, 1f)),
            Segment(.41f, 250f, timed(0f, .697417f)),
            Segment(0f, 333.333333f, timed(.364084f, 1f)),
        ),
        delayMs = 833.333333f,
    )

    /** The flower turns a little while it works and comes back; 1 is a further [TURN_DEGREES]. */
    val turn = Track(
        0f,
        listOf(
            Segment(.045f, 166.666667f, timed(0f, .618143f)),
            Segment(.95f, 2500f, timed(.28481f, .660787f)),
            Segment(1f, 133.333333f, timed(.327454f, 1f)),
            Segment(.85f, 200f, timed(0f, .536585f)),
            Segment(.28f, 333.333333f, timed(.203252f, .764607f)),
            Segment(0f, 300f, timed(.431274f, 1f)),
        ),
    )

    /** Breathing while the flower is out, in units of a 244-unit radius. It ends where it began so it can loop. */
    val breathe = Track(
        0f,
        listOf(Segment(5f, 1016.666666f), Segment(-5f, 2500f), Segment(3f, 5666.666667f), Segment(3f, 583.333333f), Segment(0f, 1333.333333f)),
    )

    // The quiet state: the blue drains to frost, then a milky glint moves across it.
    val frost = Track.to(0f, 1f, 450f)
    val glint = Track.to(0f, 1f, 1166.666667f, delayMs = 450f)

    /** Flower to bar: a few quick steps, then two longer ones; 250 ms in all. */
    val morphOut = Track(
        1f,
        listOf(
            Segment(.708333f, 16.666667f, timed(0f, .851852f)),
            Segment(.625f, 16.666667f, timed(.518519f, .666667f)),
            Segment(.541667f, 16.666666f, timed(.333333f, .666667f)),
            Segment(.458333f, 16.666667f, timed(.333333f, .777778f)),
            Segment(.416667f, 16.666667f, timed(.444444f, .666667f)),
            Segment(.208333f, 83.333333f, timed(.333333f, .666667f)),
            Segment(0f, 83.333333f, timed(.333333f, 1f)),
        ),
    )

    /** The bar overshoots in width as it lands; in reference units of half-width, starting 200 ms into [morphOut]. */
    val bounce = Track(
        0f,
        listOf(Segment(18f, 116.666667f), Segment(6f, 183.333333f, timed(0f, .763441f)), Segment(0f, 166.666667f, timed(.430108f, 1f))),
        delayMs = 200f,
    )

    /** Where the pill under the flower starts to come in, once the bar's own content has faded. */
    const val PILL_IN_DELAY_MS = 300f
    const val PILL_IN_MS = 320f
    const val PILL_OUT_MS = 160f

    /** The label fades out, then the new one in, as in the reference's Listening to Working change. */
    const val LABEL_OUT_MS = 180f
    const val LABEL_IN_MS = 240f

    const val FLOWER_ANGLE_DEGREES = 13.2f
    const val TURN_DEGREES = 18.5f

    /** The reference's half-width of the bar at rest and the radius of the open flower. */
    const val BAR_HALF_WIDTH = 547f
    const val FLOWER_RADIUS = 244f
}
