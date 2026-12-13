package com.jerichofalls.app.bluetooth

import android.annotation.SuppressLint
import android.companion.AssociationInfo
import android.companion.CompanionDeviceManager
import android.companion.CompanionDeviceService
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Zero-drain Android 12+ (API 31+) presence service (`SPEC.md` §3.1, §5.8).
 *
 * The Android OS Bluetooth stack wakes this service only when a paired
 * Moondrop earbud comes into range (`onDeviceAppeared`) or disconnects
 * (`onDeviceDisappeared`), eliminating polling and persistent foreground wake locks.
 */
@RequiresApi(Build.VERSION_CODES.S)
class JerichoCompanionDeviceService : CompanionDeviceService() {

    sealed interface PresenceEvent {
        data class Appeared(val address: String) : PresenceEvent
        data class Disappeared(val address: String) : PresenceEvent
    }

    companion object {
        private val _presenceEvents = MutableSharedFlow<PresenceEvent>(extraBufferCapacity = 16)
        val presenceEvents: SharedFlow<PresenceEvent> = _presenceEvents.asSharedFlow()

        /**
         * Register a paired device MAC address with Android's zero-drain
         * `CompanionDeviceManager.startObservingDevicePresence`.
         */
        @SuppressLint("MissingPermission")
        @RequiresApi(Build.VERSION_CODES.S)
        fun startObserving(context: Context, deviceAddress: String): Result<Unit> = runCatching {
            val manager = context.getSystemService(CompanionDeviceManager::class.java)
                ?: error("CompanionDeviceManager unavailable on this device")
            manager.startObservingDevicePresence(deviceAddress)
        }

        @SuppressLint("MissingPermission")
        @RequiresApi(Build.VERSION_CODES.S)
        fun stopObserving(context: Context, deviceAddress: String): Result<Unit> = runCatching {
            val manager = context.getSystemService(CompanionDeviceManager::class.java)
                ?: error("CompanionDeviceManager unavailable on this device")
            manager.stopObservingDevicePresence(deviceAddress)
        }
    }

    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        val address = associationInfo.deviceMacAddress?.toString() ?: return
        _presenceEvents.tryEmit(PresenceEvent.Appeared(address))
    }

    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        val address = associationInfo.deviceMacAddress?.toString() ?: return
        _presenceEvents.tryEmit(PresenceEvent.Disappeared(address))
    }

    @Deprecated("Deprecated in API 33")
    @Suppress("DEPRECATION")
    override fun onDeviceAppeared(address: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            _presenceEvents.tryEmit(PresenceEvent.Appeared(address))
        }
    }

    @Deprecated("Deprecated in API 33")
    @Suppress("DEPRECATION")
    override fun onDeviceDisappeared(address: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            _presenceEvents.tryEmit(PresenceEvent.Disappeared(address))
        }
    }
}
