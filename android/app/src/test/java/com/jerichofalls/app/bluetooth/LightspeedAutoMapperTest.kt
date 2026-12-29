package com.jerichofalls.app.bluetooth

import com.jerichofalls.core.FfiDeviceProfile
import com.jerichofalls.core.FfiTransport
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class LightspeedAutoMapperTest {

    private class FakeTransport(
        override val kind: FfiTransport = FfiTransport.CLASSIC_RFCOMM,
        private val rawEvents: MutableSharedFlow<TransportEvent> =
            MutableSharedFlow(replay = 0, extraBufferCapacity = 64),
        eventsOverride: SharedFlow<TransportEvent>? = null,
        private val onSendResult: suspend (
            index: Int,
            frame: ByteArray,
            events: MutableSharedFlow<TransportEvent>,
        ) -> Result<Unit>,
    ) : BluetoothTransport {
        override val events: SharedFlow<TransportEvent> = eventsOverride ?: rawEvents
        private var sendCount = 0

        override suspend fun connect(address: String) = Unit

        override suspend fun send(frame: ByteArray): Result<Unit> {
            val idx = sendCount++
            return onSendResult(idx, frame, rawEvents)
        }

        override suspend fun disconnect() = Unit
    }

    private fun fakeTransport(
        kind: FfiTransport = FfiTransport.CLASSIC_RFCOMM,
        onSend: suspend (index: Int, frame: ByteArray, events: MutableSharedFlow<TransportEvent>) -> Unit,
    ): FakeTransport = FakeTransport(kind = kind) { index, frame, events ->
        onSend(index, frame, events)
        Result.success(Unit)
    }

    private fun ByteArray.toHex(): String =
        joinToString(" ") { b -> "%02X".format(b.toInt() and 0xFF) }

    private fun frameEvent(
        payload: ByteArray,
        kind: FfiTransport = FfiTransport.CLASSIC_RFCOMM,
    ): TransportEvent.FrameReceived = TransportEvent.FrameReceived(kind, payload)

    private fun peqReplyFrame(startBand: Int, endBand: Int, bandCount: Int = 5): ByteArray {
        val block = ByteArray(4 + bandCount * 7).apply {
            this[0] = startBand.toByte()
            this[1] = endBand.toByte()
            this[2] = 0x00
            this[3] = 0x00
        }
        return LightspeedAutoMapper.rfcommFrame(0x0B, 0x05, block)
    }

    /**
     * Test 1 (Issue #20 reproducer):
     * BASIC_FEATURES (01 01) and FIRMWARE (01 05) replies arrive late during BATTERY_LR's window
     * while all battery probes are silent -> routed back to BASIC_FEATURES and FIRMWARE;
     * BATTERY_SINGLE, BATTERY_LR, BATTERY_LRC remain empty.
     */
    @Test
    fun lateBasicFeaturesAndFirmwareRepliesRouteBackDuringBatteryLrWindow() = runBlocking {
        val probes = listOf(
            LightspeedAutoMapper.ReadOnlyProbe("BASIC_FEATURES", LightspeedAutoMapper.rfcommFrame(0x00, 0x01)),
            LightspeedAutoMapper.ReadOnlyProbe("FIRMWARE", LightspeedAutoMapper.rfcommFrame(0x00, 0x05)),
            LightspeedAutoMapper.ReadOnlyProbe("BATTERY_SINGLE", LightspeedAutoMapper.rfcommFrame(0x1A, 0x01, byteArrayOf(0x00))),
            LightspeedAutoMapper.ReadOnlyProbe("BATTERY_LR", LightspeedAutoMapper.rfcommFrame(0x1A, 0x01, byteArrayOf(0x01, 0x02))),
            LightspeedAutoMapper.ReadOnlyProbe("BATTERY_LRC", LightspeedAutoMapper.rfcommFrame(0x1A, 0x01, byteArrayOf(0x01, 0x02, 0x03))),
        )

        val basicFeaturesReply = LightspeedAutoMapper.rfcommFrame(0x01, 0x01, byteArrayOf(0x01, 0x02))
        val firmwareReply = LightspeedAutoMapper.rfcommFrame(0x01, 0x05, "1.6.0".toByteArray())

        val transport = fakeTransport { index, _, events ->
            // Index 3 is BATTERY_LR: deterministically emit delayed BASIC_FEATURES and FIRMWARE replies.
            if (index == 3) {
                assertTrue(events.tryEmit(frameEvent(basicFeaturesReply)))
                assertTrue(events.tryEmit(frameEvent(firmwareReply)))
            }
        }

        val exchanges = LightspeedAutoMapper.runProbeSweep(
            transport = transport,
            probes = probes,
            firstProbeTimeoutMs = 15L,
            probeTimeoutMs = 15L,
            postMatchSettleMs = 0L,
            tailDrainMs = 10L,
        )

        val byLabel = exchanges.associateBy { it.label }
        assertEquals(listOf(basicFeaturesReply.toHex()), byLabel.getValue("BASIC_FEATURES").rxHexFrames)
        assertEquals(listOf(firmwareReply.toHex()), byLabel.getValue("FIRMWARE").rxHexFrames)
        assertTrue(byLabel.getValue("BATTERY_SINGLE").rxHexFrames.isEmpty())
        assertTrue(byLabel.getValue("BATTERY_LR").rxHexFrames.isEmpty())
        assertTrue(byLabel.getValue("BATTERY_LRC").rxHexFrames.isEmpty())
    }

    /**
     * Test 2 (final tail drain):
     * PEQ_0_9 reply (0B 05, 74-byte 10-band block) arrives after PEQ_0_9's per-probe timeout
     * during tail drain -> routed to PEQ_0_9 and surfaced in ProbeReport.toMarkdownSection().
     */
    @Test
    fun tailDrainCapturesLatePeqReplyAndSurfacesBandMapInMarkdown() = runBlocking {
        val probes = listOf(
            LightspeedAutoMapper.ReadOnlyProbe("PEQ_0_9", LightspeedAutoMapper.rfcommFrame(0x0A, 0x05, byteArrayOf(0x00, 0x09))),
        )

        val peqReply = peqReplyFrame(startBand = 0x00, endBand = 0x09, bandCount = 10)

        val transport = fakeTransport { index, _, events ->
            if (index == 0) {
                // Arrive strictly after firstProbeTimeoutMs (35ms) and well within tailDrainMs (300ms).
                launch {
                    delay(75L)
                    events.emit(frameEvent(peqReply))
                }
            }
        }

        val exchanges = LightspeedAutoMapper.runProbeSweep(
            transport = transport,
            probes = probes,
            firstProbeTimeoutMs = 35L,
            probeTimeoutMs = 35L,
            postMatchSettleMs = 0L,
            tailDrainMs = 300L,
        )

        assertEquals(1, exchanges.size)
        assertEquals("PEQ_0_9", exchanges[0].label)
        assertEquals(listOf(peqReply.toHex()), exchanges[0].rxHexFrames)

        val report = LightspeedAutoMapper.ProbeReport(
            profile = FfiDeviceProfile.SPACE_TRAVEL2,
            transportName = FfiTransport.CLASSIC_RFCOMM.name,
            transportDiagnostics = "RFCOMM OK",
            bleAdvertisedUuids = emptyList(),
            exchanges = exchanges,
        )
        val markdown = report.toMarkdownSection()
        assertTrue(markdown.contains("### PEQ Band Map (read-only)"))
        assertTrue(markdown.contains("PEQ_0_9: 74-byte block, header 00..09 -> 10 bands"))
        assertTrue(markdown.contains("Highest band count reported by hardware: **10**."))
    }

    /**
     * Test 3 (onSubscription barrier):
     * Fake BluetoothTransport emits a synchronous reply inside send() on a zero-replay
     * MutableSharedFlow for probe 0 -> probe 0 reply is never dropped across repeated runs.
     */
    @Test
    fun onSubscriptionBarrierPreventsColdStartProbe0DropAcrossRepeatedRuns() = runBlocking {
        val probes = listOf(
            LightspeedAutoMapper.ReadOnlyProbe("BASIC_FEATURES", LightspeedAutoMapper.rfcommFrame(0x00, 0x01)),
        )
        val reply = LightspeedAutoMapper.rfcommFrame(0x01, 0x01, byteArrayOf(0xAA.toByte()))
        val expectedHex = reply.toHex()

        repeat(40) { iteration ->
            val transport = fakeTransport { index, _, events ->
                if (index == 0) {
                    assertEquals(
                        "Collector must be subscribed before probe 0 send (iteration $iteration)",
                        1,
                        events.subscriptionCount.value,
                    )
                    assertTrue(events.tryEmit(frameEvent(reply)))
                }
            }

            val exchanges = LightspeedAutoMapper.runProbeSweep(
                transport = transport,
                probes = probes,
                firstProbeTimeoutMs = 40L,
                probeTimeoutMs = 20L,
                postMatchSettleMs = 0L,
                tailDrainMs = 0L,
            )

            assertEquals(
                "Probe 0 reply dropped on iteration $iteration",
                listOf(expectedHex),
                exchanges[0].rxHexFrames,
            )
        }
    }

    /**
     * Test 4 (duplicate-opcode battery probes):
     * - BATTERY_SINGLE (1A 01 00) is present in both RFCOMM and BLE probe lists with exact bytes
     *   before BATTERY_LR and BATTERY_LRC.
     * - When BATTERY_SINGLE is silent, BATTERY_LR replies in-window, and BATTERY_LRC replies late
     *   during the next probe, each reply lands on its own probe and BATTERY_SINGLE stays empty.
     * - Over-ear BATTERY_SINGLE reply (1B 01 00 5A) attaches to BATTERY_SINGLE.
     */
    @Test
    fun duplicateOpcodeBatteryProbesPresenceAndRouting() = runBlocking {
        val rfcomm = LightspeedAutoMapper.rfcommProbes()
        val ble = LightspeedAutoMapper.probesFor(FfiDeviceProfile.GOLDEN_AGES2)

        val rfSingleIdx = rfcomm.indexOfFirst { it.label == "BATTERY_SINGLE" }
        val rfLrIdx = rfcomm.indexOfFirst { it.label == "BATTERY_LR" }
        val rfLrcIdx = rfcomm.indexOfFirst { it.label == "BATTERY_LRC" }
        assertTrue(rfSingleIdx >= 0)
        assertTrue(rfSingleIdx < rfLrIdx && rfLrIdx < rfLrcIdx)
        assertEquals("FF 04 00 01 00 1D 1A 01 00", rfcomm[rfSingleIdx].payload.toHex())

        val bleSingleIdx = ble.indexOfFirst { it.label == "BATTERY_SINGLE" }
        val bleLrIdx = ble.indexOfFirst { it.label == "BATTERY_LR" }
        val bleLrcIdx = ble.indexOfFirst { it.label == "BATTERY_LRC" }
        assertTrue(bleSingleIdx >= 0)
        assertTrue(bleSingleIdx < bleLrIdx && bleLrIdx < bleLrcIdx)
        assertEquals("00 1D 1A 01 00", ble[bleSingleIdx].payload.toHex())

        val subset = listOf(
            LightspeedAutoMapper.ReadOnlyProbe("BATTERY_SINGLE", LightspeedAutoMapper.rfcommFrame(0x1A, 0x01, byteArrayOf(0x00))),
            LightspeedAutoMapper.ReadOnlyProbe("BATTERY_LR", LightspeedAutoMapper.rfcommFrame(0x1A, 0x01, byteArrayOf(0x01, 0x02))),
            LightspeedAutoMapper.ReadOnlyProbe("BATTERY_LRC", LightspeedAutoMapper.rfcommFrame(0x1A, 0x01, byteArrayOf(0x01, 0x02, 0x03))),
            LightspeedAutoMapper.ReadOnlyProbe("ANC_V1", LightspeedAutoMapper.rfcommFrame(0x04, 0x01)),
        )

        val lrReply = LightspeedAutoMapper.rfcommFrame(0x1B, 0x01, byteArrayOf(0x01, 0x50, 0x02, 0x55))
        val lrcReply = LightspeedAutoMapper.rfcommFrame(0x1B, 0x01, byteArrayOf(0x01, 0x50, 0x02, 0x55, 0x03, 0x64))
        val ancReply = LightspeedAutoMapper.rfcommFrame(0x05, 0x01, byteArrayOf(0x01))

        val twsTransport = fakeTransport { index, _, events ->
            when (index) {
                // BATTERY_SINGLE silent
                1 -> assertTrue(events.tryEmit(frameEvent(lrReply))) // BATTERY_LR replies in-window
                // BATTERY_LRC silent during its own window
                3 -> {
                    // BATTERY_LRC late reply arrives during ANC_V1's window, then ANC_V1 replies.
                    assertTrue(events.tryEmit(frameEvent(lrcReply)))
                    assertTrue(events.tryEmit(frameEvent(ancReply)))
                }
            }
        }

        val twsExchanges = LightspeedAutoMapper.runProbeSweep(
            transport = twsTransport,
            probes = subset,
            firstProbeTimeoutMs = 15L,
            probeTimeoutMs = 30L,
            postMatchSettleMs = 0L,
            tailDrainMs = 10L,
        ).associateBy { it.label }

        assertTrue(twsExchanges.getValue("BATTERY_SINGLE").rxHexFrames.isEmpty())
        assertEquals(listOf(lrReply.toHex()), twsExchanges.getValue("BATTERY_LR").rxHexFrames)
        assertEquals(listOf(lrcReply.toHex()), twsExchanges.getValue("BATTERY_LRC").rxHexFrames)
        assertEquals(listOf(ancReply.toHex()), twsExchanges.getValue("ANC_V1").rxHexFrames)

        // Over-ear headphone: responds to BATTERY_SINGLE with 1B 01 00 5A (90% single battery).
        val overEarReply = LightspeedAutoMapper.rfcommFrame(0x1B, 0x01, byteArrayOf(0x00, 0x5A))
        val overEarTransport = fakeTransport { index, _, events ->
            if (index == 0) {
                assertTrue(events.tryEmit(frameEvent(overEarReply)))
            }
        }

        val overEarExchanges = LightspeedAutoMapper.runProbeSweep(
            transport = overEarTransport,
            probes = subset.take(3),
            firstProbeTimeoutMs = 30L,
            probeTimeoutMs = 15L,
            postMatchSettleMs = 0L,
            tailDrainMs = 10L,
        ).associateBy { it.label }

        assertEquals(listOf(overEarReply.toHex()), overEarExchanges.getValue("BATTERY_SINGLE").rxHexFrames)
        assertTrue(overEarExchanges.getValue("BATTERY_LR").rxHexFrames.isEmpty())
        assertTrue(overEarExchanges.getValue("BATTERY_LRC").rxHexFrames.isEmpty())
    }

    /**
     * Test 5 (zero dropped unmatched/unsolicited/malformed frames):
     * Unsolicited notification (0A 81 3F), unknown-opcode response (31 09 01), and raw non-GAIA
     * bytes (DE AD BE EF) are preserved verbatim without short-circuiting the active probe's
     * wait for its real reply.
     */
    @Test
    fun unmatchedUnsolicitedAndMalformedFramesArePreservedWithoutShortCircuiting() = runBlocking {
        val probes = listOf(
            LightspeedAutoMapper.ReadOnlyProbe("BASIC_FEATURES", LightspeedAutoMapper.rfcommFrame(0x00, 0x01)),
        )

        val unsolicitedNotification = LightspeedAutoMapper.rfcommFrame(0x0A, 0x81, byteArrayOf(0x3F))
        val unknownOpcodeResponse = LightspeedAutoMapper.rfcommFrame(0x31, 0x09, byteArrayOf(0x01))
        val rawNonGaia = byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte())
        val realReply = LightspeedAutoMapper.rfcommFrame(0x01, 0x01, byteArrayOf(0x07))

        val transport = fakeTransport { index, _, events ->
            if (index == 0) {
                assertTrue(events.tryEmit(frameEvent(unsolicitedNotification)))
                assertTrue(events.tryEmit(frameEvent(unknownOpcodeResponse)))
                assertTrue(events.tryEmit(frameEvent(rawNonGaia)))
                // Real reply arrives later; if any of the 3 unmatched frames completed
                // currentProbeSignal early, this reply would be missed (postMatchSettleMs = 0, tailDrainMs = 0).
                launch {
                    delay(40L)
                    events.emit(frameEvent(realReply))
                }
            }
        }

        val exchanges = LightspeedAutoMapper.runProbeSweep(
            transport = transport,
            probes = probes,
            firstProbeTimeoutMs = 400L,
            probeTimeoutMs = 100L,
            postMatchSettleMs = 0L,
            tailDrainMs = 0L,
        )

        assertEquals(
            listOf(
                unsolicitedNotification.toHex(),
                unknownOpcodeResponse.toHex(),
                rawNonGaia.toHex(),
                realReply.toHex(),
            ),
            exchanges[0].rxHexFrames,
        )
    }

    /**
     * Test 6 (BLE GAIA V3 4-byte frames & Error PDU pduType = 3):
     * 00 1D 01 05 ... and 00 1D 1B 81 02 correlate to FIRMWARE and BATTERY_SINGLE.
     * Also validates GAIA opcode parsing across RFCOMM 8-byte, RFCOMM 9-byte V4 (unchecksummed),
     * and BLE 4-byte frames.
     */
    @Test
    fun bleGaiaV3AndErrorPduCorrelateAndAllEnvelopesParse() = runBlocking {
        val bleFwReply = byteArrayOf(0x00, 0x1D, 0x01, 0x05, 0x31, 0x2E, 0x32)
        val bleBatteryError = byteArrayOf(0x00, 0x1D, 0x1B, 0x81.toByte(), 0x02)
        // RFCOMM 9-byte GAIA V4 (unchecksummed, type=00): FF 04 00 <seq=02> <lenH=00> <lenL=02> 1D 01 05 <2B>
        val rfcommV4FwReply = byteArrayOf(
            0xFF.toByte(), 0x04, 0x00, 0x02, 0x00, 0x02, 0x1D, 0x01, 0x05, 0x41, 0x42,
        )
        val notif = LightspeedAutoMapper.rfcommFrame(0x0A, 0x81, byteArrayOf(0x3F))

        val parsedBleFw = LightspeedAutoMapper.parseGaiaOpcode(bleFwReply)
        assertNotNull(parsedBleFw)
        assertEquals(0, parsedBleFw!!.featureId)
        assertEquals(2, parsedBleFw.pduType)
        assertEquals(5, parsedBleFw.commandId)
        assertTrue(parsedBleFw.isReplyOrError)

        val parsedBleErr = LightspeedAutoMapper.parseGaiaOpcode(bleBatteryError)
        assertNotNull(parsedBleErr)
        assertEquals(0x0D, parsedBleErr!!.featureId)
        assertEquals(3, parsedBleErr.pduType)
        assertEquals(1, parsedBleErr.commandId)
        assertTrue(parsedBleErr.isReplyOrError)

        val parsedV4 = LightspeedAutoMapper.parseGaiaFrame(rfcommV4FwReply)
        assertNotNull(parsedV4)
        assertEquals(0, parsedV4!!.opcode.featureId)
        assertEquals(2, parsedV4.opcode.pduType)
        assertEquals(5, parsedV4.opcode.commandId)
        assertEquals(9, parsedV4.payloadOffset)
        assertEquals(2, parsedV4.payloadLength)

        val parsedNotif = LightspeedAutoMapper.parseGaiaOpcode(notif)
        assertNotNull(parsedNotif)
        assertEquals(1, parsedNotif!!.pduType)
        assertFalse(parsedNotif.isReplyOrError)

        assertNull(LightspeedAutoMapper.parseGaiaOpcode(byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte())))

        // End-to-end BLE sweep with late FIRMWARE response and Error PDU for BATTERY_SINGLE.
        val probes = listOf(
            LightspeedAutoMapper.ReadOnlyProbe("FIRMWARE", LightspeedAutoMapper.gaiaBleFrame(0x00, 0x05)),
            LightspeedAutoMapper.ReadOnlyProbe("BATTERY_SINGLE", LightspeedAutoMapper.gaiaBleFrame(0x1A, 0x01, byteArrayOf(0x00))),
        )

        val transport = fakeTransport(kind = FfiTransport.BLE_GATT) { index, _, events ->
            if (index == 1) {
                assertTrue(events.tryEmit(frameEvent(bleFwReply, FfiTransport.BLE_GATT)))
                assertTrue(events.tryEmit(frameEvent(bleBatteryError, FfiTransport.BLE_GATT)))
            }
        }

        val exchanges = LightspeedAutoMapper.runProbeSweep(
            transport = transport,
            probes = probes,
            firstProbeTimeoutMs = 15L,
            probeTimeoutMs = 40L,
            postMatchSettleMs = 0L,
            tailDrainMs = 10L,
        ).associateBy { it.label }

        assertEquals(listOf(bleFwReply.toHex()), exchanges.getValue("FIRMWARE").rxHexFrames)
        assertEquals(listOf(bleBatteryError.toHex()), exchanges.getValue("BATTERY_SINGLE").rxHexFrames)
    }

    /**
     * Test 7 (send failure handling):
     * - When BATTERY_LRC send() returns Result.failure, a late BATTERY_LR reply must NOT route
     *   to unsent BATTERY_LRC; it routes to BATTERY_LR while BATTERY_LRC stays empty.
     * - When every probe send() fails, the sweep finishes rapidly without sleeping per-probe or
     *   tail drain timeouts.
     */
    @Test
    fun sendFailureDoesNotRouteToUnsentProbeAndAllFailedSweepFailsFast() = runBlocking {
        val probes = listOf(
            LightspeedAutoMapper.ReadOnlyProbe("BATTERY_SINGLE", LightspeedAutoMapper.rfcommFrame(0x1A, 0x01, byteArrayOf(0x00))),
            LightspeedAutoMapper.ReadOnlyProbe("BATTERY_LR", LightspeedAutoMapper.rfcommFrame(0x1A, 0x01, byteArrayOf(0x01, 0x02))),
            LightspeedAutoMapper.ReadOnlyProbe("BATTERY_LRC", LightspeedAutoMapper.rfcommFrame(0x1A, 0x01, byteArrayOf(0x01, 0x02, 0x03))),
            LightspeedAutoMapper.ReadOnlyProbe("ANC_V1", LightspeedAutoMapper.rfcommFrame(0x04, 0x01)),
        )
        val lrReply = LightspeedAutoMapper.rfcommFrame(0x1B, 0x01, byteArrayOf(0x01, 0x50, 0x02, 0x55))
        val ancReply = LightspeedAutoMapper.rfcommFrame(0x05, 0x01, byteArrayOf(0x01))

        val partialFailureTransport = FakeTransport { index, _, events ->
            when (index) {
                2 -> Result.failure(IOException("BATTERY_LRC send failed"))
                3 -> {
                    assertTrue(events.tryEmit(frameEvent(lrReply)))
                    assertTrue(events.tryEmit(frameEvent(ancReply)))
                    Result.success(Unit)
                }
                else -> Result.success(Unit)
            }
        }

        val partialExchanges = LightspeedAutoMapper.runProbeSweep(
            transport = partialFailureTransport,
            probes = probes,
            firstProbeTimeoutMs = 15L,
            probeTimeoutMs = 15L,
            postMatchSettleMs = 0L,
            tailDrainMs = 10L,
        ).associateBy { it.label }

        assertTrue(partialExchanges.getValue("BATTERY_SINGLE").rxHexFrames.isEmpty())
        assertEquals(listOf(lrReply.toHex()), partialExchanges.getValue("BATTERY_LR").rxHexFrames)
        assertTrue(partialExchanges.getValue("BATTERY_LRC").rxHexFrames.isEmpty())
        assertEquals(listOf(ancReply.toHex()), partialExchanges.getValue("ANC_V1").rxHexFrames)

        // All-failed sends must fail fast without waiting per-probe or tailDrainMs timeouts.
        val allFailTransport = FakeTransport { _, _, _ ->
            Result.failure(IOException("link dead"))
        }
        val startNs = System.nanoTime()
        val failedExchanges = LightspeedAutoMapper.runProbeSweep(
            transport = allFailTransport,
            probes = probes,
            firstProbeTimeoutMs = 2_000L,
            probeTimeoutMs = 2_000L,
            postMatchSettleMs = 500L,
            tailDrainMs = 2_000L,
        )
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("Expected all-failed sweep to finish fast, took ${elapsedMs}ms", elapsedMs < 500L)
        assertEquals(probes.size, failedExchanges.size)
        assertTrue(failedExchanges.all { it.rxHexFrames.isEmpty() })
    }

    /**
     * Test 8 (duplicate-opcode PEQ correlation):
     * - Shifted/late PEQ replies (00 04, 05 09, 00 09) route to their exact probes without
     *   short-circuiting the active probe.
     * - Edge/EVO2 identical-header (00 04) in-window replies route cleanly to each of the 3 probes.
     */
    @Test
    fun duplicateOpcodePeqShiftedLateRepliesAndIdenticalHeaderReplies() = runBlocking {
        val peqAndAncProbes = listOf(
            LightspeedAutoMapper.ReadOnlyProbe("PEQ_0_4", LightspeedAutoMapper.rfcommFrame(0x0A, 0x05, byteArrayOf(0x00, 0x04))),
            LightspeedAutoMapper.ReadOnlyProbe("PEQ_5_9", LightspeedAutoMapper.rfcommFrame(0x0A, 0x05, byteArrayOf(0x05, 0x09))),
            LightspeedAutoMapper.ReadOnlyProbe("PEQ_0_9", LightspeedAutoMapper.rfcommFrame(0x0A, 0x05, byteArrayOf(0x00, 0x09))),
            LightspeedAutoMapper.ReadOnlyProbe("ANC_V1", LightspeedAutoMapper.rfcommFrame(0x04, 0x01)),
        )

        val reply04 = peqReplyFrame(0x00, 0x04, bandCount = 5)
        val reply59 = peqReplyFrame(0x05, 0x09, bandCount = 5)
        val reply09 = peqReplyFrame(0x00, 0x09, bandCount = 10)
        val ancReply = LightspeedAutoMapper.rfcommFrame(0x05, 0x01, byteArrayOf(0x02))

        val shiftedTransport = fakeTransport { index, _, events ->
            if (index == 3) {
                // Out-of-order late replies for all three PEQ probes during ANC_V1.
                assertTrue(events.tryEmit(frameEvent(reply09)))
                assertTrue(events.tryEmit(frameEvent(reply04)))
                assertTrue(events.tryEmit(frameEvent(reply59)))
                // Delayed ANC_V1 reply proves none of the PEQ replies short-circuited ANC_V1.
                launch {
                    delay(40L)
                    events.emit(frameEvent(ancReply))
                }
            }
        }

        val shiftedExchanges = LightspeedAutoMapper.runProbeSweep(
            transport = shiftedTransport,
            probes = peqAndAncProbes,
            firstProbeTimeoutMs = 15L,
            probeTimeoutMs = 400L,
            postMatchSettleMs = 0L,
            tailDrainMs = 0L,
        ).associateBy { it.label }

        assertEquals(listOf(reply04.toHex()), shiftedExchanges.getValue("PEQ_0_4").rxHexFrames)
        assertEquals(listOf(reply59.toHex()), shiftedExchanges.getValue("PEQ_5_9").rxHexFrames)
        assertEquals(listOf(reply09.toHex()), shiftedExchanges.getValue("PEQ_0_9").rxHexFrames)
        assertEquals(listOf(ancReply.toHex()), shiftedExchanges.getValue("ANC_V1").rxHexFrames)

        // Edge/EVO2 identical-header (00 04) in-window replies for all 3 PEQ probes.
        val peqOnly = peqAndAncProbes.take(3)
        val identicalHeaderReply = peqReplyFrame(0x00, 0x04, bandCount = 5)
        val identicalTransport = fakeTransport { _, _, events ->
            assertTrue(events.tryEmit(frameEvent(identicalHeaderReply)))
        }

        val identicalExchanges = LightspeedAutoMapper.runProbeSweep(
            transport = identicalTransport,
            probes = peqOnly,
            firstProbeTimeoutMs = 30L,
            probeTimeoutMs = 30L,
            postMatchSettleMs = 0L,
            tailDrainMs = 0L,
        ).associateBy { it.label }

        assertEquals(listOf(identicalHeaderReply.toHex()), identicalExchanges.getValue("PEQ_0_4").rxHexFrames)
        assertEquals(listOf(identicalHeaderReply.toHex()), identicalExchanges.getValue("PEQ_5_9").rxHexFrames)
        assertEquals(listOf(identicalHeaderReply.toHex()), identicalExchanges.getValue("PEQ_0_9").rxHexFrames)
    }

    /**
     * Test 9 (payload-tag battery correlation):
     * - Over-ear late BATTERY_SINGLE (1B 01 00 5A) arriving during BATTERY_LR routes to BATTERY_SINGLE.
     * - Slow TWS BATTERY_LR (01 50 02 55) and BATTERY_LRC (01 50 02 55 03 64) both arriving
     *   during ANC_V1 never swap, and BATTERY_SINGLE stays empty.
     */
    @Test
    fun overEarLateBatterySingleAndSlowTwsBatteryRepliesDuringAnc() = runBlocking {
        val batteryProbes = listOf(
            LightspeedAutoMapper.ReadOnlyProbe("BATTERY_SINGLE", LightspeedAutoMapper.rfcommFrame(0x1A, 0x01, byteArrayOf(0x00))),
            LightspeedAutoMapper.ReadOnlyProbe("BATTERY_LR", LightspeedAutoMapper.rfcommFrame(0x1A, 0x01, byteArrayOf(0x01, 0x02))),
            LightspeedAutoMapper.ReadOnlyProbe("BATTERY_LRC", LightspeedAutoMapper.rfcommFrame(0x1A, 0x01, byteArrayOf(0x01, 0x02, 0x03))),
            LightspeedAutoMapper.ReadOnlyProbe("ANC_V1", LightspeedAutoMapper.rfcommFrame(0x04, 0x01)),
        )

        val singleReply = LightspeedAutoMapper.rfcommFrame(0x1B, 0x01, byteArrayOf(0x00, 0x5A))
        val overEarTransport = fakeTransport { index, _, events ->
            if (index == 1) {
                // Late BATTERY_SINGLE reply arrives during BATTERY_LR's window.
                assertTrue(events.tryEmit(frameEvent(singleReply)))
            }
        }

        val overEarExchanges = LightspeedAutoMapper.runProbeSweep(
            transport = overEarTransport,
            probes = batteryProbes.take(3),
            firstProbeTimeoutMs = 15L,
            probeTimeoutMs = 15L,
            postMatchSettleMs = 0L,
            tailDrainMs = 10L,
        ).associateBy { it.label }

        assertEquals(listOf(singleReply.toHex()), overEarExchanges.getValue("BATTERY_SINGLE").rxHexFrames)
        assertTrue(overEarExchanges.getValue("BATTERY_LR").rxHexFrames.isEmpty())
        assertTrue(overEarExchanges.getValue("BATTERY_LRC").rxHexFrames.isEmpty())

        // Slow TWS: both BATTERY_LR and BATTERY_LRC arrive late during ANC_V1.
        val lrReply = LightspeedAutoMapper.rfcommFrame(0x1B, 0x01, byteArrayOf(0x01, 0x50, 0x02, 0x55))
        val lrcReply = LightspeedAutoMapper.rfcommFrame(0x1B, 0x01, byteArrayOf(0x01, 0x50, 0x02, 0x55, 0x03, 0x64))
        val ancReply = LightspeedAutoMapper.rfcommFrame(0x05, 0x01, byteArrayOf(0x01))

        val slowTwsTransport = fakeTransport { index, _, events ->
            if (index == 3) {
                assertTrue(events.tryEmit(frameEvent(lrReply)))
                assertTrue(events.tryEmit(frameEvent(lrcReply)))
                assertTrue(events.tryEmit(frameEvent(ancReply)))
            }
        }

        val slowTwsExchanges = LightspeedAutoMapper.runProbeSweep(
            transport = slowTwsTransport,
            probes = batteryProbes,
            firstProbeTimeoutMs = 15L,
            probeTimeoutMs = 20L,
            postMatchSettleMs = 0L,
            tailDrainMs = 10L,
        ).associateBy { it.label }

        assertTrue(slowTwsExchanges.getValue("BATTERY_SINGLE").rxHexFrames.isEmpty())
        assertEquals(listOf(lrReply.toHex()), slowTwsExchanges.getValue("BATTERY_LR").rxHexFrames)
        assertEquals(listOf(lrcReply.toHex()), slowTwsExchanges.getValue("BATTERY_LRC").rxHexFrames)
        assertEquals(listOf(ancReply.toHex()), slowTwsExchanges.getValue("ANC_V1").rxHexFrames)
    }

    /**
     * Test 10 (strict RFCOMM length validation & checksummed 9-byte GAIA V4):
     * - Malformed length-mismatched RFCOMM frame FF 04 00 50 00 1D 01 01 returns null from
     *   parseGaiaOpcode, is preserved verbatim, and does NOT short-circuit BASIC_FEATURES.
     * - Checksummed 9-byte GAIA V4 frame [FF, 04, 01, 02, 00, 1D, 1D, 01, 01, <29B>, <chk>]
     *   (size 39) decodes to GaiaOpcode(0, 2, 1) with payloadOffset=9 and payloadLength=29.
     */
    @Test
    fun malformedLengthMismatchedRfcommFrameReturnsNullAndChecksummedV4Parses() = runBlocking {
        val malformedFrame = byteArrayOf(
            0xFF.toByte(), 0x04, 0x00, 0x50, 0x00, 0x1D, 0x01, 0x01,
        )
        assertNull(LightspeedAutoMapper.parseGaiaOpcode(malformedFrame))
        assertNull(LightspeedAutoMapper.parseGaiaFrame(malformedFrame))

        val checksummedV4 = ByteArray(39).apply {
            this[0] = 0xFF.toByte()
            this[1] = 0x04
            this[2] = 0x01 // checksum flag set
            this[3] = 0x02
            this[4] = 0x00
            this[5] = 0x1D // len9 = 29
            this[6] = 0x1D
            this[7] = 0x01
            this[8] = 0x01
            for (i in 9 until 38) this[i] = (i - 9).toByte()
            this[38] = 0x5A // checksum byte
        }
        val parsedV4 = LightspeedAutoMapper.parseGaiaFrame(checksummedV4)
        assertNotNull(parsedV4)
        assertEquals(LightspeedAutoMapper.GaiaOpcode(0, 2, 1), parsedV4!!.opcode)
        assertEquals(9, parsedV4.payloadOffset)
        assertEquals(29, parsedV4.payloadLength)
        assertEquals(
            LightspeedAutoMapper.GaiaOpcode(0, 2, 1),
            LightspeedAutoMapper.parseGaiaOpcode(checksummedV4),
        )

        val probes = listOf(
            LightspeedAutoMapper.ReadOnlyProbe("BASIC_FEATURES", LightspeedAutoMapper.rfcommFrame(0x00, 0x01)),
        )
        val realReply = LightspeedAutoMapper.rfcommFrame(0x01, 0x01, byteArrayOf(0x01, 0x02))
        val transport = fakeTransport { index, _, events ->
            if (index == 0) {
                assertTrue(events.tryEmit(frameEvent(malformedFrame)))
                launch {
                    delay(40L)
                    events.emit(frameEvent(realReply))
                }
            }
        }

        val exchanges = LightspeedAutoMapper.runProbeSweep(
            transport = transport,
            probes = probes,
            firstProbeTimeoutMs = 400L,
            probeTimeoutMs = 50L,
            postMatchSettleMs = 0L,
            tailDrainMs = 0L,
        )

        assertEquals(
            listOf(malformedFrame.toHex(), realReply.toHex()),
            exchanges[0].rxHexFrames,
        )
    }

    /**
     * Test 11 (pre-sweep unsolicited frame preservation):
     * An unsolicited frame emitted right after onSubscription before probe 0 send() is preserved
     * in exchanges[0].rxHexFrames and does not falsely mark probe 0 matched.
     */
    @Test
    fun preSweepUnsolicitedFramePreservedWithoutMarkingProbe0Matched() = runBlocking {
        val probes = listOf(
            LightspeedAutoMapper.ReadOnlyProbe("BASIC_FEATURES", LightspeedAutoMapper.rfcommFrame(0x00, 0x01)),
        )
        // Even if the pre-sweep frame has BASIC_FEATURES' reply opcode, no probe has been sent yet.
        val preSweepFrame = LightspeedAutoMapper.rfcommFrame(0x01, 0x01, byteArrayOf(0x99.toByte()))
        val realReply = LightspeedAutoMapper.rfcommFrame(0x01, 0x01, byteArrayOf(0x01, 0x02))

        val rawEvents = MutableSharedFlow<TransportEvent>(replay = 0, extraBufferCapacity = 64)
        val eventsWithPreSweep = rawEvents.onSubscription {
            emit(frameEvent(preSweepFrame))
        }
        val transport = FakeTransport(
            rawEvents = rawEvents,
            eventsOverride = eventsWithPreSweep,
        ) { index, _, events ->
            if (index == 0) {
                launch {
                    delay(40L)
                    events.emit(frameEvent(realReply))
                }
            }
            Result.success(Unit)
        }

        val exchanges = LightspeedAutoMapper.runProbeSweep(
            transport = transport,
            probes = probes,
            firstProbeTimeoutMs = 400L,
            probeTimeoutMs = 50L,
            postMatchSettleMs = 0L,
            tailDrainMs = 0L,
        )

        assertEquals(
            listOf(preSweepFrame.toHex(), realReply.toHex()),
            exchanges[0].rxHexFrames,
        )
    }

    /**
     * Test 12 (zero-timeout buffered frame preservation):
     * Zero-timeout (0L, 0L, 0L, 0L) synchronous tryEmit inside send() still captures probe 0's
     * reply across repeated runs.
     */
    @Test
    fun zeroTimeoutStillCapturesSynchronousProbe0ReplyAcrossRepeatedRuns() = runBlocking {
        val probes = listOf(
            LightspeedAutoMapper.ReadOnlyProbe("BASIC_FEATURES", LightspeedAutoMapper.rfcommFrame(0x00, 0x01)),
        )
        val reply = LightspeedAutoMapper.rfcommFrame(0x01, 0x01, byteArrayOf(0x55))
        val expectedHex = reply.toHex()

        repeat(40) { iteration ->
            val transport = fakeTransport { index, _, events ->
                if (index == 0) {
                    assertTrue(events.tryEmit(frameEvent(reply)))
                }
            }

            val exchanges = LightspeedAutoMapper.runProbeSweep(
                transport = transport,
                probes = probes,
                firstProbeTimeoutMs = 0L,
                probeTimeoutMs = 0L,
                postMatchSettleMs = 0L,
                tailDrainMs = 0L,
            )

            assertEquals(
                "Zero-timeout sweep dropped probe 0 reply on iteration $iteration",
                listOf(expectedHex),
                exchanges[0].rxHexFrames,
            )
        }
    }
}
