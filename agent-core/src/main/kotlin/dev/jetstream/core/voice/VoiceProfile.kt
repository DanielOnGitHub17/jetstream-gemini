package dev.jetstream.core.voice

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import java.nio.ByteBuffer
import java.util.Base64
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * The enrolled voice as a direction: [centroid] always has length 1, whatever it was made from. It is
 * biometric data, so it must stay on the device and out of backups and logs.
 */
class VoiceProfile(val encoder: String, centroid: FloatArray) {
    val centroid: FloatArray = requireNotNull(unit(centroid)) { "not a direction" }

    init {
        require(encoder.isNotBlank()) { "no encoder named" }
    }

    fun serialize(): String {
        val bytes = ByteBuffer.allocate(centroid.size * Float.SIZE_BYTES)
        centroid.forEach(bytes::putFloat)
        return json.writeValueAsString(mapOf("version" to VERSION, "encoder" to encoder, "centroid" to Base64.getEncoder().encodeToString(bytes.array())))
    }

    override fun toString() = "VoiceProfile(encoder=$encoder)"

    companion object {
        private const val VERSION = 1
        private const val ROUNDING = 1e-3
        private val json = ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)

        /** Null for anything [serialize] of this version did not write: the user then has to enrol again. */
        fun parse(text: String?): VoiceProfile? = try {
            val root = json.readValue(text, Map::class.java)
            val bytes = Base64.getDecoder().decode(root["centroid"] as String)
            val numbers = FloatArray(bytes.size / Float.SIZE_BYTES).also { ByteBuffer.wrap(bytes).asFloatBuffer().get(it) }
            if (root["version"] != VERSION || bytes.size % Float.SIZE_BYTES != 0 || abs(length(numbers) - 1) > ROUNDING) null
            else VoiceProfile(root["encoder"] as String, numbers)
        } catch (_: Exception) {
            null
        }
    }
}

private fun length(v: FloatArray): Double = sqrt(v.sumOf { it.toDouble() * it })

/** [v] scaled to length 1, or null when it points nowhere: empty, all zero, or not made of numbers. */
internal fun unit(v: FloatArray): FloatArray? {
    val length = length(v)
    return if (length > 0 && length.isFinite()) FloatArray(v.size) { (v[it] / length).toFloat() } else null
}

/** Cosine similarity of two vectors of length 1; null when they cannot come from the same encoder. */
internal fun similarity(a: FloatArray, b: FloatArray): Float? =
    if (a.size == b.size) a.indices.sumOf { a[it].toDouble() * b[it] }.toFloat() else null
