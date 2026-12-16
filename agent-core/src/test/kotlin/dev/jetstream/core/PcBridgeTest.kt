package dev.jetstream.core

import dev.jetstream.core.bridge.PcBridge
import dev.jetstream.core.device.UiElement
import dev.jetstream.core.gesture.Bounds
import dev.jetstream.core.safety.SafetyPolicy
import dev.jetstream.core.tools.ToolCatalog
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PcBridgeTest {
    private val device = FakeDeviceController(
        elements = listOf(UiElement("button", "Wi-Fi", Bounds(100f, 100f, 500f, 200f), clickable = true)),
    )
    private fun bridge(policy: SafetyPolicy = SafetyPolicy()) = PcBridge(device, policy, riskGate = null, confirm = { false })

    @Test
    fun `it offers the device tools and none that belong to the built-in loop`() {
        val names = bridge().tools.map { it.name }
        assertTrue(ToolCatalog.TAP_TEXT in names && ToolCatalog.SCROLL in names && ToolCatalog.SET_SYSTEM in names)
        assertTrue(PcBridge.LOOP_ONLY.none { it in names })
    }

    @Test
    fun `a look describes the screen, and takes no picture unless asked`() = runTest {
        val look = bridge().look(withImage = false)
        assertTrue("\"Wi-Fi\"" in look.text, look.text)
        assertNull(look.jpeg)
        assertEquals(0, device.screenshots)
        assertTrue(bridge().look(withImage = true).jpeg != null)
    }

    @Test
    fun `a call runs through the same executor as the built-in agent`() = runTest {
        val outcome = bridge().call(ToolCatalog.TAP_TEXT, mapOf("text" to "Wi-Fi", "nth" to 1))
        assertFalse(outcome.isError, outcome.message)
        assertEquals(1, device.gestures.size)
    }

    @Test
    fun `a protected app in front is neither shown nor touched`() = runTest {
        device.foreground = "com.example.bank"
        val guarded = bridge(SafetyPolicy(listOf("com.example.bank")))
        assertTrue("protected app" in guarded.look(withImage = true).text)
        assertEquals(0, device.screenshots)
        assertTrue(guarded.call(ToolCatalog.TAP, mapOf("x" to 10, "y" to 10)).isError)
        assertEquals(0, device.gestures.size)
    }

    @Test
    fun `unknown tools, loop-only tools and bad input are refused`() = runTest {
        assertTrue(bridge().call("format_disk", emptyMap()).isError)
        assertTrue(bridge().call(ToolCatalog.FINISH, mapOf("message" to "done")).isError)
        assertTrue(bridge().call(ToolCatalog.TAP, mapOf("x" to "left")).isError)
    }

    @Test
    fun `only the exact token is accepted`() {
        assertTrue(PcBridge.sameToken("abc123", "abc123"))
        assertFalse(PcBridge.sameToken("abc124", "abc123"))
        assertFalse(PcBridge.sameToken("abc1234", "abc123"))
        assertFalse(PcBridge.sameToken("", ""))
    }
}
