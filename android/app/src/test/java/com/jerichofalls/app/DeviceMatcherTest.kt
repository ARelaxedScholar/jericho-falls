package com.jerichofalls.app

import com.jerichofalls.app.bluetooth.DeviceMatcher
import com.jerichofalls.app.ui.BondedDeviceItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceMatcherTest {

    @Test
    fun rejectsNavigationCarAndGpsDevicesThatShareModelSubstrings() {
        val nonMoondropCases = listOf(
            Triple("Garmin Edge 1040", 0x0700 /* WEARABLE */, 0x0704),
            Triple("Garmin Edge 530", DeviceMatcher.MAJOR_UNCATEGORIZED, DeviceMatcher.MAJOR_UNCATEGORIZED),
            Triple("Edge 830", 0x0100 /* COMPUTER */, 0x0100),
            Triple("Ford Edge", DeviceMatcher.MAJOR_AUDIO_VIDEO, DeviceMatcher.DEVICE_CAR_AUDIO),
            Triple("Ford Edge", DeviceMatcher.MAJOR_AUDIO_VIDEO, 0x0408 /* HANDSFREE */),
            Triple("Edge Navigation", DeviceMatcher.MAJOR_AUDIO_VIDEO, 0x0408),
            Triple("Car Navigation", DeviceMatcher.MAJOR_AUDIO_VIDEO, DeviceMatcher.DEVICE_CAR_AUDIO),
            Triple("My Navigation", DeviceMatcher.MAJOR_AUDIO_VIDEO, 0x0408),
            Triple("Robin's Car", DeviceMatcher.MAJOR_AUDIO_VIDEO, DeviceMatcher.DEVICE_CAR_AUDIO),
            Triple("Alice GPS", DeviceMatcher.MAJOR_UNCATEGORIZED, DeviceMatcher.MAJOR_UNCATEGORIZED),
            Triple("Moto Edge 40", 0x0200 /* PHONE */, 0x020C),
            Triple("Galaxy S7 Edge", 0x0200 /* PHONE */, 0x020C),
            Triple("Knowledge Base Speaker", DeviceMatcher.MAJOR_AUDIO_VIDEO, 0x0414),
            Triple("EDGE", DeviceMatcher.MAJOR_AUDIO_VIDEO, DeviceMatcher.DEVICE_CAR_AUDIO),
        )

        for ((name, major, deviceClass) in nonMoondropCases) {
            assertFalse(
                "Expected '$name' (major=0x${major.toString(16)}, class=0x${deviceClass.toString(16)}) to be rejected",
                DeviceMatcher.isLikelyMoondrop(name, major, deviceClass),
            )
        }
    }

    @Test
    fun matchesRealMoondropTwsAndHeadphones() {
        assertEquals(
            DeviceMatcher.SCORE_EXPLICIT_BRAND,
            DeviceMatcher.scoreDevice(
                "MOONDROP Space Travel 2",
                DeviceMatcher.MAJOR_AUDIO_VIDEO,
                DeviceMatcher.DEVICE_WEARABLE_HEADSET,
            ),
        )
        assertEquals(
            DeviceMatcher.SCORE_EXPLICIT_BRAND,
            DeviceMatcher.scoreDevice(
                "MOONDROP EDGE",
                DeviceMatcher.MAJOR_AUDIO_VIDEO,
                DeviceMatcher.DEVICE_HEADPHONES,
            ),
        )
        assertEquals(
            DeviceMatcher.SCORE_EXPLICIT_BRAND,
            DeviceMatcher.scoreDevice(
                "MD-TWS-056",
                DeviceMatcher.MAJOR_AUDIO_VIDEO,
                DeviceMatcher.DEVICE_WEARABLE_HEADSET,
            ),
        )
        assertEquals(
            DeviceMatcher.SCORE_EXPLICIT_BRAND,
            DeviceMatcher.scoreDevice(
                "Space Travel 2",
                DeviceMatcher.MAJOR_AUDIO_VIDEO,
                DeviceMatcher.DEVICE_WEARABLE_HEADSET,
            ),
        )
        assertEquals(
            DeviceMatcher.SCORE_EXPLICIT_BRAND,
            DeviceMatcher.scoreDevice("梦回2"),
        )
        assertEquals(
            DeviceMatcher.SCORE_VERIFIED_UUID,
            DeviceMatcher.scoreDevice(
                name = "Renamed Buds",
                serviceUuids = listOf("9ECA0000-7F3A-4F32-9A38-A91B2C6E0100"),
            ),
        )
        // Bare "EDGE" matches ONLY when Bluetooth class is headphones/headset.
        assertEquals(
            DeviceMatcher.SCORE_GENERIC_MODEL,
            DeviceMatcher.scoreDevice(
                "EDGE",
                DeviceMatcher.MAJOR_AUDIO_VIDEO,
                DeviceMatcher.DEVICE_HEADPHONES,
            ),
        )
    }

    @Test
    fun defaultSelectionPicksMoondropTwsOverNavigationDevice() {
        val navScore = DeviceMatcher.scoreDevice(
            "Ford Edge",
            DeviceMatcher.MAJOR_AUDIO_VIDEO,
            DeviceMatcher.DEVICE_CAR_AUDIO,
        )
        val garminScore = DeviceMatcher.scoreDevice(
            "Garmin Edge 830",
            DeviceMatcher.MAJOR_UNCATEGORIZED,
            DeviceMatcher.MAJOR_UNCATEGORIZED,
        )
        val twsScore = DeviceMatcher.scoreDevice(
            "MOONDROP Space Travel 2",
            DeviceMatcher.MAJOR_AUDIO_VIDEO,
            DeviceMatcher.DEVICE_WEARABLE_HEADSET,
        )

        val devices = listOf(
            BondedDeviceItem("Ford Edge", "AA:BB:CC:DD:EE:01", navScore > 0, navScore),
            BondedDeviceItem("Garmin Edge 830", "AA:BB:CC:DD:EE:02", garminScore > 0, garminScore),
            BondedDeviceItem("MOONDROP Space Travel 2", "AA:BB:CC:DD:EE:03", twsScore > 0, twsScore),
        )

        val sorted = DeviceMatcher.sortBondedDevices(devices, preferredAddress = null)
        assertEquals("MOONDROP Space Travel 2", sorted.first().name)

        val target = DeviceMatcher.selectDefaultTarget(sorted, preferredAddress = null)
        assertEquals("AA:BB:CC:DD:EE:03", target?.address)
    }

    @Test
    fun explicitMoondropMatchOutranksAlphabeticallyEarlierGenericModel() {
        val genericScore = DeviceMatcher.scoreDevice(
            "Alice",
            DeviceMatcher.MAJOR_AUDIO_VIDEO,
            DeviceMatcher.DEVICE_WEARABLE_HEADSET,
        )
        val brandScore = DeviceMatcher.scoreDevice(
            "MOONDROP Space Travel 2",
            DeviceMatcher.MAJOR_AUDIO_VIDEO,
            DeviceMatcher.DEVICE_WEARABLE_HEADSET,
        )
        val devices = listOf(
            BondedDeviceItem("Alice", "11:11:11:11:11:11", genericScore > 0, genericScore),
            BondedDeviceItem("MOONDROP Space Travel 2", "22:22:22:22:22:22", brandScore > 0, brandScore),
        )

        val target = DeviceMatcher.selectDefaultTarget(devices, preferredAddress = null)
        assertEquals("22:22:22:22:22:22", target?.address)
    }

    @Test
    fun savedPreferredDeviceWinsWhenStillBonded() {
        val devices = listOf(
            BondedDeviceItem(
                "MOONDROP Golden Ages 2",
                "AA:00:00:00:00:01",
                isMoondrop = true,
                matchScore = DeviceMatcher.SCORE_EXPLICIT_BRAND,
            ),
            BondedDeviceItem(
                "MOONDROP Space Travel 2",
                "AA:00:00:00:00:02",
                isMoondrop = true,
                matchScore = DeviceMatcher.SCORE_EXPLICIT_BRAND,
            ),
        )

        val target = DeviceMatcher.selectDefaultTarget(
            devices,
            preferredAddress = "aa:00:00:00:00:02",
        )
        assertEquals("AA:00:00:00:00:02", target?.address)

        // Falls back cleanly when preferred device is no longer bonded.
        val fallback = DeviceMatcher.selectDefaultTarget(
            devices,
            preferredAddress = "FF:FF:FF:FF:FF:FF",
        )
        assertEquals("AA:00:00:00:00:01", fallback?.address)
    }

    @Test
    fun returnsNullWhenOnlyNavigationDevicesAreBonded() {
        val navScore = DeviceMatcher.scoreDevice(
            "Car Navigation",
            DeviceMatcher.MAJOR_AUDIO_VIDEO,
            DeviceMatcher.DEVICE_CAR_AUDIO,
        )
        val devices = listOf(
            BondedDeviceItem("Car Navigation", "AA:BB:CC:DD:EE:01", navScore > 0, navScore),
        )
        assertNull(DeviceMatcher.selectDefaultTarget(devices, preferredAddress = null))
    }
}
