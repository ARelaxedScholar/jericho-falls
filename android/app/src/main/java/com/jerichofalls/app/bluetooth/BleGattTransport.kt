package com.jerichofalls.app.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import com.jerichofalls.core.FfiTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * BLE GATT transport with a strictly serialized command queue (`SPEC.md` §3.1,
 * Milestone 3), MTU negotiation, `9ECA0000` prefix service discovery, and
 * raw disconnect-status forwarding for stale-LE-address self-healing.
 *
 * No unverified (`[VERIFY]`) characteristic UUIDs are hardcoded here: write and
 * notify characteristics are discovered dynamically under services matching the
 * verified `9ECA0000` prefix (`PROTOCOL_VECTORS.md` §1.2).
 */
class BleGattTransport(
    private val context: Context,
    private val adapter: BluetoothAdapter,
    private val scope: CoroutineScope,
) : BluetoothTransport {

    companion object {
        /** Verified Qualcomm GAIA BLE service & characteristic UUIDs (`PROTOCOL_VECTORS.md` §1.3). */
        val GAIA_BLE_SERVICE_UUID: UUID = UUID.fromString("00001100-d102-11e1-9b23-00025b00a5a5")
        val GAIA_BLE_COMMAND_UUID: UUID = UUID.fromString("00001101-d102-11e1-9b23-00025b00a5a5")
        val GAIA_BLE_RESPONSE_UUID: UUID = UUID.fromString("00001102-d102-11e1-9b23-00025b00a5a5")

        /** Verified Bluetrum `9ECA0000` service & characteristic UUIDs (`PROTOCOL_VECTORS.md` §1.2). */
        const val MOONDROP_SERVICE_PREFIX = "9ECA0000"
        val ECA_SERVICE_UUID: UUID = UUID.fromString("9eca0000-7f3a-4f32-9a38-a91b2c6e0100")
        val ECA_COMMAND_UUID: UUID = UUID.fromString("9eca0001-7f3a-4f32-9a38-a91b2c6e0100")
        val ECA_RESPONSE_UUID: UUID = UUID.fromString("9eca0002-7f3a-4f32-9a38-a91b2c6e0100")

        /** Verified standard CCCD UUID (`PROTOCOL_VECTORS.md` §1.2). */
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

        private const val DEFAULT_MTU = 23
        private const val ATT_HEADER_BYTES = 3
        private const val REQUESTED_MTU = 517
        private const val OP_TIMEOUT_MS = 5_000L
        private const val LE_SCAN_TIMEOUT_MS = 4_500L

        private val MOONDROP_BLE_NAME_HINTS = listOf(
            "moondrop",
            "golden ages",
            "ga2",
            "space travel",
            "梦回",
        )
    }

    override val kind: FfiTransport = FfiTransport.BLE_GATT

    private val _events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<TransportEvent> = _events.asSharedFlow()

    @Volatile
    private var cachedLeAddress: String? = null
    @Volatile
    private var handshakeVerified: Boolean = false
    @Volatile
    private var gattConnected: Boolean = false
    @Volatile
    private var lastConnectDetail: String = "idle"
    @Volatile
    private var lastDiscoveredServices: List<String> = emptyList()
    @Volatile
    private var negotiatedMtu: Int = DEFAULT_MTU

    override val isLinkOpen: Boolean
        get() = gatt != null && gattConnected && writeCharacteristic != null

    override val bleCommandUuid: UUID?
        get() = writeCharacteristic?.uuid

    override val diagnosticsSummary: String
        get() {
            val svcText = if (lastDiscoveredServices.isEmpty()) {
                "none"
            } else {
                lastDiscoveredServices.joinToString(",")
            }
            return "BLE_GATT (open=$isLinkOpen, mode=$lastConnectDetail, mtu=$negotiatedMtu, writeChar=${writeCharacteristic != null}, services=[$svcText])"
        }

    private sealed interface GattOp {
        val result: CompletableDeferred<Result<Unit>>

        data class WriteCharacteristic(
            val payload: ByteArray,
            override val result: CompletableDeferred<Result<Unit>> = CompletableDeferred(),
        ) : GattOp

        data class EnableNotifications(
            val characteristic: BluetoothGattCharacteristic,
            override val result: CompletableDeferred<Result<Unit>> = CompletableDeferred(),
        ) : GattOp
    }

    private val opQueue = Channel<GattOp>(capacity = Channel.UNLIMITED)
    @Volatile
    private var activeOpResult: CompletableDeferred<Result<Unit>>? = null

    @Volatile
    private var gatt: BluetoothGatt? = null
    @Volatile
    private var writeCharacteristic: BluetoothGattCharacteristic? = null

    init {
        scope.launch(Dispatchers.IO) {
            for (op in opQueue) {
                executeSerializedOp(op)
            }
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun connect(address: String) = withContext(Dispatchers.IO) {
        disconnect()
        handshakeVerified = false
        gattConnected = false
        negotiatedMtu = DEFAULT_MTU
        lastDiscoveredServices = emptyList()
        if (!adapter.isEnabled) {
            lastConnectDetail = "bluetooth-disabled"
            _events.emit(TransportEvent.Disconnected(kind, status = -1))
            return@withContext
        }
        lastConnectDetail = "scanning-le"
        _events.emit(TransportEvent.Connecting(kind))

        // Golden Ages 2 & Bluetrum dual-mode buds advertise GATT on a separate
        // LE random address rather than the bonded Classic PUBLIC MAC. Prefer a
        // cached address, an already-connected GATT device, or a fresh LE scan,
        // falling back to `address`.
        val cached = cachedLeAddress
        val (targetAddress, addressSource) = when {
            cached != null -> cached to "cached-le"
            else -> {
                val connectedLe = findConnectedMoondropGattAddress()
                if (connectedLe != null) {
                    cachedLeAddress = connectedLe
                    connectedLe to "connected-gatt"
                } else {
                    val scanned = scanForMoondropLeAddress()
                    if (scanned != null) {
                        scanned to "le-scan-hit"
                    } else {
                        address to "classic-mac-fallback"
                    }
                }
            }
        }
        lastConnectDetail = "connecting($addressSource)"
        val device = try {
            adapter.getRemoteDevice(targetAddress)
        } catch (_: IllegalArgumentException) {
            lastConnectDetail = "invalid-address($addressSource)"
            _events.emit(TransportEvent.Disconnected(kind, status = -1))
            return@withContext
        } catch (_: SecurityException) {
            lastConnectDetail = "permission-denied($addressSource)"
            _events.emit(TransportEvent.Disconnected(kind, status = -1))
            return@withContext
        }

        val connectedGatt = try {
            device.connectGatt(
                context,
                false,
                gattCallback,
                android.bluetooth.BluetoothDevice.TRANSPORT_LE,
            )
        } catch (_: SecurityException) {
            gatt = null
            lastConnectDetail = "permission-denied-connectGatt($addressSource)"
            _events.emit(TransportEvent.Disconnected(kind, status = -1))
            return@withContext
        }

        if (connectedGatt == null) {
            gatt = null
            lastConnectDetail = "connectGatt-null($addressSource)"
            _events.emit(TransportEvent.Disconnected(kind, status = -1))
            return@withContext
        }
        gatt = connectedGatt
    }

    /**
     * Check if Android already holds an active GATT connection to a Moondrop
     * earbud (common when dual-mode buds are already connected for A2DP and
     * have stopped advertising over BLE).
     */
    @SuppressLint("MissingPermission")
    private fun findConnectedMoondropGattAddress(): String? {
        val manager = context.getSystemService(BluetoothManager::class.java) ?: return null
        val devices = try {
            manager.getConnectedDevices(BluetoothProfile.GATT)
        } catch (_: SecurityException) {
            return null
        } catch (_: Throwable) {
            return null
        }
        return devices.firstOrNull { dev ->
            val name = runCatching { dev.name }.getOrNull().orEmpty().lowercase()
            MOONDROP_BLE_NAME_HINTS.any { hint -> hint in name }
        }?.address
    }

    /**
     * Short bounded BLE scan to discover a dual-mode Moondrop earbud's random LE
     * address (advertising GAIA `00001100`, Bluetrum `9ECA0000`, or a Moondrop name).
     */
    @SuppressLint("MissingPermission")
    private suspend fun scanForMoondropLeAddress(): String? {
        val scanner = try {
            adapter.bluetoothLeScanner
        } catch (_: SecurityException) {
            null
        } ?: return null
        val found = CompletableDeferred<String?>()
        val gaiaParcel = ParcelUuid(GAIA_BLE_SERVICE_UUID)
        val ecaParcel = ParcelUuid(ECA_SERVICE_UUID)

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                try {
                    val record = result.scanRecord
                    val uuids = record?.serviceUuids.orEmpty()
                    val matchesUuid = uuids.any { u ->
                        u == gaiaParcel || u == ecaParcel ||
                            u.uuid.toString().uppercase().startsWith(MOONDROP_SERVICE_PREFIX)
                    }
                    val deviceName = try {
                        result.device?.name
                    } catch (_: SecurityException) {
                        null
                    }
                    val advName = (record?.deviceName ?: deviceName).orEmpty().lowercase()
                    val matchesName = MOONDROP_BLE_NAME_HINTS.any { hint -> hint in advName }
                    if (matchesUuid || matchesName) {
                        val addr = result.device?.address
                        if (!addr.isNullOrBlank()) {
                            cachedLeAddress = addr
                            found.complete(addr)
                        }
                    }
                } catch (_: SecurityException) {
                    found.complete(null)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                found.complete(null)
            }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        return try {
            scanner.startScan(null, settings, callback)
            withTimeoutOrNull(LE_SCAN_TIMEOUT_MS) { found.await() }
        } catch (_: SecurityException) {
            null
        } catch (_: Throwable) {
            null
        } finally {
            try {
                scanner.stopScan(callback)
            } catch (_: SecurityException) {
                // Permission revoked while scan was active; ignore cleanly.
            } catch (_: Throwable) {
                // Ignore teardown errors.
            }
        }
    }

    override suspend fun send(frame: ByteArray): Result<Unit> {
        val op = GattOp.WriteCharacteristic(frame)
        opQueue.send(op)
        return op.result.await()
    }

    @SuppressLint("MissingPermission")
    override suspend fun disconnect() = withContext(Dispatchers.IO) {
        val active = gatt
        gatt = null
        gattConnected = false
        negotiatedMtu = DEFAULT_MTU
        writeCharacteristic = null
        activeOpResult?.complete(Result.failure(IllegalStateException("GATT disconnected")))
        activeOpResult = null
        if (active != null) {
            try {
                active.disconnect()
            } catch (_: SecurityException) {
                // Permission revoked before disconnect; proceed to close/cleanup.
            } catch (_: Throwable) {
                // Ignore teardown errors.
            }
            try {
                active.close()
            } catch (_: SecurityException) {
                // Permission revoked before close; ignore cleanly.
            } catch (_: Throwable) {
                // Ignore teardown errors.
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleSecurityException(activeGatt: BluetoothGatt? = gatt) {
        writeCharacteristic = null
        activeOpResult?.complete(
            Result.failure(SecurityException("Bluetooth permission missing or revoked")),
        )
        activeOpResult = null
        if (activeGatt != null) {
            try {
                activeGatt.close()
            } catch (_: SecurityException) {
                // Ignore close failure under revoked permission.
            } catch (_: Throwable) {
                // Ignore teardown errors.
            }
            if (this.gatt === activeGatt) {
                this.gatt = null
            }
        } else {
            this.gatt = null
        }
        handshakeVerified = false
        gattConnected = false
        negotiatedMtu = DEFAULT_MTU
        lastConnectDetail = "security-exception"
        _events.tryEmit(TransportEvent.Disconnected(kind, status = -1))
    }

    @SuppressLint("MissingPermission")
    private suspend fun executeSerializedOp(op: GattOp) {
        val activeGatt = gatt
        if (activeGatt == null) {
            op.result.complete(Result.failure(IllegalStateException("BLE GATT not connected")))
            return
        }

        val pending = CompletableDeferred<Result<Unit>>()
        activeOpResult = pending

        val started = try {
            when (op) {
                is GattOp.WriteCharacteristic -> {
                    val ch = writeCharacteristic
                    if (ch == null) {
                        activeOpResult = null
                        op.result.complete(
                            Result.failure(IllegalStateException("No verified writable GATT characteristic discovered")),
                        )
                        return
                    }
                    val maxPayloadBytes = (negotiatedMtu - ATT_HEADER_BYTES).coerceAtLeast(1)
                    if (op.payload.size > maxPayloadBytes) {
                        activeOpResult = null
                        op.result.complete(
                            Result.failure(
                                IllegalArgumentException(
                                    "GATT payload (${op.payload.size} B) exceeds negotiated ATT limit ($maxPayloadBytes B, MTU=$negotiatedMtu)",
                                ),
                            ),
                        )
                        return
                    }
                    writeCharacteristicCompat(activeGatt, ch, op.payload)
                }
                is GattOp.EnableNotifications -> {
                    activeGatt.setCharacteristicNotification(op.characteristic, true)
                    val cccd = op.characteristic.getDescriptor(CCCD_UUID)
                    if (cccd == null) {
                        activeOpResult = null
                        op.result.complete(Result.success(Unit))
                        return
                    }
                    writeDescriptorCompat(
                        activeGatt,
                        cccd,
                        BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE,
                    )
                }
            }
        } catch (e: SecurityException) {
            activeOpResult = null
            op.result.complete(Result.failure(e))
            handleSecurityException(activeGatt)
            return
        }

        if (!started) {
            activeOpResult = null
            op.result.complete(Result.failure(IllegalStateException("Android GATT operation rejected")))
            return
        }

        val outcome = try {
            withTimeout(OP_TIMEOUT_MS) { pending.await() }
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            if (activeOpResult === pending) {
                activeOpResult = null
            }
        }
        op.result.complete(outcome)
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun writeCharacteristicCompat(
        activeGatt: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        payload: ByteArray,
    ): Boolean {
        val writeType = if (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activeGatt.writeCharacteristic(ch, payload, writeType) == android.bluetooth.BluetoothStatusCodes.SUCCESS
        } else {
            ch.writeType = writeType
            ch.value = payload
            activeGatt.writeCharacteristic(ch)
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun writeDescriptorCompat(
        activeGatt: BluetoothGatt,
        descriptor: BluetoothGattDescriptor,
        value: ByteArray,
    ): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activeGatt.writeDescriptor(descriptor, value) == android.bluetooth.BluetoothStatusCodes.SUCCESS
        } else {
            descriptor.value = value
            activeGatt.writeDescriptor(descriptor)
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    gattConnected = true
                    lastConnectDetail = "gatt-connected(status=$status)"
                    _events.tryEmit(TransportEvent.Connected(kind))
                    try {
                        if (!gatt.requestMtu(REQUESTED_MTU)) {
                            if (!gatt.discoverServices()) {
                                lastConnectDetail = "discoverServices-start-failed"
                                _events.tryEmit(TransportEvent.Disconnected(kind, status = -1))
                            }
                        }
                    } catch (_: SecurityException) {
                        handleSecurityException(gatt)
                    }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    gattConnected = false
                    negotiatedMtu = DEFAULT_MTU
                    writeCharacteristic = null
                    lastConnectDetail = "gatt-disconnected(status=$status)"
                    activeOpResult?.complete(
                        Result.failure(IllegalStateException("GATT disconnected (status=$status)")),
                    )
                    activeOpResult = null
                    try {
                        gatt.close()
                    } catch (_: SecurityException) {
                        // Permission revoked; ignore close failure.
                    } catch (_: Throwable) {
                        // Ignore teardown errors.
                    }
                    if (this@BleGattTransport.gatt === gatt) {
                        this@BleGattTransport.gatt = null
                    }
                    // If the LE address failed before handshake verification, evict it so the
                    // next reconnect rescans for a rotated random address.
                    if (!handshakeVerified) {
                        cachedLeAddress = null
                    }
                    handshakeVerified = false
                    // Forward exact status (e.g. status == 0 for clean pre-handshake disconnect).
                    _events.tryEmit(TransportEvent.Disconnected(kind, status = status))
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS && mtu >= DEFAULT_MTU) {
                negotiatedMtu = mtu
            }
            try {
                if (!gatt.discoverServices()) {
                    _events.tryEmit(TransportEvent.Disconnected(kind, status = -1))
                }
            } catch (_: SecurityException) {
                handleSecurityException(gatt)
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                lastConnectDetail = "services-failed(status=$status)"
                _events.tryEmit(TransportEvent.Disconnected(kind, status = status))
                return
            }

            try {
                val serviceUuids = gatt.services.map { it.uuid.toString().uppercase() }
                lastDiscoveredServices = serviceUuids
                val gaiaService = gatt.getService(GAIA_BLE_SERVICE_UUID)
                val moondropService = gatt.getService(ECA_SERVICE_UUID)
                    ?: gatt.services.firstOrNull {
                        it.uuid.toString().uppercase().startsWith(MOONDROP_SERVICE_PREFIX)
                    }

                val controlService = gaiaService ?: moondropService
                if (controlService != null) {
                    writeCharacteristic = controlService.getCharacteristic(GAIA_BLE_COMMAND_UUID)
                        ?: controlService.getCharacteristic(ECA_COMMAND_UUID)
                        ?: controlService.characteristics.firstOrNull { ch ->
                            (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 ||
                                (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                        }
                    val notifyChar = controlService.getCharacteristic(GAIA_BLE_RESPONSE_UUID)
                        ?: controlService.getCharacteristic(ECA_RESPONSE_UUID)
                        ?: controlService.characteristics.firstOrNull { ch ->
                            (ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                        }
                    if (notifyChar != null) {
                        scope.launch {
                            opQueue.send(GattOp.EnableNotifications(notifyChar))
                        }
                    }
                    handshakeVerified = true
                    lastConnectDetail = "gatt-ready(${controlService.uuid.toString().take(8).uppercase()})"
                } else {
                    lastConnectDetail = "gatt-no-control-service(count=${serviceUuids.size})"
                }

                _events.tryEmit(
                    TransportEvent.HandshakeReady(
                        transport = kind,
                        discoveredServiceUuids = serviceUuids,
                    ),
                )
            } catch (_: SecurityException) {
                handleSecurityException(gatt)
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            val outcome = if (status == BluetoothGatt.GATT_SUCCESS) {
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException("GATT characteristic write failed: $status"))
            }
            activeOpResult?.complete(outcome)
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            val outcome = if (status == BluetoothGatt.GATT_SUCCESS) {
                Result.success(Unit)
            } else {
                Result.failure(IllegalStateException("GATT descriptor write failed: $status"))
            }
            activeOpResult?.complete(outcome)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            _events.tryEmit(TransportEvent.FrameReceived(kind, value))
        }

        @Deprecated("Deprecated in API 33")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                val payload = characteristic.value ?: return
                _events.tryEmit(TransportEvent.FrameReceived(kind, payload.copyOf()))
            }
        }
    }
}
