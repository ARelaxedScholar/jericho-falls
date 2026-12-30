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

    /** Mirrors `BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER` (`0x0414`). */
    const val DEVICE_LOUDSPEAKER: Int = 0x0414

    /** Mirrors `BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES` (`0x0418`). */
    const val DEVICE_HEADPHONES: Int = 0x0418

    /** Mirrors `BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO` (`0x041C`). */
    const val DEVICE_PORTABLE_AUDIO: Int = 0x041C

    /** Mirrors `BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO` (`0x0420`). */
    const val DEVICE_CAR_AUDIO: Int = 0x0420

    /** Mirrors `BluetoothClass.Device.AUDIO_VIDEO_SET_TOP_BOX` (`0x0424`). */
    const val DEVICE_SET_TOP_BOX: Int = 0x0424

    /** Mirrors `BluetoothClass.Device.AUDIO_VIDEO_VIDEO_MONITOR` (`0x0438`). */
    const val DEVICE_VIDEO_MONITOR: Int = 0x0438

    /** Mirrors `BluetoothClass.Device.AUDIO_VIDEO_VIDEO_DISPLAY_AND_LOUDSPEAKER` (`0x043C`). */
    const val DEVICE_VIDEO_DISPLAY_AND_LOUDSPEAKER: Int = 0x043C

    /** Negative sentinel for explicitly excluded car/navigation/non-earbud devices. */
    const val SCORE_EXCLUDED: Int = -1
    const val SCORE_NONE: Int = 0
    const val SCORE_GENERIC_MODEL: Int = 100
    const val SCORE_GAIA_AUDIO_MODEL: Int = 200
    const val SCORE_EXPLICIT_BRAND: Int = 300
    const val SCORE_VERIFIED_UUID: Int = 400

    private const val MOONDROP_9ECA_PREFIX = "9ECA0000"
    private const val GAIA_BLE_SERVICE = "00001100-D102-11E1-9B23-00025B00A5A5"

    /** Non-earbud `AUDIO_VIDEO` minor device classes (cars, speakers, TVs, set-top boxes, monitors). */
    private val EXCLUDED_AUDIO_VIDEO_CLASSES = setOf(
        0x0410, // AUDIO_VIDEO_MICROPHONE
        DEVICE_LOUDSPEAKER,
        DEVICE_CAR_AUDIO,
        DEVICE_SET_TOP_BOX,
        0x0428, // AUDIO_VIDEO_HIFI_AUDIO
        0x042C, // AUDIO_VIDEO_VCR
        0x0430, // AUDIO_VIDEO_VIDEO_CAMERA
        0x0434, // AUDIO_VIDEO_CAMCORDER
        DEVICE_VIDEO_MONITOR,
        DEVICE_VIDEO_DISPLAY_AND_LOUDSPEAKER,
        0x0440, // AUDIO_VIDEO_VIDEO_CONFERENCING
        0x0448, // AUDIO_VIDEO_VIDEO_GAMING_TOY
    )

    /** Unambiguous Moondrop brand and hardware-ID markers. */
    private val EXPLICIT_BRAND_MARKERS = listOf(
        "moondrop",
        "水月雨",
        "md-tws-",
    )

    /** Distinctive non-brand Moondrop model phrases (only valid on eligible audio classes). */
    private val EXPLICIT_MODEL_MARKERS = listOf(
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

    /**
     * Normalized tokens indicating vehicle infotainment, navigation, hands-free kits,
     * or non-earbud gear. Matched after splitting on non-alphanumeric separators,
     * camelCase boundaries, and letter/digit transitions (plus adjacent token pairs).
     */
    private val NON_EARBUD_EXCLUSION_TOKENS = setOf(
        "nav",
        "navi",
        "navigation",
        "navsys",
        "satnav",
        "autonav",
        "gps",
        "garmin",
        "tomtom",
        "wahoo",
        "karoo",
        "car",
        "carkit",
        "caraudio",
        "carplay",
        "auto",
        "handsfree",
        "headunit",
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
        "dashcam",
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
    )

    private val NON_ALNUM_SPLIT_REGEX = Regex("""[^A-Za-z0-9\p{IsHan}]+""")
    private val CAMEL_OR_DIGIT_BOUNDARY_REGEX = Regex(
        """(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])|(?<=[A-Za-z])(?=[0-9])|(?<=[0-9])(?=[A-Za-z])""",
    )

    /**
     * Score how confidently a bonded Bluetooth device is a Moondrop TWS / headphone.
     *
     * Returns [SCORE_EXCLUDED] (`-1`) for excluded vehicle/navigation/non-earbud gear,
     * [SCORE_NONE] (`0`) for neutral non-Moondrop audio devices (e.g. a renamed headset),
     * and positive scores for Moondrop candidates.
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

        val isExcludedAudioMinor = deviceClass != null && deviceClass in EXCLUDED_AUDIO_VIDEO_CLASSES
        val isHeadphoneOrHeadset =
            deviceClass == DEVICE_HEADPHONES || deviceClass == DEVICE_WEARABLE_HEADSET
        val isNonAudioMajor = majorDeviceClass != null &&
            majorDeviceClass != MAJOR_AUDIO_VIDEO &&
            majorDeviceClass != MAJOR_UNCATEGORIZED
        val isExcludedClass = isExcludedAudioMinor || isNonAudioMajor

        // 1. Moondrop-specific Bluetrum 9ECA0000 GATT service UUID.
        if (!isExcludedClass && normalizedUuids.any { it.startsWith(MOONDROP_9ECA_PREFIX) }) {
            return SCORE_VERIFIED_UUID
        }

        // 2. Explicit brand or hardware-ID marker (e.g. "MOONDROP Space Travel 2",
        //    "MOONDROP EDGE", "MD-TWS-056", "水月雨").
        if (!isExcludedClass && EXPLICIT_BRAND_MARKERS.any { marker -> lower.contains(marker) }) {
            return SCORE_EXPLICIT_BRAND
        }

        // 3. Immediately exclude car audio, non-earbud AUDIO_VIDEO minor classes
        //    (loudspeakers, set-top boxes, video monitors/displays), non-audio major
        //    device classes (watches, GPS/bike computers, phones, PCs), and names
        //    containing vehicle/navigation/hands-free tokens.
        if (isExcludedClass || hasNonEarbudExclusion(trimmed)) {
            return SCORE_EXCLUDED
        }

        // 4. Distinctive non-brand Moondrop model phrases (e.g. "Space Travel 2",
        //    "Golden Ages 2", "NekoCake", "梦回2") on eligible audio classes.
        if (EXPLICIT_MODEL_MARKERS.any { marker -> lower.contains(marker) }) {
            return SCORE_EXPLICIT_BRAND
        }

        val matchesGenericModel = GENERIC_MODEL_REGEXES.any { it.containsMatchIn(trimmed) }
        val matchesBareEdgeHeadphone =
            isHeadphoneOrHeadset && lower.replace(Regex("""\s+"""), " ") in BARE_EDGE_HEADPHONE_NAMES

        // 5. Qualcomm GAIA BLE service UUID on an audio/headphone device that also
        //    matches a Moondrop model name.
        val hasGaiaUuid = normalizedUuids.any { it == GAIA_BLE_SERVICE }
        if (hasGaiaUuid && (matchesGenericModel || matchesBareEdgeHeadphone)) {
            return SCORE_GAIA_AUDIO_MODEL
        }

        // 6. Whole-word generic Moondrop model match (ranked strictly below explicit
        //    brand matches so "MOONDROP ..." always wins over ambiguous names).
        if (matchesGenericModel || matchesBareEdgeHeadphone) {
            return SCORE_GENERIC_MODEL
        }

        return SCORE_NONE
    }

    private val hardwareId = Regex("""(?<![\p{L}\d])md-tws-(030|056|063)(?![\p{L}\d])""")
    private val leSuffix = Regex("""(?:[ _-]+le|\s*\(le\))$""")

    /** Acoustic model, not transport profile: MIRAGE and Pudding must not share measurements. */
    internal fun autoEqModel(name: String?): String? {
        if (name.isNullOrBlank() || hasNonEarbudExclusion(name)) return null
        val lower = name.trim().lowercase()
        when (hardwareId.find(lower)?.groupValues?.get(1)) {
            "030" -> return "Block"
            "056" -> return "Pudding"
            "063" -> return "MIRAGE"
        }
        // Match the entire remaining name, not a suffix like "Edge" in "Garmin Edge".
        val model = lower.replace(leSuffix, "").removePrefix("le-")
            .removePrefix("moondrop ").removePrefix("水月雨").trim()
        return when (model) {
            "ga2", "梦回2", "golden ages2" -> "Golden Ages 2"
            "梦回" -> "Golden Ages"
            "space travel2" -> "Space Travel 2"
            "edge2" -> "Edge 2"
            in BARE_EDGE_HEADPHONE_NAMES -> "Edge"
            else -> autoEqModels.firstOrNull { it.equals(model, ignoreCase = true) }
        }
    }

    private val autoEqModels = listOf(
        "Alice", "Block", "Edge 2", "EVO 2", "GM-01 Pro", "Golden Ages", "Golden Ages 2", "MIRAGE",
        "Moca", "Nekocake", "Pudding", "Robin", "Space Travel", "Space Travel 2", "Sparks", "Sparxie",
        "Ultrasonic", "Voyager",
    )

    /** Convenience predicate for whether a device should be treated as a Moondrop candidate. */
    fun isLikelyMoondrop(
        name: String,
        majorDeviceClass: Int? = null,
        deviceClass: Int? = null,
        serviceUuids: List<String> = emptyList(),
    ): Boolean = scoreDevice(name, majorDeviceClass, deviceClass, serviceUuids) > SCORE_NONE

    /**
     * Sort bonded devices so the user's eligible preferred device (if any) appears first,
     * followed by highest-confidence Moondrop matches, then alphabetically by name.
     */
    fun sortBondedDevices(
        devices: List<BondedDeviceItem>,
        preferredAddress: String?,
    ): List<BondedDeviceItem> = devices.sortedWith(
        compareByDescending<BondedDeviceItem> {
            preferredAddress != null &&
                it.address.equals(preferredAddress, ignoreCase = true) &&
                it.matchScore >= SCORE_NONE
        }
            .thenByDescending { it.matchScore }
            .thenBy { it.name.lowercase() },
    )

    /**
     * Select the default device for automatic connection or one-tap reconnect.
     *
     * Prefers [preferredAddress] when still bonded and not excluded (`matchScore >= SCORE_NONE`),
     * so a user-verified renamed headset reconnects while a poisoned car/navigation/non-audio
     * address is rejected; otherwise selects the highest-scoring Moondrop candidate.
     */
    fun selectDefaultTarget(
        devices: List<BondedDeviceItem>,
        preferredAddress: String?,
    ): BondedDeviceItem? {
        if (!preferredAddress.isNullOrBlank()) {
            val preferred = devices.firstOrNull {
                it.address.equals(preferredAddress, ignoreCase = true) &&
                    it.matchScore >= SCORE_NONE
            }
            if (preferred != null) return preferred
        }
        return devices
            .filter { it.isMoondrop && it.matchScore > SCORE_NONE }
            .maxWithOrNull(
                compareBy<BondedDeviceItem> { it.matchScore }
                    .thenByDescending { it.name.lowercase() },
            )
    }

    private fun hasNonEarbudExclusion(name: String): Boolean {
        val tokens = NON_ALNUM_SPLIT_REGEX
            .split(name)
            .asSequence()
            .filter { it.isNotEmpty() }
            .flatMap { chunk -> CAMEL_OR_DIGIT_BOUNDARY_REGEX.split(chunk).asSequence() }
            .map { it.lowercase() }
            .filter { it.isNotEmpty() }
            .toList()
        if (tokens.any { it in NON_EARBUD_EXCLUSION_TOKENS }) {
            return true
        }
        return tokens.zipWithNext { a, b -> a + b }.any { it in NON_EARBUD_EXCLUSION_TOKENS }
    }
}
