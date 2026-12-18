package dev.jetstream.core.bridge

import dev.jetstream.core.agent.AgentConfig
import dev.jetstream.core.agent.ElementFormatter
import dev.jetstream.core.agent.ToolExecutor
import dev.jetstream.core.agent.ToolOutcome
import dev.jetstream.core.device.DeviceController
import dev.jetstream.core.safety.RiskGate
import dev.jetstream.core.safety.RiskyTarget
import dev.jetstream.core.safety.SafetyPolicy
import dev.jetstream.core.screen.CoordinateMapper
import dev.jetstream.core.screen.ScreenshotSizer
import dev.jetstream.core.tools.ParseResult
import dev.jetstream.core.tools.ToolCall
import dev.jetstream.core.tools.ToolCatalog
import dev.jetstream.core.tools.ToolInputParser
import dev.jetstream.core.tools.ToolSpec

/** What the screen holds: the element list, and the picture when it was asked for. */
class Look(val text: String, val jpeg: ByteArray? = null)

/**
 * Lets an agent that runs somewhere else use the device through the same tools, and the same
 * gate, as the built-in one: protected apps, password fields and the confirmation of risky steps
 * all apply. It holds no model and no credentials; whoever calls it brings their own agent.
 */
class PcBridge(
    private val device: DeviceController,
    private val policy: SafetyPolicy,
    riskGate: RiskGate?,
    confirm: suspend (RiskyTarget) -> Boolean,
    private val config: AgentConfig = AgentConfig(),
) {
    private val executor = ToolExecutor(device, policy, askUser = { null }, riskGate, confirm = confirm)

    val tools: List<ToolSpec> get() = TOOLS

    private suspend fun imageSize() = ScreenshotSizer.targetSize(device.displaySize(), config.screenshotLongEdge)

    suspend fun look(withImage: Boolean): Look {
        val pkg = device.currentPackage()
        if (policy.isBlocked(pkg)) {
            return Look("Screen not captured: the protected app $pkg is in the foreground. JetStream does not look at or act inside it. Press home to leave.")
        }
        val image = imageSize()
        val mapper = CoordinateMapper(image, device.displaySize())
        val header = "Coordinates are in a ${image.width}x${image.height} px picture of the screen" + (pkg?.let { ", foreground app $it" } ?: "") + "."
        val text = header + "\n" + ElementFormatter.format(device.uiTree(), mapper, config.maxElements)
        return Look(text, if (withImage) device.screenshot(image, config.jpegQuality).jpeg else null)
    }

    suspend fun call(name: String, input: Map<String, Any?>): ToolOutcome {
        if (tools.none { it.name == name }) return ToolOutcome("There is no tool called $name here.", isError = true)
        val image = imageSize()
        return when (val parsed = ToolInputParser(image).parse(ToolCall("bridge", name, input))) {
            is ParseResult.Invalid -> ToolOutcome("Invalid input: ${parsed.reason}", isError = true)
            is ParseResult.Ok -> executor.execute(parsed.action, CoordinateMapper(image, device.displaySize()))
        }
    }

    companion object {
        val LOOP_ONLY = setOf(ToolCatalog.UPDATE_PLAN, ToolCatalog.ASK_USER, ToolCatalog.FINISH, ToolCatalog.SCREENSHOT)

        /** Tools that only make sense inside JetStream's own loop are left out. */
        val TOOLS: List<ToolSpec> = ToolCatalog.all.filter { it.name !in LOOP_ONLY }

        /** Compares in time that does not depend on where the two differ. */
        fun sameToken(given: String, expected: String): Boolean {
            if (expected.isEmpty()) return false
            var diff = given.length xor expected.length
            for (i in expected.indices) diff = diff or (expected[i].code xor given.getOrElse(i) { '\u0000' }.code)
            return diff == 0
        }
    }
}
