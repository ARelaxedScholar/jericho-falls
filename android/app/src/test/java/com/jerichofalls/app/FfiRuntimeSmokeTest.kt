package com.jerichofalls.app

import com.jerichofalls.app.audio.AndroidSoftwareDspEngine
import com.jerichofalls.app.system.UpdateChecker
import com.jerichofalls.core.DeviceSession
import com.jerichofalls.core.FfiAncMode
import com.jerichofalls.core.FfiDeviceProfile
import com.jerichofalls.core.FfiFilterType
import com.jerichofalls.core.FfiPeqBand
import com.jerichofalls.core.FfiPeqProfile
import com.jerichofalls.core.FfiProtocolEvent
import com.jerichofalls.core.FfiSessionInput
import com.jerichofalls.core.FfiTransport
import com.jerichofalls.core.computePeqResponseDb
import com.jerichofalls.core.decryptVaultSnapshotJson
import com.jerichofalls.core.deriveRelayCredentials
import com.jerichofalls.core.encryptVaultSnapshotJson
import com.jerichofalls.core.jerichoCoreVersion
import com.jerichofalls.core.mergeVaultSnapshotsJson
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic JVM + live JNI smoke test executed in CI before any APK/Release
 * is published.
 *
 * Loading `libjericho_ffi.so` via JNA triggers UniFFI's full API checksum gate,
 * making a `UniFFI API checksum mismatch` startup crash impossible to ship.
 */
class FfiRuntimeSmokeTest {

    @Test
    fun uniffiChecksumsAndAllDeviceSessionsBootCleanly() {
        assertTrue(jerichoCoreVersion().isNotBlank())

        val st2 = DeviceSession(FfiDeviceProfile.SPACE_TRAVEL2_RFCOMM, 1u)
        assertTrue(st2.encodeQueryBattery().isNotEmpty())
        assertTrue(st2.encodeSetAncMode(FfiAncMode.ANC_ON).isNotEmpty())

        val pudding = DeviceSession(FfiDeviceProfile.PUDDING, 1u)
        assertTrue(pudding.encodeQueryBattery().isNotEmpty())
        assertTrue(pudding.encodeQueryLed().isNotEmpty())
        assertTrue(pudding.encodeSetLed(true).isNotEmpty())

        val ga2 = DeviceSession(FfiDeviceProfile.GOLDEN_AGES2, 1u)
        assertTrue(ga2.encodeQueryBattery().isNotEmpty())
        assertTrue(ga2.encodeQuerySupportedFeatures().isNotEmpty())
        assertTrue(ga2.encodeQueryFirmware().isNotEmpty())
        assertTrue(ga2.encodeQueryAncMode().isNotEmpty())
        assertTrue(ga2.encodeQueryMultipoint().isNotEmpty())
        assertTrue(ga2.encodeSetMultipoint(true).isNotEmpty())
        assertTrue(ga2.encodeSetAncMode(FfiAncMode.TRANSPARENCY).isNotEmpty())
        ga2.step(FfiSessionInput.HandshakeVerified(FfiTransport.BLE_GATT))
        val ga2Peq = ga2.encodeApplyCompositeEq()
        assertEquals(3, ga2Peq.frames.size)
        assertEquals(43, ga2Peq.frames[1].size)
        val ga2FwOutcome = ga2.decodeAndApplyFrame(
            byteArrayOf(0x00, 0x1D, 0x01, 0x05, 0x31, 0x2E, 0x32, 0x2E, 0x30),
        )
        assertEquals(
            FfiProtocolEvent.FirmwareVersion("1.2.0"),
            ga2FwOutcome.event,
        )

        val edge = DeviceSession(FfiDeviceProfile.EDGE, 1u)
        assertTrue(edge.encodeQueryBattery().isNotEmpty())
        assertTrue(edge.encodeSetAncMode(FfiAncMode.ANC_ON).isNotEmpty())
        val edgeBatteryFrame = byteArrayOf(
            0xFF.toByte(), 0x04, 0x00, 0x02, 0x00, 0x1D, 0x1B, 0x01, 0x00, 0x5A,
        )
        edge.onFrameReceived(edgeBatteryFrame)
        assertEquals(
            com.jerichofalls.core.FfiBudBattery.Percentage(90u),
            edge.currentState().leftBattery,
        )

        val evo2 = DeviceSession(FfiDeviceProfile.EVO2, 1u)
        assertEquals(10u.toUByte(), evo2.currentState().peqBandCap)
        assertTrue(evo2.encodeQueryBattery().isNotEmpty())
        assertTrue(evo2.encodeQueryFirmware().isNotEmpty())
        assertTrue(evo2.encodeQueryGain().isNotEmpty())
        assertTrue(evo2.encodeQueryMultipoint().isNotEmpty())
        evo2.step(FfiSessionInput.HandshakeVerified(FfiTransport.CLASSIC_RFCOMM))
        val evo2Peq = evo2.encodeApplyCompositeEq()
        assertEquals(3, evo2Peq.frames.size)
        assertEquals(8 + 74, evo2Peq.frames[1].size)
        val evo2BatteryFrame = byteArrayOf(
            0xFF.toByte(), 0x04, 0x00, 0x04, 0x00, 0x1D, 0x1B, 0x01, 0x01, 0x28, 0x02, 0x32,
        )
        evo2.onFrameReceived(evo2BatteryFrame)
        assertEquals(
            com.jerichofalls.core.FfiBudBattery.Percentage(40u),
            evo2.currentState().leftBattery,
        )
        assertEquals(
            com.jerichofalls.core.FfiBudBattery.Percentage(50u),
            evo2.currentState().rightBattery,
        )
    }

    @Test
    fun mirageUsesPuddingAncAndTenBandPeq() {
        val profile = inferProfileFromDeviceName("MOONDROP MIRAGE")
        assertEquals(FfiDeviceProfile.PUDDING, profile)
        assertEquals(profile, inferProfileFromDeviceName("md-tws-063"))
        assertNotEquals(profile, inferProfileFromDeviceName("Mitsubishi Mirage"))
        assertNotEquals(profile, inferProfileFromDeviceName("MD-TWS-0630"))

        val session = DeviceSession(profile, 1u)
        assertEquals(10u.toUByte(), session.currentState().peqBandCap)
        assertArrayEquals(
            byteArrayOf(0xFF.toByte(), 0x04, 0x00, 0x00, 0x00, 0x1D, 0x40, 0x03),
            session.encodeQueryAncMode(),
        )
        session.step(FfiSessionInput.HandshakeVerified(FfiTransport.CLASSIC_RFCOMM))
        val frames = session.encodeApplyCompositeEq().frames
        assertEquals(3, frames.size)
        assertEquals(8 + 74, frames[1].size)
        assertArrayEquals(byteArrayOf(0x0A, 0x05, 0x00, 0x09), frames[2].copyOfRange(6, 10))
    }

    @Test
    fun peqResponseAndRelayCredentialsWorkAcrossJni() {
        val profile = FfiPeqProfile(
            preampDb = -2.0f,
            bands = listOf(
                FfiPeqBand(FfiFilterType.PEAKING, 1000u, 3.0f, 1.0f),
            ),
        )
        val freqs = listOf(100.0, 1000.0, 10_000.0)
        val resp = computePeqResponseDb(profile, freqs)
        assertEquals(3, resp.size)
        assertTrue(resp[1] > resp[0])

        val creds = deriveRelayCredentials(ByteArray(32) { 0x42 })
        assertEquals(64, creds.vaultId.length)
        assertEquals(64, creds.authToken.length)

        val masterKey = ByteArray(32) { 0x11 }
        val nonce = ByteArray(24) { 0x22 }
        val emptySnapshot =
            """{"schema_version":1,"peq_presets":{},"listener_profiles":{},"agents":{},"listening_stats":{"buckets":{}}}"""
        val blob = encryptVaultSnapshotJson(masterKey, nonce, emptySnapshot)
        assertTrue(blob.size >= 4096)
        val decrypted = decryptVaultSnapshotJson(masterKey, blob)
        val merged = mergeVaultSnapshotsJson(emptySnapshot, decrypted)
        assertTrue(merged.contains("\"schema_version\":1"))
    }

    @Test
    fun softwareDspPreampIsAlwaysAttenuationOnlyWithAutoHeadroom() {
        // Positive preamp is clamped to <= 0 dB and offset by max positive band boost.
        assertEquals(
            -6.0f,
            AndroidSoftwareDspEngine.computeSafePreampDb(6.0f, listOf(6.0f, -3.0f, 2.0f)),
            1e-4f,
        )
        // Cut-only EQ with positive requested preamp clamps to 0 dB (never boosts).
        assertEquals(
            0.0f,
            AndroidSoftwareDspEngine.computeSafePreampDb(4.0f, listOf(-4.0f, -2.0f)),
            1e-4f,
        )
        // Deeper user attenuation is preserved without double-attenuating.
        assertEquals(
            -10.0f,
            AndroidSoftwareDspEngine.computeSafePreampDb(-10.0f, listOf(5.0f)),
            1e-4f,
        )
        // Non-finite inputs never produce NaN or positive gain.
        assertEquals(
            -12.0f,
            AndroidSoftwareDspEngine.computeSafePreampDb(Float.NaN, listOf(20.0f, Float.POSITIVE_INFINITY)),
            1e-4f,
        )
    }

    @Test
    fun updateCheckerSemverComparisonIsDeterministic() {
        assertTrue(UpdateChecker.isNewerVersion("0.1.0", "v0.1.1-alpha"))
        assertTrue(UpdateChecker.isNewerVersion("0.1.1-alpha", "v0.1.1"))
        assertTrue(UpdateChecker.isNewerVersion("0.1.1-alpha", "v0.1.2-alpha"))
        assertFalse(UpdateChecker.isNewerVersion("0.1.2-alpha", "v0.1.2-alpha"))
        assertFalse(UpdateChecker.isNewerVersion("0.2.0", "v0.1.9"))
    }
}
