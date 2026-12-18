package dev.jetstream.core.attention

import dev.jetstream.core.agent.LocalCommands
import dev.jetstream.core.agent.SpeechKind
import dev.jetstream.core.agent.SpokenCommand
import dev.jetstream.core.agent.Triage
import dev.jetstream.core.agent.Verdict
import dev.jetstream.core.device.AppMatcher
import dev.jetstream.core.voice.VoiceMatch
import dev.jetstream.core.within
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * One finished sentence. [vouched] means that something else has already judged it to be for JetStream, as the GPT-Live
 * engine does. [voice] compares it with the enrolled voice, and is asked only when the answer could matter.
 */
class Utterance(
    val text: String,
    val vouched: Boolean = false,
    /** Every reading the recognizer offered, best first. */
    val alternatives: List<String> = emptyList(),
    val voice: suspend () -> VoiceMatch = { VoiceMatch.UNKNOWN },
    /** Heard inside sound that went on without a pause, such as music or a room full of talk, so it may be a lyric or someone else's. */
    val amidSound: Boolean = false,
) {
    /** How it was settled, for the log: what the sorter said and how long it took, and what the voice was found to be. */
    var verdict: Verdict? = null
        internal set
    var match: VoiceMatch? = null
        internal set
}

/** What to do about something that was heard. [label] is for the log, where class names do not survive minification. */
sealed class Hearing(val label: String) {
    /** Not for JetStream. Nothing is shown, kept or passed on. */
    data object Ignore : Hearing("ignored")

    /** Called by name and nothing else: the next sentence is for JetStream. */
    data object Attend : Hearing("called by name")
    data object Stop : Hearing("stop")
    data object Pause : Hearing("pause")
    data object Resume : Hearing("go on")
    /** [doubted] when the sorter was unsure and the form of the words settled it, so sending is checked first. */
    data class Start(val request: String, val doubted: Boolean = false) : Hearing("request")

    /** It may have been for JetStream: show the words, and act only if the user taps. */
    data class Offer(val text: String) : Hearing("offered")
    /** [sure] is false when the sorter took it for side talk: the one who asked decides whether it answers. */
    data class Answer(val text: String, val sure: Boolean = true) : Hearing("answer")

    /** "Shut up": stop talking, and stay quiet. Never a request. */
    data object Quiet : Hearing("be quiet")

    /** "Are you listening?", "you're not doing anything": say what was heard and what it is waiting for. */
    data object Status : Hearing("status")
    data object Allow : Hearing("allow")
    data object Deny : Hearing("deny")

    /** Someone tried to approve a risky press by voice, and that was not enough. */
    data object TapNeeded : Hearing("not enough to approve")

    /** Changes the running task, so it interrupts. */
    data class Correct(val text: String) : Hearing("correction")

    /** Passed to the running task without interrupting it. [sure] is false when it may have been side talk. */
    data class Add(val text: String, val sure: Boolean) : Hearing("passed to the task")
    data class Reply(val text: String, val answer: String) : Hearing("answered")
}

/**
 * Decides whether something heard is meant for JetStream, and what to do about it, in every state: idle, during a task,
 * and while a question or a risky press is waiting. The states differ in what a wrong guess costs:
 *
 * - Idle: starting a task nobody asked for is the costly mistake, so a doubtful sentence is offered, not started.
 * - During a task: losing a correction is the costly mistake, so a doubtful sentence goes to the task without interrupting it.
 * - A question: a wrong answer sends the task the wrong way, so a doubtful one is offered and the question stays open.
 * - A risky press: only plain words in the enrolled voice, or a tap, approve it. No model is asked.
 *
 * A voice that does not match can only hold something back, and a voice that does match lets nothing through by itself:
 * the user talks to other people in the same voice. "Stop" waits for neither the voice nor a model, and it also ends
 * whatever is still being decided.
 */
class Attention(
    /** The sorter for speech; null when the user has turned sorting off or there is no model to ask. */
    private val sorter: () -> Triage?,
    private val appNames: suspend () -> List<String> = { emptyList() },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    /** Called when an idle sentence goes to the sorter, so that whoever would act on it can get ready meanwhile. */
    private val judging: (String) -> Unit = {},
    /** Names that may be said: people and chats on screen or in recent requests. */
    private val names: () -> List<String> = { emptyList() },
) {
    private class Past(val request: String, val reply: String, val at: Long)

    private val past = ArrayDeque<Past>()
    private var activeAt: Long? = null
    private var attendUntil = Long.MIN_VALUE
    private var stops = 0

    /** The user tapped the microphone, so what is said next is for JetStream. */
    fun tapped() {
        attendUntil = clock() + AFTER_TAP_MS
    }

    /** Someone began to speak. A sentence begun within the time after a tap is for JetStream, however long it runs. */
    fun speechBegan() {
        if (clock() < attendUntil) attendUntil = maxOf(attendUntil, clock() + LONGEST_SENTENCE_MS)
    }

    /** JetStream has just asked or told the user something. */
    fun spoke() {
        activeAt = clock()
    }

    fun finished(request: String, reply: String) {
        past.addLast(Past(request, reply, clock()))
        while (past.size > REMEMBERED) past.removeFirst()
        spoke()
    }

    /** The user stopped everything. What was said before that, and is still being decided, comes to nothing. */
    fun stopped() {
        stops++
        attendUntil = Long.MIN_VALUE
    }

    fun forget() {
        stopped()
        past.clear()
        activeAt = null
    }

    /** [moment] is read again after anything that takes time, so that a late answer is never given to the wrong question. */
    suspend fun hear(utterance: Utterance, moment: () -> Moment): Hearing {
        val call = CalledByName.find(utterance.text)
        val said = call?.rest ?: utterance.text.trim()
        if (isStop(said)) {
            stopped()
            return Hearing.Stop
        }
        if (isQuiet(said)) return Hearing.Quiet
        val before = moment()
        if (before !is Moment.Confirming && asksAfterIt(said)) return Hearing.Status
        val stopsBefore = stops
        val hearing = if (call != null && said.isEmpty()) called(utterance, before) else coroutineScope {
            // A name made out amid a room's talk is too often the recognizer's guess at noise to skip the sorter.
            val addressed = (call?.sure == true && !utterance.amidSound) || utterance.vouched || clock() < attendUntil
            val voice = async { voiceOf(utterance) }
            // The sorter is given the name too, to tell whether JetStream was spoken to or about.
            val sort: suspend () -> Verdict = { sort(utterance, before) }
            when (before) {
                Moment.Idle -> idle(said, addressed, sort, voice::await)
                is Moment.Working -> working(said, addressed, utterance.amidSound, sort, voice::await)
                is Moment.Asking -> asking(said, addressed, utterance.amidSound, sort, voice::await)
                is Moment.Confirming -> confirming(said, voice::await)
            }.also { voice.cancel() }
        }
        if (stops != stopsBefore) return Hearing.Ignore
        val now = moment()
        return (if (continues(before, now)) hearing else late(hearing, now)).also { if (it.accepted()) attendUntil = Long.MIN_VALUE }
    }

    private suspend fun called(utterance: Utterance, moment: Moment): Hearing {
        if (moment is Moment.Confirming || voiceOf(utterance) == VoiceMatch.DIFFERENT) return Hearing.Ignore
        // Heard amid sound it may be no one's call, and what the room says next must not count as said to JetStream.
        if (!utterance.amidSound) attendUntil = clock() + AFTER_NAME_MS
        return Hearing.Attend
    }

    private suspend fun idle(said: String, addressed: Boolean, sort: suspend () -> Verdict, voice: suspend () -> VoiceMatch): Hearing {
        if (Triage.isHum(said) || SpokenCommand.of(said) == SpokenCommand.PAUSE) return Hearing.Ignore
        if (Triage.words(said) in NEVER_MIND) {
            attendUntil = Long.MIN_VALUE
            return Hearing.Ignore
        }
        // "Yes" and "go on" mean something only when JetStream has just asked.
        if (Triage.local(said) != null && !justAsked()) return Hearing.Ignore
        // "All right, um" after the microphone is pressed is someone gathering their thoughts.
        if (isFiller(said) && !justAsked()) return Hearing.Ignore
        val clear = addressed || isPlainCommand(said)
        if (clear) return if (voice() == VoiceMatch.DIFFERENT) Hearing.Offer(said) else Hearing.Start(said)
        if (sorter() != null) judging(said)
        val verdict = sort()
        val kind = verdict.kind
        val meant = verdict.heardAs?.let { CalledByName.find(it)?.rest?.takeIf(String::isNotBlank) ?: it } ?: said
        // A repaired sentence that would reach someone else is shown first: the repair may have picked the wrong name.
        val checkFirst = verdict.heardAs != null && REACHES_OTHERS.containsMatchIn(meant.lowercase())
        val shape = CommandShape.of(meant, appNames())
        // The judge's doubt about an order is settled by its form: a wrong start can be stopped, and a button nobody presses is a request lost.
        val ordered = kind == SpeechKind.UNSURE && verdict.source == "judge" && shape != CommandShape.NONE
        return when {
            kind == SpeechKind.REQUEST || ordered -> if (checkFirst || voice() == VoiceMatch.DIFFERENT) Hearing.Offer(meant) else Hearing.Start(meant, doubted = ordered)
            voice() == VoiceMatch.DIFFERENT -> Hearing.Ignore
            // An order that names an app here is never dropped as talk between people.
            kind == SpeechKind.IGNORE -> if (shape == CommandShape.NAMES_AN_APP) Hearing.Offer(meant) else Hearing.Ignore
            else -> Hearing.Offer(meant)
        }
    }

    private suspend fun working(said: String, addressed: Boolean, amid: Boolean, sort: suspend () -> Verdict, voice: suspend () -> VoiceMatch): Hearing {
        // Pausing for nothing costs a "go on"; pressing on past a "no" can cost a sent message.
        if (isObjection(said)) return Hearing.Pause
        when (Triage.local(said)) {
            SpeechKind.PAUSE -> return Hearing.Pause
            SpeechKind.RESUME -> return if (voice() == VoiceMatch.DIFFERENT) Hearing.Ignore else Hearing.Resume
            null -> Unit
            else -> return Hearing.Ignore
        }
        val verdict = sort()
        val stranger = voice() == VoiceMatch.DIFFERENT
        return when (verdict.kind) {
            SpeechKind.STOP -> Hearing.Stop
            SpeechKind.PAUSE, SpeechKind.OBJECTION -> Hearing.Pause
            SpeechKind.QUIET -> Hearing.Quiet
            SpeechKind.IGNORE -> if (addressed && !stranger) Hearing.Add(said, sure = false) else Hearing.Ignore
            // With no verdict, words that sound like a protest pause the task: a needless pause costs a "go on".
            // Amid music or chatter a doubtful sentence is most likely a lyric or someone else's, and would only distract the task.
            SpeechKind.UNSURE -> if (stranger) Hearing.Ignore else if (soundsAlarmed(said)) Hearing.Pause else if (amid) Hearing.Ignore else Hearing.Add(said, sure = false)
            else -> if (stranger) Hearing.Offer(said) else when (verdict.kind) {
                SpeechKind.RESUME -> Hearing.Resume
                SpeechKind.CORRECTION -> Hearing.Correct(said)
                SpeechKind.QUESTION -> verdict.answer?.let { Hearing.Reply(said, it) } ?: Hearing.Add(said, sure = true)
                else -> Hearing.Add(said, sure = true)
            }
        }
    }

    private suspend fun asking(said: String, addressed: Boolean, amid: Boolean, sort: suspend () -> Verdict, voice: suspend () -> VoiceMatch): Hearing {
        if (Triage.isHum(said) || SpokenCommand.of(said) == SpokenCommand.PAUSE) return Hearing.Ignore
        if (addressed && voice() != VoiceMatch.DIFFERENT) return Hearing.Answer(said)
        val verdict = sort()
        val meant = verdict.heardAs ?: said
        val stranger = voice() == VoiceMatch.DIFFERENT
        return when (verdict.kind) {
            SpeechKind.STOP -> Hearing.Stop
            // Nothing said while its own question waits is thrown away: whoever asked sees it and may ask again.
            SpeechKind.IGNORE -> if (stranger || amid) Hearing.Ignore else Hearing.Answer(meant, sure = false)
            SpeechKind.ANSWER -> if (stranger) Hearing.Offer(meant) else Hearing.Answer(meant)
            else -> if (stranger) Hearing.Ignore else Hearing.Offer(meant)
        }
    }

    private suspend fun confirming(said: String, voice: suspend () -> VoiceMatch): Hearing {
        val words = Triage.words(said)
        return when {
            // A refusal costs nothing but asking again, so anything that begins or ends like one will do.
            words.substringBefore(' ') in REFUSING || words.substringAfterLast(' ') in REFUSING_LAST || words in NEVER_MIND -> Hearing.Deny
            ALLOW.matches(words) -> if (voice() == VoiceMatch.SAME) Hearing.Allow else Hearing.TapNeeded
            // Said all the time to other people, so it approves nothing.
            words in YES -> Hearing.TapNeeded
            else -> Hearing.Ignore
        }
    }

    private fun justAsked(): Boolean = past.lastOrNull()?.let { it.reply.trimEnd().endsWith('?') && clock() - it.at < REPLY_WITHIN_MS } == true

    /** With sorting off, every sentence during a task is taken for a correction, and nothing heard while idle or asked is taken for certain. */
    private suspend fun sort(utterance: Utterance, moment: Moment): Verdict {
        val sorter = sorter()
        val verdict = when {
            sorter != null -> sorter.classify(utterance.text.trim(), scene(moment, utterance))
            moment is Moment.Working -> Verdict(SpeechKind.CORRECTION, source = "sorting is off")
            else -> Verdict(SpeechKind.UNSURE, source = "sorting is off")
        }
        return verdict.also { utterance.verdict = it }
    }

    private suspend fun scene(moment: Moment, utterance: Utterance): Scene {
        val now = clock()
        // During a task the judge is told the task alone, which is what its prompt was measured with.
        val known = if (moment is Moment.Working) null else Known(appNames(), names(), utterance.alternatives)
        return Scene(
            moment,
            past.filter { now - it.at < STALE_MS }.map { Exchange(it.request, it.reply, (now - it.at) / 1000) },
            activeAt?.let { (now - it) / 1000 },
            known,
        )
    }

    private fun isFiller(said: String): Boolean = Triage.words(said).split(' ').all { it in FILLERS }

    /** A whole sentence that can only be an order to the phone: "turn on dark mode", or "open" and an app that is installed. */
    private suspend fun isPlainCommand(said: String): Boolean = when (val command = LocalCommands.parse(said)) {
        is LocalCommands.Command.Switch, is LocalCommands.Command.Direct -> true
        is LocalCommands.Command.Open -> AppMatcher.normalize(command.name).let { wanted -> appNames().any { AppMatcher.normalize(it) == wanted } }
        else -> false
    }

    private suspend fun voiceOf(utterance: Utterance): VoiceMatch = try {
        within(VOICE_WITHIN_MS, utterance.voice) ?: VoiceMatch.UNKNOWN
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        VoiceMatch.UNKNOWN
    }.also { utterance.match = it }

    private fun continues(before: Moment, now: Moment): Boolean = when (before) {
        Moment.Idle -> now == Moment.Idle
        is Moment.Working -> now is Moment.Working
        is Moment.Asking -> now is Moment.Asking && now.number == before.number
        is Moment.Confirming -> now == before
    }

    /** What [hearing] comes to when JetStream has moved on to [now] while it was being worked out. */
    private fun late(hearing: Hearing, now: Moment): Hearing = when (hearing) {
        // Words said before a question must not become its answer, and offered they would be one tap away from it.
        is Hearing.Start, is Hearing.Answer, is Hearing.Offer -> when {
            now is Moment.Asking || now is Moment.Confirming -> Hearing.Ignore
            hearing is Hearing.Start -> Hearing.Add(hearing.request, sure = true)
            hearing is Hearing.Answer -> Hearing.Offer(hearing.text)
            else -> hearing
        }
        is Hearing.Correct -> if (now == Moment.Idle) Hearing.Start(hearing.text) else hearing
        is Hearing.Add -> when {
            now != Moment.Idle -> hearing
            hearing.sure -> Hearing.Start(hearing.text)
            else -> Hearing.Offer(hearing.text)
        }
        Hearing.Stop, Hearing.Pause, Hearing.Resume -> if (now == Moment.Idle) Hearing.Ignore else hearing
        Hearing.Allow, Hearing.Deny, Hearing.TapNeeded -> Hearing.Ignore
        is Hearing.Reply, Hearing.Ignore, Hearing.Attend, Hearing.Quiet, Hearing.Status -> hearing
    }

    private fun Hearing.accepted() = this is Hearing.Start || this is Hearing.Answer || this is Hearing.Correct || this is Hearing.Add || this is Hearing.Reply

    companion object {
        /** How long after being called by name, or after the microphone is tapped, the next sentence is taken to be for JetStream. */
        const val AFTER_NAME_MS = 8_000L
        const val AFTER_TAP_MS = 10_000L

        /** The longest stretch the microphone takes as one sentence, and the time to make words of it. */
        private const val LONGEST_SENTENCE_MS = 40_000L

        /** The voice comparison runs beside everything else and is never waited for longer than this. */
        const val VOICE_WITHIN_MS = 400L

        /** How long after a reply that ended in a question "yes" is still taken for the answer to it. */
        const val REPLY_WITHIN_MS = 30_000L
        private const val REMEMBERED = 3
        private val REACHES_OTHERS = Regex("\\b(send|message|text|email|mail|call|ring|phone|pay|transfer|post|reply|share|delete|remove)\\b")
        private const val STALE_MS = 5 * 60_000L

        private val STOPPING = setOf("stop", "no", "please", "now", "wait", "just", "it", "that", "ok", "okay", "everything")
        private val YES = setOf("yes", "yeah", "yep", "ok", "okay", "sure", "go ahead", "do it", "yes do it", "confirm", "yes please")
        private val ALLOW = Regex("(?:yes |okay |ok )?(?:send it|allow(?: it| that| (?:jet ?streams?|it) to (?:do|press|delete|remove) (?:it|that))?)")
        private val REFUSING = setOf("no", "nope", "don't", "deny", "never", "not")
        private val REFUSING_LAST = setOf("don't", "not")
        private val FILLERS = setOf("all", "right", "alright", "okay", "ok", "so", "well", "um", "uh", "er", "hmm", "yeah", "like", "now", "let's", "see")
        private val NEVER_MIND = setOf("never mind", "nevermind", "no never mind", "oh never mind", "forget it")

        private val QUIET = setOf(
            "shut up", "be quiet", "quiet", "stop talking", "stop speaking", "silence", "hush", "shush", "don't talk", "no talking", "keep quiet", "shut it",
        )
        private val OBJECTING = setOf("no", "nope", "don't")
        private val AROUND_AN_OBJECTION = OBJECTING + setOf("oh", "hey", "please", "wait")
        private val ASKS_AFTER_IT = Regex(
            "\\b(?:(?:are|were) you (?:still |even )?(?:listening|there|working|hearing)|can you hear|did you (?:hear|get) (?:me|that)|" +
                "(?:you're|you are|it's|it is) not (?:doing anything|listening|working|responding))",
        )

        private fun plain(said: String) = Triage.words(said).removePrefix("okay ").removePrefix("ok ").removePrefix("just ").removeSuffix(" please")

        fun isQuiet(said: String): Boolean = plain(said) in QUIET

        private val ALARMED_START = setOf("no", "nah", "nope", "wait", "hold", "hang", "stop", "hey", "whoa", "don't")

        /** A hint and never proof: opens like a protest, or is one word said three times or more. */
        fun soundsAlarmed(said: String): Boolean {
            val words = plain(said).split(' ').filter { it.isNotEmpty() }
            return words.firstOrNull() in ALARMED_START || words.groupingBy { it }.eachCount().any { it.value >= 3 }
        }

        /** "No", "no no no", "no don't": only when it is the whole utterance. "Not that one" says what is wanted, so it goes on as a correction. */
        fun isObjection(said: String): Boolean {
            val words = plain(said).split(' ')
            return words.any { it in OBJECTING } && words.all { it in AROUND_AN_OBJECTION } && words.size <= 8
        }

        fun asksAfterIt(said: String): Boolean = ASKS_AFTER_IT.containsMatchIn(Triage.words(said))

        /** "No, stop, stop everything" as well as the commands in [SpokenCommand]. Stopping for nothing costs little, so this is generous. */
        fun isStop(said: String): Boolean {
            if (SpokenCommand.of(said) == SpokenCommand.STOP) return true
            val words = Triage.words(said).split(' ')
            return "stop" in words && words.all { it in STOPPING }
        }
    }
}
