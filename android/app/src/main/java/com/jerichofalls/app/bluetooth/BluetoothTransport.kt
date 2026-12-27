package com.jerichofalls.app.bluetooth

import com.jerichofalls.core.FfiTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch

/** Install both non-replaying event subscriptions before allowing the first connection. */
internal suspend fun collectTransportEvents(
    transports: List<BluetoothTransport>,
    ready: CompletableDeferred<Unit>,
    onEvent: (TransportEvent) -> Unit,
) = coroutineScope<Unit> {
    for (transport in transports) {
        // SharedFlow drops emissions without subscribers, even with extraBufferCapacity.
        launch(start = CoroutineStart.UNDISPATCHED) {
            transport.events.collect { onEvent(it) }
        }
    }
    ready.complete(Unit)
}

/**
 * Raw asynchronous events produced by an Android Bluetooth transport and fed
 * into [DeviceSessionOrchestrator] -> `jericho-core` [com.jerichofalls.core.DeviceSession].
 */
sealed interface TransportEvent {
    val transport: FfiTransport

    data class Connecting(override val transport: FfiTransport) : TransportEvent

    data class Connected(override val transport: FfiTransport) : TransportEvent

    data class HandshakeReady(
        override val transport: FfiTransport,
        val discoveredServiceUuids: List<String> = emptyList(),
        val hasGaiaRfcommChannel16: Boolean = false,
    ) : TransportEvent

    data class FrameReceived(
        override val transport: FfiTransport,
        val payload: ByteArray,
    ) : TransportEvent

    /**
     * [status] carries the raw Android GATT/HCI status (`0` = clean disconnect),
     * enabling stale-LE-address candidate rotation in `jericho-core` (`SPEC.md` §2.5.4).
     */
    data class Disconnected(
        override val transport: FfiTransport,
        val status: Int,
    ) : TransportEvent
}

/**
 * Platform transport contract implemented by [RfcommTransport] and [BleGattTransport].
 * All I/O executes strictly off the main thread.
 */
interface BluetoothTransport {
    val kind: FfiTransport
    val events: SharedFlow<TransportEvent>

    /** Whether the underlying OS link/socket is currently open (even before vendor verification). */
    val isLinkOpen: Boolean get() = false

    /** Privacy-safe one-line transport diagnostics (never includes MAC addresses). */
    val diagnosticsSummary: String get() = kind.name

    suspend fun connect(address: String)
    suspend fun send(frame: ByteArray): Result<Unit>
    suspend fun disconnect()
}
