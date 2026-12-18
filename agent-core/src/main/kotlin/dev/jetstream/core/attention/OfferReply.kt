package dev.jetstream.core.attention

import dev.jetstream.core.agent.SpokenCommand
import dev.jetstream.core.agent.Triage

/** A spoken answer to "Was that for me?", for when the Yes and No buttons are out of reach. */
object OfferReply {
    enum class Kind { YES, NO }

    /** [before] is what was said ahead of the answer in the same breath, which goes with the offered words. */
    data class Reply(val kind: Kind, val before: String)

    fun read(sentence: String): Reply? {
        if (hasStop(sentence)) return null
        val clauses = clauses(sentence)
        val last = Triage.words(clauses.lastOrNull() ?: return null)
        val kind = kindOf(last) ?: return null
        val before = clauses.dropLast(1).joinToString(" ")
        // After other talk, only words that name JetStream's question count: a bare "yeah" there is part of a conversation.
        if (before.isNotEmpty() && !addressed(last)) return null
        return Reply(kind, before)
    }

    /** A stop anywhere in [sentence]; it is for the task, not an answer about the offered words. */
    fun hasStop(sentence: String): Boolean = clauses(sentence).any { Attention.isStop(it) || SpokenCommand.of(it) == SpokenCommand.STOP }

    private fun clauses(sentence: String) = sentence.split(CLAUSE_END).map { it.trim() }.filter { Triage.words(it).isNotEmpty() }

    /** True when [sentence] says the offered words again, which means they were meant. */
    fun repeats(offered: String, sentence: String): Boolean {
        val asked = Triage.words(offered).split(' ').filter { it.length > 2 }.toSet()
        val now = Triage.words(sentence).split(' ').filter { it.length > 2 }.toSet()
        val shared = now.count { it in asked }
        return shared >= MIN_REPEATED && shared * 100 >= now.size * REPEATED_PERCENT
    }

    private fun kindOf(words: String): Kind? {
        val list = words.split(' ')
        if (list.size > MAX_WORDS) return null
        if (NO_PHRASES.any { " $words ".contains(" $it ") } || list.first() in NO_FIRST) return Kind.NO
        if (list.first() in YES_FIRST || YES_PHRASES.any { " $words ".contains(" $it ") }) return Kind.YES
        return null
    }

    private fun addressed(words: String) = " $words ".let { w -> ADDRESSED.any { w.contains(" $it ") } }

    private val CLAUSE_END = Regex("(?<=[.!?])\\s+")
    private const val MAX_WORDS = 6
    private const val MIN_REPEATED = 3
    private const val REPEATED_PERCENT = 60
    private val YES_FIRST = setOf("yes", "yeah", "yep", "yup", "sure", "correct")
    private val YES_PHRASES = listOf("for you", "go ahead", "do it", "do that", "that's right")
    private val NO_FIRST = setOf("no", "nope", "nah")
    private val NO_PHRASES = listOf("not for you", "wasn't for you", "was not for you", "not you", "ignore that", "ignore it", "never mind")
    private val ADDRESSED = listOf("for you", "go ahead", "do it", "do that", "ignore that", "ignore it")
}
