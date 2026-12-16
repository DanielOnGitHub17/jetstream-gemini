package dev.jetstream.core

import dev.jetstream.core.agent.ModelException
import dev.jetstream.core.openai.OpenAiTranscriber
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class OpenAiTranscriberTest {
    @Test
    fun `an utterance goes up as a wav with the words to expect, and the text comes back`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"text":" Open WhatsApp. ","usage":{"type":"duration","seconds":1}}"""))
            val transcriber = OpenAiTranscriber("key", url = server.url("/v1/audio/transcriptions").toString(), http = OkHttpClient())
            assertEquals("Open WhatsApp.", transcriber.transcribe(ShortArray(16_000) { 7 }, 16_000, listOf("WhatsApp", "Olu<mi>de\n", "WhatsApp")))
            val sent = server.takeRequest()
            val body = sent.body.readByteString()
            val text = body.utf8()
            assertEquals("Bearer key", sent.getHeader("Authorization"))
            assertTrue("name=\"model\"" in text && "gpt-transcribe" in text)
            assertTrue("name=\"languages[]\"" in text)
            assertEquals(2, Regex("name=\"keywords\\[]\"").findAll(text).count(), "each keyword once")
            assertTrue("Olu mi de" in text, "characters the API refuses are taken out")
            assertTrue(body.size > 32_000 + 44, "the audio is there, with its header")
        }
    }

    @Test
    fun `a refusal is an error the caller can fall back on`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(429).setBody("""{"error":{"message":"Rate limit."}}"""))
            val transcriber = OpenAiTranscriber("key", url = server.url("/").toString(), http = OkHttpClient())
            val error = assertFailsWith<ModelException> { transcriber.transcribe(ShortArray(160), 16_000) }
            assertTrue("429" in error.message.orEmpty())
        }
    }

    @Test
    fun `the wav header says what the audio is`() {
        val wav = OpenAiTranscriber.wav(ShortArray(8_000) { 1 }, 16_000)
        assertEquals(44 + 16_000, wav.size)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
    }
}
