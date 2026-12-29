package com.jerichofalls.app.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import com.jerichofalls.core.FfiDeviceProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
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

    internal data class ReadOnlyProbe(
        val label: String,
        val payload: ByteArray,
    )

    internal data class GaiaOpcode(
        val featureId: Int,
        val pduType: Int,
        val commandId: Int,
    ) {
        val isReplyOrError: Boolean
            get() = pduType == 2 || pduType == 3
    }

    internal data class ParsedGaiaFrame(
        val opcode: GaiaOpcode,
        val payloadOffset: Int,
        val payloadLength: Int,
    )

    internal fun parseGaiaOpcode(frame: ByteArray): GaiaOpcode? = parseGaiaFrame(frame)?.opcode

    internal fun parseGaiaFrame(frame: ByteArray): ParsedGaiaFrame? {
        val cHi: Int
        val cLo: Int
        val payloadOffset: Int
        val payloadLength: Int

        when {
            frame.size >= 8 &&
                (frame[0].toInt() and 0xFF) == 0xFF &&
                (frame[1].toInt() and 0xFF) == 0x04 -> {
                val b2 = frame[2].toInt() and 0xFF
                val b3 = frame[3].toInt() and 0xFF
                val b4 = frame[4].toInt() and 0xFF
                val b5 = frame[5].toInt() and 0xFF
                val len8 = b3 or (b4 shl 8)
                val matches8 = b5 == 0x1D && frame.size == 8 + len8

                val len9 = (b4 shl 8) or b5
                val hasChecksum = (b2 and 0x01) != 0
                val matches9 = frame.size >= 9 &&
                    (frame[6].toInt() and 0xFF) == 0x1D &&
                    frame.size == 9 + len9 + (if (hasChecksum) 1 else 0)

                val use8 = when {
                    matches8 && matches9 -> b2 == 0x00
                    matches8 -> true
                    matches9 -> false
                    else -> return null
                }

                if (use8) {
                    cHi = frame[6].toInt() and 0xFF
                    cLo = frame[7].toInt() and 0xFF
                    payloadOffset = 8
                    payloadLength = frame.size - 8
                } else {
                    cHi = frame[7].toInt() and 0xFF
                    cLo = frame[8].toInt() and 0xFF
                    payloadOffset = 9
                    payloadLength = len9
                }
            }
            frame.size >= 4 &&
                (frame[0].toInt() and 0xFF) == 0x00 &&
                (frame[1].toInt() and 0xFF) == 0x1D -> {
                cHi = frame[2].toInt() and 0xFF
                cLo = frame[3].toInt() and 0xFF
                payloadOffset = 4
                payloadLength = frame.size - 4
            }
            else -> return null
        }

        val cmdVal = (cHi shl 8) or cLo
        val opcode = GaiaOpcode(
            featureId = (cmdVal ushr 9) and 0x7F,
            pduType = (cmdVal ushr 7) and 0x03,
            commandId = cmdVal and 0x7F,
        )
        return ParsedGaiaFrame(
            opcode = opcode,
            payloadOffset = payloadOffset,
            payloadLength = payloadLength,
        )
    }

    internal fun rfcommFrame(feature: Int, command: Int, payload: ByteArray = ByteArray(0)): ByteArray {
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

    internal fun gaiaBleFrame(cmdHi: Int, cmdLo: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val out = ByteArray(4 + payload.size)
        out[0] = 0x00
        out[1] = 0x1D
        out[2] = cmdHi.toByte()
        out[3] = cmdLo.toByte()
        payload.copyInto(out, destinationOffset = 4)
        return out
    }

    private const val CLASSIC_SPP_UUID = "00001101-0000-1000-8000-00805F9B34FB"

    internal fun rfcommProbes(): List<ReadOnlyProbe> = listOf(
        ReadOnlyProbe("BASIC_FEATURES", rfcommFrame(0x00, 0x01)),
        ReadOnlyProbe("FIRMWARE", rfcommFrame(0x00, 0x05)),
        ReadOnlyProbe("BATTERY_SINGLE", rfcommFrame(0x1A, 0x01, byteArrayOf(0x00))),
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

    internal fun probesFor(profile: FfiDeviceProfile): List<ReadOnlyProbe> =
        if (profile == FfiDeviceProfile.GOLDEN_AGES2) {
            listOf(
                ReadOnlyProbe("BASIC_FEATURES", gaiaBleFrame(0x00, 0x01)),
                ReadOnlyProbe("FIRMWARE", gaiaBleFrame(0x00, 0x05)),
                ReadOnlyProbe("BATTERY_SINGLE", gaiaBleFrame(0x1A, 0x01, byteArrayOf(0x00))),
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
                        val exchanges = runProbeSweep(sppProbeTransport, rfcommProbes())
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

        val results = runProbeSweep(transport, probesFor(profile))
        ProbeReport(
            profile = profile,
            transportName = transport.kind.name,
            transportDiagnostics = transport.diagnosticsSummary,
            bleAdvertisedUuids = bleUuids,
            exchanges = results,
        )
    }

    internal suspend fun runProbeSweep(
        transport: BluetoothTransport,
        probes: List<ReadOnlyProbe>,
        firstProbeTimeoutMs: Long = 300L,
        probeTimeoutMs: Long = 160L,
        postMatchSettleMs: Long = 25L,
        tailDrainMs: Long = 250L,
    ): List<ProbeExchange> = coroutineScope {
        if (probes.isEmpty()) return@coroutineScope emptyList()

        val probeParsed = probes.map { parseGaiaFrame(it.payload) }
        val probeTxPayloads = probes.mapIndexed { idx, probe ->
            val parsed = probeParsed[idx]
            if (parsed != null) {
                probe.payload.copyOfRange(parsed.payloadOffset, parsed.payloadOffset + parsed.payloadLength)
            } else {
                ByteArray(0)
            }
        }
        val lock = Any()
        val rxByProbe = Array(probes.size) { mutableListOf<Pair<ByteArray, String>>() }
        val sentProbes = BooleanArray(probes.size)
        val matchedReplyReceived = BooleanArray(probes.size)
        val preSweepUnmatched = mutableListOf<String>()
        var activeIndex = -1
        var lastSentIndex = -1
        var currentProbeSignal: CompletableDeferred<Unit>? = null

        fun matchesOpcode(idx: Int, decoded: GaiaOpcode): Boolean {
            val expected = probeParsed[idx]?.opcode ?: return false
            return expected.featureId == decoded.featureId && expected.commandId == decoded.commandId
        }

        fun findCorrelationTargetLocked(payload: ByteArray, parsed: ParsedGaiaFrame): Int {
            val decoded = parsed.opcode
            if (!decoded.isReplyOrError) return -1

            // Priority 1: Unanswered payload-tag match (Response pduType == 2 only).
            if (decoded.pduType == 2) {
                val rxPayload = payload.copyOfRange(
                    parsed.payloadOffset,
                    parsed.payloadOffset + parsed.payloadLength,
                )
                if (decoded.featureId == 0x05 && decoded.commandId == 0x05 && rxPayload.size >= 2) {
                    // Exact band-range match: (00 04), (05 09), (00 09).
                    for (idx in probes.lastIndex downTo 0) {
                        if (sentProbes[idx] && !matchedReplyReceived[idx] && matchesOpcode(idx, decoded)) {
                            val tx = probeTxPayloads[idx]
                            if (tx.size >= 2 && tx[0] == rxPayload[0] && tx[1] == rxPayload[1]) {
                                return idx
                            }
                        }
                    }
                    // Unique start-band match (e.g. SINGER 05 01 ... -> PEQ_5_9 without stealing 00 01 ...).
                    var uniqueStartMatch = -1
                    var startMatchCount = 0
                    for (idx in probes.lastIndex downTo 0) {
                        if (sentProbes[idx] && !matchedReplyReceived[idx] && matchesOpcode(idx, decoded)) {
                            val tx = probeTxPayloads[idx]
                            if (tx.isNotEmpty() && tx[0] == rxPayload[0]) {
                                uniqueStartMatch = idx
                                startMatchCount++
                            }
                        }
                    }
                    if (startMatchCount == 1) {
                        return uniqueStartMatch
                    }
                } else if (decoded.featureId == 0x0D &&
                    decoded.commandId == 0x01 &&
                    rxPayload.size >= 2 &&
                    rxPayload.size % 2 == 0
                ) {
                    val channelCount = rxPayload.size / 2
                    val rxTags = ByteArray(channelCount) { c -> rxPayload[c * 2] }
                    for (idx in probes.lastIndex downTo 0) {
                        if (sentProbes[idx] && !matchedReplyReceived[idx] && matchesOpcode(idx, decoded)) {
                            if (probeTxPayloads[idx].contentEquals(rxTags)) {
                                return idx
                            }
                        }
                    }
                }
            }

            // Priority 2: Active probe if sent, unanswered, and opcode matches.
            if (activeIndex in probes.indices &&
                sentProbes[activeIndex] &&
                !matchedReplyReceived[activeIndex] &&
                matchesOpcode(activeIndex, decoded)
            ) {
                return activeIndex
            }

            // Priority 3: Most recent sent, unanswered probe matching (featureId, commandId).
            for (idx in probes.lastIndex downTo 0) {
                if (sentProbes[idx] && !matchedReplyReceived[idx] && matchesOpcode(idx, decoded)) {
                    return idx
                }
            }

            // Priority 4: Most recent sent probe matching (featureId, commandId).
            for (idx in probes.lastIndex downTo 0) {
                if (sentProbes[idx] && matchesOpcode(idx, decoded)) {
                    return idx
                }
            }

            return -1
        }

        fun routeFrameLocked(payload: ByteArray, hex: String): CompletableDeferred<Unit>? {
            val parsed = parseGaiaFrame(payload)
            val matchedTarget = if (parsed != null) {
                findCorrelationTargetLocked(payload, parsed)
            } else {
                -1
            }

            if (matchedTarget >= 0) {
                rxByProbe[matchedTarget].add(payload to hex)
                matchedReplyReceived[matchedTarget] = true
                if (matchedTarget == activeIndex) {
                    return currentProbeSignal
                }
                return null
            }

            // Priority 5 (Unmatched): preserve verbatim, never completing currentProbeSignal.
            val fallbackIndex = when {
                activeIndex in probes.indices && sentProbes[activeIndex] -> activeIndex
                lastSentIndex >= 0 -> lastSentIndex
                else -> -1
            }
            if (fallbackIndex >= 0) {
                rxByProbe[fallbackIndex].add(payload to hex)
            } else {
                preSweepUnmatched.add(hex)
            }
            return null
        }

        val subscribed = CompletableDeferred<Unit>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            transport.events
                .onSubscription { subscribed.complete(Unit) }
                .collect { ev ->
                    if (ev !is TransportEvent.FrameReceived) return@collect
                    val hex = ev.payload.toSpacedHex()
                    val signalToComplete = synchronized(lock) {
                        routeFrameLocked(ev.payload, hex)
                    }
                    signalToComplete?.complete(Unit)
                }
        }
        collector.invokeOnCompletion { subscribed.complete(Unit) }

        try {
            subscribed.await()
            for (i in probes.indices) {
                val probe = probes[i]
                val replySignal = CompletableDeferred<Unit>()
                synchronized(lock) {
                    activeIndex = i
                    sentProbes[i] = true
                    currentProbeSignal = replySignal
                }
                val sendResult = try {
                    transport.send(probe.payload)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Result.failure(t)
                }
                if (sendResult.isFailure) {
                    synchronized(lock) {
                        sentProbes[i] = false
                        activeIndex = lastSentIndex
                        currentProbeSignal = null
                        matchedReplyReceived[i] = false
                        if (rxByProbe[i].isNotEmpty()) {
                            val stranded = rxByProbe[i].toList()
                            rxByProbe[i].clear()
                            for ((strandedPayload, strandedHex) in stranded) {
                                routeFrameLocked(strandedPayload, strandedHex)
                            }
                        }
                    }
                    continue
                }
                synchronized(lock) {
                    lastSentIndex = i
                }
                val timeoutMs = if (i == 0) firstProbeTimeoutMs else probeTimeoutMs
                val gotMatch = when {
                    replySignal.isCompleted -> true
                    timeoutMs <= 0L -> {
                        yield()
                        replySignal.isCompleted
                    }
                    else -> withTimeoutOrNull(timeoutMs) {
                        replySignal.await()
                        true
                    } == true
                }
                if (gotMatch && postMatchSettleMs > 0L) {
                    delay(postMatchSettleMs)
                }
            }

            val shouldTailDrain = synchronized(lock) {
                activeIndex = -1
                currentProbeSignal = null
                lastSentIndex >= 0 && tailDrainMs > 0L
            }
            if (shouldTailDrain) {
                delay(tailDrainMs)
            }
            yield()
        } finally {
            collector.cancel()
        }

        synchronized(lock) {
            val firstSentIndex = sentProbes.indexOfFirst { it }.let { if (it >= 0) it else 0 }
            probes.mapIndexed { index, probe ->
                val frames = if (index == firstSentIndex && preSweepUnmatched.isNotEmpty()) {
                    preSweepUnmatched + rxByProbe[index].map { it.second }
                } else {
                    rxByProbe[index].map { it.second }
                }
                ProbeExchange(
                    label = probe.label,
                    txHex = probe.payload.toSpacedHex(),
                    rxHexFrames = frames,
                )
            }
        }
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

