package dev.jetstream.core.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** What something heard during a task turned out to be. */
enum class SpeechKind {
    /** Not for the assistant: a murmur of agreement, filler, talk with someone else, a television. */
    IGNORE,
    STOP,
    PAUSE,
    RESUME,

    /** A question about what the assistant is doing, answerable without touching the task. */
    QUESTION,

    /** Changes or cancels something the running task is doing, so work in flight may be wrong. */
    CORRECTION,

    /** One more thing to do; the work in flight is still wanted. */
    NEW_GOAL,
    UNSURE,
}

data class Verdict(val kind: SpeechKind, val answer: String? = null, val source: String = "local", val ms: Long = 0)

/** What the judge is told about the running task. */
data class TaskState(val request: String, val plan: List<PlanItem> = emptyList(), val doing: String = "")

/** A fast model that sorts one utterance. Throws [ModelException] when it cannot be reached. */
fun interface UtteranceJudge {
    suspend fun judge(utterance: String, state: TaskState): Verdict
}

/**
 * Sorts what is heard while a task runs, so that only a real correction interrupts it. Words that
 * need no judgement are settled here; the rest go to [judge]. When the judge is missing, slow or
 * unsure the utterance is passed on to the task without interrupting it: a possible instruction
 * is never dropped, and work is never thrown away on a guess.
 */
class Triage(private val judge: UtteranceJudge?, private val timeoutMs: Long = 1500) {

    suspend fun classify(utterance: String, state: TaskState): Verdict {
        local(utterance)?.let { return Verdict(it) }
        judge ?: return Verdict(SpeechKind.UNSURE, source = "no judge")
        val started = System.nanoTime()
        fun ms() = (System.nanoTime() - started) / 1_000_000
        val verdict = try {
            withTimeoutOrNull(timeoutMs) { judge.judge(utterance, state) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ModelException) {
            return Verdict(SpeechKind.UNSURE, source = "judge failed", ms = ms())
        }
        return verdict?.copy(ms = ms()) ?: Verdict(SpeechKind.UNSURE, source = "judge timed out", ms = ms())
    }

    companion object {
        private val BACKCHANNEL = setOf(
            "mm", "mhm", "mm hmm", "mmhmm", "uh huh", "uh", "um", "hmm", "hm", "ah", "oh", "ok", "okay", "yeah", "yep", "yes",
            "right", "cool", "nice", "great", "good", "alright", "all right", "sure", "i see", "got it", "thanks", "thank you",
            "wow", "oh okay", "oh ok", "okay cool", "okay good", "okay great", "sounds good", "perfect", "awesome",
        )

        /** The kinds that need no model: the spoken commands, and a murmur that is the whole utterance. English only. */
        fun local(utterance: String): SpeechKind? {
            when (SpokenCommand.of(utterance)) {
                SpokenCommand.STOP -> return SpeechKind.STOP
                SpokenCommand.PAUSE -> return SpeechKind.PAUSE
                SpokenCommand.RESUME -> return SpeechKind.RESUME
                null -> Unit
            }
            val said = utterance.lowercase().map { if (it.isLetter()) it else ' ' }.joinToString("").trim().replace(Regex(" +"), " ")
            return if (said.isEmpty() || said in BACKCHANNEL) SpeechKind.IGNORE else null
        }

        /** Reads the judge's reply: a label on the first line, and for a question the answer on the second. */
        fun parse(reply: String): Verdict {
            val lines = reply.trim().lines().map { it.trim() }.filter { it.isNotEmpty() }
            val label = lines.firstOrNull()?.uppercase()?.filter { it.isLetter() || it == '_' }.orEmpty()
            val kind = SpeechKind.entries.firstOrNull { it.name == label } ?: SpeechKind.UNSURE
            val answer = lines.drop(1).joinToString(" ").takeIf { kind == SpeechKind.QUESTION && it.isNotBlank() && it != "?" }
            // A question it could not answer from what it was told belongs to the model doing the task.
            return if (kind == SpeechKind.QUESTION && answer == null) Verdict(SpeechKind.NEW_GOAL, source = "judge")
            else Verdict(kind, answer, "judge")
        }

        fun describe(state: TaskState, utterance: String): String = buildString {
            append("Task the user gave: ").append(state.request.ifBlank { "(unknown)" }).append('\n')
            if (state.plan.isNotEmpty()) {
                append("Plan:\n")
                state.plan.forEach { append("- [").append(it.status.name.lowercase()).append("] ").append(it.title).append('\n') }
            }
            if (state.doing.isNotBlank()) append("Doing right now: ").append(state.doing).append('\n')
            append("Heard: \"").append(utterance).append('"')
        }

        const val PROMPT = """You sort speech picked up by an open microphone while a phone assistant is carrying out a task for its user. Other people, a television, or the user thinking aloud may be audible. You are told the task, its plan, and one transcribed utterance. Reply with exactly one label on the first line and nothing else, except where noted.

IGNORE: not an instruction to the assistant. Agreement or filler, thinking aloud, talk addressed to another person, narration or dialogue from a television or call, a fragment with no clear instruction, a remark about the world that asks for nothing.
STOP: the user wants the whole task abandoned.
PAUSE: the user wants the assistant to hold on for a moment.
RESUME: the user wants a paused assistant to carry on.
QUESTION: the user asks the assistant about the task or its progress. On a second line give the answer in at most 20 words, using only the task and plan you were given. If they do not contain the answer, put a single ? on the second line.
CORRECTION: the user changes, narrows or cancels something this task is doing or about to do, so continuing as planned would be wrong. Includes taking back one item of the plan.
NEW_GOAL: the user asks for something more, and what is under way is still wanted.
UNSURE: it could be an instruction to the assistant but you cannot tell.

Speech aimed at the assistant usually names something the assistant can do on the phone or refers to the task. Speech that fits a conversation between people, with no connection to the task or the phone, is IGNORE. When an utterance might be an instruction and might not, answer UNSURE, never IGNORE."""
    }
}
