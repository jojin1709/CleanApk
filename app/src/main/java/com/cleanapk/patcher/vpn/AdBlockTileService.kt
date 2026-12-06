package com.cleanapk.patcher.vpn

import android.content.Intent
import android.net.VpnService
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * Quick Settings Tile to toggle CleanApk Network Shield directly from the notification shade.
 */
class AdBlockTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        val running = AdBlockVpnService.stats.value.isRunning
        qsTile?.apply {
            state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            label = "Network Shield"
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val running = AdBlockVpnService.stats.value.isRunning
        if (running) {
            startService(
                Intent(this, AdBlockVpnService::class.java).apply {
                    action = AdBlockVpnService.ACTION_STOP
                }
            )
            qsTile?.apply {
                state = Tile.STATE_INACTIVE
                updateTile()
            }
        } else {
            val prepIntent = VpnService.prepare(this)
            if (prepIntent == null) {
                startService(
                    Intent(this, AdBlockVpnService::class.java).apply {
                        action = AdBlockVpnService.ACTION_START
                    }
                )
                qsTile?.apply {
                    state = Tile.STATE_ACTIVE
                    updateTile()
                }
            } else {
                // Need user VPN consent via Activity
                prepIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivityAndCollapse(prepIntent)
            }
        }
    }
}
