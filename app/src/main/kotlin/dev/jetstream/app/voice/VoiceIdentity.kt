package dev.jetstream.app.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import dev.jetstream.app.settings.KeystoreBox
import dev.jetstream.core.voice.Enrolment
import dev.jetstream.core.voice.Loudness
import dev.jetstream.core.voice.SpeakerEncoder
import dev.jetstream.core.voice.Take
import dev.jetstream.core.voice.VoiceCheck
import dev.jetstream.core.voice.VoiceMatch
import dev.jetstream.core.voice.VoiceProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** The one place a speaker model is plugged in. None is included yet, so the voice check and its setup stay out of sight. */
object SpeakerEncoders {
    fun installed(): SpeakerEncoder? = null
}

/** The voice setup as the settings page shows it. */
data class VoiceSetup(
    val supported: Boolean,
    val enrolled: Boolean,
    /** The sentence to read next; null when the setup is not running. */
    val sentence: String? = null,
    val taken: Int = 0,
    val needed: Int = 0,
    val recording: Boolean = false,
    val message: String? = null,
)

/**
 * Knows the user's voice, if they have set it up. The profile is biometric data: it is kept encrypted in this app's own
 * storage, out of backups, and is never logged or sent. Recordings are not kept at all. Used from the main thread.
 */
class VoiceIdentity(private val context: Context, private val encoder: SpeakerEncoder? = SpeakerEncoders.installed()) {
    // Shared preferences are the one place data_extraction_rules.xml already keeps out of backups and transfers.
    private val saved = context.getSharedPreferences("jetstream_voice", Context.MODE_PRIVATE)
    private val box = KeystoreBox("jetstream_voice_profile")
    private val ear = Ear()
    private val comparing = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var check: VoiceCheck? = encoder?.let { e -> VoiceProfile.parse(saved.getString(PROFILE, null)?.let(box::open))?.let { VoiceCheck(e, it) } }
    private var enrolment: Enrolment? = null
    private var readingEndedAt = 0L

    private val state = MutableStateFlow(VoiceSetup(supported = encoder != null, enrolled = check != null))
    val setup: StateFlow<VoiceSetup> get() = state

    /** Records beside the recognizer, if there is a profile to compare with. */
    fun open() {
        if (check != null) ear.open()
    }

    fun close() {
        if (!state.value.recording) ear.close()
    }

    /** True when the user was reading a setup sentence aloud at any time after [fromMs]: words that ask for nothing. */
    fun readAloudSince(fromMs: Long): Boolean = state.value.recording || fromMs < readingEndedAt

    /** Compares what was heard from [fromMs] until now with the enrolled voice. The sound is taken at once, the comparison made when asked for. */
    fun since(fromMs: Long): suspend () -> VoiceMatch {
        val check = check?.takeIf { ear.isOpen } ?: return { VoiceMatch.UNKNOWN }
        val heard = ear.between(fromMs - MARGIN_MS, SystemClock.elapsedRealtime())
        return {
            // Outside the caller's own job, because a comparison that is under way cannot be interrupted and the caller must not wait for it.
            comparing.async {
                val started = SystemClock.elapsedRealtime()
                val match = check.check(heard)
                val loudness = Loudness.of(heard)
                heard.fill(0)
                Log.i(TAG, "ear: ${describe(loudness)}, voice ${match.name.lowercase()} in ${SystemClock.elapsedRealtime() - started} ms")
                match
            }.await()
        }
    }

    fun startSetup() {
        enrolment = encoder?.let(::Enrolment)
        show(null)
    }

    /** Records one sentence. The finished profile is saved, and the recording is wiped either way. */
    suspend fun record() {
        val enrolment = enrolment ?: return
        if (state.value.recording) return
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            state.update { it.copy(message = "Allow the microphone in the JetStream app first.") }
            return
        }
        state.update { it.copy(recording = true, message = null) }
        val take = try {
            ear.open()
            val from = SystemClock.elapsedRealtime()
            delay(SENTENCE_MS)
            val heard = ear.between(from, SystemClock.elapsedRealtime())
            withContext(Dispatchers.Default) { enrolment.add(heard).also { heard.fill(0) } }
        } finally {
            ear.close()
            readingEndedAt = SystemClock.elapsedRealtime()
            state.update { it.copy(recording = false) }
        }
        // The setup was cancelled or begun again meanwhile.
        if (this.enrolment !== enrolment) return
        enrolment.profile()?.let { save(it) }
        show(take)
    }

    fun cancelSetup() {
        enrolment = null
        show(null)
    }

    fun delete() {
        check = null
        ear.close()
        saved.edit().clear().apply()
        box.destroyKey()
        cancelSetup()
    }

    private fun save(profile: VoiceProfile) {
        saved.edit().putString(PROFILE, box.seal(profile.serialize())).apply()
        check = encoder?.let { VoiceCheck(it, profile) }
        enrolment = null
    }

    private fun show(take: Take?) {
        val running = enrolment
        state.update {
            it.copy(
                enrolled = check != null,
                sentence = running?.let { e -> e.sentences[e.taken] },
                taken = running?.taken ?: 0,
                needed = running?.sentences?.size ?: 0,
                message = take?.message,
            )
        }
    }

    companion object {
        private const val TAG = "JetStream"
        private const val PROFILE = "profile"
        private const val SENTENCE_MS = 6_000L

        /** The recognizer reports speech a moment after it starts, and the room is heard in the pause before it. */
        private const val MARGIN_MS = 500L

        fun describe(loudness: Loudness): String = when (loudness.noiseDb) {
            Loudness.SILENT_DB -> "${loudness.speechMs} ms of speech at %.0f dB, room not heard".format(loudness.speechDb)
            else -> "${loudness.speechMs} ms of speech at %.0f dB, %.0f dB above the room".format(loudness.speechDb, loudness.aboveNoiseDb)
        }
    }
}
