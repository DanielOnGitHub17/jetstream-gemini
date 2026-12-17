package dev.jetstream.core.attention

/** Whether words have the form of an order to a phone: a clause that opens with something a phone does. English only. */
enum class CommandShape {
    NONE,

    /** "Send Ade this is a test": an order by its form, to nobody in particular. */
    ORDER,

    /** An order that also names an app installed here, which people rarely say to one another. */
    NAMES_AN_APP;

    companion object {
        fun of(said: String, apps: List<String>): CommandShape {
            // "Open, um, my page" is one clause.
            val text = said.lowercase().replace('’', '\'').replace(HESITATION, " ")
            val ordered = text.split(CLAUSE_ENDS).any { clause ->
                val words = clause.split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotEmpty() }.dropWhile { it in OPENERS }
                val verb = VERBS.firstOrNull { verb -> words.take(verb.size) == verb } ?: return@any false
                val rest = words.drop(verb.size)
                // "Send me the file" and "call your mum" are said to a person.
                rest.isNotEmpty() && rest.first() !in TO_A_PERSON
            }
            if (!ordered) return NONE
            val named = apps.any { app -> app.length > 2 && Regex("\\b${Regex.escape(app.lowercase())}\\b").containsMatchIn(text) }
            return if (named) NAMES_AN_APP else ORDER
        }

        private val CLAUSE_ENDS = Regex("[.!?;,:]+|\\b(?:and then|then|and|i said|i say|i meant)\\b")
        private val HESITATION = Regex(",?\\s*\\b(?:um+|uh+|er+|erm)\\b,?")
        private val OPENERS = setOf("no", "okay", "ok", "so", "um", "uh", "please", "now", "just", "hey", "well", "alright", "right", "can", "could", "you")
        private val VERBS = listOf(
            "go to", "turn on", "turn off", "switch on", "switch off", "send", "open", "message", "text", "call", "search", "play", "launch",
            "reply", "type", "set",
        ).map { it.split(' ') }
        private val TO_A_PERSON = setOf("me", "us", "your", "yourself", "it", "that", "this", "them", "up", "down", "back", "off", "out", "the", "outside", "inside", "with")
    }
}
