package dev.jetstream.app.service

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.jetstream.app.JetStreamApp

/** A Quick Settings tile that does what the mic on the pill does: start, or stop, listening. */
class ListenTileService : TileService() {
    override fun onStartListening() {
        qsTile?.apply {
            state = if (JetStreamAccessibilityService.connected.value != null) Tile.STATE_INACTIVE else Tile.STATE_UNAVAILABLE
            updateTile()
        }
    }

    override fun onClick() {
        val service = JetStreamAccessibilityService.connected.value
        // Closing the shade first lets the user see the pill, and what the agent then does.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            service?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        }
        (application as JetStreamApp).runtime.micPressed()
    }
}
