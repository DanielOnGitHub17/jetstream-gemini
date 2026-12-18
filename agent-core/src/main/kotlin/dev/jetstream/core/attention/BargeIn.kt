package dev.jetstream.core.attention

import dev.jetstream.core.agent.SpokenCommand
import dev.jetstream.core.agent.Triage

/**
 * Words caught in the middle of sound that does not stop, such as music with lyrics or a room full of talk, while a task
 * runs. The task never waits for them. A stop or a protest among the newest words acts at once, before the sound ends;
 * a line that keeps coming back is a song's, and nobody's order. Only words that rose above the sound around them,
 * as a voice near the device does over music, are worth asking a model about.
 */
class BargeIn(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    sealed interface Call {
        data object Stop : Call
        data object Pause : Call

        /** May be meant for JetStream: [words] go to the sorter as a sentence of their own. */
        data class Check(val words: String) : Call
        data object Nothing : Call
    }

    private class Line(val words: List<String>, val at: Long)

    private val heard = ArrayDeque<Line>()

    /** Words that have already been acted on, so the sentence they end up in later is not acted on twice. */
    private val acted = ArrayDeque<Line>()

    /**
     * [text] is what was made of the latest seconds of sound; [rose] when a louder voice came in over it. Each call
     * is remembered, so a line heard again later can be told for a song's. While a question [waiting], a single word
     * can be the answer, and one said again may be said again because it was not heard.
     */
    fun judge(text: String, rose: Boolean, waiting: Boolean = false): Call {
        val now = clock()
        val clauses = clauses(text)
        val newest = clauses.takeLast(NEWEST)
        val call = newest.firstNotNullOfOrNull { clause -> command(clause, now) }
            ?: newest.lastOrNull()?.takeIf { clause ->
                rose && clause.size >= (if (waiting) 1 else MIN_CHECKED_WORDS) && !clause.all { it in FILLER } &&
                    repeats(clause, now) < (if (waiting) SONG_REPEATS else 1) && !checkedJustNow(clause, now)
            }?.let { Call.Check(it.joinToString(" ")) }
            ?: Call.Nothing
        remember(clauses, now)
        if (call is Call.Check) acted += Line(Triage.words(call.words).split(' '), now)
        return call
    }

    /** A stop, or else a protest, anywhere in [sentence], heard whole from sound that went on without a pause. */
    fun commandIn(sentence: String): Call? {
        val now = clock()
        val found = clauses(sentence).mapNotNull { command(it, now) }
        return found.firstOrNull { it == Call.Stop } ?: found.firstOrNull()
    }

    /** Overlapping looks at the same seconds find the same words; they are sorted once. */
    private fun checkedJustNow(clause: List<String>, now: Long): Boolean =
        acted.any { now - it.at < SAME_MOMENT_MS && it.words == clause }

    private fun command(clause: List<String>, now: Long): Call? {
        val said = clause.joinToString(" ")
        val kind = when {
            Attention.isStop(said) || SpokenCommand.of(said) == SpokenCommand.STOP -> Call.Stop
            Attention.isObjection(said) || SpokenCommand.of(said) == SpokenCommand.PAUSE -> Call.Pause
            stopSungOver(clause, now) -> Call.Stop
            else -> return null
        }
        // A chorus that shouts "stop" comes back again and again; a person who wants it stopped says it now.
        if (repeats(clause, now) >= SONG_REPEATS) return null
        acted += Line(clause, now)
        return kind
    }

    /**
     * A recognizer given a song with "stop" said over it tends to write the stop into the line being sung. When a line
     * heard earlier comes back with a "stop" in it that it did not have, the stop was someone's.
     */
    private fun stopSungOver(clause: List<String>, now: Long): Boolean {
        if (STOP_WORD !in clause) return false
        val rest = clause.filter { it != STOP_WORD }
        val earlier = heard.filter { now - it.at >= SAME_MOMENT_MS && contains(it.words, rest) }
        return rest.size >= MIN_LYRIC_WORDS && earlier.isNotEmpty() && earlier.none { STOP_WORD in it.words }
    }

    /**
     * True when [sentence], heard whole from sound that went on without a pause, repeats a line from an earlier moment:
     * a song's. It is remembered either way, for the lines that come after it.
     */
    fun lyric(sentence: String): Boolean {
        val now = clock()
        val words = Triage.words(sentence).split(' ').filter { it.isNotEmpty() }
        val repeated = words.size >= MIN_LYRIC_WORDS && repeats(words, now) >= 1
        remember(clauses(sentence), now)
        return repeated
    }

    /** [sentence] without the words at its end that were already acted on while the sound went on. Empty when that was all of it. */
    fun unacted(sentence: String): String {
        val now = clock()
        acted.removeAll { now - it.at > ACTED_KEPT_MS }
        var words = sentence.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        for (done in acted.sortedByDescending { it.at }) {
            val plain = words.map { Triage.words(it) }
            if (plain.size >= done.words.size && plain.takeLast(done.words.size) == done.words) words = words.dropLast(done.words.size)
        }
        return words.joinToString(" ")
    }

    fun clear() {
        heard.clear()
        acted.clear()
    }

    /** How many separate earlier moments [clause] was heard in, leaving out the moment that is still going on. */
    private fun repeats(clause: List<String>, now: Long): Int {
        var moments = 0
        var last: Long? = null
        for (line in heard) {
            if (now - line.at < SAME_MOMENT_MS) break
            if (!contains(line.words, clause)) continue
            if (last == null || line.at - last >= SAME_MOMENT_MS) moments++
            last = line.at
        }
        return moments
    }

    private fun remember(clauses: List<List<String>>, now: Long) {
        val words = clauses.flatten()
        if (words.isNotEmpty()) heard += Line(words, now)
        while (heard.isNotEmpty() && now - heard.first().at > KEPT_MS) heard.removeFirst()
    }

    companion object {
        private const val NEWEST = 2
        private const val MIN_CHECKED_WORDS = 2
        private const val MIN_LYRIC_WORDS = 3
        private const val SONG_REPEATS = 2
        private const val STOP_WORD = "stop"

        /** Overlapping looks at the same seconds of sound find the same words; only a later moment counts again. */
        private const val SAME_MOMENT_MS = 6_000L
        private const val KEPT_MS = 5 * 60_000L
        private const val ACTED_KEPT_MS = 60_000L
        private val FILLER = setOf("oh", "yeah", "uh", "um", "ah", "la", "na", "ooh", "hey", "baby")

        /** Sentences and phrases, newest last, each as plain lower-case words. */
        fun clauses(text: String): List<List<String>> = text.split(Regex("[.?!,;:\\n]+"))
            .map { Triage.words(it).split(' ').filter { w -> w.isNotEmpty() } }
            .filter { it.isNotEmpty() }

        /**
         * Whether [line] holds [clause]: in order, word for word for short ones, and for longer ones with a word in four
         * allowed to differ, since the same lyric comes out of the recognizer a little differently each time.
         */
        fun contains(line: List<String>, clause: List<String>): Boolean {
            if (clause.isEmpty() || line.size < clause.size) {
                return clause.size >= 4 && common(line, clause) * 4 >= clause.size * 3
            }
            for (i in 0..line.size - clause.size) if (line.subList(i, i + clause.size) == clause) return true
            return clause.size >= 4 && common(line, clause) * 4 >= clause.size * 3
        }

        private fun common(a: List<String>, b: List<String>): Int {
            val table = Array(a.size + 1) { IntArray(b.size + 1) }
            for (i in a.indices) for (j in b.indices) {
                table[i + 1][j + 1] = if (a[i] == b[j]) table[i][j] + 1 else maxOf(table[i][j + 1], table[i + 1][j])
            }
            return table[a.size][b.size]
        }
    }
}
