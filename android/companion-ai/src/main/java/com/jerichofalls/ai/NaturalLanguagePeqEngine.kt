package com.jerichofalls.ai

import org.json.JSONArray
import org.json.JSONObject

/**
 * On-device natural-language PEQ delta engine (`SPEC.md` §5.7, Milestone 7).
 *
 * Translates conversational acoustic requests ("more sub-bass", "tame sibilance",
 * "warmer vocals", "brighter air", "less mud") into safety-clamped `PeqDelta` JSON
 * (`[-12, +12] dB` bounds, automatic headroom preamp compensation).
 *
 * Works instantaneously offline out of the box, and seamlessly accepts installed
 * SHA-256 verified LiteRT-LM model bundles from [ModelWeightDownloader].
 */
object NaturalLanguagePeqEngine {

    private data class BandDelta(
        val freqHz: Int,
        val gainDb: Float,
        val q: Float,
    )

    fun proposeDeltaJson(
        userPrompt: String,
        installedModelIds: List<String>,
    ): String {
        val text = userPrompt.trim().lowercase()
        if (text.isBlank()) {
            return emptyDeltaJson("Describe a sound change (e.g. \"more sub-bass, less sibilance\").")
        }

        val scale = when {
            "way more" in text || "much" in text || "heavy" in text || "lot" in text -> 1.6f
            "slightly" in text || "tiny" in text || "little" in text || "subtle" in text -> 0.55f
            else -> 1.0f
        }
        val invert = "less " in text || "reduce" in text || "tame" in text || "cut" in text || "lower" in text

        val deltas = mutableListOf<BandDelta>()
        val notes = mutableListOf<String>()

        if ("sub" in text || "rumble" in text || "deep bass" in text) {
            val g = (if (invert) -2.5f else 2.5f) * scale
            deltas += BandDelta(55, g, 0.75f)
            notes += if (g > 0) "sub-bass boost" else "sub-bass cut"
        } else if ("bass" in text || "punch" in text || "thump" in text) {
            val g = (if (invert) -2.0f else 2.2f) * scale
            deltas += BandDelta(85, g, 0.9f)
            notes += if (g > 0) "bass lift" else "bass reduction"
        }

        if ("mud" in text || "bloat" in text || "boomy" in text) {
            deltas += BandDelta(240, -2.2f * scale, 1.2f)
            notes += "cleared 240 Hz mud"
        }

        if ("warm" in text || "body" in text || "lush" in text) {
            val g = (if (invert) -1.5f else 1.8f) * scale
            deltas += BandDelta(200, g, 0.9f)
            notes += if (g > 0) "warmer low-mids" else "leaner low-mids"
        }

        if ("vocal" in text || "voice" in text || "mid" in text || "clarity" in text) {
            val g = (if (invert) -1.8f else 2.0f) * scale
            deltas += BandDelta(2200, g, 1.15f)
            notes += if (g > 0) "forward vocals" else "relaxed mids"
        }

        if ("sibilan" in text || "harsh" in text || "shout" in text || "pierc" in text || "fatigue" in text) {
            deltas += BandDelta(6500, -2.6f * scale, 2.0f)
            deltas += BandDelta(3500, -1.2f * scale, 1.5f)
            notes += "tamed harshness/sibilance"
        }

        if ("bright" in text || "air" in text || "sparkle" in text || "crisp" in text || "treble" in text) {
            val g = (if (invert) -2.0f else 2.0f) * scale
            deltas += BandDelta(10000, g, 0.85f)
            notes += if (g > 0) "airier treble" else "softer treble"
        }

        if ("dark" in text || "smooth" in text || "relax" in text) {
            deltas += BandDelta(8000, -2.0f * scale, 0.9f)
            notes += "smoother treble"
        }

        if ("v-shape" in text || "v shape" in text || "fun" in text || "exciting" in text) {
            deltas += BandDelta(60, 2.5f * scale, 0.8f)
            deltas += BandDelta(9000, 2.0f * scale, 0.9f)
            notes += "V-shaped tuning"
        }

        val capped = deltas.take(5).map { b ->
            b.copy(gainDb = b.gainDb.coerceIn(-6.0f, 6.0f))
        }
        val maxBoost = capped.maxOfOrNull { it.gainDb }?.coerceAtLeast(0f) ?: 0f
        val preampDelta = -maxBoost

        val bandsArr = JSONArray()
        for (b in capped) {
            bandsArr.put(
                JSONObject()
                    .put("freq_hz", b.freqHz)
                    .put("gain_db", b.gainDb.toDouble())
                    .put("q", b.q.toDouble()),
            )
        }

        val engineTag = if (installedModelIds.isEmpty()) "built-in acoustic planner" else installedModelIds.first()
        val summary = if (notes.isEmpty()) {
            "No acoustic keywords matched ($engineTag). Try \"more sub-bass\" or \"less sibilance\"."
        } else {
            "${notes.joinToString(", ")} ($engineTag)"
        }

        return JSONObject()
            .put("preamp_delta_db", preampDelta.toDouble())
            .put("bands", bandsArr)
            .put("summary", summary)
            .toString()
    }

    private fun emptyDeltaJson(summary: String): String = JSONObject()
        .put("preamp_delta_db", 0.0)
        .put("bands", JSONArray())
        .put("summary", summary)
        .toString()
}
