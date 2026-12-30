package com.jerichofalls.app.bluetooth

import com.jerichofalls.core.FfiDeviceProfile
import com.jerichofalls.core.FfiTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class LightspeedAutoMapperTest {

    private fun runSuspendTest(
        timeoutSeconds: Long = 10L,
        block: suspend CoroutineScope.() -> Unit,
    ) {
        val executor = Executors.newSingleThreadExecutor()
        val dispatcher = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val latch = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>(null)
        val job = scope.launch {
            try {
                block()
            } catch (t: Throwable) {
                failure.set(t)
            } finally {
                latch.countDown()
            }
        }
        try {
            val completed = latch.await(timeoutSeconds, TimeUnit.SECONDS)
            if (!completed) {
                job.cancel()
                throw AssertionError("Test timed out after ${timeoutSeconds}s")
            }
            failure.get()?.let { throw it }
        } finally {
            scope.cancel()
            dispatcher.close()
            executor.shutdownNow()
        }
    }

    private class FakeTransport(
        override val kind: FfiTransport = FfiTransport.CLASSIC_RFCOMM,
        private val rawEvents: MutableSharedFlow<TransportEvent> =
            MutableSharedFlow(replay = 0, extraBufferCapacity = 64),
        eventsOverride: SharedFlow<TransportEvent>? = null,
        override val bleCommandUuid: java.util.UUID? = null,
        private val onSendResult: suspend (
            index: Int,
            frame: ByteArray,
            events: MutableSharedFlow<TransportEvent>,
        ) -> Result<Unit>,
    ) : BluetoothTransport {
        override val isLinkOpen = true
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
    fun lateBasicFeaturesAndFirmwareRepliesRouteBackDuringBatteryLrWindow() = runSuspendTest {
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
    fun tailDrainCapturesLatePeqReplyAndSurfacesBandMapInMarkdown() = runSuspendTest {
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
    fun onSubscriptionBarrierPreventsColdStartProbe0DropAcrossRepeatedRuns() = runSuspendTest {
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
    fun duplicateOpcodeBatteryProbesPresenceAndRouting() = runSuspendTest {
        val rfcomm = LightspeedAutoMapper.rfcommProbes()
        val ble = LightspeedAutoMapper.bleProbes(BleGattTransport.GAIA_BLE_COMMAND_UUID)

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
    fun unmatchedUnsolicitedAndMalformedFramesArePreservedWithoutShortCircuiting() = runSuspendTest {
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
    fun bleGaiaV3AndErrorPduCorrelateAndAllEnvelopesParse() = runSuspendTest {
        val bleFwReply = byteArrayOf(0x00, 0x1D, 0x01, 0x05, 0x31, 0x2E, 0x32)
        val bleBatteryError = byteArrayOf(0x00, 0x1D, 0x1B, 0x81.toByte(), 0x02)
        // RFCOMM 9-byte GAIA V4 (unchecksummed, type=00): FF 04 00 <seq=02> <lenH=00> <lenL=02> 1D 01 05 <2B>
        val rfcommV4FwReply = byteArrayOf(
            0xFF.toByte(), 0x04, 0x00, 0x02, 0x00, 0x02, 0x1D, 0x01, 0x05, 0x41, 0x42,
        )
        val notif = LightspeedAutoMapper.rfcommFrame(0x0A, 0x81, byteArrayOf(0x3F))

        val parsedBleFw = requireNotNull(LightspeedAutoMapper.parseGaiaOpcode(bleFwReply))
        assertEquals(0, parsedBleFw.featureId)
        assertEquals(2, parsedBleFw.pduType)
        assertEquals(5, parsedBleFw.commandId)
        assertTrue(parsedBleFw.isReplyOrError)

        val parsedBleErr = requireNotNull(LightspeedAutoMapper.parseGaiaOpcode(bleBatteryError))
        assertEquals(0x0D, parsedBleErr.featureId)
        assertEquals(3, parsedBleErr.pduType)
        assertEquals(1, parsedBleErr.commandId)
        assertTrue(parsedBleErr.isReplyOrError)

        val parsedV4 = requireNotNull(LightspeedAutoMapper.parseGaiaFrame(rfcommV4FwReply))
        assertEquals(0, parsedV4.opcode.featureId)
        assertEquals(2, parsedV4.opcode.pduType)
        assertEquals(5, parsedV4.opcode.commandId)
        assertEquals(9, parsedV4.payloadOffset)
        assertEquals(2, parsedV4.payloadLength)

        val parsedNotif = requireNotNull(LightspeedAutoMapper.parseGaiaOpcode(notif))
        assertEquals(1, parsedNotif.pduType)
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
    fun sendFailureDoesNotRouteToUnsentProbeAndAllFailedSweepFailsFast() = runSuspendTest {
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
    fun duplicateOpcodePeqShiftedLateRepliesAndIdenticalHeaderReplies() = runSuspendTest {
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
    fun overEarLateBatterySingleAndSlowTwsBatteryRepliesDuringAnc() = runSuspendTest {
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
    fun malformedLengthMismatchedRfcommFrameReturnsNullAndChecksummedV4Parses() = runSuspendTest {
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
        val parsedV4 = requireNotNull(LightspeedAutoMapper.parseGaiaFrame(checksummedV4))
        assertEquals(LightspeedAutoMapper.GaiaOpcode(0, 2, 1), parsedV4.opcode)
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
    fun preSweepUnsolicitedFramePreservedWithoutMarkingProbe0Matched() = runSuspendTest {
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
    fun zeroTimeoutStillCapturesSynchronousProbe0ReplyAcrossRepeatedRuns() = runSuspendTest {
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

    @Test
    fun unmappedLinkGetsAllReadsWithoutHandshakeOrFeatureList() = runSuspendTest {
        val sent = mutableListOf<String>()
        val link = FakeTransport { i, frame, _ ->
            sent.add(frame.toHex())
            // No handshake or BASIC_FEATURES reply. Fail later sends to skip timeouts.
            if (i == 0) Result.success(Unit) else Result.failure(IOException())
        }
        val report = LightspeedAutoMapper.run(FfiDeviceProfile.GOLDEN_AGES2, link, false, null, "Unknown", scope = this)
        assertEquals(LightspeedAutoMapper.rfcommProbes().map { it.payload.toHex() }, sent)
        val text = report.toMarkdownSection()
        assertEquals("No reply: BASIC_FEATURES", text.lines().single { it.startsWith("No reply:") })
        assertTrue(text.contains("Not sent: FIRMWARE"))
    }

    @Test
    fun bleMatchesLate9EcaRepliesByCommandAndSequence() = runSuspendTest {
        assertTrue(LightspeedAutoMapper.bleProbes(null).isEmpty())
        assertTrue(LightspeedAutoMapper.bleProbes(BleGattTransport.GAIA_BLE_RESPONSE_UUID).isEmpty())
        val uuid = BleGattTransport.ECA_COMMAND_UUID
        val probes = LightspeedAutoMapper.bleProbes(uuid)
        assertEquals(
            listOf("A5 01 01 7F 01 00", "A5 01 01 04 02 00", "A5 01 01 01 03 00"),
            probes.map { it.payload.toHex() },
        )
        // Replay vector 7 during the next request, alongside a mismatched sequence.
        val source = byteArrayOf(0xA5.toByte(), 1, 2, 1, 3, 1, 0)
        val wrongSeq = source.copyOf().apply { this[4] = 2 }
        val link = FakeTransport(FfiTransport.BLE_GATT, bleCommandUuid = uuid) { i, _, events ->
            if (i == 1) {
                events.emit(frameEvent(wrongSeq, FfiTransport.BLE_GATT))
                events.emit(frameEvent(source, FfiTransport.BLE_GATT))
                events.emit(TransportEvent.Disconnected(FfiTransport.BLE_GATT, 0))
            }
            Result.success(Unit)
        }
        val replies = LightspeedAutoMapper.runProbeSweep(link, probes.reversed(), 0, 0, 0, 0)
        assertEquals(listOf(source.toHex()), replies[0].rxHexFrames)
        assertEquals(listOf(wrongSeq.toHex()), replies[1].rxHexFrames)
        assertFalse(replies[2].sent)
    }

    /**
     * Test 13 (RFCOMM & BLE probe parity + new live-verified probes):
     * - Both RFCOMM and BLE probe sets expose identical labels in identical order.
     * - AUX_1C is renamed to PROMPT_TONES (`1C 01`) and ACTIVE_EQ_BANK (`0A 02`) is present
     *   in both paths, along with ANC_CYCLE (`10 29`) and MP_POLICY (`28 03`) on BLE.
     * - End-to-end sweeps correlate PROMPT_TONES, ACTIVE_EQ_BANK, ANC_CYCLE, MP_POLICY, and
     *   PEQ_0_4 without opcode cross-talk on both RFCOMM and BLE.
     */
    @Test
    fun rfcommAndBleProbesHaveParityAndCorrelateNewProbes() = runSuspendTest {
        val rfcomm = LightspeedAutoMapper.rfcommProbes()
        val ble = LightspeedAutoMapper.bleProbes(BleGattTransport.GAIA_BLE_COMMAND_UUID)

        assertEquals(rfcomm.map { it.label }, ble.map { it.label })
        assertEquals(26, rfcomm.size)
        val extra = listOf("20 05", "20 02", "20 01", "40 29", "2C 01", "2C 02", "1A 00", "1A 01")
        assertEquals(extra.map { "FF 04 00 00 00 1D $it" }, rfcomm.drop(18).map { it.payload.toHex() })
        assertEquals(extra.map { "00 1D $it" }, ble.drop(18).map { it.payload.toHex() })
        assertFalse("AUX_1C must be renamed to PROMPT_TONES", rfcomm.any { it.label == "AUX_1C" })
        assertFalse("AUX_1C must not exist in BLE probes", ble.any { it.label == "AUX_1C" })

        val rfByLabel = rfcomm.associateBy { it.label }
        val bleByLabel = ble.associateBy { it.label }

        assertEquals("FF 04 00 00 00 1D 10 29", rfByLabel.getValue("ANC_CYCLE").payload.toHex())
        assertEquals("FF 04 00 00 00 1D 28 03", rfByLabel.getValue("MP_POLICY").payload.toHex())
        assertEquals("FF 04 00 00 00 1D 1C 01", rfByLabel.getValue("PROMPT_TONES").payload.toHex())
        assertEquals("FF 04 00 00 00 1D 0A 02", rfByLabel.getValue("ACTIVE_EQ_BANK").payload.toHex())

        assertEquals("00 1D 10 29", bleByLabel.getValue("ANC_CYCLE").payload.toHex())
        assertEquals("00 1D 28 03", bleByLabel.getValue("MP_POLICY").payload.toHex())
        assertEquals("00 1D 1C 01", bleByLabel.getValue("PROMPT_TONES").payload.toHex())
        assertEquals("00 1D 0A 02", bleByLabel.getValue("ACTIVE_EQ_BANK").payload.toHex())

        // RFCOMM sweep: ACTIVE_EQ_BANK (0B 02 3F) never collides with PEQ_0_4 (0B 05 ...).
        val rfSubset = listOf("ANC_CYCLE", "MP_POLICY", "PROMPT_TONES", "ACTIVE_EQ_BANK", "PEQ_0_4")
            .map { rfByLabel.getValue(it) }
        val rfCycleReply = LightspeedAutoMapper.rfcommFrame(0x11, 0x29, byteArrayOf(0x01, 0x01, 0x01, 0x01, 0x00))
        val rfPolicyReply = LightspeedAutoMapper.rfcommFrame(0x29, 0x03, byteArrayOf(0x04))
        val rfPromptReply = LightspeedAutoMapper.rfcommFrame(0x1D, 0x01, byteArrayOf(0x01, 0x32, 0x00))
        val rfEqBankReply = LightspeedAutoMapper.rfcommFrame(0x0B, 0x02, byteArrayOf(0x3F))
        val rfPeqReply = peqReplyFrame(0x00, 0x04, bandCount = 5)

        val rfTransport = fakeTransport { index, _, events ->
            val reply = when (index) {
                0 -> rfCycleReply
                1 -> rfPolicyReply
                2 -> rfPromptReply
                3 -> rfEqBankReply
                else -> rfPeqReply
            }
            assertTrue(events.tryEmit(frameEvent(reply)))
        }
        val rfResult = LightspeedAutoMapper.runProbeSweep(
            transport = rfTransport,
            probes = rfSubset,
            firstProbeTimeoutMs = 30L,
            probeTimeoutMs = 30L,
            postMatchSettleMs = 0L,
            tailDrainMs = 0L,
        ).associateBy { it.label }

        assertEquals(listOf(rfCycleReply.toHex()), rfResult.getValue("ANC_CYCLE").rxHexFrames)
        assertEquals(listOf(rfPolicyReply.toHex()), rfResult.getValue("MP_POLICY").rxHexFrames)
        assertEquals(listOf(rfPromptReply.toHex()), rfResult.getValue("PROMPT_TONES").rxHexFrames)
        assertEquals(listOf(rfEqBankReply.toHex()), rfResult.getValue("ACTIVE_EQ_BANK").rxHexFrames)
        assertEquals(listOf(rfPeqReply.toHex()), rfResult.getValue("PEQ_0_4").rxHexFrames)

        // BLE GAIA sweep parity check.
        val bleSubset = listOf("ANC_CYCLE", "MP_POLICY", "PROMPT_TONES", "ACTIVE_EQ_BANK")
            .map { bleByLabel.getValue(it) }
        val bleCycleReply = LightspeedAutoMapper.gaiaBleFrame(0x11, 0x29, byteArrayOf(0x01, 0x01, 0x00, 0x01, 0x00))
        val blePolicyReply = LightspeedAutoMapper.gaiaBleFrame(0x29, 0x03, byteArrayOf(0x01))
        val blePromptReply = LightspeedAutoMapper.gaiaBleFrame(0x1D, 0x01, byteArrayOf(0x00, 0x00, 0x00))
        val bleEqBankReply = LightspeedAutoMapper.gaiaBleFrame(0x0B, 0x02, byteArrayOf(0x02))

        val bleTransport = fakeTransport(kind = FfiTransport.BLE_GATT) { index, _, events ->
            val reply = when (index) {
                0 -> bleCycleReply
                1 -> blePolicyReply
                2 -> blePromptReply
                else -> bleEqBankReply
            }
            assertTrue(events.tryEmit(frameEvent(reply, FfiTransport.BLE_GATT)))
        }
        val bleResult = LightspeedAutoMapper.runProbeSweep(
            transport = bleTransport,
            probes = bleSubset,
            firstProbeTimeoutMs = 30L,
            probeTimeoutMs = 30L,
            postMatchSettleMs = 0L,
            tailDrainMs = 0L,
        ).associateBy { it.label }

        assertEquals(listOf(bleCycleReply.toHex()), bleResult.getValue("ANC_CYCLE").rxHexFrames)
        assertEquals(listOf(blePolicyReply.toHex()), bleResult.getValue("MP_POLICY").rxHexFrames)
        assertEquals(listOf(blePromptReply.toHex()), bleResult.getValue("PROMPT_TONES").rxHexFrames)
        assertEquals(listOf(bleEqBankReply.toHex()), bleResult.getValue("ACTIVE_EQ_BANK").rxHexFrames)
    }

    /**
     * Test 14 (Fail-closed safety & privacy gate):
     * Verifies ZERO write opcodes and ZERO `28 05` PII opcodes exist in either probe table,
     * and every single probe is a read-only GAIA command (`pduType == 0`) on the strict allowlist.
     */
    @Test
    fun probeTablesContainZeroWriteOpcodesAndZeroPiiOpcodes() {
        val forbiddenWriteAndPiiPairs = setOf(
            0x00 to 0x07, // push notification subscribe (mutates session state)
            0x04 to 0x02, // ANC V1 write
            0x0A to 0x03, // EQ bank select / custom slot activate write
            0x0A to 0x04, // EQ write
            0x0A to 0x06, // PEQ curve write
            0x10 to 0x04, // ANC mode write
            0x10 to 0x2A, // ANC cycle write
            0x1C to 0x02, // Prompt tones write
            0x1E to 0x02, // Gain write
            0x26 to 0x02, // LED write
            0x28 to 0x02, // Multipoint enable write
            0x28 to 0x04, // Multipoint policy write
            0x28 to 0x05, // Multipoint host list (PII: raw Bluetooth MAC & phone name!)
            0x40 to 0x04, // ANC V2 write
        )
        val allowedReadOnlyPairs = setOf(
            0x00 to 0x01,
            0x00 to 0x05,
            0x04 to 0x01,
            0x0A to 0x02,
            0x0A to 0x05,
            0x10 to 0x03,
            0x10 to 0x29,
            0x1A to 0x00,
            0x1A to 0x01,
            0x1C to 0x01,
            0x1E to 0x01,
            0x20 to 0x01,
            0x20 to 0x02,
            0x20 to 0x05,
            0x26 to 0x01,
            0x28 to 0x01,
            0x28 to 0x03,
            0x2C to 0x01,
            0x2C to 0x02,
            0x40 to 0x03,
            0x40 to 0x29,
        )

        val tables = listOf(
            "RFCOMM" to LightspeedAutoMapper.rfcommProbes(),
            "BLE_GAIA" to LightspeedAutoMapper.bleProbes(BleGattTransport.GAIA_BLE_COMMAND_UUID),
        )

        for ((tableName, probes) in tables) {
            for (probe in probes) {
                val parsed = requireNotNull(LightspeedAutoMapper.parseGaiaFrame(probe.payload)) {
                    "$tableName probe ${probe.label} must parse as a valid GAIA frame"
                }
                assertEquals(
                    "$tableName probe ${probe.label} must be a GAIA Command (pduType=0)",
                    0,
                    parsed.opcode.pduType,
                )
                val cmdOffset = parsed.payloadOffset - 2
                val pair = (probe.payload[cmdOffset].toInt() and 0xFF) to
                    (probe.payload[cmdOffset + 1].toInt() and 0xFF)
                assertFalse(
                    "$tableName probe ${probe.label} uses forbidden write/PII opcode $pair",
                    pair in forbiddenWriteAndPiiPairs,
                )
                assertTrue(
                    "$tableName probe ${probe.label} opcode $pair is not in the read-only allowlist",
                    pair in allowedReadOnlyPairs,
                )
            }
        }
    }

    /**
     * Test 15 (Multi-chipset BLE & SDP UUID classification + Classic SPP fallback):
     * Covers all 8 official Moondrop vendor/transport UUID families, generic UUID rejection,
     * BLE vendor matching, Classic SPP / Qualcomm GAIA RFCOMM fallback gating, and Markdown formatting.
     */
    @Test
    fun multiChipsetUuidClassificationAndFallbackDetection() {
        val expectedFamilies = listOf(
            "00001101-0000-1000-8000-00805F9B34FB" to "Classic-SPP",
            "00001107-d102-11e1-9b23-00025b00a5a5" to "Qualcomm-GAIA-RFCOMM",
            "00001100-d102-11e1-9b23-00025b00a5a5" to "Qualcomm-GAIA-BLE",
            "9eca0000-7f3a-4f32-9a38-a91b2c6e0100" to "Bluetrum-9ECA",
            "8AF0B4D0-1234-5678-9ABC-DEF012345678" to "Bluetrum-8AF0",
            "5052494D-2DAB-0141-6972-6F6861424C45" to "Airoha-BLE",
            "0000AE00-0000-1000-8000-00805F9B34FB" to "JieLi-BLE",
            "49535343-FE7D-4AE5-8FA9-9FAFD205E455" to "ISSC-BLE",
        )
        for ((uuid, expectedFamily) in expectedFamilies) {
            assertEquals(
                "Unexpected chipset family for $uuid",
                expectedFamily,
                LightspeedAutoMapper.classifyUuidChipsetFamily("  $uuid  "),
            )
            assertEquals(
                "`$uuid` (`$expectedFamily`)",
                LightspeedAutoMapper.formatUuidWithChipsetFamily(uuid),
            )
        }

        // Standard non-vendor UUIDs and GAIA BLE characteristic UUIDs must not misclassify.
        val genericUuids = listOf(
            "",
            "   ",
            "0000110B-0000-1000-8000-00805F9B34FB", // A2DP Sink
            "0000111E-0000-1000-8000-00805F9B34FB", // HFP
            "0000180F-0000-1000-8000-00805F9B34FB", // Generic Battery Service
            "00001101-D102-11E1-9B23-00025B00A5A5", // GAIA BLE Command char (must not match Classic SPP)
        )
        for (uuid in genericUuids) {
            assertNull("Generic UUID $uuid must return null", LightspeedAutoMapper.classifyUuidChipsetFamily(uuid))
            assertFalse(LightspeedAutoMapper.isVendorBleUuid(uuid))
        }

        // Classic-SPP is excluded from passive BLE vendor matching, while all 7 vendor families match.
        assertFalse(LightspeedAutoMapper.isVendorBleUuid("00001101-0000-1000-8000-00805F9B34FB"))
        for ((uuid, _) in expectedFamilies.drop(1)) {
            assertTrue("Vendor BLE UUID $uuid must match passive scan", LightspeedAutoMapper.isVendorBleUuid(uuid))
        }

        // Classic SPP fallback triggers on Classic-SPP or Qualcomm-GAIA-RFCOMM SDP UUIDs.
        assertTrue(LightspeedAutoMapper.supportsClassicSppFallback(listOf("00001101-0000-1000-8000-00805f9b34fb")))
        assertTrue(LightspeedAutoMapper.supportsClassicSppFallback(listOf("00001107-d102-11e1-9b23-00025b00a5a5")))
        assertFalse(LightspeedAutoMapper.supportsClassicSppFallback(listOf("0000110B-0000-1000-8000-00805F9B34FB")))
        assertFalse(LightspeedAutoMapper.supportsClassicSppFallback(emptyList()))

        // Deduplicated chipset family summary across BLE + SDP.
        val families = LightspeedAutoMapper.detectChipsetFamilies(
            bleUuids = listOf(
                "8AF0B4D0-0001-1000-8000-00805F9B34FB",
                "8AF0B4D0-0002-1000-8000-00805F9B34FB",
                "5052494D-2DAB-0141-6972-6F6861424C45",
            ),
            sdpUuids = listOf(
                "00001101-0000-1000-8000-00805F9B34FB",
                "0000110B-0000-1000-8000-00805F9B34FB",
            ),
        )
        assertEquals(listOf("Bluetrum-8AF0", "Airoha-BLE", "Classic-SPP"), families)
    }

    /**
     * Test 16 (Human-readable Decoded Capabilities Markdown summary on real captured
     * Space Travel 2 `fw 1.6.0` frames + BLE/bitmap variants):
     */
    @Test
    fun decodedCapabilitiesMarkdownRendersLiveSpaceTravel2Fw160Frames() {
        val exchanges = listOf(
            LightspeedAutoMapper.ProbeExchange(
                label = "BASIC_FEATURES",
                txHex = "FF 04 00 00 00 1D 00 01",
                rxHexFrames = listOf(
                    "FF 04 00 15 00 1D 01 01 00 00 02 05 01 08 01 0D 01 0E 01 0F 01 13 01 14 01 20 01 16 01",
                ),
            ),
            LightspeedAutoMapper.ProbeExchange(
                label = "FIRMWARE",
                txHex = "FF 04 00 00 00 1D 00 05",
                rxHexFrames = listOf("FF 04 00 05 00 1D 01 05 31 2E 36 2E 30"),
            ),
            LightspeedAutoMapper.ProbeExchange(
                label = "ANC_AC",
                txHex = "FF 04 00 00 00 1D 10 03",
                rxHexFrames = listOf("FF 04 00 04 00 1D 11 03 01 01 00 00"),
            ),
            LightspeedAutoMapper.ProbeExchange(
                label = "ANC_CYCLE",
                txHex = "FF 04 00 00 00 1D 10 29",
                rxHexFrames = listOf("FF 04 00 05 00 1D 11 29 01 01 00 01 00"),
            ),
            LightspeedAutoMapper.ProbeExchange(
                label = "GAIN",
                txHex = "FF 04 00 00 00 1D 1E 01",
                rxHexFrames = listOf("FF 04 00 01 00 1D 1F 01 01"),
            ),
            LightspeedAutoMapper.ProbeExchange(
                label = "PROMPT_TONES",
                txHex = "FF 04 00 00 00 1D 1C 01",
                rxHexFrames = listOf("FF 04 00 03 00 1D 1D 01 01 32 00"),
            ),
            LightspeedAutoMapper.ProbeExchange(
                label = "MULTIPOINT",
                txHex = "FF 04 00 00 00 1D 28 01",
                rxHexFrames = listOf("FF 04 00 01 00 1D 29 01 01"),
            ),
            LightspeedAutoMapper.ProbeExchange(
                label = "ACTIVE_EQ_BANK",
                txHex = "FF 04 00 00 00 1D 0A 02",
                rxHexFrames = listOf("FF 04 00 01 00 1D 0B 02 3F"),
            ),
            LightspeedAutoMapper.ProbeExchange(
                label = "PEQ_0_4",
                txHex = "FF 04 00 02 00 1D 0A 05 00 04",
                rxHexFrames = listOf(peqReplyFrame(0x00, 0x04, bandCount = 5).toHex()),
            ),
        )

        val report = LightspeedAutoMapper.ProbeReport(
            profile = FfiDeviceProfile.SPACE_TRAVEL2_RFCOMM,
            transportName = FfiTransport.CLASSIC_RFCOMM.name,
            transportDiagnostics = "CLASSIC_RFCOMM (open=true, mode=secure-spp, requestedChannel=1)",
            bleAdvertisedUuids = listOf(
                "8AF0B4D0-1234-5678-9ABC-DEF012345678",
                "00001100-D102-11E1-9B23-00025B00A5A5",
            ),
            exchanges = exchanges,
            discoveredSdpUuids = listOf(
                "00001101-0000-1000-8000-00805F9B34FB",
                "0000110B-0000-1000-8000-00805F9B34FB",
            ),
        )

        val markdown = report.toMarkdownSection()
        assertTrue(markdown.contains("### BLE Service UUIDs"))
        assertTrue(markdown.contains("- `8AF0B4D0-1234-5678-9ABC-DEF012345678` (`Bluetrum-8AF0`)"))
        assertTrue(markdown.contains("- `00001100-D102-11E1-9B23-00025B00A5A5` (`Qualcomm-GAIA-BLE`)"))
        assertTrue(markdown.contains("### Decoded Capabilities (read-only)"))
        assertTrue(markdown.contains("- Chipset Families: Bluetrum-8AF0, Qualcomm-GAIA-BLE, Classic-SPP"))
        assertTrue(markdown.contains("- Firmware: 1.6.0"))
        assertTrue(
            markdown.contains(
                "- Basic Features: 0x00=Basic, 0x05=PEQ, 0x08=ANC, 0x0D=Battery, " +
                    "0x0E=PromptTones, 0x0F=Gain, 0x13=LED, 0x14=Multipoint, 0x20=ANC_V2, 0x16",
            ),
        )
        assertTrue(markdown.contains("- ANC Mode: ANC On"))
        assertTrue(markdown.contains("- ANC Cycle: [ANC ON=On, ANC OFF=Off, Transparency=On]"))
        assertTrue(markdown.contains("- Gain: Medium"))
        assertTrue(markdown.contains("- Prompt Tones: On (level 50)"))
        assertTrue(markdown.contains("- Multipoint: On"))
        assertTrue(markdown.contains("- Active EQ Bank: 0x3F (Custom PEQ)"))
        assertTrue(markdown.contains("### PEQ Band Map (read-only)"))
        assertTrue(markdown.contains("### Lightspeed Probe (TX -> RX)"))

        // Verify remaining decoded enum branches (BLE 4-byte + RFCOMM 8-byte + 32-bit bitmap).
        assertEquals("Off", LightspeedAutoMapper.decodeAncAcReply("00 1D 11 03 00 01 00 00"))
        assertEquals("Transparency", LightspeedAutoMapper.decodeAncAcReply("00 1D 11 03 02"))
        assertEquals("Wind Reduction", LightspeedAutoMapper.decodeAncAcReply("FF 04 00 04 00 1D 11 03 03 01 00 00"))
        assertEquals(
            "Disabled [ANC ON=Off, ANC OFF=On, Transparency=Off]",
            LightspeedAutoMapper.decodeAncCycleReply("00 1D 11 29 00 00 01 00 00"),
        )
        assertEquals("High", LightspeedAutoMapper.decodeGainReply("00 1D 1F 01 00"))
        assertEquals("Low", LightspeedAutoMapper.decodeGainReply("00 1D 1F 01 02"))
        assertEquals("Off (level 0)", LightspeedAutoMapper.decodePromptTonesReply("00 1D 1D 01 00 00 00"))
        assertEquals("Off", LightspeedAutoMapper.decodeMultipointReply("00 1D 29 01 00"))
        assertEquals("Preset bank 0x02", LightspeedAutoMapper.decodeActiveEqBankReply("00 1D 0B 02 02"))

        // 32-bit bitmap BASIC_FEATURES (bits 5=PEQ, 8=ANC, 13=Battery => 0x00002120).
        assertEquals(
            listOf("0x05=PEQ", "0x08=ANC", "0x0D=Battery"),
            LightspeedAutoMapper.decodeBasicFeaturesReply("00 1D 01 01 00 00 21 20"),
        )
    }

    /**
     * Test 17 (Fail-closed capability decoding on error PDUs & malformed frames):
     * Error PDUs (`pduType = 3`), unsolicited notifications (`pduType = 1`), wrong payload lengths,
     * out-of-range wire enums, and invalid hex never throw and never emit bogus decoded lines.
     */
    @Test
    fun capabilityDecodersIgnoreErrorPdusAndMalformedFramesWithoutThrowing() {
        val errorAndMalformedExchanges = listOf(
            LightspeedAutoMapper.ProbeExchange(
                label = "FIRMWARE",
                txHex = "00 1D 00 05",
                rxHexFrames = listOf(
                    "00 1D 01 85 02", // Error PDU
                    "00 1D 01 05 00 00", // NUL-only firmware
                    "00 1D 01 05 FF FE", // Non-ASCII bytes
                ),
            ),
            LightspeedAutoMapper.ProbeExchange(
                label = "BASIC_FEATURES",
                txHex = "00 1D 00 01",
                rxHexFrames = listOf(
                    "00 1D 01 81 02", // Error PDU
                    "00 1D 01 01 00 05", // Even length not a multiple of 4
                ),
            ),
            LightspeedAutoMapper.ProbeExchange(
                label = "ANC_AC",
                txHex = "00 1D 10 03",
                rxHexFrames = listOf(
                    "00 1D 11 83 02", // Error PDU
                    "00 1D 11 03 01 02", // Invalid 2-byte length
                    "00 1D 11 03 09 01 00 00", // Unknown mode byte
                ),
            ),
            LightspeedAutoMapper.ProbeExchange(
                label = "ANC_CYCLE",
                txHex = "00 1D 10 29",
                rxHexFrames = listOf(
                    "00 1D 11 A9 02", // Error PDU (cmd=0x29, pduType=3 => 0x80 | 0x29 = 0xA9)
                    "00 1D 11 29 01 01", // Truncated
                    "00 1D 11 29 01 02 01 01 00", // Non-boolean byte
                ),
            ),
            LightspeedAutoMapper.ProbeExchange(
                label = "GAIN",
                txHex = "00 1D 1E 01",
                rxHexFrames = listOf(
                    "00 1D 1F 81 02", // Error PDU
                    "00 1D 1F 01 03", // Out-of-range gain
                    "00 1D 1F 01 00 01", // Oversized
                ),
            ),
            LightspeedAutoMapper.ProbeExchange(
                label = "PROMPT_TONES",
                txHex = "00 1D 1C 01",
                rxHexFrames = listOf(
                    "00 1D 1D 81 02", // Error PDU
                    "00 1D 1D 01 01 32", // Truncated (2 bytes instead of 3)
                    "00 1D 1D 01 02 32 00", // Non-boolean enabled byte
                ),
            ),
            LightspeedAutoMapper.ProbeExchange(
                label = "MULTIPOINT",
                txHex = "00 1D 28 01",
                rxHexFrames = listOf(
                    "00 1D 29 81 02", // Error PDU
                    "00 1D 29 01 05", // Non-boolean
                ),
            ),
            LightspeedAutoMapper.ProbeExchange(
                label = "ACTIVE_EQ_BANK",
                txHex = "00 1D 0A 02",
                rxHexFrames = listOf(
                    "00 1D 0B 82 02", // Error PDU
                    "00 1D 0A 82 3F", // Unsolicited notification (pduType = 1), not a response
                    "00 1D 0B 02 3F 00", // Wrong length
                    "NOT VALID HEX",
                    "",
                ),
            ),
        )

        val report = LightspeedAutoMapper.ProbeReport(
            profile = FfiDeviceProfile.GOLDEN_AGES2,
            transportName = FfiTransport.BLE_GATT.name,
            transportDiagnostics = "BLE_GATT (open=true)",
            bleAdvertisedUuids = emptyList(),
            exchanges = errorAndMalformedExchanges,
            discoveredSdpUuids = emptyList(),
        )

        val markdown = report.toMarkdownSection()
        assertFalse(
            "Malformed & error-only replies must not produce a Decoded Capabilities section",
            markdown.contains("### Decoded Capabilities (read-only)"),
        )
        assertTrue(markdown.contains("### Lightspeed Probe (TX -> RX)"))
        assertTrue(markdown.contains("ACTIVE_EQ_BANK RX: NOT VALID HEX"))
    }
}
