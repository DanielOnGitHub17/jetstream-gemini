package dev.jetstream.core.openai

import com.fasterxml.jackson.databind.ObjectMapper
import dev.jetstream.core.agent.ModelErrorKind
import dev.jetstream.core.agent.ModelException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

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
    suspend fun transcribe(pcm: ShortArray, rate: Int, keywords: List<String> = emptyList(), language: String = "en"): String {
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", "json")
            .addFormDataPart("languages[]", language)
            .addFormDataPart("file", "speech.wav", wav(pcm, rate).toRequestBody("audio/wav".toMediaType()))
        keywords.map { it.replace(Regex("[<>\\r\\n]"), " ").trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_KEYWORDS)
            .forEach { form.addFormDataPart("keywords[]", it) }
        val request = Request.Builder().url(url).header("Authorization", "Bearer $apiKey").post(form.build()).build()
        return try {
            runInterruptible(Dispatchers.IO) {
                http.newCall(request).execute().use { reply ->
                    val body = reply.body?.string().orEmpty()
                    if (!reply.isSuccessful) {
                        val why = runCatching { JSON.readTree(body).path("error").path("message").asText() }.getOrNull().orEmpty()
                        throw ModelException(ModelErrorKind.UNKNOWN, "The transcription model answered ${reply.code}. ${why.take(200)}".trim())
                    }
                    JSON.readTree(body).path("text").asText("").trim()
                }
            }
        } catch (e: IOException) {
            throw ModelException(ModelErrorKind.NETWORK, "The transcription model could not be reached.")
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
