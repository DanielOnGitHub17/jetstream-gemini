package dev.jetstream.core.agent

/**
 * The few spoken words that act at once, without asking the model. They only count when they are
 * the whole utterance, so "don't stop the music" is an ordinary sentence. English only.
 */
enum class SpokenCommand {
    STOP, PAUSE, RESUME;

    companion object {
        private val WORDS = mapOf(
            STOP to setOf("stop", "stop it", "stop that", "stop now", "cancel", "cancel that", "cancel it"),
            PAUSE to setOf("wait", "wait a second", "wait a moment", "wait a minute", "hold on", "pause"),
            RESUME to setOf("go on", "continue", "carry on", "keep going", "resume", "go ahead"),
        )

        fun of(utterance: String): SpokenCommand? {
            val said = utterance.lowercase().filter { it.isLetter() || it == ' ' }.trim().replace(Regex(" +"), " ")
                .removePrefix("okay ").removePrefix("ok ").removeSuffix(" please")
            return WORDS.entries.firstOrNull { said in it.value }?.key
        }
    }
}
