package dev.jetstream.core.attention

/**
 * Finds JetStream's name at the start of an utterance. Recognizers do not know the name, so the words they are likely to
 * write instead are listed too. The list was put together by ear, not collected from a recognizer, and is English only.
 */
object CalledByName {
    private const val GREETING = "(?:hey|hi|hello|ok|okay|yo)"
    private const val LEAD_IN = "(?:(?:um|uh|so|and|now|please)[\\s,.]+)*"

    /** Hardly ever said for anything else, so these count without a greeting. */
    private const val NAMES = "(?:jett?|jed|chet|gent)[\\s-]?(?:streams?|steams?|screams?|streets?|streem|streme)|jets[\\s-]?(?:dreams?|creams?|tream)"

    /** Ordinary words ("just stream it"), so these count only after a greeting. */
    private const val SOUNDS_LIKE = "(?:get|just|yet|chat|jack|jeff|check|set|that|jess)[\\s-]?(?:streams?|steams?|screams?|screens?|dreams?)|jets? ?ring|jetson|jetstar"

    private const val END = "(?![\\p{L}\\p{N}])"
    private val CALLED = Regex(
        "^\\s*$LEAD_IN(?:($GREETING)[\\s,.]+(?:$NAMES|$SOUNDS_LIKE)|(?:$NAMES))$END[\\s,.!?:;-]*(.*)$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    /** "JetStream is great" and "jet stream winds" talk about it, not to it. */
    private val TALKED_ABOUT = Regex(
        "^(?:'s|’s|is|isn't|was|wasn't|has|hasn't|had|does|doesn't|did|didn't|winds?|will(?! you)|would(?! you)|can(?! you)|could(?! you))$END",
        RegexOption.IGNORE_CASE,
    )

    /** What was said after the name, empty when the name was all of it; null when JetStream was not called. */
    fun restOf(utterance: String): String? {
        val match = CALLED.matchEntire(utterance) ?: return null
        val rest = match.groupValues[2].trim()
        val greeted = match.groupValues[1].isNotEmpty()
        return rest.takeIf { greeted || !TALKED_ABOUT.containsMatchIn(it) }
    }
}
