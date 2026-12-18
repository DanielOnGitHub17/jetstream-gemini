package dev.jetstream.app.overlay.motion

/**
 * What the indicator shows. [IDLE] and [OFFER] are the voice bar; the rest are the flower with its
 * label pill under it.
 */
enum class Mode(val flower: Boolean) {
    /** Nothing going on: the voice bar with a microphone. */
    IDLE(false),

    /** The microphone is open and the words count. */
    LISTENING(true),

    /** A task is under way. */
    WORKING(true),

    /** Quiet: a task just ended or was paused, or listening has heard nothing for a while. The blue drains to frost. */
    RESTING(true),

    /** A risky action waits for Allow or Deny. */
    CONFIRMING(true),

    /** Something heard may have been meant for JetStream; the bar asks with No and Yes. */
    OFFER(false),
}

/** What the runtime says, reduced to what decides the [Mode]. */
data class Signals(
    val busy: Boolean = false,
    /** The task waits for a spoken answer to a question. */
    val asking: Boolean = false,
    val confirming: Boolean = false,
    val paused: Boolean = false,
    /** The microphone is open, during a task or not. */
    val listening: Boolean = false,
    /** A voice is being heard right now. */
    val voiced: Boolean = false,
    val offer: Boolean = false,
)

/**
 * Turns [Signals] over time into one [Mode]. It holds two pieces of time: a task that ends rests on
 * the frosted flower for [restHoldMs] before the bar comes back, and listening that hears nothing for
 * [quietAfterMs] rests too. Call [update] with every new signal, and again at [nextCheckAt].
 */
class OverlayMachine(private val restHoldMs: Long = REST_HOLD_MS, private val quietAfterMs: Long = QUIET_AFTER_MS) {
    var mode = Mode.IDLE
        private set
    private var restUntil = Long.MIN_VALUE
    private var lastSound = 0L
    private var wasListening = false
    private var last = Signals()

    fun update(signals: Signals, now: Long): Mode {
        if (signals.voiced || (signals.listening && !wasListening) || (last.busy && !signals.busy)) lastSound = now
        wasListening = signals.listening
        val taskEnded = last.busy && !signals.busy
        last = signals
        val next = when {
            signals.confirming -> Mode.CONFIRMING
            signals.busy && signals.paused -> Mode.RESTING
            signals.busy && signals.asking -> Mode.LISTENING
            signals.busy -> Mode.WORKING
            signals.offer -> Mode.OFFER
            signals.listening -> if (now - lastSound >= quietAfterMs) Mode.RESTING else Mode.LISTENING
            else -> {
                if (taskEnded) restUntil = now + restHoldMs
                if (now < restUntil) Mode.RESTING else Mode.IDLE
            }
        }
        // Anything going on again ends the rest after a task.
        if (signals.busy || signals.listening || signals.offer || signals.confirming) restUntil = Long.MIN_VALUE
        mode = next
        return next
    }

    /** When the mode may change with no new signal, or null when it can only change on one. */
    fun nextCheckAt(): Long? = when {
        mode == Mode.RESTING && restUntil != Long.MIN_VALUE -> restUntil
        mode == Mode.LISTENING && last.listening && !last.busy -> lastSound + quietAfterMs
        else -> null
    }

    companion object {
        /** How long a finished task rests on the frosted flower: the reference's frost-to-bar interval. */
        const val REST_HOLD_MS = 1530L
        const val QUIET_AFTER_MS = 8000L
    }
}
