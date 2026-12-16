package dev.jetstream.core.probe

import dev.jetstream.core.openai.GptLive
import dev.jetstream.core.openai.LiveTasks
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Talks to the real GPT-Live service without a microphone: plays a recorded request into a
 * session, answers the delegation as the app would, and prints what came back. Costs a few cents.
 *
 *   OPENAI_API_KEY=... ./gradlew :agent-core:liveProbe --args="request.wav"
 *
 * The file must be 24 kHz, 16-bit, mono WAV.
 */
fun main(args: Array<String>) {
    val key = System.getenv("OPENAI_API_KEY")?.takeIf { it.isNotBlank() } ?: run {
        println("OPENAI_API_KEY is not set")
        exitProcess(2)
    }
    val wav = File(args.firstOrNull() ?: "request.wav").readBytes()
    val pcm = wav.copyOfRange(44, wav.size)
    val began = System.nanoTime()
    fun at() = "%5.1f s".format((System.nanoTime() - began) / 1e9)
    val tasks = LiveTasks()
    val started = CountDownLatch(1)
    val closed = CountDownLatch(1)
    var audioBytes = 0
    var firstAudio = ""
    val spoken = StringBuilder()
    lateinit var live: GptLive
    live = GptLive(OkHttpClient(), key, object : GptLive.Listener {
        override fun onStarted(sessionId: String) {
            println("${at()} session started")
            started.countDown()
        }
        override fun onAudio(pcm: ByteArray) {
            if (audioBytes == 0) firstAudio = at()
            audioBytes += pcm.size
        }
        override fun onHeard(text: String) = tasks.heard(text)
        override fun onSpoke(text: String) { spoken.append(text) }
        override fun onDelegation(id: String) {
            println("${at()} delegation received")
            Thread {
                Thread.sleep(LiveTasks.SETTLE_MS)
                println("${at()} request taken from the transcript: \"${tasks.take()}\"")
                live.progress(id, "Opened Display settings.")
                Thread.sleep(1500)
                live.say(id, "Dark theme is now on.")
                println("${at()} result sent")
            }.start()
        }
        override fun onError(message: String) = println("${at()} error: $message")
        override fun onClosed(seconds: Double?) {
            println("${at()} closed, billed seconds: $seconds")
            closed.countDown()
        }
    })
    live.start(GptLive.INSTRUCTIONS)
    if (!started.await(15, TimeUnit.SECONDS)) {
        println("the session did not start")
        exitProcess(1)
    }
    val chunk = GptLive.SAMPLE_RATE * 2 / 10
    val silence = ByteArray(chunk)
    var sent = 0
    while (sent < pcm.size) {
        val n = minOf(chunk, pcm.size - sent)
        live.audio(pcm.copyOfRange(sent, sent + n))
        sent += n
        Thread.sleep(100)
    }
    println("${at()} request audio sent (${pcm.size / (GptLive.SAMPLE_RATE * 2.0)} s of speech)")
    repeat(90) {
        live.audio(silence)
        Thread.sleep(100)
    }
    println("${at()} first speech audio came at $firstAudio; ${audioBytes / (GptLive.SAMPLE_RATE * 2.0)} s of speech received")
    println("       the model said: \"${spoken.toString().trim()}\"")
    println("       heard but not delegated: \"${tasks.take()}\"")
    live.close()
    closed.await(5, TimeUnit.SECONDS)
    exitProcess(0)
}
