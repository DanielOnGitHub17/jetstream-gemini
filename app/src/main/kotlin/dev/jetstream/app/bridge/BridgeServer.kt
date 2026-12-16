package dev.jetstream.app.bridge

import android.util.Base64
import android.util.Log
import dev.jetstream.app.agent.AgentRuntime
import dev.jetstream.core.bridge.PcBridge
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * The tablet end of the PC bridge: a few HTTP routes on the loopback address only, so nothing on
 * the network can reach them; a PC gets there through `adb forward` over the USB cable. Every
 * request carries the token shown in Settings.
 */
class BridgeServer(private val runtime: AgentRuntime, private val token: () -> String) {
    @Volatile private var socket: ServerSocket? = null

    val running: Boolean get() = socket != null

    fun start() {
        if (socket != null) return
        val server = try {
            ServerSocket(PORT, 4, InetAddress.getLoopbackAddress())
        } catch (e: IOException) {
            Log.w(TAG, "PC bridge could not open port $PORT", e)
            return
        }
        socket = server
        Log.i(TAG, "PC bridge listening on 127.0.0.1:$PORT")
        thread(name = "pc-bridge", isDaemon = true) {
            while (!server.isClosed) {
                val client = try {
                    server.accept()
                } catch (e: IOException) {
                    break
                }
                thread(name = "pc-bridge-request", isDaemon = true) { client.use(::serve) }
            }
        }
    }

    fun stop() {
        socket?.let { runCatching { it.close() } }
        socket = null
    }

    private fun serve(client: Socket) {
        try {
            client.soTimeout = READ_TIMEOUT_MS
            val input = BufferedInputStream(client.getInputStream())
            val head = readHead(input) ?: return
            val lines = head.split("\r\n")
            val (method, path) = lines.first().split(' ').let { it.getOrElse(0) { "" } to it.getOrElse(1) { "" } }
            val headers = lines.drop(1).mapNotNull { line -> line.split(':', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim().lowercase() to it[1].trim() } }.toMap()
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            if (length > MAX_BODY) return respond(client, 413, error("The request is too large."))
            val body = ByteArray(length).also { buffer ->
                var read = 0
                while (read < length) read += input.read(buffer, read, length - read).takeIf { it > 0 } ?: return
            }
            // A page in a browser on the tablet can also reach the loopback address; it cannot set this header to the token.
            if (!PcBridge.sameToken(headers["authorization"].orEmpty().removePrefix("Bearer ").trim(), token())) {
                return respond(client, 401, error("Missing or wrong bridge token."))
            }
            respond(client, 200, route(method, path, String(body, Charsets.UTF_8)))
        } catch (e: IOException) {
            Log.w(TAG, "PC bridge request dropped: ${e.message}")
        }
    }

    private fun route(method: String, path: String, body: String): JSONObject = try {
        val request = if (body.isBlank()) JSONObject() else JSONObject(body)
        when {
            method == "GET" && path == "/tools" -> JSONObject().put("tools", JSONArray(runtime.bridgeTools().map {
                JSONObject().put("name", it.name).put("description", it.description).put("inputSchema", JSONObject(it.inputSchema))
            }))
            method == "POST" && path == "/look" -> runBlocking {
                runtime.bridged("Looking") { bridge ->
                    val look = bridge.look(request.optBoolean("image", false))
                    JSONObject().put("text", look.text).apply { look.jpeg?.let { put("image", Base64.encodeToString(it, Base64.NO_WRAP)) } }
                }
            }
            method == "POST" && path == "/call" -> runBlocking {
                val name = request.optString("name")
                runtime.bridged(name) { bridge ->
                    val outcome = bridge.call(name, plain(request.optJSONObject("input") ?: JSONObject()))
                    JSONObject().put("text", outcome.message).put("isError", outcome.isError)
                }
            }
            else -> error("No such route.")
        }
    } catch (e: JSONException) {
        error("The request body is not valid JSON.")
    }

    private fun plain(json: JSONObject): Map<String, Any?> = json.keys().asSequence().associateWith { key -> plain(json.get(key)) }

    private fun plain(value: Any?): Any? = when (value) {
        is JSONObject -> plain(value)
        is JSONArray -> (0 until value.length()).map { plain(value.get(it)) }
        JSONObject.NULL -> null
        else -> value
    }

    private fun readHead(input: BufferedInputStream): String? {
        val bytes = java.io.ByteArrayOutputStream()
        while (bytes.size() < MAX_HEAD) {
            val b = input.read()
            if (b < 0) return null
            bytes.write(b)
            val a = bytes.toByteArray()
            if (a.size >= 4 && a[a.size - 4] == '\r'.code.toByte() && a[a.size - 3] == '\n'.code.toByte() && a[a.size - 2] == '\r'.code.toByte() && a[a.size - 1] == '\n'.code.toByte()) {
                return String(a, 0, a.size - 4, Charsets.ISO_8859_1)
            }
        }
        return null
    }

    private fun respond(client: Socket, status: Int, body: JSONObject) {
        val bytes = body.toString().toByteArray(Charsets.UTF_8)
        client.getOutputStream().apply {
            write("HTTP/1.1 $status ${if (status == 200) "OK" else "Error"}\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            write(bytes)
            flush()
        }
    }

    companion object {
        const val PORT = 8765
        private const val TAG = "JetStream"
        private const val READ_TIMEOUT_MS = 10_000
        private const val MAX_HEAD = 16 * 1024
        private const val MAX_BODY = 256 * 1024

        fun error(message: String): JSONObject = JSONObject().put("text", message).put("isError", true)
    }
}
