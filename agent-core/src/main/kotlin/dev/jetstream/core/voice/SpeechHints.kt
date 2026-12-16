package dev.jetstream.core.voice

/**
 * The words a speech recognizer is told to expect, most useful first: the wake phrase, the installed apps, and names
 * that are on screen or were in recent requests. A name is what recognizers get wrong most, and these are the names
 * that are likely to be said next.
 */
object SpeechHints {
    fun of(apps: List<String>, onScreen: List<String>, recent: List<String>, limit: Int = 100): List<String> =
        (WAKE + apps.map { it.trim() } + onScreen.filter(::isLabel).map { it.trim() } + recent.flatMap(::names))
            .filter { it.length in 2..MAX_LENGTH }
            .distinctBy { it.lowercase() }
            .take(limit)

    /** Short text that starts with a capital: the name of a chat, a person, a button. Sentences and numbers tell the recognizer nothing. */
    private fun isLabel(text: String): Boolean {
        val words = text.trim().split(Regex("\\s+"))
        return words.size <= MAX_WORDS && text.trim().firstOrNull()?.isUpperCase() == true && text.any { it.isLetter() } && text.none { it.isDigit() }
    }

    /** Words written with a capital inside a sentence, which is how names come out of a request that was typed or heard before. */
    private fun names(sentence: String): List<String> =
        sentence.split(Regex("[^\\p{L}'-]+")).drop(1).filter { it.length > 2 && it.first().isUpperCase() && it.lowercase() !in NOT_NAMES }

    private const val MAX_WORDS = 3
    private const val MAX_LENGTH = 40
    private val WAKE = listOf("JetStream", "Hey JetStream")
    private val NOT_NAMES = setOf("i'm", "i'll", "i've", "i'd")
}
