package dev.jetstream.app.settings

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

class ApprovalSettingsTest {
    @Test
    fun `out of the box nothing stops for a yes`() {
        val settings = AppSettings()
        assertFalse(settings.askBeforePermanent)
        assertNull(settings.riskGate())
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

    @Test
    fun `the check for misheard sends stays its own choice`() {
        val gate = AppSettings(checkUnsureSends = true).riskGate { true }!!
        assertNull(gate.match("Delete"))
    }
}
