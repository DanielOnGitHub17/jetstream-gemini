package dev.jetstream.core.voice

/**
 * Tells a speech recognizer session that has hung from one that is only quiet. A recognizer that
 * accepts a session and then never calls back leaves the microphone looking open with nothing listening.
 * Times are milliseconds on one clock; 0 means "not yet".
 */
object ListeningWatch {
    const val READY_WITHIN_MS = 3_000L
    /** A recognizer gives up on silence by itself after about five seconds. */
    const val SPEECH_WITHIN_MS = 12_000L
    const val SIGN_WITHIN_MS = 6_000L

    const val RELISTEN_MS = 120L
    const val TROUBLE_MS = 400L
    const val LONGEST_WAIT_MS = 3_000L

    /** Why the session is taken for hung, or null while it is healthy. [longSession] ones may stay silent for as long as they like. */
    fun stalled(now: Long, started: Long, ready: Long, began: Long, lastSign: Long, longSession: Boolean = false): String? = when {
        ready == 0L -> "not ready".takeIf { now - started > READY_WITHIN_MS }
        longSession -> null
        began == 0L -> "no end to the silence".takeIf { now - ready > SPEECH_WITHIN_MS }
        else -> "went quiet mid-speech".takeIf { now - lastSign > SIGN_WITHIN_MS }
    }

    /** How long to wait before listening again after [troubles] sessions in a row were refused or hung. */
    fun retryDelay(troubles: Int): Long =
        if (troubles <= 0) RELISTEN_MS else (TROUBLE_MS shl (troubles - 1).coerceAtMost(4)).coerceAtMost(LONGEST_WAIT_MS)
}
