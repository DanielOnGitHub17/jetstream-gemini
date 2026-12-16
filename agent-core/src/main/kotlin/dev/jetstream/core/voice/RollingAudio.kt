package dev.jetstream.core.voice

/**
 * The last [seconds] the app's own recording heard, kept in memory only. One thread records into it while
 * another reads. Times are milliseconds on one clock that starts at 0 or later.
 */
class RollingAudio(seconds: Int) {
    /** Where one piece of recording lies, counted in samples since the start, and when its last sample was heard. */
    private class Piece(val first: Long, val end: Long, val endedAtMs: Long)

    private val samples = ShortArray(seconds * 1000 * SAMPLES_PER_MS)
    private val pieces = ArrayDeque<Piece>()
    private var written = 0L

    /** Takes the first [length] samples of [pcm]. A [length] of 0 or less, which is how a recorder reports trouble, adds nothing. */
    @Synchronized
    fun add(pcm: ShortArray, length: Int, endedAtMs: Long) {
        if (length <= 0) return
        val first = written
        for (i in 0 until length) samples[(written++ % samples.size).toInt()] = pcm[i]
        pieces.addLast(Piece(first, written, endedAtMs))
        while (pieces.first().end <= written - samples.size) pieces.removeFirst()
    }

    /** What was heard from [fromMs] to [toMs] and is still held. Time in which nothing was recorded is left out, not filled with silence. */
    @Synchronized
    fun between(fromMs: Long, toMs: Long): ShortArray {
        val oldest = (written - samples.size).coerceAtLeast(0)
        val wanted = pieces.map { piece ->
            val first = piece.end - samplesAfter(piece, fromMs)
            maxOf(first, oldest) until piece.end - samplesAfter(piece, toMs)
        }.filterNot { it.isEmpty() }
        val heard = ShortArray(wanted.sumOf { it.last - it.first + 1 }.toInt())
        var at = 0
        for (range in wanted) for (i in range) heard[at++] = samples[(i % samples.size).toInt()]
        return heard
    }

    @Synchronized
    fun clear() {
        samples.fill(0)
        pieces.clear()
        written = 0
    }

    /** How many samples of [piece] were heard after [timeMs]. */
    private fun samplesAfter(piece: Piece, timeMs: Long): Long {
        val length = piece.end - piece.first
        val ms = (piece.endedAtMs - timeMs.coerceAtLeast(0)).coerceIn(0, length / SAMPLES_PER_MS + 1)
        return (ms * SAMPLES_PER_MS).coerceAtMost(length)
    }
}
