package com.jerichofalls.app.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import com.jerichofalls.core.FfiDeviceProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections

/**
 * One-tap, strictly read-only Lightspeed Auto-Mapper.
 *
 * Sends a comprehensive suite of read-only GAIA / RFCOMM / BLE queries in ~2 seconds,
 * records EVERY raw TX and RX hex frame verbatim (even for unverified opcodes or
 * unexpected payload lengths), and strips all personal identifiers / MAC addresses.
 */
object LightspeedAutoMapper {

    data class ProbeExchange(
        val label: String,
        val txHex: String,
        val rxHexFrames: List<String>,
    )

    data class ProbeReport(
        val profile: FfiDeviceProfile,
        val transportName: String,
        val transportDiagnostics: String,
        val bleAdvertisedUuids: List<String>,
        val exchanges: List<ProbeExchange>,
    ) {
        fun toMarkdownSection(): String = buildString {
            appendLine("### Transport Diagnostics")
            appendLine("- `$transportDiagnostics`")
            appendLine()
            if (bleAdvertisedUuids.isNotEmpty()) {
                appendLine("### BLE Service UUIDs")
                bleAdvertisedUuids.forEach { appendLine("- `$it`") }
                appendLine()
            }
            // Decoded PEQ shape first: a 39-byte block is 5 bands, a 74-byte block
            // is 10. This is the only reliable way to learn the hardware band
            // count without trusting what we ourselves wrote.
            val peqLines = exchanges
                .filter { it.label.startsWith("PEQ_") }
                .flatMap { ex -> ex.rxHexFrames.mapNotNull { parsePeqReply(ex.label, it) } }
            if (peqLines.isNotEmpty()) {
                appendLine("### PEQ Band Map (read-only)")
                peqLines.forEach { appendLine("- $it") }
                val bands = exchanges
                    .filter { it.label.startsWith("PEQ_") }
                    .flatMap { ex -> ex.rxHexFrames.mapNotNull { peqBandCount(it) } }
                    .maxOrNull()
                if (bands != null) {
                    appendLine()
                    appendLine("Highest band count reported by hardware: **$bands**.")
                }
                appendLine()
            }
            appendLine("### Lightspeed Probe (TX -> RX)")
            if (exchanges.isEmpty()) {
                appendLine("_Not connected during probe._")
            } else {
                val responded = exchanges.filter { it.rxHexFrames.isNotEmpty() }
                val silent = exchanges.filter { it.rxHexFrames.isEmpty() }.map { it.label }
                if (responded.isEmpty()) {
                    appendLine("_No frames received._")
                } else {
                    appendLine("```")
                    for (ex in responded) {
                        appendLine("${ex.label} TX: ${ex.txHex}")
                        for (rx in ex.rxHexFrames) {
                            appendLine("${ex.label} RX: $rx")
                        }
                    }
                    appendLine("```")
                }
                if (silent.isNotEmpty()) {
                    appendLine("No reply: ${silent.joinToString(", ")}")
                }
            }
        }
    }

    private data class ReadOnlyProbe(
        val label: String,
        val payload: ByteArray,
    )

    private fun rfcommFrame(feature: Int, command: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val len = payload.size
        val out = ByteArray(8 + len)
        out[0] = 0xFF.toByte()
        out[1] = 0x04
        out[2] = 0x00
        out[3] = (len and 0xFF).toByte()
        out[4] = ((len shr 8) and 0xFF).toByte()
        out[5] = 0x1D
        out[6] = feature.toByte()
        out[7] = command.toByte()
        payload.copyInto(out, destinationOffset = 8)
        return out
    }

    private fun gaiaBleFrame(cmdHi: Int, cmdLo: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val out = ByteArray(4 + payload.size)
        out[0] = 0x00
        out[1] = 0x1D
        out[2] = cmdHi.toByte()
        out[3] = cmdLo.toByte()
        payload.copyInto(out, destinationOffset = 4)
        return out
    }

    private const val CLASSIC_SPP_UUID = "00001101-0000-1000-8000-00805F9B34FB"

    private fun rfcommProbes(): List<ReadOnlyProbe> = listOf(
        ReadOnlyProbe("BASIC_FEATURES", rfcommFrame(0x00, 0x01)),
        ReadOnlyProbe("FIRMWARE", rfcommFrame(0x00, 0x05)),
        ReadOnlyProbe("BATTERY_LR", rfcommFrame(0x1A, 0x01, byteArrayOf(0x01, 0x02))),
        ReadOnlyProbe("BATTERY_LRC", rfcommFrame(0x1A, 0x01, byteArrayOf(0x01, 0x02, 0x03))),
        ReadOnlyProbe("ANC_V1", rfcommFrame(0x04, 0x01)),
        ReadOnlyProbe("ANC_AC", rfcommFrame(0x10, 0x03)),
        ReadOnlyProbe("ANC_CYCLE", rfcommFrame(0x10, 0x29)),
        ReadOnlyProbe("ANC_V2", rfcommFrame(0x40, 0x03)),
        ReadOnlyProbe("GAIN", rfcommFrame(0x1E, 0x01)),
        ReadOnlyProbe("LED", rfcommFrame(0x26, 0x01)),
        ReadOnlyProbe("MULTIPOINT", rfcommFrame(0x28, 0x01)),
        ReadOnlyProbe("MP_POLICY", rfcommFrame(0x28, 0x03)),
        ReadOnlyProbe("AUX_1C", rfcommFrame(0x1C, 0x01)),
        ReadOnlyProbe("PEQ_0_4", rfcommFrame(0x0A, 0x05, byteArrayOf(0x00, 0x04))),
        ReadOnlyProbe("PEQ_5_9", rfcommFrame(0x0A, 0x05, byteArrayOf(0x05, 0x09))),
        ReadOnlyProbe("PEQ_0_9", rfcommFrame(0x0A, 0x05, byteArrayOf(0x00, 0x09))),
    )

    private fun probesFor(profile: FfiDeviceProfile): List<ReadOnlyProbe> =
        if (profile == FfiDeviceProfile.GOLDEN_AGES2) {
            listOf(
                ReadOnlyProbe("BASIC_FEATURES", gaiaBleFrame(0x00, 0x01)),
                ReadOnlyProbe("FIRMWARE", gaiaBleFrame(0x00, 0x05)),
                ReadOnlyProbe("BATTERY_LR", gaiaBleFrame(0x1A, 0x01, byteArrayOf(0x01, 0x02))),
                ReadOnlyProbe("BATTERY_LRC", gaiaBleFrame(0x1A, 0x01, byteArrayOf(0x01, 0x02, 0x03))),
                ReadOnlyProbe("ANC_V1", gaiaBleFrame(0x04, 0x01)),
                ReadOnlyProbe("ANC_AC", gaiaBleFrame(0x10, 0x03)),
                ReadOnlyProbe("ANC_V2", gaiaBleFrame(0x40, 0x03)),
                ReadOnlyProbe("GAIN", gaiaBleFrame(0x1E, 0x01)),
                ReadOnlyProbe("LED", gaiaBleFrame(0x26, 0x01)),
                ReadOnlyProbe("MULTIPOINT", gaiaBleFrame(0x28, 0x01)),
                ReadOnlyProbe("PEQ_0_4", gaiaBleFrame(0x0A, 0x05, byteArrayOf(0x00, 0x04))),
                ReadOnlyProbe("PEQ_5_9", gaiaBleFrame(0x0A, 0x05, byteArrayOf(0x05, 0x09))),
                ReadOnlyProbe("PEQ_0_9", gaiaBleFrame(0x0A, 0x05, byteArrayOf(0x00, 0x09))),
            )
        } else {
            rfcommProbes()
        }

    /**
     * Execute the full read-only sweep against [transport] (if connected) plus a brief
     * passive BLE service UUID scan so dual-mode models are identified on the first tap.
     *
     * When the primary transport is disconnected (for example a dual-mode earbud whose
     * BLE GATT link failed) and SDP advertises Classic SPP (`00001101`), this also runs
     * a temporary, strictly read-only RFCOMM SPP probe so hardware capabilities are still
     * captured without modifying the active session transport.
     */
    suspend fun run(
        profile: FfiDeviceProfile,
        transport: BluetoothTransport?,
        isConnected: Boolean,
        adapter: BluetoothAdapter?,
        deviceName: String,
        deviceAddress: String? = null,
        discoveredSdpUuids: List<String> = emptyList(),
        scope: CoroutineScope,
    ): ProbeReport = withContext(Dispatchers.IO) {
        val bleUuids = scanNearbyMoondropBleUuids(adapter, deviceName)
        val canProbeLink = transport != null && (isConnected || transport.isLinkOpen)
        val primaryDiagnostics = transport?.diagnosticsSummary ?: "NONE (no transport)"
        if (!canProbeLink) {
            val hasClassicSpp = discoveredSdpUuids.any { it.equals(CLASSIC_SPP_UUID, ignoreCase = true) }
            if (adapter != null && !deviceAddress.isNullOrBlank() && hasClassicSpp) {
                val sppProbeTransport = RfcommTransport(
                    adapter = adapter,
                    scope = scope,
                    explicitChannel = RfcommTransport.ST2_RFCOMM_CHANNEL_1,
                )
                return@withContext try {
                    withTimeoutOrNull(4_500L) { sppProbeTransport.connect(deviceAddress) }
                    val combinedDiag = "$primaryDiagnostics | spp-probe: ${sppProbeTransport.diagnosticsSummary}"
                    if (sppProbeTransport.isLinkOpen) {
                        val exchanges = runProbeSweep(sppProbeTransport, rfcommProbes(), scope)
                        ProbeReport(
                            profile = profile,
                            transportName = sppProbeTransport.kind.name,
                            transportDiagnostics = combinedDiag,
                            bleAdvertisedUuids = bleUuids,
                            exchanges = exchanges,
                        )
                    } else {
                        ProbeReport(
                            profile = profile,
                            transportName = transport?.kind?.name ?: "NONE",
                            transportDiagnostics = combinedDiag,
                            bleAdvertisedUuids = bleUuids,
                            exchanges = emptyList(),
                        )
                    }
                } finally {
                    runCatching { sppProbeTransport.disconnect() }
                }
            }
            return@withContext ProbeReport(
                profile = profile,
                transportName = transport?.kind?.name ?: "NONE",
                transportDiagnostics = primaryDiagnostics,
                bleAdvertisedUuids = bleUuids,
                exchanges = emptyList(),
            )
        }

        val results = runProbeSweep(transport, probesFor(profile), scope)
        ProbeReport(
            profile = profile,
            transportName = transport.kind.name,
            transportDiagnostics = transport.diagnosticsSummary,
            bleAdvertisedUuids = bleUuids,
            exchanges = results,
        )
    }

    private suspend fun runProbeSweep(
        transport: BluetoothTransport,
        probes: List<ReadOnlyProbe>,
        scope: CoroutineScope,
    ): List<ProbeExchange> {
        val currentRx = Collections.synchronizedList(mutableListOf<String>())
        val collector = scope.launch(Dispatchers.IO) {
            transport.events.collect { ev ->
                if (ev is TransportEvent.FrameReceived) {
                    currentRx.add(ev.payload.toSpacedHex())
                }
            }
        }

        val results = mutableListOf<ProbeExchange>()
        try {
            for (probe in probes) {
                currentRx.clear()
                transport.send(probe.payload)
                delay(120L)
                val replies = synchronized(currentRx) { currentRx.toList() }
                results.add(
                    ProbeExchange(
                        label = probe.label,
                        txHex = probe.payload.toSpacedHex(),
                        rxHexFrames = replies,
                    ),
                )
            }
        } finally {
            collector.cancel()
        }
        return results
    }

    @SuppressLint("MissingPermission")
    private suspend fun scanNearbyMoondropBleUuids(
        adapter: BluetoothAdapter?,
        deviceName: String,
    ): List<String> {
        val scanner = adapter?.bluetoothLeScanner ?: return emptyList()
        val found = Collections.synchronizedSet(linkedSetOf<String>())
        val nameNeedle = deviceName.lowercase().trim()

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val record = result.scanRecord ?: return
                val advName = (record.deviceName ?: result.device?.name).orEmpty().lowercase()
                val uuids = record.serviceUuids.orEmpty().map { it.uuid.toString().uppercase() }
                val matches = (nameNeedle.isNotEmpty() && nameNeedle in advName) ||
                    "moondrop" in advName ||
                    uuids.any { it.startsWith("9ECA0000") || it.startsWith("00001100-D102") }
                if (matches) {
                    found.addAll(uuids)
                }
            }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        return try {
            scanner.startScan(null, settings, callback)
            withTimeoutOrNull(1_200L) { delay(1_200L) }
            synchronized(found) { found.toList() }
        } catch (_: Throwable) {
            emptyList()
        } finally {
            runCatching { scanner.stopScan(callback) }
        }
    }

    private fun ByteArray.toSpacedHex(): String =
        joinToString(" ") { b -> "%02X".format(b.toInt() and 0xFF) }
}

/** Bytes per packed hardware band (`PROTOCOL_VECTORS.md` §4.2). */
private const val PEQ_BAND_BYTES = 7

/** Header / band-range / preamp prefix in the PEQ block (§4.2). */
private const val PEQ_BLOCK_HEADER_LEN = 4

private const val PEQ_REPLY_FEATURE = 0x0B
private const val PEQ_REPLY_COMMAND = 0x05

/**
 * Extract the PEQ block payload from a raw `0B 05` reply frame.
 *
 * Handles both envelopes (RFCOMM `FF 04 .. 1D 0B 05 <block>` and BLE
 * `00 1D 0B 05 <block>`) by locating the `0B 05` opcode pair. Returns
 * `null` when the frame carries no PEQ read reply.
 */
private fun peqReplyPayload(rxHex: String): List<Int>? {
    val bytes = rxHex.trim().split(' ').mapNotNull { it.toIntOrNull(16) }
    val idx = bytes.indices.firstOrNull { i ->
        i + 1 < bytes.size &&
            bytes[i] == PEQ_REPLY_FEATURE &&
            bytes[i + 1] == PEQ_REPLY_COMMAND
    } ?: return null
    return bytes.drop(idx + 2)
}

/** Band count implied by a PEQ read reply, or `null` if the length doesn't fit. */
private fun peqBandCount(rxHex: String): Int? {
    val payload = peqReplyPayload(rxHex) ?: return null
    val body = payload.size - PEQ_BLOCK_HEADER_LEN
    if (body <= 0 || body % PEQ_BAND_BYTES != 0) return null
    return body / PEQ_BAND_BYTES
}

/** Human-readable summary of one PEQ read reply for the probe report. */
private fun parsePeqReply(label: String, rxHex: String): String? {
    val payload = peqReplyPayload(rxHex) ?: return null
    if (payload.size < PEQ_BLOCK_HEADER_LEN) {
        return "$label: ${payload.size}-byte reply (too short for a PEQ block)"
    }
    val start = payload[0]
    val end = payload[1]
    val body = payload.size - PEQ_BLOCK_HEADER_LEN
    val bands = peqBandCount(rxHex)
    return buildString {
        append(label).append(": ").append(payload.size).append("-byte block, header ")
        append("%02X..%02X".format(start, end))
        if (bands != null) {
            append(" -> ").append(bands).append(" bands")
        } else {
            append(" -> ").append(body).append(" body bytes (not a multiple of ")
            append(PEQ_BAND_BYTES).append(")")
        }
    }
}

