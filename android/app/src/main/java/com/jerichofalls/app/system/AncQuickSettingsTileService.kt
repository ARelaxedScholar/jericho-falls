package com.jerichofalls.app.system

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.jerichofalls.core.FfiAncMode
import kotlinx.coroutines.flow.StateFlow

/**
 * Android Quick Settings Tile (`SPEC.md` §5.8, Milestone 4) cycling ANC modes
 * with live battery subtitle and zero wake locks or background polling.
 */
class AncQuickSettingsTileService : TileService() {

    companion object {
        private val CYCLE = listOf(
            FfiAncMode.OFF,
            FfiAncMode.ANC_ON,
            FfiAncMode.TRANSPARENCY,
        )

        val status: StateFlow<SystemStatusSnapshot>
            get() = SystemControlBridge.status
    }

    override fun onStartListening() {
        super.onStartListening()
        renderTile(SystemControlBridge.status.value)
    }

    override fun onClick() {
        super.onClick()
        val current = SystemControlBridge.status.value
        val currentIdx = CYCLE.indexOf(current.ancMode).coerceAtLeast(0)
        val next = CYCLE[(currentIdx + 1) % CYCLE.size]
        SystemControlBridge.requestAncMode(applicationContext, next)
        renderTile(SystemControlBridge.status.value)
    }

    private fun renderTile(snapshot: SystemStatusSnapshot) {
        val tile = qsTile ?: return
        tile.label = when (snapshot.ancMode) {
            FfiAncMode.OFF -> "ANC: Off"
            FfiAncMode.ANC_ON -> "ANC: On"
            FfiAncMode.TRANSPARENCY -> "ANC: Ambient"
            FfiAncMode.WIND_REDUCTION -> "ANC: Wind"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = snapshot.batterySummary()
        }
        tile.state = when {
            !snapshot.connected -> Tile.STATE_UNAVAILABLE
            snapshot.ancMode == FfiAncMode.OFF -> Tile.STATE_INACTIVE
            else -> Tile.STATE_ACTIVE
        }
        tile.updateTile()
    }
}
