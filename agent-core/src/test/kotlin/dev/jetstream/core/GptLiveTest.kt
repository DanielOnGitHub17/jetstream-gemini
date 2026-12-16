package dev.jetstream.core

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import dev.jetstream.core.openai.GptLive
import dev.jetstream.core.openai.LiveTasks
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GptLiveTest {
    private val json = ObjectMapper()

    /** A stand-in for the service: records what the client sends and plays [script] back once the session starts. */
    private class Service(val script: List<String>) : WebSocketListener() {
        val received = LinkedBlockingQueue<String>()
        var authorization: String? = null
        override fun onMessage(webSocket: WebSocket, text: String) {
            received += text
            if ("session.start" in text) script.forEach(webSocket::send)
        }
        override fun onOpen(webSocket: WebSocket, response: Response) = Unit
    }

    @Test
    fun `a session starts with client delegation, relays audio both ways and reports a delegation and its result`() {
        val server = MockWebServer()
        val service = Service(
            listOf(
                """{"type":"session.started","session":{"id":"live_1"}}""",
                """{"type":"session.input_transcript.delta","delta":"turn on ","start_ms":0,"end_ms":400}""",
                """{"type":"session.delegation.created","delegation":{"id":"item_9","type":"delegation","target":"client"}}""",
                """{"type":"session.input_transcript.delta","delta":"dark theme"}""",
                """{"type":"session.output_audio.delta","delta":"${Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4))}"}""",
                """{"type":"session.output_transcript.delta","delta":"On it."}""",
                """{"type":"session.closed","usage":{"seconds":12.5}}""",
            )
        )
        server.enqueue(MockResponse().withWebSocketUpgrade(service))
        val events = LinkedBlockingQueue<String>()
        val tasks = LiveTasks()
        var audio = ByteArray(0)
        val live = GptLive(OkHttpClient(), "test-key", object : GptLive.Listener {
            override fun onStarted(sessionId: String) { events += "started:$sessionId" }
            override fun onAudio(pcm: ByteArray) { audio = pcm }
            override fun onHeard(text: String) = tasks.heard(text)
            override fun onSpoke(text: String) { events += "spoke:$text" }
            override fun onDelegation(id: String) { events += "delegation:$id" }
            override fun onClosed(seconds: Double?) { events += "closed:$seconds" }
        }, server.url("/v1/live/sessions").toString())

        live.start("Be brief.")
        val seen = (1..4).map { events.poll(5, TimeUnit.SECONDS) }
        assertEquals(listOf("started:live_1", "delegation:item_9", "spoke:On it.", "closed:12.5"), seen)
        assertContentEquals(byteArrayOf(1, 2, 3, 4), audio)
        assertEquals("turn on dark theme", tasks.take(), "the request is what was heard around the delegation")
        assertEquals("", tasks.take())

        live.audio(byteArrayOf(9, 8, 7), 3)
        live.progress("item_9", "Opened Display settings.")
        live.say("item_9", "Dark theme is on.")
        live.close()

        assertEquals("Bearer test-key", server.takeRequest().getHeader("Authorization"))
        fun next(): JsonNode = json.readTree(service.received.poll(5, TimeUnit.SECONDS))
        val start = next()
        assertEquals("session.start", start["type"].asText())
        assertEquals("gpt-live-1.1", start["session"]["model"].asText())
        assertEquals("client", start["session"]["delegation"]["type"].asText())
        assertEquals(24000, start["session"]["audio"]["format"]["rate"].asInt())
        assertEquals("audio/pcm", start["session"]["audio"]["format"]["type"].asText())
        val sound = next()
        assertEquals("session.input_audio.append", sound["type"].asText())
        assertEquals(2, Base64.getDecoder().decode(sound["audio"].asText()).size, "an odd byte would split a sample")
        val progress = next()
        assertEquals("session.thinking.append" to "item_9", progress["type"].asText() to progress["delegation_id"].asText())
        val result = next()
        assertEquals("session.commentary.append", result["type"].asText())
        assertEquals("Dark theme is on.", result["content"].asText())
        assertTrue(result["event_id"].asText() != progress["event_id"].asText())
        assertEquals("session.close", next()["type"].asText())
        // A web socket still closing makes shutdown throw on slow machines; the assertions above are the test.
        runCatching { server.shutdown() }
    }

    @Test
    fun `a refused connection is explained and ends the session`() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(401))
        val events = LinkedBlockingQueue<String>()
        GptLive(OkHttpClient(), "bad", object : GptLive.Listener {
            override fun onError(message: String) { events += message }
            override fun onClosed(seconds: Double?) { events += "closed" }
        }, server.url("/v1/live/sessions").toString()).start("x")
        assertEquals("OpenAI rejected the API key.", events.poll(5, TimeUnit.SECONDS))
        assertEquals("closed", events.poll(5, TimeUnit.SECONDS))
        // A web socket still closing makes shutdown throw on slow machines; the assertions above are the test.
        runCatching { server.shutdown() }
    }
}
