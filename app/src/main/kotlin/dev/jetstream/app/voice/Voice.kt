package dev.jetstream.app.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

class VoiceInput(private val context: Context) {

    val available: Boolean get() = SpeechRecognizer.isRecognitionAvailable(context) || onDevice

    private val onDevice: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    /** Listens for one utterance. Returns null on silence, an error, or when nothing was understood. */
    suspend fun listen(onPartial: (String) -> Unit): String? = withContext(Dispatchers.Main) {
        if (!available) return@withContext null
        val recognizer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && onDevice) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }
        try {
            suspendCancellableCoroutine { continuation ->
                fun finish(text: String?) {
                    if (continuation.isActive) continuation.resume(text?.trim()?.takeIf { it.isNotEmpty() })
                }
                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onResults(results: Bundle) = finish(best(results))
                    override fun onError(error: Int) {
                        Log.i(TAG, "speech recognizer error $error")
                        finish(null)
                    }
                    override fun onPartialResults(partialResults: Bundle) {
                        best(partialResults)?.takeIf { it.isNotBlank() }?.let(onPartial)
                    }
                    override fun onReadyForSpeech(params: Bundle?) = Unit
                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() = Unit
                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                continuation.invokeOnCancellation { recognizer.cancel() }
                recognizer.startListening(intent)
            }
        } finally {
            recognizer.destroy()
        }
    }

    private fun best(bundle: Bundle): String? =
        bundle.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    private companion object {
        const val TAG = "JetStream"
    }
}

class VoiceOutput(context: Context) {
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val ready = CompletableDeferred<Boolean>()
    private var counter = 0

    private val tts = TextToSpeech(context.applicationContext) { status -> ready.complete(status == TextToSpeech.SUCCESS) }.apply {
        setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) = Unit
            override fun onDone(utteranceId: String) = done(utteranceId)
            override fun onStop(utteranceId: String, interrupted: Boolean) = done(utteranceId)
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String) = done(utteranceId)
            override fun onError(utteranceId: String, errorCode: Int) = done(utteranceId)
        })
    }

    private fun done(id: String) {
        pending.remove(id)?.complete(Unit)
    }

    /** Speaks [text] and returns once it has been said, stopped, or could not be spoken. */
    suspend fun speak(text: String) {
        if (text.isBlank() || !ready.await()) return
        val id = "jetstream-${counter++}"
        val finished = CompletableDeferred<Unit>()
        pending[id] = finished
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
            pending.remove(id)
            return
        }
        try {
            finished.await()
        } finally {
            pending.remove(id)
        }
    }

    fun stop() {
        tts.stop()
        pending.values.forEach { it.complete(Unit) }
        pending.clear()
    }
}
