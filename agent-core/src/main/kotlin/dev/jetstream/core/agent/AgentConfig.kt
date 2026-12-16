package dev.jetstream.core.agent

import dev.jetstream.core.screen.ScreenshotSizer

enum class Effort { LOW, MEDIUM, HIGH }

data class AgentConfig(
    val model: String = DEFAULT_MODEL,
    val effort: Effort = Effort.LOW,
    val fastMode: Boolean = false,
    val screenshotLongEdge: Int = ScreenshotSizer.DEFAULT_LONG_EDGE,
    val jpegQuality: Int = 80,
    val stepCap: Int = 40,
    val settleMs: Long = 600,
    val maxElements: Int = 60,
    /** How long the loop holds off the next action while the user is in the middle of saying something. */
    val speechHoldMs: Long = 4000,
) {
    init {
        require(stepCap in 1..200) { "stepCap must be between 1 and 200" }
        require(jpegQuality in 30..100) { "jpegQuality must be between 30 and 100" }
    }

    companion object {
        const val DEFAULT_MODEL = "claude-fable-5-2"

        /** Models the app offers. Each one accepts adaptive thinking and the effort parameter. */
        val MODELS: List<String> = listOf(
            "claude-fable-5-2",
            "claude-opus-5-5",
            "claude-sonnet-5-5",
            "claude-haiku-5-5",
        )

        val FAST_MODE_MODELS: Set<String> = setOf("claude-fable-5-2", "claude-opus-5-5")

        /** Models whose safety refusals the API can retry on a fallback model. */
        val FALLBACK_MODELS: Set<String> = setOf("claude-fable-5-2", "claude-opus-5-5", "claude-sonnet-5-5")
    }
}
