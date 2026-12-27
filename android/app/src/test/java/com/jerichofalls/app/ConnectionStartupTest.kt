package com.jerichofalls.app

import com.jerichofalls.app.bluetooth.BluetoothTransport
import com.jerichofalls.app.bluetooth.TransportEvent
import com.jerichofalls.app.bluetooth.collectTransportEvents
import com.jerichofalls.app.bluetooth.connectBeforeDeadline
import com.jerichofalls.core.FfiTransport
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionStartupTest {
    private class ImmediateTransport(override val kind: FfiTransport) : BluetoothTransport {
        override val events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 64)
        override suspend fun connect(address: String) {
            events.emit(TransportEvent.Connecting(kind))
            events.emit(TransportEvent.Connected(kind))
        }
        override suspend fun send(frame: ByteArray) = Result.success(Unit)
        override suspend fun disconnect() = Unit
    }

    @Test
    fun coldStartDeliversImmediateConnectEvents() = runBlocking {
        val rf = ImmediateTransport(FfiTransport.CLASSIC_RFCOMM)
        val ble = ImmediateTransport(FfiTransport.BLE_GATT)
        val ready = CompletableDeferred<Unit>()
        val received = mutableListOf<TransportEvent>()
        val connected = CompletableDeferred<Unit>()
        val start = launch {
            ready.await()
            assertEquals(1, rf.events.subscriptionCount.value)
            assertEquals(1, ble.events.subscriptionCount.value)
            rf.connect("paired")
            ble.connect("paired-le")
        }
        val collect = launch {
            collectTransportEvents(listOf(rf, ble), ready) {
                received.add(it)
                if (received.size == 4) connected.complete(Unit)
            }
        }
        withTimeout(2_000L) { connected.await() }
        start.join()
        assertEquals(
            setOf(
                TransportEvent.Connecting(rf.kind),
                TransportEvent.Connected(rf.kind),
                TransportEvent.Connecting(ble.kind),
                TransportEvent.Connected(ble.kind),
            ),
            received.toSet(),
        )
        collect.cancelAndJoin()
        assertEquals(0, rf.events.subscriptionCount.value)
        assertEquals(0, ble.events.subscriptionCount.value)
    }

    @Test
    fun immediateIoFailureIsNotReportedAsTimeout() = runBlocking {
        val failure = IOException("SPP unavailable")
        val result = runCatching {
            connectBeforeDeadline(1_000L, {}) { throw failure }
        }
        val error = result.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals(failure.message, error?.message)
    }

    @Test
    fun timeoutClosesBlockedSocketAndAllowsAnotherAttempt() = runBlocking {
        val closed = CountDownLatch(1)
        val result = connectBeforeDeadline(150L, closed::countDown) {
            check(closed.await(2, TimeUnit.SECONDS))
            throw IOException("socket closed")
        }
        assertFalse(result)
        assertEquals(0L, closed.count)
        var retryClosed = false
        assertTrue(connectBeforeDeadline(1_000L, { retryClosed = true }) {})
        assertFalse(retryClosed)
    }
}
