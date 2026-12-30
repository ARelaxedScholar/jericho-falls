package com.jerichofalls.app.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import com.jerichofalls.core.FfiDeviceProfile
import com.jerichofalls.core.FfiTransport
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
import java.util.UUID

/**
 * One-tap, strictly read-only Lightspeed Auto-Mapper.
 *
 * Sends a fixed set of documented, non-identifying reads for the active protocol.
 * Preserves raw replies, including unknown opcodes and unexpected payload lengths.
 */
object LightspeedAutoMapper {

    data class ProbeExchange(
        val label: String,
        val txHex: String,
        val rxHexFrames: List<String>,
        val sent: Boolean = true,
    )

    data class ProbeReport(
        val profile: FfiDeviceProfile,
        val transportName: String,
        val transportDiagnostics: String,
        val bleAdvertisedUuids: List<String>,
        val exchanges: List<ProbeExchange>,
        val discoveredSdpUuids: List<String> = emptyList(),
    ) {
        fun toMarkdownSection(): String = buildString {
            appendLine("### Transport Diagnostics")
            appendLine("- `$transportDiagnostics`")
            appendLine()
            if (bleAdvertisedUuids.isNotEmpty()) {
                appendLine("### BLE Service UUIDs")
                bleAdvertisedUuids.forEach { appendLine("- ${formatUuidWithChipsetFamily(it)}") }
                appendLine()
            }
            val capabilityLines = decodeCapabilitySummaryLines(
                exchanges = exchanges,
                bleAdvertisedUuids = bleAdvertisedUuids,
                discoveredSdpUuids = discoveredSdpUuids,
            )
            if (capabilityLines.isNotEmpty()) {
                appendLine("### Decoded Capabilities (read-only)")
                capabilityLines.forEach { appendLine("- $it") }
                appendLine()
            }
            // Decoded PEQ shape: a 39-byte block is 5 bands, a 74-byte block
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
                appendLine("_No connected link with a recognized command protocol._")
            } else {
                val responded = exchanges.filter { it.rxHexFrames.isNotEmpty() }
                val silent = exchanges.filter { it.sent && it.rxHexFrames.isEmpty() }.map { it.label }
                if (responded.isEmpty()) {
                    appendLine("_No frames received._")
                } else {
                    appendLine("```")
                    for (ex in responded) {
                        if (ex.sent) appendLine("${ex.label} TX: ${ex.txHex}")
                        for (rx in ex.rxHexFrames) {
                            appendLine("${ex.label} RX: $rx")
                        }
                    }
                    appendLine("```")
                }
                if (silent.isNotEmpty()) {
                    appendLine("No reply: ${silent.joinToString(", ")}")
                }
                val unsent = exchanges.filterNot { it.sent }.map { it.label }
                if (unsent.isNotEmpty()) appendLine("Not sent: ${unsent.joinToString(", ")}")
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

    internal const val CLASSIC_SPP_UUID = "00001101-0000-1000-8000-00805F9B34FB"
    internal const val QUALCOMM_GAIA_RFCOMM_UUID = "00001107-D102-11E1-9B23-00025B00A5A5"
    internal const val QUALCOMM_GAIA_BLE_UUID = "00001100-D102-11E1-9B23-00025B00A5A5"

    private const val CHIPSET_CLASSIC_SPP = "Classic-SPP"
    private const val CHIPSET_QUALCOMM_GAIA_RFCOMM = "Qualcomm-GAIA-RFCOMM"
    private const val CHIPSET_QUALCOMM_GAIA_BLE = "Qualcomm-GAIA-BLE"
    private const val CHIPSET_BLUETRUM_9ECA = "Bluetrum-9ECA"
    private const val CHIPSET_BLUETRUM_8AF0 = "Bluetrum-8AF0"
    private const val CHIPSET_AIROHA_BLE = "Airoha-BLE"
    private const val CHIPSET_JIELI_BLE = "JieLi-BLE"
    private const val CHIPSET_ISSC_BLE = "ISSC-BLE"

    /**
     * Classify a BLE service or Classic SDP UUID into its official Moondrop vendor / transport
     * chipset family, or return `null` when the UUID is generic or unrecognized.
     */
    fun classifyUuidChipsetFamily(uuid: String): String? {
        val normalized = uuid.trim().uppercase()
        if (normalized.isEmpty()) return null
        return when {
            normalized == CLASSIC_SPP_UUID -> CHIPSET_CLASSIC_SPP
            normalized == QUALCOMM_GAIA_RFCOMM_UUID -> CHIPSET_QUALCOMM_GAIA_RFCOMM
            normalized == QUALCOMM_GAIA_BLE_UUID || normalized.startsWith("00001100-D102") ->
                CHIPSET_QUALCOMM_GAIA_BLE
            normalized.startsWith("9ECA0000") -> CHIPSET_BLUETRUM_9ECA
            normalized.startsWith("8AF0B4D0") -> CHIPSET_BLUETRUM_8AF0
            normalized.startsWith("5052494D-2DAB") -> CHIPSET_AIROHA_BLE
            normalized.startsWith("0000AE00") -> CHIPSET_JIELI_BLE
            normalized.startsWith("49535343-") -> CHIPSET_ISSC_BLE
            else -> null
        }
    }

    /**
     * Format a BLE or SDP UUID for Markdown output, appending its detected chipset family when known.
     */
    fun formatUuidWithChipsetFamily(uuid: String): String {
        val family = classifyUuidChipsetFamily(uuid)
        return if (family != null) "`$uuid` (`$family`)" else "`$uuid`"
    }

    /**
     * Return deduplicated chipset / protocol family names detected across BLE and SDP UUIDs,
     * preserving discovery order.
     */
    fun detectChipsetFamilies(
        bleUuids: List<String>,
        sdpUuids: List<String> = emptyList(),
    ): List<String> = (bleUuids + sdpUuids)
        .mapNotNull { classifyUuidChipsetFamily(it) }
        .distinct()

    internal fun isVendorBleUuid(uuid: String): Boolean {
        val family = classifyUuidChipsetFamily(uuid) ?: return false
        return family != CHIPSET_CLASSIC_SPP
    }

    internal fun supportsClassicSppFallback(discoveredSdpUuids: List<String>): Boolean =
        discoveredSdpUuids.any { uuid ->
            val normalized = uuid.trim().uppercase()
            normalized == CLASSIC_SPP_UUID || normalized == QUALCOMM_GAIA_RFCOMM_UUID
        }

    private data class ProbeSpec(
        val label: String,
        val cmdHi: Int,
        val cmdLo: Int,
        val payload: ByteArray = ByteArray(0),
    )

    /**
     * Complete strictly read-only, strictly PII-free GAIA probe table shared across both
     * RFCOMM and BLE paths.
     *
     * SAFETY & PRIVACY INVARIANT:
     * - Zero write opcodes (never `0A 03`, `0A 04`, `0A 06`, `10 04`, `10 2A`, `1C 02`,
     *   `1E 02`, `26 02`, `28 02`, `28 04`, `40 04`).
     * - Zero PII opcodes (never `28 05` Multipoint host list, which leaks raw Bluetooth MAC
     *   addresses and paired phone names).
     */
    private val READ_ONLY_PROBE_SPECS: List<ProbeSpec> = listOf(
        ProbeSpec("BASIC_FEATURES", 0x00, 0x01),
        ProbeSpec("FIRMWARE", 0x00, 0x05),
        ProbeSpec("BATTERY_SINGLE", 0x1A, 0x01, byteArrayOf(0x00)),
        ProbeSpec("BATTERY_LR", 0x1A, 0x01, byteArrayOf(0x01, 0x02)),
        ProbeSpec("BATTERY_LRC", 0x1A, 0x01, byteArrayOf(0x01, 0x02, 0x03)),
        ProbeSpec("ANC_V1", 0x04, 0x01),
        ProbeSpec("ANC_AC", 0x10, 0x03),
        ProbeSpec("ANC_CYCLE", 0x10, 0x29),
        ProbeSpec("ANC_V2", 0x40, 0x03),
        ProbeSpec("GAIN", 0x1E, 0x01),
        ProbeSpec("LED", 0x26, 0x01),
        ProbeSpec("MULTIPOINT", 0x28, 0x01),
        ProbeSpec("MP_POLICY", 0x28, 0x03),
        ProbeSpec("PROMPT_TONES", 0x1C, 0x01),
        ProbeSpec("ACTIVE_EQ_BANK", 0x0A, 0x02),
        ProbeSpec("PEQ_0_4", 0x0A, 0x05, byteArrayOf(0x00, 0x04)),
        ProbeSpec("PEQ_5_9", 0x0A, 0x05, byteArrayOf(0x05, 0x09)),
        ProbeSpec("PEQ_0_9", 0x0A, 0x05, byteArrayOf(0x00, 0x09)),
        // Discovery reads (§2B): don't require a complete BASIC_FEATURES reply.
        ProbeSpec("LHDC", 0x20, 0x05),
        ProbeSpec("LDAC", 0x20, 0x02),
        ProbeSpec("LC3", 0x20, 0x01),
        ProbeSpec("ANC_CYCLE_V2", 0x40, 0x29),
        ProbeSpec("TOUCH_V2_DEFAULT", 0x2C, 0x01),
        ProbeSpec("TOUCH_V2_CURRENT", 0x2C, 0x02),
        ProbeSpec("BATTERY_TYPES", 0x1A, 0x00),
        ProbeSpec("BATTERY_ALL", 0x1A, 0x01),
    )

    internal fun rfcommProbes(): List<ReadOnlyProbe> = READ_ONLY_PROBE_SPECS.map { spec ->
        ReadOnlyProbe(spec.label, rfcommFrame(spec.cmdHi, spec.cmdLo, spec.payload))
    }

    internal fun bleProbes(commandUuid: UUID?) = when (commandUuid) {
        BleGattTransport.GAIA_BLE_COMMAND_UUID -> READ_ONLY_PROBE_SPECS.map { spec ->
            ReadOnlyProbe(spec.label, gaiaBleFrame(spec.cmdHi, spec.cmdLo, spec.payload))
        }
        BleGattTransport.ECA_COMMAND_UUID -> listOf( // PROTOCOL_VECTORS.md §3.1, vector 7
            ReadOnlyProbe("ECA_PING", byteArrayOf(0xA5.toByte(), 1, 1, 0x7F, 1, 0)),
            ReadOnlyProbe("ECA_FIRMWARE", byteArrayOf(0xA5.toByte(), 1, 1, 0x04, 2, 0)),
            ReadOnlyProbe("ECA_AUDIO_SOURCE", byteArrayOf(0xA5.toByte(), 1, 1, 0x01, 3, 0)),
        )
        else -> emptyList()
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
            val hasClassicSpp = supportsClassicSppFallback(discoveredSdpUuids)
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
                            discoveredSdpUuids = discoveredSdpUuids,
                        )
                    } else {
                        ProbeReport(
                            profile = profile,
                            transportName = transport?.kind?.name ?: "NONE",
                            transportDiagnostics = combinedDiag,
                            bleAdvertisedUuids = bleUuids,
                            exchanges = emptyList(),
                            discoveredSdpUuids = discoveredSdpUuids,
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
                discoveredSdpUuids = discoveredSdpUuids,
            )
        }

        val commandUuid = transport.bleCommandUuid
        val probes = when (transport.kind) {
            FfiTransport.CLASSIC_RFCOMM -> rfcommProbes()
            FfiTransport.BLE_GATT -> bleProbes(commandUuid)
        }
        val results = runProbeSweep(transport, probes, commandUuid = commandUuid)
        ProbeReport(
            profile = profile,
            transportName = transport.kind.name,
            transportDiagnostics = transport.diagnosticsSummary,
            bleAdvertisedUuids = bleUuids,
            exchanges = results,
            discoveredSdpUuids = discoveredSdpUuids,
        )
    }

    // §3.1: only a complete 9ECA response with the request's command and sequence can
    // complete a wait. Notifications, malformed frames and unrelated bytes stay raw.
    private fun matchesEcaResponse(tx: ByteArray, rx: ByteArray): Boolean =
        tx.size == 6 && tx[0] == 0xA5.toByte() && tx[1] == 1.toByte() && tx[2] == 1.toByte() &&
            rx.size in 6..20 && rx[0] == tx[0] && rx[1] == tx[1] && rx[2] == 2.toByte() &&
            rx[3] == tx[3] && rx[4] == tx[4] && rx[5].toInt() == rx.size - 6

    internal suspend fun runProbeSweep(
        transport: BluetoothTransport,
        probes: List<ReadOnlyProbe>,
        firstProbeTimeoutMs: Long = 300L,
        probeTimeoutMs: Long = 160L,
        postMatchSettleMs: Long = 25L,
        tailDrainMs: Long = 250L,
        commandUuid: UUID? = transport.bleCommandUuid,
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
        var linkChanged = false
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
            val matchedTarget = when {
                parsed != null -> findCorrelationTargetLocked(payload, parsed)
                commandUuid == BleGattTransport.ECA_COMMAND_UUID -> probes.indices.lastOrNull {
                    sentProbes[it] && matchesEcaResponse(probes[it].payload, payload)
                } ?: -1
                else -> -1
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
                    if (ev.transport != transport.kind) return@collect
                    // Never continue a sweep on a different device or mix two devices' reports.
                    if (ev is TransportEvent.Disconnected || ev is TransportEvent.Connecting ||
                        ev is TransportEvent.Connected
                    ) {
                        synchronized(lock) { linkChanged = true }
                        return@collect
                    }
                    if (ev !is TransportEvent.FrameReceived) return@collect
                    val hex = ev.payload.toSpacedHex()
                    val signalToComplete = synchronized(lock) {
                        if (linkChanged) null else routeFrameLocked(ev.payload, hex)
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
                    if (linkChanged || !transport.isLinkOpen || commandUuid != transport.bleCommandUuid) {
                        linkChanged = true
                        return@synchronized
                    }
                    activeIndex = i
                    sentProbes[i] = true
                    currentProbeSignal = replySignal
                }
                if (!sentProbes[i]) break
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
                    sent = sentProbes[index],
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
                    uuids.any { isVendorBleUuid(it) }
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

    internal fun decodeCapabilitySummaryLines(
        exchanges: List<ProbeExchange>,
        bleAdvertisedUuids: List<String>,
        discoveredSdpUuids: List<String> = emptyList(),
    ): List<String> {
        val lines = mutableListOf<String>()
        val rxFrames = exchanges.asSequence().flatMap { it.rxHexFrames.asSequence() }

        val chipsetFamilies = detectChipsetFamilies(bleAdvertisedUuids, discoveredSdpUuids)
        if (chipsetFamilies.isNotEmpty()) {
            lines.add("Chipset Families: ${chipsetFamilies.joinToString(", ")}")
        }

        rxFrames.mapNotNull(::decodeFirmwareReply).firstOrNull()?.let { fw ->
            lines.add("Firmware: $fw")
        }
        rxFrames.mapNotNull(::decodeBasicFeaturesReply).firstOrNull()?.let { features ->
            lines.add("Basic Features: ${features.joinToString(", ")}")
        }
        rxFrames.mapNotNull(::decodeAncAcReply).firstOrNull()?.let { ancMode ->
            lines.add("ANC Mode: $ancMode")
        }
        rxFrames.mapNotNull(::decodeAncCycleReply).firstOrNull()?.let { ancCycle ->
            lines.add("ANC Cycle: $ancCycle")
        }
        rxFrames.mapNotNull(::decodeGainReply).firstOrNull()?.let { gain ->
            lines.add("Gain: $gain")
        }
        rxFrames.mapNotNull(::decodePromptTonesReply).firstOrNull()?.let { promptTones ->
            lines.add("Prompt Tones: $promptTones")
        }
        rxFrames.mapNotNull(::decodeMultipointReply).firstOrNull()?.let { multipoint ->
            lines.add("Multipoint: $multipoint")
        }
        rxFrames.mapNotNull(::decodeActiveEqBankReply).firstOrNull()?.let { eqBank ->
            lines.add("Active EQ Bank: $eqBank")
        }

        return lines
    }

    internal fun decodeFirmwareReply(rxHex: String): String? {
        val payload = parseGaiaResponsePayload(rxHex, featureId = 0x00, commandId = 0x05) ?: return null
        var end = payload.size
        while (end > 0 && payload[end - 1].toInt() == 0) end--
        if (end == 0) return null
        for (i in 0 until end) {
            val c = payload[i].toInt() and 0xFF
            if (c !in 0x20..0x7E) return null
        }
        val text = String(payload, 0, end, Charsets.US_ASCII).trim()
        return text.ifEmpty { null }
    }

    internal fun decodeBasicFeaturesReply(rxHex: String): List<String>? {
        val payload = parseGaiaResponsePayload(rxHex, featureId = 0x00, commandId = 0x01) ?: return null
        if (payload.isEmpty()) return null
        val ids = mutableListOf<Int>()
        when {
            payload.size >= 3 && payload.size % 2 == 1 -> {
                var i = 1
                while (i + 1 < payload.size) {
                    ids.add(payload[i].toInt() and 0xFF)
                    i += 2
                }
            }
            payload.size % 4 == 0 -> {
                var wordIdx = 0
                while (wordIdx * 4 + 3 < payload.size) {
                    val base = wordIdx * 4
                    val mask = ((payload[base].toInt() and 0xFF) shl 24) or
                        ((payload[base + 1].toInt() and 0xFF) shl 16) or
                        ((payload[base + 2].toInt() and 0xFF) shl 8) or
                        (payload[base + 3].toInt() and 0xFF)
                    for (bit in 0 until 32) {
                        if ((mask and (1 shl bit)) != 0) {
                            val feat = wordIdx * 32 + bit
                            if (feat in 0..0xFF) ids.add(feat)
                        }
                    }
                    wordIdx++
                }
            }
            else -> return null
        }
        if (ids.isEmpty()) return null
        return ids.distinct().map { feat ->
            val name = KNOWN_GAIA_FEATURE_NAMES[feat]
            if (name != null) "0x%02X=%s".format(feat, name) else "0x%02X".format(feat)
        }
    }

    internal fun decodeAncAcReply(rxHex: String): String? {
        val payload = parseGaiaResponsePayload(rxHex, featureId = 0x08, commandId = 0x03) ?: return null
        if (payload.size != 1 && payload.size != 4) return null
        return when (payload[0].toInt() and 0xFF) {
            0x00 -> "Off"
            0x01 -> "ANC On"
            0x02 -> "Transparency"
            0x03 -> "Wind Reduction"
            else -> null
        }
    }

    internal fun decodeAncCycleReply(rxHex: String): String? {
        val payload = parseGaiaResponsePayload(rxHex, featureId = 0x08, commandId = 0x29) ?: return null
        if (payload.size != 5) return null
        val enabled = decodeStrictBool(payload[0]) ?: return null
        val ancOn = decodeStrictBool(payload[1]) ?: return null
        val ancOff = decodeStrictBool(payload[2]) ?: return null
        val transparency = decodeStrictBool(payload[3]) ?: return null
        val flags = "ANC ON=${onOff(ancOn)}, ANC OFF=${onOff(ancOff)}, Transparency=${onOff(transparency)}"
        return if (enabled) "[$flags]" else "Disabled [$flags]"
    }

    internal fun decodeGainReply(rxHex: String): String? {
        val payload = parseGaiaResponsePayload(rxHex, featureId = 0x0F, commandId = 0x01) ?: return null
        if (payload.size != 1) return null
        return when (payload[0].toInt() and 0xFF) {
            0x00 -> "High"
            0x01 -> "Medium"
            0x02 -> "Low"
            else -> null
        }
    }

    internal fun decodePromptTonesReply(rxHex: String): String? {
        val payload = parseGaiaResponsePayload(rxHex, featureId = 0x0E, commandId = 0x01) ?: return null
        if (payload.size != 3) return null
        val enabled = decodeStrictBool(payload[0]) ?: return null
        val level = payload[1].toInt() and 0xFF
        return "${onOff(enabled)} (level $level)"
    }

    internal fun decodeMultipointReply(rxHex: String): String? {
        val payload = parseGaiaResponsePayload(rxHex, featureId = 0x14, commandId = 0x01) ?: return null
        if (payload.size != 1) return null
        val enabled = decodeStrictBool(payload[0]) ?: return null
        return onOff(enabled)
    }

    internal fun decodeActiveEqBankReply(rxHex: String): String? {
        val payload = parseGaiaResponsePayload(rxHex, featureId = 0x05, commandId = 0x02) ?: return null
        if (payload.size != 1) return null
        val bank = payload[0].toInt() and 0xFF
        return if (bank == 0x3F) {
            "0x3F (Custom PEQ)"
        } else {
            "Preset bank 0x%02X".format(bank)
        }
    }

    private fun parseGaiaResponsePayload(
        rxHex: String,
        featureId: Int,
        commandId: Int,
    ): ByteArray? {
        val bytes = parseHexBytes(rxHex) ?: return null
        val parsed = parseGaiaFrame(bytes) ?: return null
        if (parsed.opcode.pduType != 2) return null
        if (parsed.opcode.featureId != featureId || parsed.opcode.commandId != commandId) {
            return null
        }
        val end = parsed.payloadOffset + parsed.payloadLength
        if (parsed.payloadOffset < 0 || end > bytes.size || end < parsed.payloadOffset) return null
        return bytes.copyOfRange(parsed.payloadOffset, end)
    }

    private fun parseHexBytes(hex: String): ByteArray? {
        val trimmed = hex.trim()
        if (trimmed.isEmpty()) return null
        val tokens = trimmed.split(WHITESPACE_REGEX)
        val out = ByteArray(tokens.size)
        for (i in tokens.indices) {
            val value = tokens[i].toIntOrNull(16) ?: return null
            if (value !in 0..0xFF) return null
            out[i] = value.toByte()
        }
        return out
    }

    private fun decodeStrictBool(byte: Byte): Boolean? = when (byte.toInt() and 0xFF) {
        0x00 -> false
        0x01 -> true
        else -> null
    }

    private fun onOff(enabled: Boolean): String = if (enabled) "On" else "Off"

    private val WHITESPACE_REGEX = Regex("\\s+")

    private val KNOWN_GAIA_FEATURE_NAMES: Map<Int, String> = mapOf(
        0x00 to "Basic",
        0x02 to "ANC_V1",
        0x05 to "PEQ",
        0x08 to "ANC",
        0x0D to "Battery",
        0x0E to "PromptTones",
        0x0F to "Gain",
        0x13 to "LED",
        0x14 to "Multipoint",
        0x20 to "ANC_V2",
    )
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

