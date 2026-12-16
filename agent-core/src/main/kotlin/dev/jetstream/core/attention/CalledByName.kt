package dev.jetstream.core.attention

/** An utterance that begins with JetStream's name. [rest] is what follows it. [sure] is false when it may only talk about JetStream. */
class Call(val rest: String, val sure: Boolean)

/**
 * Finds JetStream's name at the start of an utterance. Recognizers do not know the name, so the words they are likely to
 * write instead are listed too. The list was put together by ear, not collected from a recognizer, and is English only.
 */
object CalledByName {
    /** Said to somebody. "Okay" is not here: "okay, JetStream opened the wrong app again" is not said to it. */
    private const val HAILING = "hey|hi|hello"
    private const val OPENING = "(?:(?:um|uh|so|and|now|please|ok|okay|yo)[\\s,.]+)*"
    private const val NAMES = "(?:jett?|jed|chet|gent)[\\s-]?(?:streams?|steams?|screams?|streets?|streem|streme)|jets[\\s-]?(?:dreams?|creams?|tream)"

    /** Ordinary words ("hey, just stream it"), so these count only when nothing follows them. */
    private const val SOUNDS_LIKE = "(?:get|just|chat|jack|jeff|jess)[\\s-]?(?:streams?|steams?|screams?)|jetson|jetstar"

    private val NAMED = Regex(
        "^\\s*$OPENING(?:($HAILING)[\\s,.]+)?(?:$NAMES)(?![\\p{L}\\p{N}])[\\s,.!?:;-]*(.*)$",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val MISHEARD = Regex("^\\s*(?:$HAILING)[\\s,.]+(?:$SOUNDS_LIKE)[\\s,.!?]*$", RegexOption.IGNORE_CASE)

    /** "Hey, JetStream is great" and "jet stream winds" talk about it, not to it. */
    private val TALKED_ABOUT = Regex(
        "^(?:'s|’s|is|isn't|was|wasn't|has|hasn't|had|does|doesn't|did|didn't|winds?|will(?! you)|would(?! you)|can(?! you)|could(?! you))(?![\\p{L}\\p{N}])",
        RegexOption.IGNORE_CASE,
    )

    /** Null when JetStream was not called. */
    fun find(utterance: String): Call? {
        if (MISHEARD.matches(utterance)) return Call("", sure = true)
        val (hailing, rest) = NAMED.matchEntire(utterance)?.destructured ?: return null
        if (TALKED_ABOUT.containsMatchIn(rest)) return null
        return Call(rest.trim(), sure = hailing.isNotEmpty() || rest.isBlank())
    }
}
