package com.jerichofalls.app.bluetooth

import com.jerichofalls.core.FfiTransport
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onSubscription

/**
 * Wrap each transport's non-replaying [SharedFlow] so [ready] completes only
 * after every transport has an active subscriber slot registered.
 */
internal fun subscribedTransportFlows(
    transports: List<BluetoothTransport>,
    ready: CompletableDeferred<Unit>,
): Array<Flow<TransportEvent>> {
    if (transports.isEmpty()) {
        ready.complete(Unit)
        return emptyArray()
    }
    val remaining = AtomicInteger(transports.size)
    return transports.map { transport ->
        transport.events.onSubscription {
            if (remaining.decrementAndGet() == 0) {
                ready.complete(Unit)
            }
        }
    }.toTypedArray()
}

/** Install all non-replaying event subscriptions and collect them serially via [merge]. */
internal suspend fun collectTransportEvents(
    transports: List<BluetoothTransport>,
    ready: CompletableDeferred<Unit>,
    onEvent: (TransportEvent) -> Unit,
) {
    val flows = subscribedTransportFlows(transports, ready)
    if (flows.isEmpty()) return
    merge(*flows).collect { onEvent(it) }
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

    /** Actual command characteristic selected on this link, not a nearby advertisement. */
    val bleCommandUuid: UUID? get() = null

    /** Privacy-safe one-line transport diagnostics (never includes MAC addresses). */
    val diagnosticsSummary: String get() = kind.name

    suspend fun connect(address: String)
    suspend fun send(frame: ByteArray): Result<Unit>
    suspend fun disconnect()
}
