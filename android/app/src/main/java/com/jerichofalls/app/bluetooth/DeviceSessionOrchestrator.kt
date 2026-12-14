package com.jerichofalls.app.bluetooth

import com.jerichofalls.core.DeviceSession
import com.jerichofalls.core.FfiDeviceProfile
import com.jerichofalls.core.FfiSessionEffect
import com.jerichofalls.core.FfiSessionInput
import com.jerichofalls.core.FfiSessionState
import com.jerichofalls.core.FfiTransport
import com.jerichofalls.core.FfiTransportFingerprint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates [RfcommTransport] and [BleGattTransport] around the formally
 * verified sans-I/O Rust [DeviceSession] (`com.jerichofalls.core`).
 *
 * Enforces `SPEC.md` §2.5.3 (Dual-MAC isolation) and §2.5.4 (Stale LE address
 * candidate rotation on clean `status == 0` pre-handshake disconnects) by
 * delegating every transition decision to `jericho-core` and executing only
 * the returned [FfiSessionEffect] list.
 */
class DeviceSessionOrchestrator(
    private val rfcommTransport: BluetoothTransport,
    private val bleTransport: BluetoothTransport,
    private val bleCandidateAddresses: List<String>,
    private val scope: CoroutineScope,
    initialProfile: FfiDeviceProfile,
) {
    private val candidateCount: UByte = bleCandidateAddresses.size.coerceIn(1, 255).toUByte()
    private val session: DeviceSession = DeviceSession(initialProfile, candidateCount)

    private val _state = MutableStateFlow(session.currentState())
    val state: StateFlow<FfiSessionState> = _state.asStateFlow()

    private val _lastEffects = MutableStateFlow<List<FfiSessionEffect>>(emptyList())
    val lastEffects: StateFlow<List<FfiSessionEffect>> = _lastEffects.asStateFlow()

    private val eventMutex = Mutex()
    private var collectors: List<Job> = emptyList()

    /** Start collecting events from both Classic RFCOMM and BLE GATT transports. */
    fun start() {
        if (collectors.isNotEmpty()) return
        collectors = listOf(
            scope.launch(Dispatchers.IO) {
                rfcommTransport.events.collect { handleTransportEvent(it) }
            },
            scope.launch(Dispatchers.IO) {
                bleTransport.events.collect { handleTransportEvent(it) }
            },
        )
    }

    /** Connect the primary transport (Classic MAC or active BLE candidate). */
    fun connectPrimary(classicAddress: String?) {
        scope.launch(Dispatchers.IO) {
            val current = session.currentState()
            when (current.primaryTransport) {
                FfiTransport.CLASSIC_RFCOMM -> {
                    if (!classicAddress.isNullOrBlank()) {
                        rfcommTransport.connect(classicAddress)
                    }
                }
                FfiTransport.BLE_GATT -> {
                    val idx = current.activeBleCandidate.toInt()
                    val target = bleCandidateAddresses.getOrNull(idx) ?: return@launch
                    bleTransport.connect(target)
                }
            }
        }
    }

    /** Stop collectors and tear down both transports cleanly. */
    fun stop() {
        collectors.forEach { it.cancel() }
        collectors = emptyList()
        scope.launch(Dispatchers.IO) {
            rfcommTransport.disconnect()
            bleTransport.disconnect()
        }
    }

    /** Export a sanitized JSON trace for Protocol Lab diagnostics (`SPEC.md` §5.9). */
    fun exportSanitizedTrace(): String = session.exportSanitizedTrace()

    private suspend fun handleTransportEvent(event: TransportEvent) = eventMutex.withLock {
        val effects: List<FfiSessionEffect> = when (event) {
            is TransportEvent.Connecting -> {
                session.step(FfiSessionInput.TransportConnecting(event.transport))
            }
            is TransportEvent.Connected -> {
                session.step(FfiSessionInput.TransportConnected(event.transport))
            }
            is TransportEvent.HandshakeReady -> {
                session.step(FfiSessionInput.HandshakeVerified(event.transport))
            }
            is TransportEvent.FrameReceived -> {
                runCatching { session.onFrameReceived(event.payload) }
                    .getOrDefault(emptyList())
            }
            is TransportEvent.Disconnected -> {
                val clampedStatus = event.status.coerceIn(0, 255).toUByte()
                session.step(
                    FfiSessionInput.TransportDisconnected(
                        transport = event.transport,
                        status = clampedStatus,
                    ),
                )
            }
        }

        _state.value = session.currentState()
        _lastEffects.value = effects
        executeEffects(effects)
    }

    private suspend fun executeEffects(effects: List<FfiSessionEffect>) {
        for (effect in effects) {
            when (effect) {
                is FfiSessionEffect.ConnectBleCandidate -> {
                    val nextAddress = bleCandidateAddresses.getOrNull(effect.candidateIndex.toInt())
                    if (nextAddress != null) {
                        bleTransport.connect(nextAddress)
                    }
                }
                is FfiSessionEffect.EmitPeqStep -> {
                    // Hardware PEQ 39-byte payload packing stays fail-closed until verified
                    // in PROTOCOL_VECTORS.md §4.2; step ordering is preserved here for Milestone 4.
                }
                is FfiSessionEffect.EmitSpatialConfig -> {
                    // Spatial audio wire command stays fail-closed until verified.
                }
                FfiSessionEffect.SessionLost -> {
                    // StateFlow already reflects the lost primary session for the Compose UI.
                }
            }
        }
    }

    companion object {
        /**
         * Attempt automatic profile routing from a discovered service/SDP fingerprint
         * without relying on device name (`SPEC.md` §2.3).
         */
        fun routeProfile(
            bleServiceUuids: List<String>,
            hasGaiaRfcommChannel16: Boolean,
            bleCandidateCount: Int,
        ): DeviceSession? {
            val fp = FfiTransportFingerprint(
                bleServiceUuids = bleServiceUuids,
                hasGaiaRfcommChannel16 = hasGaiaRfcommChannel16,
                bleCandidateCount = bleCandidateCount.coerceIn(1, 255).toUByte(),
            )
            return runCatching { DeviceSession.newFromFingerprint(fp) }.getOrNull()
        }
    }
}
