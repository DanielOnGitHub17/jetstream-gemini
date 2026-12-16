package dev.jetstream.core.agent

/** Token counts as the API reports them: [inputTokens] excludes what was read from or written to the cache. */
data class Usage(
    val inputTokens: Long = 0,
    val cacheReadTokens: Long = 0,
    val cacheWriteTokens: Long = 0,
    val outputTokens: Long = 0,
    /** What the provider says it charged, in US dollars, when it says. */
    val costUsd: Double? = null,
) {
    val totalInputTokens: Long get() = inputTokens + cacheReadTokens + cacheWriteTokens
    val isEmpty: Boolean get() = totalInputTokens == 0L && outputTokens == 0L

    operator fun plus(other: Usage) = Usage(
        inputTokens + other.inputTokens,
        cacheReadTokens + other.cacheReadTokens,
        cacheWriteTokens + other.cacheWriteTokens,
        outputTokens + other.outputTokens,
        if (costUsd == null && other.costUsd == null) null else (costUsd ?: 0.0) + (other.costUsd ?: 0.0),
    )
}

/**
 * A rough cost for a task. The prices are list prices in US dollars per million tokens, copied
 * in by hand in December 2026; they go stale, and a refusal fallback can route a request to a
 * different model than the one selected. Treat the result as an estimate, never as a bill.
 */
object Pricing {
    private class Rates(val input: Double, val output: Double, val cacheRead: Double, val fastMultiplier: Double = 1.0)

    /** Writing to the 5-minute cache is billed above the plain input price. */
    private const val CACHE_WRITE_MULTIPLIER = 1.25

    private val RATES = mapOf(
        "claude-fable-5-2" to Rates(input = 8.0, output = 40.0, cacheRead = 0.20, fastMultiplier = 2.0),
        "claude-opus-5-5" to Rates(input = 4.0, output = 20.0, cacheRead = 0.20, fastMultiplier = 2.0),
        "claude-sonnet-5-5" to Rates(input = 2.0, output = 10.0, cacheRead = 0.10),
        "claude-haiku-5-5" to Rates(input = 0.10, output = 0.50, cacheRead = 0.01),
        "gpt-6.1-terra" to Rates(input = 1.0, output = 5.0, cacheRead = 0.05),
        "gpt-6-luna" to Rates(input = 0.10, output = 0.50, cacheRead = 0.01),
    )

    /** Null for a model with no known price. */
    fun estimateUsd(model: String, fastMode: Boolean, usage: Usage): Double? {
        val rates = RATES[model] ?: return null
        val multiplier = if (fastMode && model in AgentConfig.FAST_MODE_MODELS) rates.fastMultiplier else 1.0
        val dollars = usage.inputTokens * rates.input +
            usage.cacheWriteTokens * rates.input * CACHE_WRITE_MULTIPLIER +
            usage.cacheReadTokens * rates.cacheRead +
            usage.outputTokens * rates.output
        return dollars * multiplier / 1_000_000
    }
}
