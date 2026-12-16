package dev.jetstream.core.openai

import com.fasterxml.jackson.databind.ObjectMapper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * One GPT-Live session over a WebSocket: the microphone goes up as raw audio, speech comes back
 * as raw audio, and when the user asks for something to be done the model hands it to this
 * client ("client delegation") instead of doing it. Audio is 24 kHz mono 16-bit PCM both ways.
 */
class GptLive(
    private val http: OkHttpClient,
    private val apiKey: String,
    private val listener: Listener,
    private val url: String = URL,
) {
    interface Listener {
        fun onStarted(sessionId: String) {}

        /** Speech from the model, to be played in order. */
        fun onAudio(pcm: ByteArray) {}

        /** A piece of the transcript of what the microphone heard. Pieces are not whole sentences. */
        fun onHeard(text: String) {}

        fun onSpoke(text: String) {}

        /** The model wants the client to do something. The event says only that, never what: see [LiveTasks]. */
        fun onDelegation(id: String) {}

        fun onError(message: String) {}

        /** The session is over. [seconds] is the billed length when the server says. */
        fun onClosed(seconds: Double?) {}
    }

    private var socket: WebSocket? = null
    private val ids = AtomicInteger()

    fun start(instructions: String, voice: String = DEFAULT_VOICE) {
        val request = Request.Builder().url(url).header("Authorization", "Bearer $apiKey").build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                send(
                    "session.start",
                    "session" to mapOf(
                        "model" to MODEL,
                        "instructions" to instructions,
                        "audio" to mapOf("format" to mapOf("type" to "audio/pcm", "rate" to SAMPLE_RATE), "output" to mapOf("voice" to voice)),
                        "delegation" to mapOf("type" to "client"),
                    ),
                )
            }

            override fun onMessage(webSocket: WebSocket, text: String) = receive(text)

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                listener.onError(
                    when (response?.code) {
                        401 -> "OpenAI rejected the API key."
                        403, 404 -> "This OpenAI key cannot use GPT-Live."
                        429 -> "The OpenAI account is out of credit or over its limit."
                        null -> "The connection to OpenAI was lost."
                        else -> "OpenAI refused the voice session (${response.code})."
                    }
                )
                listener.onClosed(null)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(code, null)
            }
        })
    }

    private fun receive(text: String) {
        val event = JSON.readTree(text)
        when (event.path("type").asText()) {
            "session.started" -> listener.onStarted(event.path("session").path("id").asText())
            "session.output_audio.delta" -> listener.onAudio(Base64.getDecoder().decode(event.path("delta").asText()))
            "session.input_transcript.delta" -> listener.onHeard(event.path("delta").asText())
            "session.output_transcript.delta" -> listener.onSpoke(event.path("delta").asText())
            "session.delegation.created" -> listener.onDelegation(event.path("delegation").path("id").asText())
            "error" -> listener.onError(event.path("error").path("message").asText(event.path("message").asText("unknown error")))
            "session.closed" -> listener.onClosed(event.path("usage").path("seconds").takeIf { it.isNumber }?.asDouble())
        }
    }

    /** [pcm] must hold whole 16-bit samples. */
    fun audio(pcm: ByteArray, length: Int = pcm.size) {
        val even = length and 1.inv()
        if (even > 0) send("session.input_audio.append", "audio" to Base64.getEncoder().encodeToString(pcm.copyOf(even)))
    }

    /** Something for the model to know about a delegated task without saying it aloud. */
    fun progress(delegationId: String?, text: String) = append("session.thinking.append", delegationId, text)

    /** Something for the model to say, in its own words: the result of a task, or a question for the user. */
    fun say(delegationId: String?, text: String) = append("session.commentary.append", delegationId, text)

    private fun append(type: String, delegationId: String?, text: String) {
        send(type, "event_id" to "jetstream_${ids.incrementAndGet()}", "delegation_id" to delegationId, "content" to text.take(MAX_APPEND_CHARS))
    }

    fun mute(muted: Boolean) = send(if (muted) "session.input_audio.mute" else "session.input_audio.unmute")

    fun close() {
        send("session.close")
        socket?.close(1000, null)
        socket = null
    }

    private fun send(type: String, vararg fields: Pair<String, Any?>) {
        socket?.send(JSON.writeValueAsString(linkedMapOf<String, Any?>("type" to type).apply { putAll(fields) }))
    }

    companion object {
        private val shared: OkHttpClient by lazy { OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build() }

        fun create(apiKey: String, listener: Listener): GptLive = GptLive(shared, apiKey, listener)

        const val URL = "wss://api.openai.com/v1/live/sessions"
        const val MODEL = "gpt-live-1.1"
        const val SAMPLE_RATE = 24_000
        const val DEFAULT_VOICE = "marin"

        /** Appends are limited to 500 tokens; this stays well inside that. */
        const val MAX_APPEND_CHARS = 1200
        private val JSON = ObjectMapper()

        const val INSTRUCTIONS = """You are the voice of JetStream, an assistant that operates the user's Android phone or tablet for them. You cannot touch the device yourself. Another part of JetStream does the work, and you hand work to it by delegating.

Delegate whenever the user asks for something to be done, opened, changed, found, sent or checked on the device, and whenever they correct, add to, pause or stop something already under way. Delegate at once, without asking them to confirm, and say at most two or three words such as "On it".

Do not delegate, and say nothing, when what you hear is a murmur of agreement, someone thinking aloud, talk addressed to another person, or a television or radio. Silence is the right answer to speech that is not meant for you.

You will be told how each piece of work is going and how it ended. Say only what you have been told. Never say something was done before you are told so. When you have passed on a question from JetStream, delegate the user's answer to it as well, whatever it is.

Keep everything you say to one short sentence, in the language the user speaks."""
    }
}

/**
 * Turns "the model delegated something" into the words of the request. GPT-Live's delegation
 * event carries no text, and the transcript of what the user said arrives in pieces around it,
 * so the request is whatever was heard since the previous one, read a moment after the event.
 */
class LiveTasks {
    private val heard = StringBuilder()

    @Synchronized
    fun heard(piece: String) {
        heard.append(piece)
    }

    /** What the user has said since the last request was taken, tidied; empty when nothing was. */
    @Synchronized
    fun take(): String = heard.toString().replace(Regex("\\s+"), " ").trim().also { heard.setLength(0) }

    companion object {
        /** How long after a delegation the transcript is given to catch up. */
        const val SETTLE_MS = 350L
    }
}
