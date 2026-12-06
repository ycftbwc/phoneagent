package dev.phoneagent.app.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.phoneagent.app.OverlayActivity
import dev.phoneagent.app.PhoneAgentApplication

class PhoneAgentTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val container = (application as PhoneAgentApplication).container
        val isLive = container.voiceController.isLiveActive()
        qsTile?.apply {
            state = Tile.STATE_ACTIVE
            label = "PhoneAgent"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                subtitle = if (isLive) "Voice ON - Tap to Stop" else "Ask / Live"
            }
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val container = (application as PhoneAgentApplication).container
        if (container.voiceController.isLiveActive()) {
            container.voiceController.stopSession()
            qsTile?.apply {
                state = Tile.STATE_ACTIVE
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    subtitle = "Ask / Live"
                }
                updateTile()
            }
            return
        }
        val intent = Intent(this, OverlayActivity::class.java).apply {
            action = OverlayActivity.ACTION_TILE_OVERLAY
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pi = PendingIntent.getActivity(
                this,
                404,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(intent)
        }
    }
}
