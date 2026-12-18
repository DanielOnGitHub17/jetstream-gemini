package dev.jetstream.core

import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.sun.net.httpserver.HttpServer
import dev.jetstream.core.agent.AgentConfig
import dev.jetstream.core.agent.AgentEvent
import dev.jetstream.core.agent.AgentLoop
import dev.jetstream.core.agent.AgentOutcome
import dev.jetstream.core.agent.Pricing
import dev.jetstream.core.agent.Usage
import dev.jetstream.core.claude.ClaudeModelSession
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The whole stack below the Android layer: agent loop, tool executor and the real SDK client,
 * against a local server replaying the kinds of streams the API sends. No real API is involved,
 * so this proves parsing and control flow, not that the live API accepts the request.
 */
class AgentLoopOverHttpTest {
    private val json = ObjectMapper()
    private val requests = mutableListOf<JsonNode>()
    private val responses = ArrayDeque<Pair<Int, String>>()

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/v1/messages") { exchange ->
            requests.add(json.readTree(exchange.requestBody.readBytes()))
            val (status, body) = responses.removeFirst()
            exchange.responseHeaders.add("content-type", if (status == 200) "text/event-stream" else "application/json")
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        start()
    }

    private val device = FakeDeviceController()

    @AfterTest
    fun stop() = server.stop(0)

    private val used = mutableListOf<Usage>()

    private fun loop(): AgentLoop {
        val config = AgentConfig(settleMs = 0)
        val client = AnthropicOkHttpClient.builder()
            .apiKey("test-key")
            .baseUrl("http://127.0.0.1:${server.address.port}")
            .maxRetries(0)
            .build()
        return AgentLoop(device, ClaudeModelSession(client, config), config) { if (it is AgentEvent.Used) used += it.usage }
    }

    private fun event(data: String) = "event: ${json.readTree(data)["type"].asText()}\ndata: $data\n\n"

    private val messageStart = event(
        """{"type":"message_start","message":{"id":"msg_1","type":"message","role":"assistant","model":"claude-fable-5-2","content":[],"stop_reason":null,"stop_sequence":null,"usage":{"input_tokens":2100,"cache_creation_input_tokens":0,"cache_read_input_tokens":1800,"output_tokens":1}}}"""
    )
    private val ping = event("""{"type":"ping"}""")

    private fun stream(stopReason: String, vararg blocks: (Int) -> String, stopDetails: String = "null") =
        messageStart + ping + blocks.mapIndexed { i, block -> block(i) }.joinToString("") +
            event("""{"type":"message_delta","delta":{"stop_reason":"$stopReason","stop_sequence":null,"stop_details":$stopDetails},"usage":{"output_tokens":40}}""") +
            event("""{"type":"message_stop"}""")

    private fun thinking(summary: String) = { i: Int ->
        event("""{"type":"content_block_start","index":$i,"content_block":{"type":"thinking","thinking":"","signature":""}}""") +
            event("""{"type":"content_block_delta","index":$i,"delta":{"type":"thinking_delta","thinking":"$summary"}}""") +
            ping +
            event("""{"type":"content_block_delta","index":$i,"delta":{"type":"signature_delta","signature":"EqQBCkYIAxgC"}}""") +
            event("""{"type":"content_block_stop","index":$i}""")
    }

    private fun text(vararg pieces: String) = { i: Int ->
        event("""{"type":"content_block_start","index":$i,"content_block":{"type":"text","text":""}}""") +
            pieces.joinToString("") { event("""{"type":"content_block_delta","index":$i,"delta":{"type":"text_delta","text":"$it"}}""") } +
            event("""{"type":"content_block_stop","index":$i}""")
    }

    private fun tool(id: String, name: String, vararg jsonPieces: String) = { i: Int ->
        event("""{"type":"content_block_start","index":$i,"content_block":{"type":"tool_use","id":"$id","name":"$name","input":{}}}""") +
            jsonPieces.joinToString("") {
                event("""{"type":"content_block_delta","index":$i,"delta":{"type":"input_json_delta","partial_json":${json.writeValueAsString(it)}}}""")
            } +
            event("""{"type":"content_block_stop","index":$i}""")
    }

    private fun JsonNode.types() = map { it["type"].asText() }

    @Test
    fun `a three-step task runs end to end and every request is well formed`() = runBlocking {
        responses += 200 to stream(
            "tool_use",
            thinking("Open settings first."),
            text("Opening ", "Settings."),
            tool("toolu_01", "open_app", "", "{\"name\": \"Set", "tings\"}"),
        )
        responses += 200 to stream(
            "tool_use",
            tool("toolu_02", "swipe", "{\"x1\": 600, \"y1\": 700, \"x2\": 600, \"y2\": 200, \"duration_ms\": 300}"),
            tool("toolu_03", "tap", "{\"x\": 672, \"y\": 420}"),
        )
        responses += 200 to stream("end_turn", text("Dark theme is on."))

        val outcome = loop().run("Turn on dark theme")

        assertEquals(AgentOutcome.Completed("Dark theme is on."), outcome)
        assertEquals(listOf("open:com.android.settings", "gesture", "gesture"), device.log)

        val first = requests[0]["messages"]
        assertEquals(listOf("text", "image", "text"), first[0]["content"].types())
        assertEquals("Turn on dark theme", first[0]["content"][0]["text"].asText())
        assertTrue("<screen_elements>" in first[0]["content"][2]["text"].asText())

        val second = requests[1]["messages"]
        assertEquals(listOf("user", "assistant", "user"), second.map { it["role"].asText() })
        assertEquals(listOf("thinking", "text", "tool_use"), second[1]["content"].types())
        assertEquals("EqQBCkYIAxgC", second[1]["content"][0]["signature"].asText())
        val result = second[2]["content"].single()
        assertEquals("toolu_01", result["tool_use_id"].asText())
        assertEquals(listOf("text", "image", "text"), result["content"].types())
        assertEquals("Opened Settings.", result["content"][0]["text"].asText())

        val third = requests[2]["messages"]
        assertEquals(5, third.size())
        assertEquals(second, json.createArrayNode().addAll(third.take(3)), "history must only ever grow")
        val results = third[4]["content"]
        assertEquals(listOf("toolu_02", "toolu_03"), results.map { it["tool_use_id"].asText() })
        assertEquals(listOf("text"), results[0]["content"].types(), "only the last result carries the screenshot")
        // The fake screen never changes, so the tap is pointed out as having done nothing.
        assertEquals(listOf("text", "image", "text", "text"), results[1]["content"].types())
        assertTrue("changed nothing" in results[1]["content"][3]["text"].asText())

        assertEquals(3, used.size)
        assertEquals(Usage(inputTokens = 2100, cacheReadTokens = 1800, outputTokens = 40), used.first())
        assertEquals(Usage(inputTokens = 6300, cacheReadTokens = 5400, outputTokens = 120), used.reduce(Usage::plus))

        requests.forEach { request ->
            assertEquals(1, request["system"].size())
            assertEquals(requests[0]["tools"], request["tools"], "tools must not change, or the prompt cache is lost")
            assertEquals(requests[0]["system"], request["system"])
        }
    }

    @Test
    fun `cost estimates follow the price table, fast mode and the cache`() {
        val usage = Usage(inputTokens = 1_000_000, cacheReadTokens = 1_000_000, cacheWriteTokens = 1_000_000, outputTokens = 100_000)
        assertEquals(8.0 + 0.20 + 10.0 + 4.0, Pricing.estimateUsd("claude-fable-5-2", fastMode = false, usage)!!, 1e-9)
        assertEquals(2 * (8.0 + 0.20 + 10.0 + 4.0), Pricing.estimateUsd("claude-fable-5-2", fastMode = true, usage)!!, 1e-9)
        assertEquals(2.0 + 0.10 + 2.5 + 1.0, Pricing.estimateUsd("claude-sonnet-5-5", fastMode = true, usage)!!, 1e-9)
        assertEquals(null, Pricing.estimateUsd("some-future-model", fastMode = false, usage))
        assertTrue(Usage().isEmpty)
    }

    @Test
    fun `an error event in the middle of a stream fails the task without crashing`() = runBlocking {
        responses += 200 to messageStart + text("Let me")(0).substringBeforeLast("event: content_block_stop") +
            event("""{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}""")
        val outcome = loop().run("Do something")
        assertIs<AgentOutcome.Failed>(outcome)
        assertTrue(outcome.message.isNotBlank())
        assertTrue(device.log.isEmpty())
    }

    @Test
    fun `a stream that just ends is a failure, not a completed task`() = runBlocking {
        responses += 200 to messageStart + text("Half a sent")(0)
        assertIs<AgentOutcome.Failed>(loop().run("Do something"))
        assertTrue(device.log.isEmpty())
    }

    @Test
    fun `a rejected key and a rate limit become spoken failures`() = runBlocking {
        fun error(type: String) = """{"type":"error","error":{"type":"$type","message":"nope"}}"""
        responses += 401 to error("authentication_error")
        responses += 429 to error("rate_limit_error")
        val unauthorized = loop().run("x")
        val limited = loop().run("x")
        assertIs<AgentOutcome.Failed>(unauthorized)
        assertTrue("API key" in unauthorized.message, unauthorized.message)
        assertIs<AgentOutcome.Failed>(limited)
        assertTrue(limited.message != unauthorized.message)
    }

    @Test
    fun `a refusal ends the task as refused and a cut-off reply runs no tools`() = runBlocking {
        responses += 200 to stream("refusal", stopDetails = """{"type":"refusal","category":"cyber","explanation":"no"}""")
        responses += 200 to stream("max_tokens", tool("toolu_09", "tap", "{\"x\": 1"))
        assertIs<AgentOutcome.Refused>(loop().run("x"))
        assertIs<AgentOutcome.Failed>(loop().run("y"))
        assertTrue(device.gestures.isEmpty())
    }
}
