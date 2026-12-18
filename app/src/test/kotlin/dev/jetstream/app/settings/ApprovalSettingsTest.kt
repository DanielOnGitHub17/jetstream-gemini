package dev.jetstream.app.settings

import dev.jetstream.core.device.UiElement
import dev.jetstream.core.gesture.Bounds
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

class ApprovalSettingsTest {
    @Test
    fun `out of the box only a request it may have misheard stops for a yes`() {
        val settings = AppSettings()
        assertFalse(settings.askBeforePermanent)
        val gate = settings.riskGate { false }!!
        for (label in listOf("Delete", "Send", "Pay", "Uninstall", "Call")) assertNull(label, gate.match(label))
        var unsure = false
        val doubtful = settings.riskGate { unsure }!!
        val button = UiElement("button", "Delete", Bounds(0f, 0f, 100f, 50f), clickable = true)
        assertNull(doubtful.target(button))
        unsure = true
        for (label in listOf("Delete", "Send", "Pay now", "Uninstall", "Call")) assertTrue(label, doubtful.target(button.copy(text = label))?.unsure == true)
        assertNull(AppSettings(checkUnsure = false).riskGate())
        assertFalse(settings.agentConfig().askBeforeDeleting)
        assertFalse(settings.copy(strictApprovals = true).agentConfig().strictApprovals)
    }

    @Test
    fun `turned on, deleting stops for Allow or Deny again`() {
        val settings = AppSettings(askBeforePermanent = true)
        assertEquals("delete", settings.riskGate()?.match("Delete"))
        assertTrue(settings.agentConfig().askBeforeDeleting)
        assertTrue(settings.copy(strictApprovals = true).agentConfig().strictApprovals)
    }

}
