package com.jerichofalls.app.bluetooth

import com.jerichofalls.app.ui.BondedDeviceItem

/**
 * Pure, JVM-testable Moondrop device classifier and default-target selector.
 *
 * Prevents false-positive auto-connections to car head units, GPS/bike
 * navigation computers (e.g. "Garmin Edge", "Ford Edge", "Car Navigation"),
 * watches, and phones that happen to share a substring with a Moondrop model
 * name, while preserving fast zero-I/O matching for real Moondrop TWS and
 * headphones.
 */
object DeviceMatcher {

    /** Mirrors `BluetoothClass.Device.Major.AUDIO_VIDEO` (`0x0400`). */
    const val MAJOR_AUDIO_VIDEO: Int = 0x0400

    /** Mirrors `BluetoothClass.Device.Major.UNCATEGORIZED` (`0x1F00`). */
    const val MAJOR_UNCATEGORIZED: Int = 0x1F00

    /** Mirrors `BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET` (`0x0404`). */
    const val DEVICE_WEARABLE_HEADSET: Int = 0x0404

    /** Mirrors `BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES` (`0x0418`). */
    const val DEVICE_HEADPHONES: Int = 0x0418

    /** Mirrors `BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO` (`0x041C`). */
    const val DEVICE_PORTABLE_AUDIO: Int = 0x041C

    /** Mirrors `BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO` (`0x0420`). */
    const val DEVICE_CAR_AUDIO: Int = 0x0420

    const val SCORE_NONE: Int = 0
    const val SCORE_GENERIC_MODEL: Int = 100
    const val SCORE_GAIA_AUDIO_MODEL: Int = 200
    const val SCORE_EXPLICIT_BRAND: Int = 300
    const val SCORE_VERIFIED_UUID: Int = 400

    private const val MOONDROP_9ECA_PREFIX = "9ECA0000"
    private const val GAIA_BLE_SERVICE = "00001100-D102-11E1-9B23-00025B00A5A5"

    /** Unambiguous Moondrop brand and distinctive multi-word / hardware-ID markers. */
    private val EXPLICIT_MARKERS = listOf(
        "moondrop",
        "水月雨",
        "md-tws-",
        "space travel",
        "golden ages",
        "nekocake",
        "梦回",
    )

    /**
     * Standalone model words that are safe ONLY on whole-word boundaries when
     * the device is not a car/navigation/non-audio device.
     */
    private val GENERIC_MODEL_REGEXES = listOf(
        "pudding",
        "robin",
        "ultrasonic",
        "moca",
        "sparks",
        "alice",
    ).map { word -> Regex("""(?i)\b${Regex.escape(word)}\b""") }

    /**
     * Exact normalized names accepted for a renamed Moondrop EDGE headphone
     * without the "MOONDROP" prefix (requires headphone/headset Bluetooth class).
     */
    private val BARE_EDGE_HEADPHONE_NAMES = setOf(
        "edge",
        "edge anc",
        "edge headphone",
        "edge headphones",
    )

    /** Whole-word tokens indicating vehicle infotainment, navigation, or non-earbud gear. */
    private val NON_EARBUD_EXCLUSION_REGEXES = listOf(
        "nav",
        "navi",
        "navigation",
        "gps",
        "garmin",
        "tomtom",
        "wahoo",
        "karoo",
        "car",
        "carplay",
        "auto",
        "infotainment",
        "uconnect",
        "sync",
        "ford",
        "toyota",
        "honda",
        "bmw",
        "audi",
        "vw",
        "volkswagen",
        "mazda",
        "subaru",
        "nissan",
        "chevy",
        "chevrolet",
        "kia",
        "hyundai",
        "tesla",
        "mercedes",
        "benz",
        "volvo",
        "lexus",
        "jeep",
        "dodge",
        "dash",
        "watch",
        "band",
        "tv",
        "galaxy",
        "moto",
        "motorola",
        "pixel",
        "iphone",
        "ipad",
        "macbook",
    ).map { word -> Regex("""(?i)\b${Regex.escape(word)}\b""") }

    /**
     * Score how confidently a bonded Bluetooth device is a Moondrop TWS / headphone.
     *
     * Returns [SCORE_NONE] (`0`) for non-Moondrop devices and vehicle/navigation gear.
     */
    fun scoreDevice(
        name: String,
        majorDeviceClass: Int? = null,
        deviceClass: Int? = null,
        serviceUuids: List<String> = emptyList(),
    ): Int {
        val trimmed = name.trim()
        val lower = trimmed.lowercase()
        val normalizedUuids = serviceUuids.map { it.uppercase() }

        val isCarAudio = deviceClass == DEVICE_CAR_AUDIO
        val isHeadphoneOrHeadset =
            deviceClass == DEVICE_HEADPHONES || deviceClass == DEVICE_WEARABLE_HEADSET
        val isNonAudioMajor = majorDeviceClass != null &&
            majorDeviceClass != MAJOR_AUDIO_VIDEO &&
            majorDeviceClass != MAJOR_UNCATEGORIZED

        // 1. Moondrop-specific Bluetrum 9ECA0000 GATT service UUID.
        if (!isCarAudio && normalizedUuids.any { it.startsWith(MOONDROP_9ECA_PREFIX) }) {
            return SCORE_VERIFIED_UUID
        }

        // 2. Explicit brand or distinctive model marker (e.g. "MOONDROP Space Travel 2",
        //    "MOONDROP EDGE", "MD-TWS-056", "Space Travel", "Golden Ages 2").
        if (EXPLICIT_MARKERS.any { marker -> lower.contains(marker) }) {
            if (!isCarAudio || lower.contains("moondrop") || lower.contains("md-tws-")) {
                return SCORE_EXPLICIT_BRAND
            }
        }

        // Everything below is heuristic — immediately exclude car audio, non-audio
        // major device classes (watches, GPS/bike computers, phones, PCs), and names
        // containing vehicle/navigation keywords.
        if (isCarAudio || isNonAudioMajor || hasNonEarbudExclusion(trimmed)) {
            return SCORE_NONE
        }

        val matchesGenericModel = GENERIC_MODEL_REGEXES.any { it.containsMatchIn(trimmed) }
        val matchesBareEdgeHeadphone =
            isHeadphoneOrHeadset && lower.replace(Regex("""\s+"""), " ") in BARE_EDGE_HEADPHONE_NAMES

        // 3. Qualcomm GAIA BLE service UUID on an audio/headphone device that also
        //    matches a Moondrop model name.
        val hasGaiaUuid = normalizedUuids.any { it == GAIA_BLE_SERVICE }
        if (hasGaiaUuid && (matchesGenericModel || matchesBareEdgeHeadphone)) {
            return SCORE_GAIA_AUDIO_MODEL
        }

        // 4. Whole-word generic Moondrop model match (ranked strictly below explicit
        //    brand matches so "MOONDROP ..." always wins over ambiguous names).
        if (matchesGenericModel || matchesBareEdgeHeadphone) {
            return SCORE_GENERIC_MODEL
        }

        return SCORE_NONE
    }

    /** Convenience predicate for whether a device should be treated as a Moondrop candidate. */
    fun isLikelyMoondrop(
        name: String,
        majorDeviceClass: Int? = null,
        deviceClass: Int? = null,
        serviceUuids: List<String> = emptyList(),
    ): Boolean = scoreDevice(name, majorDeviceClass, deviceClass, serviceUuids) > SCORE_NONE

    /**
     * Sort bonded devices so the user's preferred device (if any) appears first,
     * followed by highest-confidence Moondrop matches, then alphabetically by name.
     */
    fun sortBondedDevices(
        devices: List<BondedDeviceItem>,
        preferredAddress: String?,
    ): List<BondedDeviceItem> = devices.sortedWith(
        compareByDescending<BondedDeviceItem> {
            preferredAddress != null && it.address.equals(preferredAddress, ignoreCase = true)
        }
            .thenByDescending { it.matchScore }
            .thenBy { it.name.lowercase() },
    )

    /**
     * Select the default device for automatic connection or one-tap reconnect.
     *
     * Always prefers [preferredAddress] when still bonded; otherwise selects the
     * highest-scoring Moondrop candidate (never a non-Moondrop/navigation device).
     */
    fun selectDefaultTarget(
        devices: List<BondedDeviceItem>,
        preferredAddress: String?,
    ): BondedDeviceItem? {
        if (!preferredAddress.isNullOrBlank()) {
            val preferred = devices.firstOrNull {
                it.address.equals(preferredAddress, ignoreCase = true)
            }
            if (preferred != null) return preferred
        }
        return devices
            .filter { it.isMoondrop }
            .maxWithOrNull(
                compareBy<BondedDeviceItem> { it.matchScore }
                    .thenByDescending { it.name.lowercase() },
            )
    }

    private fun hasNonEarbudExclusion(name: String): Boolean =
        NON_EARBUD_EXCLUSION_REGEXES.any { it.containsMatchIn(name) }
}
