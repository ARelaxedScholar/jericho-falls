package com.jerichofalls.app.data

import android.content.Context
import android.util.AtomicFile
import com.jerichofalls.app.ui.CuratedThemes
import com.jerichofalls.app.ui.JerichoThemeSpec
import com.jerichofalls.app.ui.ThemeBaseSurface
import com.jerichofalls.core.FfiFilterType
import com.jerichofalls.core.FfiListenerCalibrationProfile
import com.jerichofalls.core.FfiPeqBand
import com.jerichofalls.core.FfiPeqProfile
import com.jerichofalls.core.TargetLimits
import java.io.File
import java.io.FileNotFoundException
import org.json.JSONArray
import org.json.JSONObject

data class SavedPeqPreset(
    val id: String,
    val name: String,
    val subtitle: String,
    val profile: FfiPeqProfile,
    val isBuiltIn: Boolean = false,
)

/**
 * Built-in curated 5-band audiophile target presets tuned for Moondrop TWS
 * hardware (`[-12, +12] dB`, peaking sections, safe negative preamp).
 */
object CommunityPresets {
    val ALL: List<SavedPeqPreset> = listOf(
        SavedPeqPreset(
            id = "builtin_flat",
            name = "Flat",
            subtitle = "Uncolored reference (0.0 dB)",
            profile = FfiPeqProfile(
                preampDb = 0.0f,
                bands = listOf(
                    band(60, 0.0f, 0.71f),
                    band(250, 0.0f, 1.0f),
                    band(1000, 0.0f, 1.0f),
                    band(4000, 0.0f, 1.0f),
                    band(10000, 0.0f, 0.71f),
                ),
            ),
            isBuiltIn = true,
        ),
        SavedPeqPreset(
            id = "builtin_harman_ie",
            name = "Harman IE",
            subtitle = "Deep sub-bass + crisp upper-mids",
            profile = FfiPeqProfile(
                preampDb = -3.5f,
                bands = listOf(
                    band(60, 3.5f, 0.71f),
                    band(250, -1.5f, 1.0f),
                    band(1200, 0.0f, 1.0f),
                    band(3000, 2.0f, 1.2f),
                    band(8000, 1.0f, 0.9f),
                ),
            ),
            isBuiltIn = true,
        ),
        SavedPeqPreset(
            id = "builtin_vdsf",
            name = "Moondrop VDSF",
            subtitle = "Clean neutral-bright house tuning",
            profile = FfiPeqProfile(
                preampDb = -2.5f,
                bands = listOf(
                    band(55, 1.5f, 0.75f),
                    band(220, -1.0f, 1.1f),
                    band(3200, 2.5f, 1.3f),
                    band(6500, -1.0f, 1.8f),
                    band(11000, 1.0f, 0.8f),
                ),
            ),
            isBuiltIn = true,
        ),
        SavedPeqPreset(
            id = "builtin_ief_neutral",
            name = "IEF Neutral",
            subtitle = "Tight bass, uncolored studio mids",
            profile = FfiPeqProfile(
                preampDb = -1.5f,
                bands = listOf(
                    band(60, 1.0f, 0.71f),
                    band(200, -1.5f, 1.0f),
                    band(2800, 1.0f, 1.2f),
                    band(6000, -1.5f, 1.5f),
                    band(10000, 0.0f, 0.8f),
                ),
            ),
            isBuiltIn = true,
        ),
        SavedPeqPreset(
            id = "builtin_basshead",
            name = "Basshead",
            subtitle = "Punchy sub-bass for EDM & Hip-Hop",
            profile = FfiPeqProfile(
                preampDb = -5.5f,
                bands = listOf(
                    band(55, 5.5f, 0.75f),
                    band(130, 2.0f, 1.0f),
                    band(320, -2.0f, 1.1f),
                    band(3500, 1.0f, 1.2f),
                    band(10000, 1.5f, 0.8f),
                ),
            ),
            isBuiltIn = true,
        ),
        SavedPeqPreset(
            id = "builtin_vocal",
            name = "Vocal & Acoustic",
            subtitle = "Forward vocals and airy strings",
            profile = FfiPeqProfile(
                preampDb = -3.0f,
                bands = listOf(
                    band(80, -1.5f, 0.8f),
                    band(280, -1.0f, 1.0f),
                    band(1800, 2.5f, 1.1f),
                    band(3800, 3.0f, 1.3f),
                    band(10000, 1.5f, 0.8f),
                ),
            ),
            isBuiltIn = true,
        ),
        SavedPeqPreset(
            id = "builtin_warm_night",
            name = "Warm / Late Night",
            subtitle = "Relaxed treble, cozy low-end",
            profile = FfiPeqProfile(
                preampDb = -3.0f,
                bands = listOf(
                    band(80, 3.0f, 0.75f),
                    band(250, 1.5f, 1.0f),
                    band(2500, -0.5f, 1.0f),
                    band(6500, -2.5f, 1.2f),
                    band(11000, -3.0f, 0.8f),
                ),
            ),
            isBuiltIn = true,
        ),
        SavedPeqPreset(
            id = "builtin_podcast",
            name = "Podcast / Speech",
            subtitle = "Cuts rumble, boosts voice clarity",
            profile = FfiPeqProfile(
                preampDb = -3.5f,
                bands = listOf(
                    band(60, -6.0f, 0.71f),
                    band(220, -2.0f, 1.0f),
                    band(2200, 3.5f, 1.1f),
                    band(4500, 2.5f, 1.2f),
                    band(10000, -2.0f, 0.8f),
                ),
            ),
            isBuiltIn = true,
        ),
    )

    private fun band(freqHz: Int, gainDb: Float, q: Float) = FfiPeqBand(
        filterType = FfiFilterType.PEAKING,
        freqHz = freqHz.toUShort(),
        gainDb = gainDb,
        q = q,
    )
}

/**
 * Lightweight, 100% offline local persistence using Android's built-in
 * `SharedPreferences` + `org.json` (zero extra dependencies, zero APK bloat).
 */
class LocalProfileStore(context: Context) {
    private val prefs = context.getSharedPreferences("jericho_falls_store_v1", Context.MODE_PRIVATE)
    private val app = context.applicationContext

    companion object {
        private const val KEY_LISTENERS = "listeners_json"
        private const val KEY_ACTIVE_LISTENER_ID = "active_listener_id"
        private const val KEY_CUSTOM_PRESETS = "custom_presets_json"
        private const val KEY_LAST_PEQ = "last_peq_json"
        private const val KEY_AUTOEQ_LIMITS = "autoeq_limits_json"
        private const val KEY_THEME_SPEC = "theme_spec_json"
        private const val KEY_LAST_DEVICE_ADDRESS = "last_device_address"
    }

    fun loadListeners(): List<FfiListenerCalibrationProfile> {
        val raw = prefs.getString(KEY_LISTENERS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i -> listenerFromJson(arr.getJSONObject(i)) }
        }.getOrDefault(emptyList())
    }

    fun saveListener(profile: FfiListenerCalibrationProfile): List<FfiListenerCalibrationProfile> {
        val updated = loadListeners().filterNot { it.profileId == profile.profileId } + profile
        val arr = JSONArray()
        updated.forEach { arr.put(listenerToJson(it)) }
        prefs.edit()
            .putString(KEY_LISTENERS, arr.toString())
            .putString(KEY_ACTIVE_LISTENER_ID, profile.profileId)
            .apply()
        return updated
    }

    fun deleteListener(profileId: String): List<FfiListenerCalibrationProfile> {
        val updated = loadListeners().filterNot { it.profileId == profileId }
        val arr = JSONArray()
        updated.forEach { arr.put(listenerToJson(it)) }
        val editor = prefs.edit().putString(KEY_LISTENERS, arr.toString())
        if (loadActiveListenerId() == profileId) {
            editor.remove(KEY_ACTIVE_LISTENER_ID)
        }
        editor.apply()
        return updated
    }

    fun loadActiveListenerId(): String? = prefs.getString(KEY_ACTIVE_LISTENER_ID, null)

    fun setActiveListenerId(profileId: String?) {
        val editor = prefs.edit()
        if (profileId == null) editor.remove(KEY_ACTIVE_LISTENER_ID)
        else editor.putString(KEY_ACTIVE_LISTENER_ID, profileId)
        editor.apply()
    }

    fun loadCustomPresets(): List<SavedPeqPreset> {
        val raw = prefs.getString(KEY_CUSTOM_PRESETS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val obj = arr.getJSONObject(i)
                SavedPeqPreset(
                    id = obj.getString("id"),
                    name = obj.getString("name"),
                    subtitle = obj.optString("subtitle", "Custom preset"),
                    profile = peqFromJson(obj.getJSONObject("profile")),
                    isBuiltIn = false,
                )
            }
        }.getOrDefault(emptyList())
    }

    fun saveCustomPreset(preset: SavedPeqPreset): List<SavedPeqPreset> {
        val updated = loadCustomPresets().filterNot { it.id == preset.id } + preset
        val arr = JSONArray()
        updated.forEach { p ->
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("subtitle", p.subtitle)
                    .put("profile", peqToJson(p.profile)),
            )
        }
        prefs.edit().putString(KEY_CUSTOM_PRESETS, arr.toString()).apply()
        return updated
    }

    fun deleteCustomPreset(id: String): List<SavedPeqPreset> {
        val updated = loadCustomPresets().filterNot { it.id == id }
        val arr = JSONArray()
        updated.forEach { p ->
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("subtitle", p.subtitle)
                    .put("profile", peqToJson(p.profile)),
            )
        }
        prefs.edit().putString(KEY_CUSTOM_PRESETS, arr.toString()).apply()
        return updated
    }

    fun loadLastPeq(): FfiPeqProfile? {
        val raw = prefs.getString(KEY_LAST_PEQ, null) ?: return null
        return runCatching { peqFromJson(JSONObject(raw)) }.getOrNull()
    }

    fun saveLastPeq(profile: FfiPeqProfile) {
        prefs.edit().putString(KEY_LAST_PEQ, peqToJson(profile).toString()).apply()
    }

    // Keep the larger, infrequently used imports out of the preferences rewritten on every EQ edit.
    // Only the AutoEq panel uses these files, on Dispatchers.IO. Never keep a provider URI or grant.
    private fun curveFile(kind: CurveKind) = AtomicFile(File(app.filesDir, "autoeq_${kind.label}.json"))

    internal fun loadAutoEqImports(kind: CurveKind): List<AutoEqCurve> = synchronized(kind) {
        val raw = try {
            curveFile(kind).openRead().bufferedReader().use { it.readText() }
        } catch (_: FileNotFoundException) {
            return emptyList()
        }
        val curves = JSONArray(raw)
        require(curves.length() <= MAX_IMPORTS)
        List(curves.length()) { i ->
            val row = curves.getJSONObject(i)
            AutoEqCurve(row.getString("name"), row.getString("text"), row.optString("model").ifBlank { null })
        }
    }

    internal fun updateAutoEqImports(
        kind: CurveKind,
        change: (List<AutoEqCurve>) -> List<AutoEqCurve>,
    ): List<AutoEqCurve> = synchronized(kind) {
        val curves = change(loadAutoEqImports(kind))
        require(curves.size <= MAX_IMPORTS)
        val rows = JSONArray()
        for (curve in curves) {
            rows.put(JSONObject().put("name", curve.name).put("text", curve.text).put("model", curve.model))
        }
        val file = curveFile(kind)
        val output = file.startWrite()
        try {
            output.write(rows.toString().toByteArray())
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
        curves
    }

    fun loadAutoEqLimits(): TargetLimits = runCatching {
        val raw = prefs.getString(KEY_AUTOEQ_LIMITS, null) ?: return@runCatching TargetLimits()
        val obj = JSONObject(raw)
        val low = obj.getInt("minHz")
        val high = obj.getInt("maxHz")
        val minQ = obj.getDouble("minQ").toFloat()
        val maxQ = obj.getDouble("maxQ").toFloat()
        val cut = obj.getInt("maxCutDb")
        val lift = if (obj.get("trebleLiftDb") == JSONObject.NULL) null else obj.getInt("trebleLiftDb")
        require(low in 20..9999 && high in (low + 1)..10000 && minQ in 0.4f..4f && maxQ in minQ..4f)
        require(cut in 1..12 && (lift == null || lift in 0..6))
        TargetLimits(low.toUShort(), high.toUShort(), minQ, maxQ, cut.toUByte(), lift?.toUByte())
    }.getOrElse { TargetLimits() }

    fun saveAutoEqLimits(limits: TargetLimits) {
        val obj = JSONObject()
            .put("minHz", limits.minHz.toInt())
            .put("maxHz", limits.maxHz.toInt())
            .put("minQ", limits.minQ.toDouble())
            .put("maxQ", limits.maxQ.toDouble())
            .put("maxCutDb", limits.maxCutDb.toInt())
            .put("trebleLiftDb", limits.trebleLiftDb?.toInt() ?: JSONObject.NULL)
        prefs.edit().putString(KEY_AUTOEQ_LIMITS, obj.toString()).apply()
    }

    fun loadLastDeviceAddress(): String? = prefs.getString(KEY_LAST_DEVICE_ADDRESS, null)

    fun saveLastDeviceAddress(address: String) {
        if (address.isNotBlank()) {
            prefs.edit().putString(KEY_LAST_DEVICE_ADDRESS, address).apply()
        }
    }

    fun loadTheme(): JerichoThemeSpec {
        val raw = prefs.getString(KEY_THEME_SPEC, null) ?: return CuratedThemes.NOTHING_LIGHT
        return runCatching {
            val obj = JSONObject(raw)
            val base = runCatching { ThemeBaseSurface.valueOf(obj.getString("base")) }
                .getOrDefault(ThemeBaseSurface.ALABASTER_LIGHT)
            JerichoThemeSpec(
                id = obj.optString("id", CuratedThemes.NOTHING_LIGHT.id),
                name = obj.optString("name", "Custom"),
                tagline = obj.optString("tagline", "User theme"),
                base = base,
                accentHex = obj.optString("accentHex", "#D71921"),
                cornerRadiusDp = obj.optInt("cornerRadiusDp", 14).coerceIn(0, 28),
                borderWidthDp = obj.optDouble("borderWidthDp", 1.0).toFloat().coerceIn(0f, 3f),
                useMonospaceAll = obj.optBoolean("useMonospaceAll", false),
                useMonospaceReadouts = obj.optBoolean("useMonospaceReadouts", true),
                uppercaseHeaders = obj.optBoolean("uppercaseHeaders", true),
            )
        }.getOrDefault(CuratedThemes.NOTHING_LIGHT)
    }

    fun saveTheme(spec: JerichoThemeSpec) {
        val obj = JSONObject()
            .put("id", spec.id)
            .put("name", spec.name)
            .put("tagline", spec.tagline)
            .put("base", spec.base.name)
            .put("accentHex", spec.accentHex)
            .put("cornerRadiusDp", spec.cornerRadiusDp)
            .put("borderWidthDp", spec.borderWidthDp.toDouble())
            .put("useMonospaceAll", spec.useMonospaceAll)
            .put("useMonospaceReadouts", spec.useMonospaceReadouts)
            .put("uppercaseHeaders", spec.uppercaseHeaders)
        prefs.edit().putString(KEY_THEME_SPEC, obj.toString()).apply()
    }

    private fun bandToJson(b: FfiPeqBand): JSONObject = JSONObject()
        .put("type", b.filterType.name)
        .put("freq", b.freqHz.toInt())
        .put("gain", b.gainDb.toDouble())
        .put("q", b.q.toDouble())

    private fun bandFromJson(obj: JSONObject): FfiPeqBand = FfiPeqBand(
        filterType = runCatching { FfiFilterType.valueOf(obj.getString("type")) }
            .getOrDefault(FfiFilterType.PEAKING),
        freqHz = obj.getInt("freq").coerceIn(20, 20000).toUShort(),
        gainDb = obj.getDouble("gain").toFloat(),
        q = obj.getDouble("q").toFloat(),
    )

    private fun peqToJson(p: FfiPeqProfile): JSONObject {
        val arr = JSONArray()
        p.bands.forEach { arr.put(bandToJson(it)) }
        return JSONObject()
            .put("preamp", p.preampDb.toDouble())
            .put("bands", arr)
    }

    private fun peqFromJson(obj: JSONObject): FfiPeqProfile {
        val arr = obj.getJSONArray("bands")
        return FfiPeqProfile(
            preampDb = obj.getDouble("preamp").toFloat(),
            bands = List(arr.length()) { i -> bandFromJson(arr.getJSONObject(i)) },
        )
    }

    private fun listenerToJson(l: FfiListenerCalibrationProfile): JSONObject {
        val arr = JSONArray()
        l.bands.forEach { arr.put(bandToJson(it)) }
        return JSONObject()
            .put("id", l.profileId)
            .put("name", l.listenerName)
            .put("balance", l.leftRightBalanceTrimDb.toDouble())
            .put("bands", arr)
    }

    private fun listenerFromJson(obj: JSONObject): FfiListenerCalibrationProfile {
        val arr = obj.getJSONArray("bands")
        return FfiListenerCalibrationProfile(
            profileId = obj.getString("id"),
            listenerName = obj.getString("name"),
            leftRightBalanceTrimDb = obj.getDouble("balance").toFloat(),
            bands = List(arr.length()) { i -> bandFromJson(arr.getJSONObject(i)) },
        )
    }
}
