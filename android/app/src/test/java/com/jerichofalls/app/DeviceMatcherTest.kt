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
    fun autoEqKeepsAcousticModelsDistinctWithoutMatchingCarsOrPartialNames() {
        for ((name, model) in listOf(
            "MD-TWS-056" to "Pudding", "MOONDROP md-tws-063 LE" to "MIRAGE",
            "MD-TWS-030" to "Block", " MOONDROP MIRAGE-LE " to "MIRAGE",
            "梦回2" to "Golden Ages 2", "水月雨梦回2 LE" to "Golden Ages 2", "GA2" to "Golden Ages 2",
            "MOONDROP Golden Ages" to "Golden Ages", "Golden Ages 2 (LE)" to "Golden Ages 2",
            "MOONDROP EDGE" to "Edge", "Moondrop Edge 2 LE" to "Edge 2",
            "LE-MOONDROP Space Travel 2" to "Space Travel 2", "Space Travel" to "Space Travel",
        )) assertEquals(name, model, DeviceMatcher.autoEqModel(name))
        for (name in listOf(null, "", "Garmin Edge", "Ford Edge LE", "Hedge", "MOONDROP EDGE 20",
            "Mitsubishi Mirage", "MD-TWS-0630", "XMD-TWS-056", "MD-TWS-030A", "GA23", "梦回20")) {
            assertNull(name, DeviceMatcher.autoEqModel(name))
        }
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

    @Test
    fun excludesUnderscoreDigitAndCamelCaseCarNavAndHandsFreeTokens() {
        val excludedCases = listOf(
            Triple("Robin MY_CAR", DeviceMatcher.MAJOR_AUDIO_VIDEO, 0x0408),
            Triple("Alice CAR_AUDIO", DeviceMatcher.MAJOR_AUDIO_VIDEO, 0x0408),
            Triple("Sparks NAV_SYS", DeviceMatcher.MAJOR_UNCATEGORIZED, DeviceMatcher.MAJOR_UNCATEGORIZED),
            Triple("Robin AutoNav", DeviceMatcher.MAJOR_AUDIO_VIDEO, 0x0408),
            Triple("Alice CarKit", DeviceMatcher.MAJOR_AUDIO_VIDEO, 0x0408),
            Triple("Robin Nav1", DeviceMatcher.MAJOR_AUDIO_VIDEO, 0x0408),
            Triple("Alice HandsFree", DeviceMatcher.MAJOR_AUDIO_VIDEO, 0x0408),
        )

        for ((name, major, deviceClass) in excludedCases) {
            val score = DeviceMatcher.scoreDevice(name, major, deviceClass, emptyList())
            assertEquals(
                "Expected '$name' to return SCORE_EXCLUDED",
                DeviceMatcher.SCORE_EXCLUDED,
                score,
            )
            assertFalse(
                "Expected '$name' not to be likely Moondrop",
                DeviceMatcher.isLikelyMoondrop(name, major, deviceClass, emptyList()),
            )
        }
    }

    @Test
    fun excludesNonEarbudAudioVideoMinorClasses() {
        val excludedMinorClassCases = listOf(
            Triple("Robin Speaker", DeviceMatcher.MAJOR_AUDIO_VIDEO, DeviceMatcher.DEVICE_LOUDSPEAKER),
            Triple("Alice SetTop", DeviceMatcher.MAJOR_AUDIO_VIDEO, DeviceMatcher.DEVICE_SET_TOP_BOX),
            Triple("Pudding Monitor", DeviceMatcher.MAJOR_AUDIO_VIDEO, DeviceMatcher.DEVICE_VIDEO_MONITOR),
            Triple(
                "Sparks Display",
                DeviceMatcher.MAJOR_AUDIO_VIDEO,
                DeviceMatcher.DEVICE_VIDEO_DISPLAY_AND_LOUDSPEAKER,
            ),
        )

        for ((name, major, deviceClass) in excludedMinorClassCases) {
            val score = DeviceMatcher.scoreDevice(name, major, deviceClass, emptyList())
            assertEquals(
                "Expected '$name' (0x${deviceClass.toString(16)}) to return SCORE_EXCLUDED",
                DeviceMatcher.SCORE_EXCLUDED,
                score,
            )
            assertFalse(DeviceMatcher.isLikelyMoondrop(name, major, deviceClass, emptyList()))
        }
    }

    @Test
    fun excludesNonAudioMajorClassesEvenWithModelPhrases() {
        val nonAudioMajorCases = listOf(
            Triple("Space Travel Phone", 0x0200 /* PHONE */, 0x020C),
            Triple("Golden Ages Watch", 0x0700 /* WEARABLE */, 0x0704),
            Triple("Space Travel Laptop", 0x0100 /* COMPUTER */, 0x010C),
        )

        for ((name, major, deviceClass) in nonAudioMajorCases) {
            val score = DeviceMatcher.scoreDevice(name, major, deviceClass, emptyList())
            assertEquals(
                "Expected '$name' (major=0x${major.toString(16)}) to return SCORE_EXCLUDED",
                DeviceMatcher.SCORE_EXCLUDED,
                score,
            )
            assertFalse(DeviceMatcher.isLikelyMoondrop(name, major, deviceClass, emptyList()))
        }

        val watchScore = DeviceMatcher.scoreDevice("Golden Ages Watch", 0x0700, 0x0704)
        val watchItem = BondedDeviceItem(
            name = "Golden Ages Watch",
            address = "AA:BB:CC:DD:EE:99",
            isMoondrop = watchScore > DeviceMatcher.SCORE_NONE,
            matchScore = watchScore,
        )
        assertNull(DeviceMatcher.selectDefaultTarget(listOf(watchItem), preferredAddress = null))
        assertNull(
            DeviceMatcher.selectDefaultTarget(
                listOf(watchItem),
                preferredAddress = watchItem.address,
            ),
        )
    }

    @Test
    fun poisonedPreferredAddressNeverOverridesExcludedCarOrNavDevice() {
        val fordScore = DeviceMatcher.scoreDevice(
            "Ford Edge",
            DeviceMatcher.MAJOR_AUDIO_VIDEO,
            DeviceMatcher.DEVICE_CAR_AUDIO,
        )
        val st2Score = DeviceMatcher.scoreDevice(
            "MOONDROP Space Travel 2",
            DeviceMatcher.MAJOR_AUDIO_VIDEO,
            DeviceMatcher.DEVICE_WEARABLE_HEADSET,
        )
        assertEquals(DeviceMatcher.SCORE_EXCLUDED, fordScore)
        assertEquals(DeviceMatcher.SCORE_EXPLICIT_BRAND, st2Score)

        val fordEdge = BondedDeviceItem(
            name = "Ford Edge",
            address = "AA:BB:CC:DD:EE:01",
            isMoondrop = fordScore > DeviceMatcher.SCORE_NONE,
            matchScore = fordScore,
        )
        val spaceTravel2 = BondedDeviceItem(
            name = "MOONDROP Space Travel 2",
            address = "AA:BB:CC:DD:EE:02",
            isMoondrop = st2Score > DeviceMatcher.SCORE_NONE,
            matchScore = st2Score,
        )

        // Falls back to eligible Moondrop device when preferredAddress is poisoned with a car.
        val selected = DeviceMatcher.selectDefaultTarget(
            listOf(fordEdge, spaceTravel2),
            preferredAddress = fordEdge.address,
        )
        assertEquals(spaceTravel2.address, selected?.address)

        // Returns null when only the poisoned car device is bonded.
        assertNull(
            DeviceMatcher.selectDefaultTarget(
                listOf(fordEdge),
                preferredAddress = fordEdge.address,
            ),
        )
    }

    @Test
    fun verifiedRenamedNeutralHeadsetStillReconnectsViaPreferredAddress() {
        val renamedScore = DeviceMatcher.scoreDevice(
            "My Daily Buds",
            DeviceMatcher.MAJOR_AUDIO_VIDEO,
            DeviceMatcher.DEVICE_WEARABLE_HEADSET,
        )
        assertEquals(DeviceMatcher.SCORE_NONE, renamedScore)

        val renamedHeadset = BondedDeviceItem(
            name = "My Daily Buds",
            address = "11:22:33:44:55:66",
            isMoondrop = false,
            matchScore = renamedScore,
        )
        val spaceTravel2 = BondedDeviceItem(
            name = "MOONDROP Space Travel 2",
            address = "AA:BB:CC:DD:EE:02",
            isMoondrop = true,
            matchScore = DeviceMatcher.SCORE_EXPLICIT_BRAND,
        )

        val selected = DeviceMatcher.selectDefaultTarget(
            listOf(spaceTravel2, renamedHeadset),
            preferredAddress = renamedHeadset.address,
        )
        assertEquals(renamedHeadset.address, selected?.address)
    }

    @Test
    fun genericModelWordsStillMatchLegitimateEarbuds() {
        for (modelName in listOf("Robin", "Alice", "Pudding", "Sparks")) {
            assertEquals(
                "Expected '$modelName' to match SCORE_GENERIC_MODEL",
                DeviceMatcher.SCORE_GENERIC_MODEL,
                DeviceMatcher.scoreDevice(
                    modelName,
                    DeviceMatcher.MAJOR_AUDIO_VIDEO,
                    DeviceMatcher.DEVICE_WEARABLE_HEADSET,
                ),
            )
            assertTrue(
                DeviceMatcher.isLikelyMoondrop(
                    modelName,
                    DeviceMatcher.MAJOR_AUDIO_VIDEO,
                    DeviceMatcher.DEVICE_WEARABLE_HEADSET,
                ),
            )
        }
    }
}
