package dev.jetstream.app.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import dev.jetstream.core.voice.RollingAudio
import kotlin.concurrent.thread

/**
 * JetStream's own recording, made while the speech recognizer, which is another app, records for itself and returns only
 * text. Android normally gives the microphone to one app at a time, but not where one of them is an accessibility service:
 * both get the sound. If that fails on some device the samples are all zero, which [dev.jetstream.core.voice.Loudness]
 * reports as no speech. Only the last seconds are held, in memory, and closing wipes them.
 */
class Ear {
    private val audio = RollingAudio(SECONDS_HELD)
    @Volatile private var session: Thread? = null

    val isOpen: Boolean get() = session != null

    fun open() {
        if (session != null) return
        session = thread(name = "ear", start = false) { record() }.also { it.start() }
    }

    fun close() {
        session = null
        audio.clear()
    }

    /** What was heard between two [SystemClock.elapsedRealtime] times. The caller wipes it when done. */
    fun between(fromMs: Long, toMs: Long): ShortArray = audio.between(fromMs, toMs)

    @SuppressLint("MissingPermission")
    private fun record() {
        val me = Thread.currentThread()
        val format = AudioFormat.ENCODING_PCM_16BIT
        val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, format)
        // The source recognizers use. It is the least processed speech Android offers, and noise suppression changes how a voice sounds.
        val recorder = runCatching {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, format, maxOf(minimum, CHUNK * 2 * 4))
                .also { it.startRecording() }
        }.getOrNull()
        if (recorder?.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            Log.w(TAG, "ear: the microphone could not be opened beside the recognizer")
            recorder?.release()
            if (session === me) session = null
            return
        }
        val chunk = ShortArray(CHUNK)
        try {
            while (session === me) {
                val read = recorder.read(chunk, 0, chunk.size)
                if (read < 0) break
                if (session === me) audio.add(chunk, read, SystemClock.elapsedRealtime())
            }
        } finally {
            chunk.fill(0)
            runCatching { recorder.stop() }
            recorder.release()
            if (session === me || session == null) close()
        }
    }

    private companion object {
        const val TAG = "JetStream"
        const val SAMPLE_RATE = 16_000
        const val CHUNK = SAMPLE_RATE / 10
        const val SECONDS_HELD = 15
    }
}
