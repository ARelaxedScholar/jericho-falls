package com.jerichofalls.app

import android.bluetooth.BluetoothAdapter
import com.jerichofalls.app.bluetooth.BluetoothTransport
import com.jerichofalls.app.bluetooth.DeviceMatcher
import com.jerichofalls.app.bluetooth.TransportEvent
import com.jerichofalls.app.ui.AncCycleUiState
import com.jerichofalls.app.ui.BondedDeviceItem
import com.jerichofalls.app.ui.devicePickerActionLabel
import com.jerichofalls.app.ui.formatActiveLayersSummary
import com.jerichofalls.app.ui.formatDashboardStatusLine
import com.jerichofalls.app.ui.toggleAncCycleMode
import com.jerichofalls.core.FfiAncMode
import com.jerichofalls.core.FfiDeviceProfile
import com.jerichofalls.core.FfiTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LiveHardwareFixesTest {

    private class RecordingTransport(
        override val kind: FfiTransport,
        private val latch: CountDownLatch,
        private val throwOnDisconnect: Boolean = false,
    ) : BluetoothTransport {
        val disconnectCalls = AtomicInteger(0)
        override val events = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 8)
        override suspend fun connect(address: String) = Unit
        override suspend fun send(frame: ByteArray) = Result.success(Unit)
        override suspend fun disconnect() {
            disconnectCalls.incrementAndGet()
            latch.countDown()
            if (throwOnDisconnect) {
                throw IllegalStateException("simulated disconnect failure")
            }
        }
    }

    @Test
    fun bluetoothRecoveryAutoSelectsMoondropOnlyOnStateOnAndRespectsCarExclusions() {
        val carScore = DeviceMatcher.scoreDevice(
            "Ford Edge",
            DeviceMatcher.MAJOR_AUDIO_VIDEO,
            DeviceMatcher.DEVICE_CAR_AUDIO,
        )
        val st2Score = DeviceMatcher.scoreDevice(
            "MOONDROP Space Travel 2",
            DeviceMatcher.MAJOR_AUDIO_VIDEO,
            DeviceMatcher.DEVICE_WEARABLE_HEADSET,
        )
        val fordEdge = BondedDeviceItem(
            name = "Ford Edge",
            address = "AA:BB:CC:DD:EE:01",
            isMoondrop = carScore > DeviceMatcher.SCORE_NONE,
            matchScore = carScore,
        )
        val spaceTravel2 = BondedDeviceItem(
            name = "MOONDROP Space Travel 2",
            address = "AA:BB:CC:DD:EE:02",
            isMoondrop = st2Score > DeviceMatcher.SCORE_NONE,
            matchScore = st2Score,
        )

        // STATE_ON selects eligible Moondrop device even when preferred address is poisoned with a car.
        val recovered = selectBluetoothRecoveryTarget(
            bluetoothState = BluetoothAdapter.STATE_ON,
            hasBtPermission = true,
            isConnected = false,
            isConnecting = false,
            bondedDevices = listOf(fordEdge, spaceTravel2),
            preferredAddress = fordEdge.address,
        )
        assertEquals(spaceTravel2.address, recovered?.address)

        // Only excluded car/nav devices -> returns null.
        assertNull(
            selectBluetoothRecoveryTarget(
                bluetoothState = BluetoothAdapter.STATE_ON,
                hasBtPermission = true,
                isConnected = false,
                isConnecting = false,
                bondedDevices = listOf(fordEdge),
                preferredAddress = fordEdge.address,
            ),
        )

        // Non-STATE_ON transitions never trigger reconnect.
        for (nonOnState in listOf(
            BluetoothAdapter.STATE_OFF,
            BluetoothAdapter.STATE_TURNING_ON,
            BluetoothAdapter.STATE_TURNING_OFF,
        )) {
            assertNull(
                selectBluetoothRecoveryTarget(
                    bluetoothState = nonOnState,
                    hasBtPermission = true,
                    isConnected = false,
                    isConnecting = false,
                    bondedDevices = listOf(spaceTravel2),
                    preferredAddress = spaceTravel2.address,
                ),
            )
        }

        // Missing permission, already connected, or connecting suppresses duplicate reconnects.
        assertNull(
            selectBluetoothRecoveryTarget(
                bluetoothState = BluetoothAdapter.STATE_ON,
                hasBtPermission = false,
                isConnected = false,
                isConnecting = false,
                bondedDevices = listOf(spaceTravel2),
                preferredAddress = spaceTravel2.address,
            ),
        )
        assertNull(
            selectBluetoothRecoveryTarget(
                bluetoothState = BluetoothAdapter.STATE_ON,
                hasBtPermission = true,
                isConnected = true,
                isConnecting = false,
                bondedDevices = listOf(spaceTravel2),
                preferredAddress = spaceTravel2.address,
            ),
        )
        assertNull(
            selectBluetoothRecoveryTarget(
                bluetoothState = BluetoothAdapter.STATE_ON,
                hasBtPermission = true,
                isConnected = false,
                isConnecting = true,
                bondedDevices = listOf(spaceTravel2),
                preferredAddress = spaceTravel2.address,
            ),
        )
    }

    @Test
    fun teardownTransportsRunsEvenAfterParentCompositionScopeIsCancelled() {
        val parentScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        parentScope.cancel()

        val latch = CountDownLatch(2)
        val rfcomm = RecordingTransport(FfiTransport.CLASSIC_RFCOMM, latch, throwOnDisconnect = true)
        val ble = RecordingTransport(FfiTransport.BLE_GATT, latch, throwOnDisconnect = false)

        val teardownJob = teardownTransportsAsync(rfcomm, ble)
        val completed = CountDownLatch(1)
        teardownJob.invokeOnCompletion { completed.countDown() }
        assertTrue("Expected both transports to disconnect cleanly", latch.await(3, TimeUnit.SECONDS))
        assertTrue("Expected teardown job to complete", completed.await(3, TimeUnit.SECONDS))
        assertEquals(1, rfcomm.disconnectCalls.get())
        assertEquals(1, ble.disconnectCalls.get())
        assertFalse(teardownJob.isCancelled)
    }

    @Test
    fun pagerSettleTriggersOnlyWhenIdleWithNonZeroOffset() {
        assertTrue(shouldSettlePager(isScrollInProgress = false, currentPageOffsetFraction = 0.15f))
        assertTrue(shouldSettlePager(isScrollInProgress = false, currentPageOffsetFraction = -0.18f))
        assertFalse(shouldSettlePager(isScrollInProgress = false, currentPageOffsetFraction = 0f))
        assertFalse(shouldSettlePager(isScrollInProgress = true, currentPageOffsetFraction = 0.15f))
        assertFalse(shouldSettlePager(isScrollInProgress = true, currentPageOffsetFraction = 0f))
    }

    @Test
    fun peqActiveLayersSummaryReflectsTenBandAndFiveBandModes() {
        assertEquals(
            "10-Band PEQ",
            formatActiveLayersSummary(use10BandMode = true, listenerName = null, iso226Enabled = false),
        )
        assertEquals(
            "10-Band PEQ + Alex + ISO 226",
            formatActiveLayersSummary(use10BandMode = true, listenerName = "Alex", iso226Enabled = true),
        )
        assertEquals(
            "5-Band PEQ + ISO 226",
            formatActiveLayersSummary(use10BandMode = false, listenerName = null, iso226Enabled = true),
        )
    }

    @Test
    fun dashboardStatusLineIsCompactAndSwitcherShowsConnectedForActiveDevice() {
        assertEquals(
            "CONNECTED · FW 1.6.0",
            formatDashboardStatusLine(
                isConnected = true,
                firmwareVersion = "1.6.0",
                isAudioOnly = false,
                softwareDspEnabled = false,
                connectionStatus = "Connected",
            ),
        )
        assertEquals(
            "CONNECTED",
            formatDashboardStatusLine(
                isConnected = true,
                firmwareVersion = null,
                isAudioOnly = false,
                softwareDspEnabled = false,
                connectionStatus = "Connected",
            ),
        )
        assertEquals("Connected", devicePickerActionLabel(isConnecting = false, isCurrentConnected = true))
        assertEquals("Connect", devicePickerActionLabel(isConnecting = false, isCurrentConnected = false))
        assertEquals("Connecting…", devicePickerActionLabel(isConnecting = true, isCurrentConnected = true))
    }

    @Test
    fun ancCycleToggleEnforcesAtLeastTwoModesEnabled() {
        val allThree = AncCycleUiState(ancOn = true, ancOff = true, transparency = true)
        val withoutOff = toggleAncCycleMode(allThree, FfiAncMode.OFF)
        assertEquals(AncCycleUiState(ancOn = true, ancOff = false, transparency = true), withoutOff)

        // With 2 enabled, disabling another is blocked so touch-hold always cycles between >= 2 modes.
        val twoOnly = AncCycleUiState(ancOn = true, ancOff = false, transparency = true)
        assertNull(toggleAncCycleMode(twoOnly, FfiAncMode.ANC_ON))
        assertNull(toggleAncCycleMode(twoOnly, FfiAncMode.TRANSPARENCY))
        // Re-enabling the third mode always succeeds.
        assertEquals(allThree, toggleAncCycleMode(twoOnly, FfiAncMode.OFF))

        // Unsupported WindReduction mode returns null.
        assertNull(toggleAncCycleMode(allThree, FfiAncMode.WIND_REDUCTION))
    }

    @Test
    fun pushSubscriptionFeaturesAndPeqReadbackSyncRulesAreDeterministic() {
        assertEquals(
            listOf<UByte>(0x08u, 0x0Du, 0x0Eu, 0x0Fu, 0x14u),
            subscriptionFeaturesForProfile(FfiDeviceProfile.SPACE_TRAVEL2_RFCOMM),
        )
        assertEquals(
            listOf<UByte>(0x08u, 0x0Du, 0x0Eu, 0x0Fu, 0x14u),
            subscriptionFeaturesForProfile(FfiDeviceProfile.EDGE),
        )
        assertEquals(
            listOf<UByte>(0x0Du, 0x0Eu, 0x0Fu, 0x14u),
            subscriptionFeaturesForProfile(FfiDeviceProfile.EVO2),
        )
        assertTrue(subscriptionFeaturesForProfile(FfiDeviceProfile.GOLDEN_AGES2).isEmpty())

        // Connect-time readback syncs hardware PEQ unless Phone Software DSP is active.
        assertTrue(
            shouldApplyHardwarePeqReadback(
                pendingConnectSync = true,
                hasExistingProfile = true,
                msSinceLastLocalWrite = 100L,
                softwareDspEnabled = false,
            ),
        )
        assertFalse(
            shouldApplyHardwarePeqReadback(
                pendingConnectSync = true,
                hasExistingProfile = true,
                msSinceLastLocalWrite = 5_000L,
                softwareDspEnabled = true,
            ),
        )
        // Immediate verification echo right after our own write does not clobber local editor state.
        assertFalse(
            shouldApplyHardwarePeqReadback(
                pendingConnectSync = false,
                hasExistingProfile = true,
                msSinceLastLocalWrite = 300L,
                softwareDspEnabled = false,
            ),
        )
        // External/unsolicited readback well after any local write syncs cleanly.
        assertTrue(
            shouldApplyHardwarePeqReadback(
                pendingConnectSync = false,
                hasExistingProfile = true,
                msSinceLastLocalWrite = 2_000L,
                softwareDspEnabled = false,
            ),
        )
    }
}
