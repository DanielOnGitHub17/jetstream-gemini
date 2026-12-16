package dev.jetstream.core

import dev.jetstream.core.voice.SpeakerEncoder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/** Made-up recordings at 16 kHz: a "voice" is a set of pitches, spoken in four syllables a second. Levels are dBFS. */
object VoiceAudio {
    val ANNA = listOf(200)
    val BEN = listOf(330)
    /** Halfway between the two. */
    val EITHER = listOf(200, 330)

    fun speech(voice: List<Int>, ms: Int, db: Double = -20.0): ShortArray = ShortArray(ms * 16) { i ->
        val syllable = 0.6 + 0.4 * sin(2 * PI * 4 * i / 16_000)
        clip(amplitude(db) * 1.41 * syllable * voice.sumOf { sin(2 * PI * it * i / 16_000) } / voice.size)
    }

    fun noise(ms: Int, db: Double, seed: Int = 1): ShortArray = Random(seed).let { random -> ShortArray(ms * 16) { clip(amplitude(db) * 1.73 * random.nextDouble(-1.0, 1.0)) } }

    /** Speech with half a second of room on either side, and the room all the way through. */
    fun recording(voice: List<Int>, ms: Int = 3_000, db: Double = -20.0, roomDb: Double = -65.0, seed: Int = 1): ShortArray =
        mix(silence(500) + speech(voice, ms, db) + silence(500), noise(ms + 1_000, roomDb, seed))

    fun silence(ms: Int) = ShortArray(ms * 16)

    fun mix(a: ShortArray, b: ShortArray) = ShortArray(a.size) { clip(a[it] + b[it].toDouble()) }

    private fun amplitude(db: Double) = 32_768 * 10.0.pow(db / 20)
    private fun clip(x: Double) = x.coerceIn(-32_768.0, 32_767.0).toInt().toShort()
}

/** Hears the pitches [VoiceAudio] speaks in, unless [embedding] says otherwise. One voice scores about 1 with itself, 0 with the other, 0.7 with the one between. */
class FakeEncoder(override val id: String = "fake-1", private val embedding: (ShortArray) -> FloatArray? = ::pitches) : SpeakerEncoder {
    override val sameAbove = 0.8f
    override val differentBelow = 0.5f
    override fun embed(pcm: ShortArray) = embedding(pcm)
}

private fun pitches(pcm: ShortArray) = FloatArray(2) { pitch ->
    val turn = 2 * PI * listOf(200, 330)[pitch] / 16_000
    hypot(pcm.indices.sumOf { pcm[it] * cos(turn * it) }, pcm.indices.sumOf { pcm[it] * sin(turn * it) }).toFloat()
}
