package dev.jetstream.app.agent

import android.util.Log
import dev.jetstream.core.agent.AgentEvent
import dev.jetstream.core.agent.AgentOutcome
import dev.jetstream.core.agent.ModelTurn
import dev.jetstream.core.agent.ScriptedModelSession
import dev.jetstream.core.agent.StopKind
import dev.jetstream.core.tools.ToolCall

/**
 * Device-control check that needs no API key: a fixed script of tool calls runs through the same
 * agent loop, executor and accessibility service as a real task, and every step is logged.
 */
object SelfTest {
    private const val TAG = "JetStream"

    private fun step(vararg calls: Pair<String, Map<String, Any?>>) = ModelTurn(
        text = "",
        toolCalls = calls.mapIndexed { i, (name, input) -> ToolCall("selftest-$name-$i", name, input) },
        stop = StopKind.TOOL_USE,
    )

    fun step(name: String, input: Map<String, Any?>) = step(name to input)

    val finished = ModelTurn("Self-test finished.", emptyList(), StopKind.END_TURN)

    private val defaultScript = listOf(
        step("open_app" to mapOf("name" to "Settings")),
        step("screenshot" to emptyMap()),
        step("swipe" to mapOf("x1" to 500, "y1" to 600, "x2" to 500, "y2" to 250, "duration_ms" to 300)),
        step("pinch" to mapOf("center_x" to 500, "center_y" to 400, "start_distance" to 120, "end_distance" to 420)),
        step("press_key" to mapOf("key" to "back")),
        step("press_key" to mapOf("key" to "home")),
        finished,
    )

    fun run(runtime: AgentRuntime, script: List<ModelTurn> = defaultScript, onDone: (Boolean) -> Unit = {}) {
        var failures = 0
        var steps = 0
        var observations = 0
        Log.i(TAG, "SELFTEST start")
        runtime.runScripted(
            session = ScriptedModelSession(script),
            request = "Run the device self-test.",
            onEvent = { event ->
                when (event) {
                    is AgentEvent.ToolFinished -> {
                        steps++
                        if (event.outcome.isError) failures++
                        val verdict = if (event.outcome.isError) "FAIL" else "ok"
                        Log.i(TAG, "SELFTEST step $steps ${event.call.name} ${event.call.input} -> $verdict: ${event.outcome.message}")
                    }
                    is AgentEvent.Observed -> {
                        observations++
                        Log.i(
                            TAG,
                            "SELFTEST observed screenshot ${event.image.width}x${event.image.height} of display " +
                                "${event.display.width}x${event.display.height}, ${event.elements} elements, foreground ${event.foreground}",
                        )
                    }
                    else -> Unit
                }
            },
            onDone = { outcome ->
                val expected = script.sumOf { it.toolCalls.size }
                val passed = outcome is AgentOutcome.Completed && failures == 0 && steps == expected && observations > 0
                Log.i(
                    TAG,
                    "SELFTEST RESULT ${if (passed) "PASS" else "FAIL"} steps=$steps/$expected failures=$failures " +
                        "observations=$observations outcome=${outcome ?: "stopped, or not started because the service is off or busy"}",
                )
                onDone(passed)
            },
        )
    }
}
