package dev.jetstream.app.overlay.motion

/**
 * The indicator's moving values and the transitions between modes. Every transition starts each value
 * from where it is, so one that interrupts another never makes the drawing jump. Pure Kotlin: the view
 * calls [go], [showStop] and [update] and reads a [Pose].
 */
class Choreography {
    val morph = Channel(0f)
    val unfold = Channel(0f)
    val listening = Channel(0f)
    val mic = Channel(1f)
    val flare = Channel(1f)
    val drift = Channel(1f)
    val lightAngle = Channel(67f)
    val fill = Channel(0f)
    val turn = Channel(0f)
    val breathe = Channel(0f)
    val rest = Channel(0f)
    val glint = Channel(0f)
    val bounce = Channel(0f)
    val pill = Channel(0f)
    val pillStop = Channel(0f)

    private val channels = listOf(morph, unfold, listening, mic, flare, drift, lightAngle, fill, turn, breathe, rest, glint, bounce, pill, pillStop)

    var mode = Mode.IDLE
        private set
    private var stopShown = false

    /** Whether anything other than the breathing loop is still moving. */
    var transitioning = false
        private set

    fun go(to: Mode, now: Long, animate: Boolean) {
        val from = mode
        if (to == from) return
        mode = to
        if (!animate) {
            settleInto(to)
            return
        }
        transitioning = true
        when {
            to.flower && !from.flower -> open(now)
            !to.flower && from.flower -> close(now)
        }
        if (!to.flower) return
        if (to == Mode.RESTING) {
            rest.play(Timeline.frost, now)
            glint.play(Timeline.glint, now, startFromCurrent = false)
        } else if (from == Mode.RESTING) {
            rest.play(Track.to(1f, 0f, Timeline.frost.durationMs), now)
            relight(now)
        }
        if (to == Mode.WORKING && from != Mode.WORKING) turn.play(Timeline.turn, now)
    }

    /** The stop button in the pill grows in and shrinks out on the reference's listening curves. */
    fun showStop(visible: Boolean, now: Long, animate: Boolean) {
        if (visible == stopShown) return
        stopShown = visible
        if (animate) pillStop.play(if (visible) Timeline.listenIn else Timeline.listenOut, now) else pillStop.snap(if (visible) 1f else 0f)
        transitioning = transitioning || animate
    }

    /** Moves every value to [now]; returns whether a frame is still needed for anything but breathing. */
    fun update(now: Long): Boolean {
        var moving = false
        for (channel in channels) {
            val stillMoving = channel.update(now)
            if (stillMoving && channel !== breathe) moving = true
        }
        transitioning = moving
        return moving
    }

    fun breathing(now: Long, on: Boolean) {
        if (on && !breathe.moving && mode.flower) breathe.loop(Timeline.breathe, now)
        // Only a loop is stopped: the fade that stops it is left to finish rather than restarted every frame.
        if (!on && breathe.looping) breathe.play(Track.to(breathe.value, 0f, 400f), now)
    }

    private fun open(now: Long) {
        val left = 1f - morph.value
        morph.play(Timeline.morphIn.scaled(left), now)
        unfold.play(Timeline.unfold.scaled(maxOf(left, .25f)), now)
        listening.play(Timeline.listenIn, now)
        mic.play(Timeline.micOut, now)
        bounce.play(Track.to(bounce.value, 0f, 120f), now)
        pill.play(Track.to(pill.value, 1f, Timeline.PILL_IN_MS, delayMs = Timeline.PILL_IN_DELAY_MS * left), now)
        relight(now)
    }

    private fun close(now: Long) {
        val at = morph.value
        // From the open flower, the reference's stepped collapse; from partway, a plain glide back from there.
        morph.play(if (at >= .999f) Timeline.morphOut else Track.to(at, 0f, Timeline.morphOut.durationMs * at), now)
        val closeMs = Timeline.morphOut.durationMs
        unfold.play(Track(unfold.value, listOf(Segment(0f, 0f)), delayMs = closeMs), now)
        bounce.play(Timeline.bounce, now)
        // Skydive's bar lands in its own listening state and leaves it after the collapse. This bar never
        // listens, so the waveform and stop leave as the collapse starts instead of showing over the label.
        listening.play(Timeline.listenOut, now)
        mic.play(Timeline.micIn, now)
        pill.play(Track.to(pill.value, 0f, Timeline.PILL_OUT_MS), now)
        breathe.play(Track.to(breathe.value, 0f, closeMs), now)
        turn.play(Track.to(turn.value, 0f, closeMs), now)
        rest.play(Track(rest.value, listOf(Segment(0f, 0f)), delayMs = closeMs), now)
        glint.play(Track(glint.value, listOf(Segment(0f, 0f)), delayMs = closeMs), now)
    }

    /** The light that sweeps the glass when the flower opens or wakes from rest. */
    private fun relight(now: Long) {
        flare.play(Timeline.flare, now)
        drift.play(Timeline.drift, now)
        lightAngle.play(Timeline.lightAngle, now)
        fill.play(Timeline.fill, now)
    }

    private fun settleInto(to: Mode) {
        val open = if (to.flower) 1f else 0f
        morph.snap(open)
        unfold.snap(open)
        listening.snap(open)
        mic.snap(1f - open)
        flare.snap(1f - open)
        drift.snap(1f - open)
        lightAngle.snap(if (to.flower) Timeline.lightAngle.end else Timeline.lightAngle.from)
        fill.snap(0f)
        turn.snap(0f)
        breathe.snap(0f)
        rest.snap(if (to == Mode.RESTING) 1f else 0f)
        glint.snap(if (to == Mode.RESTING) 1f else 0f)
        bounce.snap(0f)
        pill.snap(open)
        transitioning = false
    }
}
