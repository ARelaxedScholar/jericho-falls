package com.jerichofalls.app.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import com.jerichofalls.core.FfiTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

// BluetoothSocket.connect() blocks even after coroutine cancellation. Android's
// documented way to interrupt it is to close the same socket from another thread.
internal suspend fun connectBeforeDeadline(
    timeoutMs: Long,
    close: () -> Unit,
    connect: () -> Unit,
): Boolean = withContext(Dispatchers.IO) {
    withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine<Unit> { continuation ->
            continuation.invokeOnCancellation { runCatching { close() } }
            if (continuation.isActive) continuation.resumeWith(runCatching { connect() })
        }
        true
    } ?: false
}

/**
 * Classic Bluetooth RFCOMM / SPP transport for Space Travel (Gen 1, channel 16)
 * and Space Travel 2 Classic SPP (channel 1, explicit selection only).
 *
 * Uses the verified standard SPP UUID (`PROTOCOL_VECTORS.md` §1.1) and falls
 * back to an explicit channel socket only when requested by the caller.
 */
class RfcommTransport(
    private val adapter: BluetoothAdapter,
    private val scope: CoroutineScope,
    private val explicitChannel: Int? = null,
) : BluetoothTransport {

    companion object {
        /** Verified standard Bluetooth SPP UUID (`PROTOCOL_VECTORS.md` §1.1). */
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        const val GAIA_RFCOMM_CHANNEL_16 = 16
        const val ST2_RFCOMM_CHANNEL_1 = 1
        private const val CONNECT_TIMEOUT_MS = 6_000L
        private const val READ_BUFFER_BYTES = 1024
        private const val MAX_FRAME_BUFFER_BYTES = 4096
    }

    override val kind: FfiTransport = FfiTransport.CLASSIC_RFCOMM

    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<TransportEvent> = _events.asSharedFlow()

    private val writeMutex = Mutex()
    @Volatile
    private var socket: BluetoothSocket? = null
    @Volatile
    private var lastConnectDetail: String = "idle"
    private var readJob: Job? = null

    override val isLinkOpen: Boolean
        get() = socket?.isConnected == true

    override val diagnosticsSummary: String
        get() = "CLASSIC_RFCOMM (open=$isLinkOpen, mode=$lastConnectDetail, requestedChannel=${explicitChannel ?: "sdp"})"

    val disconnectMessage: String
        get() = when (lastConnectDetail) {
            "connect-timeout" -> "Control connection timed out. Close other earbud apps and retry."
            "permission-denied" -> "Allow Nearby devices and retry."
            "bluetooth-disabled" -> "Turn on Bluetooth and retry."
            "secure-spp", "insecure-spp-fallback" -> "Control connection closed."
            else -> "Could not open Bluetooth controls ($lastConnectDetail)."
        }

    @SuppressLint("MissingPermission")
    override suspend fun connect(address: String) = withContext(Dispatchers.IO) {
        disconnect()
        if (!adapter.isEnabled) {
            lastConnectDetail = "bluetooth-disabled"
            _events.emit(TransportEvent.Disconnected(kind, status = -1))
            return@withContext
        }
        lastConnectDetail = "connecting"
        _events.emit(TransportEvent.Connecting(kind))

        val device: BluetoothDevice = try {
            adapter.getRemoteDevice(address)
        } catch (_: IllegalArgumentException) {
            lastConnectDetail = "invalid-address"
            _events.emit(TransportEvent.Disconnected(kind, status = -1))
            return@withContext
        } catch (_: SecurityException) {
            lastConnectDetail = "permission-denied"
            _events.emit(TransportEvent.Disconnected(kind, status = -1))
            return@withContext
        }

        val sock = try {
            createSocket(device, explicitChannel)
        } catch (e: Exception) {
            lastConnectDetail = "socket-create-failed:${e.javaClass.simpleName}"
            _events.emit(TransportEvent.Disconnected(kind, status = -1))
            return@withContext
        }

        val primaryMode = if (explicitChannel != null && explicitChannel != ST2_RFCOMM_CHANNEL_1) {
            "explicit-ch-$explicitChannel"
        } else {
            "secure-spp"
        }

        var connectedSocket = sock
        val connected = try {
            try {
                connectBeforeDeadline(CONNECT_TIMEOUT_MS, sock::close, sock::connect)
            } catch (_: IOException) {
                runCatching { sock.close() }
                // Keep the existing SPP fallback on I/O failure, not on timeout or cancellation.
                connectedSocket = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
                connectBeforeDeadline(CONNECT_TIMEOUT_MS, connectedSocket::close, connectedSocket::connect)
            }
        } catch (e: Exception) {
            runCatching { connectedSocket.close() }
            if (e is kotlinx.coroutines.CancellationException) throw e
            lastConnectDetail = if (e is SecurityException) "permission-denied" else "connect-failed:${e.javaClass.simpleName}"
            _events.emit(TransportEvent.Disconnected(kind, status = -1))
            return@withContext
        }
        if (!connected) {
            lastConnectDetail = "connect-timeout"
            _events.emit(TransportEvent.Disconnected(kind, status = -1))
            return@withContext
        }
        lastConnectDetail = if (connectedSocket === sock) primaryMode else "insecure-spp-fallback"
        socket = connectedSocket
        // Start the reader loop BEFORE emitting Connected so early replies to
        // handshake probes are never missed.
        startReaderLoop(connectedSocket)
        _events.emit(TransportEvent.Connected(kind))
        // Do NOT emit HandshakeReady here: an open generic SPP socket (`00001101`)
        // does not prove the earbuds speak a supported vendor protocol. The session
        // controller promotes the link to Verified only after a valid decoded reply.
    }

    @SuppressLint("MissingPermission")
    private fun createSocket(device: BluetoothDevice, channel: Int?): BluetoothSocket {
        if (channel != null && channel != ST2_RFCOMM_CHANNEL_1) {
            val method = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
            return method.invoke(device, channel) as BluetoothSocket
        }
        return device.createRfcommSocketToServiceRecord(SPP_UUID)
    }

    private fun startReaderLoop(sock: BluetoothSocket) {
        readJob?.cancel()
        readJob = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(READ_BUFFER_BYTES)
            var pendingBytes = ByteArray(0)
            try {
                val input = sock.inputStream
                while (isActive) {
                    val read = input.read(buffer)
                    if (read <= 0) {
                        break
                    }
                    val chunk = buffer.copyOf(read)
                    val combined = if (pendingBytes.size + chunk.size > MAX_FRAME_BUFFER_BYTES) {
                        // Guard against unbounded memory growth on corrupt/garbage streams.
                        if (chunk.size > MAX_FRAME_BUFFER_BYTES) {
                            chunk.copyOfRange(chunk.size - MAX_FRAME_BUFFER_BYTES, chunk.size)
                        } else {
                            chunk
                        }
                    } else if (pendingBytes.isEmpty()) {
                        chunk
                    } else {
                        pendingBytes + chunk
                    }
                    val (frames, remaining) = drainRfcommFrames(combined)
                    pendingBytes = remaining
                    for (frame in frames) {
                        _events.emit(
                            TransportEvent.FrameReceived(
                                transport = kind,
                                payload = frame,
                            ),
                        )
                    }
                }
                if (isActive && socket === sock) _events.emit(TransportEvent.Disconnected(kind, status = 0))
            } catch (_: IOException) {
                if (isActive && socket === sock) _events.emit(TransportEvent.Disconnected(kind, status = -1))
            } finally {
                runCatching { sock.close() }
                if (socket === sock) {
                    socket = null
                }
            }
        }
    }

    /**
     * Extract all complete `FF 04` frames from [buf] and return any trailing partial
     * frame bytes to be reassembled on the next `InputStream.read()`.
     */
    private fun drainRfcommFrames(buf: ByteArray): Pair<List<ByteArray>, ByteArray> {
        val frames = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < buf.size) {
            if (buf[offset] == 0xFF.toByte()) {
                if (offset + 1 >= buf.size) {
                    // Single trailing 0xFF could be the start of a split FF 04 header.
                    return frames to buf.copyOfRange(offset, buf.size)
                }
                if (buf[offset + 1] == 0x04.toByte()) {
                    if (offset + 8 > buf.size) {
                        // Incomplete 8-byte FF 04 header; wait for more bytes.
                        return frames to buf.copyOfRange(offset, buf.size)
                    }
                    val payloadLen = (buf[offset + 3].toInt() and 0xFF) or
                        ((buf[offset + 4].toInt() and 0xFF) shl 8)
                    val frameLen = 8 + payloadLen
                    if (frameLen < 8 || frameLen > MAX_FRAME_BUFFER_BYTES) {
                        // Implausible length on corrupt stream; discard buffer cleanly.
                        return frames to ByteArray(0)
                    }
                    if (offset + frameLen > buf.size) {
                        // Fragmented FF 04 frame spanning reads; retain for reassembly.
                        return frames to buf.copyOfRange(offset, buf.size)
                    }
                    frames.add(buf.copyOfRange(offset, offset + frameLen))
                    offset += frameLen
                    continue
                }
            }
            // Non-FF-04 bytes: emit up to the next FF 04 header (or end of buffer).
            var nextHeader = offset + 1
            while (nextHeader + 1 < buf.size) {
                if (buf[nextHeader] == 0xFF.toByte() && buf[nextHeader + 1] == 0x04.toByte()) {
                    break
                }
                nextHeader++
            }
            val end = if (
                nextHeader + 1 < buf.size &&
                buf[nextHeader] == 0xFF.toByte() &&
                buf[nextHeader + 1] == 0x04.toByte()
            ) {
                nextHeader
            } else if (buf[buf.size - 1] == 0xFF.toByte() && buf.size - 1 > offset) {
                buf.size - 1
            } else {
                buf.size
            }
            frames.add(buf.copyOfRange(offset, end))
            offset = end
        }
        return frames to ByteArray(0)
    }

    override suspend fun send(frame: ByteArray): Result<Unit> = withContext(Dispatchers.IO) {
        writeMutex.withLock {
            val active = socket ?: return@withLock Result.failure(
                IllegalStateException("RFCOMM transport is not connected"),
            )
            runCatching {
                active.outputStream.write(frame)
                active.outputStream.flush()
            }
        }
    }

    override suspend fun disconnect() = withContext(Dispatchers.IO) {
        readJob?.cancel()
        readJob = null
        val active = socket
        socket = null
        if (active != null) {
            runCatching { active.close() }
        }
    }
}
