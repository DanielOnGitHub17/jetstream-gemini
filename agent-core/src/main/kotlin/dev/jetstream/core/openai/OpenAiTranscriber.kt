package dev.jetstream.core.openai

import com.fasterxml.jackson.databind.ObjectMapper
import dev.jetstream.core.agent.ModelErrorKind
import dev.jetstream.core.agent.ModelException
import dev.jetstream.core.voice.UtteranceCollector
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.pow

/**
 * Turns one finished utterance into text with OpenAI's transcription endpoint. The audio is sent as it is, in one
 * request, and nothing is kept here. [keywords] are words to expect: app names, names on screen, the wake phrase.
 */
class OpenAiTranscriber(
    private val apiKey: String,
    private val model: String = MODEL,
    private val url: String = "https://api.openai.com/v1/audio/transcriptions",
    private val http: OkHttpClient = client,
) {
    suspend fun transcribe(pcm: ShortArray, rate: Int, keywords: List<String> = emptyList(), language: String? = "en"): String {
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", "json")
            .addFormDataPart("file", "speech.wav", wav(louder(pcm, rate), rate).toRequestBody("audio/wav".toMediaType()))
        language?.let { form.addFormDataPart("languages[]", it) }
        keywords.map { it.replace(Regex("[<>\\r\\n]"), " ").trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_KEYWORDS)
            .forEach { form.addFormDataPart("keywords[]", it) }
        val request = Request.Builder().url(url).header("Authorization", "Bearer $apiKey").post(form.build()).build()
        // Not a blocking call: a name lookup that hangs cannot be interrupted, and the caller must be free to give up on it.
        return suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(
                            ModelException(ModelErrorKind.NETWORK, "The transcription model could not be reached (${e.javaClass.simpleName}: ${e.message}).", e),
                        )
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use { reply ->
                            val body = reply.body?.string().orEmpty()
                            if (!reply.isSuccessful) {
                                val why = runCatching { JSON.readTree(body).path("error").path("message").asText() }.getOrNull().orEmpty()
                                throw ModelException(ModelErrorKind.UNKNOWN, "The transcription model answered ${reply.code}. ${why.take(200)}".trim())
                            }
                            JSON.readTree(body).path("text").asText("").trim()
                        }
                    }
                    if (continuation.isActive) continuation.resumeWith(result)
                }
            })
        }
    }

    companion object {
        /** OpenAI's model for finished audio; a quarter of the price of its live one. */
        const val MODEL = "gpt-transcribe"
        const val USD_PER_MINUTE = 0.0045
        private const val MAX_KEYWORDS = 100
        private val JSON = ObjectMapper()
        private val client: OkHttpClient by lazy {
            OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).writeTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
        }

        /** Brings speech far from the microphone up to an ordinary level: the model can take quiet speech for none. */
        fun louder(pcm: ShortArray, rate: Int): ShortArray {
            val frame = (rate / 50).coerceAtLeast(1)
            val levels = (0 until pcm.size / frame).map { UtteranceCollector.level(pcm.copyOfRange(it * frame, (it + 1) * frame)) }.sorted()
            if (levels.isEmpty()) return pcm
            // The loud end of the frames is the voice; the rest is pauses and the room.
            val voice = levels[(levels.size * 9 / 10).coerceAtMost(levels.size - 1)]
            // A click or a knock must not hold the voice down, so the peak is taken just short of the very top.
            val counts = IntArray(32_769)
            pcm.forEach { counts[abs(it.toInt())]++ }
            var peak = counts.size - 1
            var above = 0
            while (peak > 1 && above + counts[peak] <= pcm.size / 1000) above += counts[peak--]
            val gain = minOf(10.0.pow((SPEECH_DB - voice) / 20.0), MAX_GAIN, 0.9 * Short.MAX_VALUE / peak)
            if (gain <= 1.0) return pcm
            return ShortArray(pcm.size) { (pcm[it] * gain).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort() }
        }

        private const val SPEECH_DB = -26.0
        private const val MAX_GAIN = 30.0

        /** 16-bit mono PCM in a WAV container. */
        fun wav(pcm: ShortArray, rate: Int): ByteArray {
            val data = pcm.size * 2
            val out = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
            out.put("RIFF".toByteArray()).putInt(36 + data).put("WAVE".toByteArray())
            out.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
            out.put("data".toByteArray()).putInt(data)
            pcm.forEach { out.putShort(it) }
            return out.array()
        }

        /** Opens the connection ahead of the first utterance, so that one does not pay for the handshake. */
        fun warm(apiKey: String) {
            runCatching {
                client.newCall(Request.Builder().url("https://api.openai.com/v1/models/$MODEL").header("Authorization", "Bearer $apiKey").build())
                    .execute().close()
            }
        }
    }
}
