package com.jerichofalls.app.system

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.TileService
import com.jerichofalls.core.FfiAncMode
import com.jerichofalls.core.FfiBudBattery
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lightweight snapshot shared between `MainActivity`, `AncQuickSettingsTileService`,
 * and `JerichoWidgetProvider` (`SPEC.md` §5.8, Milestone 4).
 *
 * Preserves `"In Case"` and `"--"` battery sentinels; never coerces docked buds to `0%`.
 */
data class SystemStatusSnapshot(
    val deviceName: String = "Jericho Falls",
    val connected: Boolean = false,
    val leftBatteryLabel: String = "--",
    val rightBatteryLabel: String = "--",
    val ancMode: FfiAncMode = FfiAncMode.OFF,
) {
    fun batterySummary(): String =
        if (!connected) "Disconnected" else "L $leftBatteryLabel · R $rightBatteryLabel"
}

fun FfiBudBattery.toShortLabel(): String = when (this) {
    is FfiBudBattery.Percentage -> "${percent.toInt()}%"
    is FfiBudBattery.InCase -> "In Case"
    is FfiBudBattery.Unknown -> "--"
}

object SystemControlBridge {
    private val _status = MutableStateFlow(SystemStatusSnapshot())
    val status: StateFlow<SystemStatusSnapshot> = _status.asStateFlow()

    private val _ancRequests = MutableSharedFlow<FfiAncMode>(extraBufferCapacity = 8)
    val ancRequests: SharedFlow<FfiAncMode> = _ancRequests.asSharedFlow()

    fun requestAncMode(context: Context, mode: FfiAncMode) {
        val updated = _status.value.copy(ancMode = mode)
        _status.value = updated
        _ancRequests.tryEmit(mode)
        JerichoWidgetProvider.updateAll(context, updated)
        requestTileRefresh(context)
    }

    fun publishStatus(context: Context, snapshot: SystemStatusSnapshot) {
        if (_status.value == snapshot) return
        _status.value = snapshot
        JerichoWidgetProvider.updateAll(context, snapshot)
        requestTileRefresh(context)
    }

    private fun requestTileRefresh(context: Context) {
        runCatching {
            TileService.requestListeningState(
                context.applicationContext,
                ComponentName(context.applicationContext, AncQuickSettingsTileService::class.java),
            )
        }
    }
}
