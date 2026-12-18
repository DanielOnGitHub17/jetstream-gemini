package dev.jetstream.core.voice

import dev.jetstream.core.agent.Triage

/**
 * The words the quick looks found in the stretch of sound that is open. A recognizer given a long stretch of a noisy
 * room can return nothing for all of it while the looks at its latest seconds each caught a phrase; those phrases are
 * then all there is of what was said.
 */
class QuickWords {
    private val texts = mutableListOf<String>()
    private var part = 0

    /** Starts over, for a new stretch or for the rest of one whose start was handed on. Looks already asked for are let go. */
    @Synchronized
    fun restart(): Int {
        texts.clear()
        return ++part
    }

    /** The part a look was asked for in, to hand back with its words. */
    @Synchronized
    fun current(): Int = part

    @Synchronized
    fun add(part: Int, text: String) {
        if (part == this.part && text.isNotBlank()) texts += text.trim()
    }

    /** What the looks found, overlaps taken out; null when they found nothing. */
    @Synchronized
    fun joined(): String? = merge(texts).takeIf { it.isNotBlank() }

    companion object {
        /**
         * Joins what overlapping looks found, in the order they were taken. A phrase another one already holds is left
         * out, one that holds the phrase before it takes its place, and where one starts with the end of the last only
         * the new words are added.
         */
        fun merge(texts: List<String>): String {
            val parts = mutableListOf<List<String>>()
            for (text in texts) {
                val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                if (plain(words).isEmpty()) continue
                val all = parts.flatten()
                if (holds(plain(all), plain(words))) continue
                if (parts.isNotEmpty() && holds(plain(words), plain(parts.last()))) parts.removeAt(parts.lastIndex)
                val before = parts.flatten()
                parts += words.drop(overlap(plain(before), plain(words)))
            }
            return parts.flatten().joinToString(" ")
        }

        private fun plain(words: List<String>) = words.map { Triage.words(it) }.filter { it.isNotEmpty() }

        private fun holds(line: List<String>, part: List<String>): Boolean =
            part.isNotEmpty() && line.size >= part.size && (0..line.size - part.size).any { line.subList(it, it + part.size) == part }

        private fun overlap(before: List<String>, words: List<String>): Int =
            (minOf(before.size, words.size) downTo 1).firstOrNull { before.takeLast(it) == words.take(it) } ?: 0
    }
}
