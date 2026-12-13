package com.jerichofalls.app.system

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.jerichofalls.core.FfiAncMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Android Quick Settings Tile (`SPEC.md` §5.8, Milestone 4) cycling ANC modes
 * with zero wake locks or background polling.
 */
class AncQuickSettingsTileService : TileService() {

    companion object {
        private val CYCLE = listOf(
            FfiAncMode.OFF,
            FfiAncMode.ANC_ON,
            FfiAncMode.TRANSPARENCY,
        )

        private val _requestedMode = MutableStateFlow(FfiAncMode.OFF)
        val requestedMode: StateFlow<FfiAncMode> = _requestedMode.asStateFlow()
    }

    override fun onStartListening() {
        super.onStartListening()
        renderTile(_requestedMode.value)
    }

    override fun onClick() {
        super.onClick()
        val currentIdx = CYCLE.indexOf(_requestedMode.value).coerceAtLeast(0)
        val next = CYCLE[(currentIdx + 1) % CYCLE.size]
        _requestedMode.value = next
        renderTile(next)
    }

    private fun renderTile(mode: FfiAncMode) {
        val tile = qsTile ?: return
        tile.label = when (mode) {
            FfiAncMode.OFF -> "ANC: Off"
            FfiAncMode.ANC_ON -> "ANC: On"
            FfiAncMode.TRANSPARENCY -> "ANC: Ambient"
            FfiAncMode.WIND_REDUCTION -> "ANC: Wind"
        }
        tile.state = if (mode == FfiAncMode.OFF) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        tile.updateTile()
    }
}
