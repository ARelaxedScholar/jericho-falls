package com.jerichofalls.app.data

import com.jerichofalls.core.TargetLimits
import com.jerichofalls.core.fitAutoeqTarget
import java.io.InputStream

internal enum class CurveKind(val label: String) { Measurement("Measurement"), Target("Target") }

/** Plain Hz/dB data, not a provider URI. Imported measurements can optionally be linked by model. */
internal data class AutoEqCurve(val name: String, val text: String, val model: String? = null) {
    val label get() = if (model == null) name else "$model · $name"
}

/** Don't silently apply a different headphone's measurement when the active device changes. */
internal fun List<AutoEqCurve>.forModel(model: String?): AutoEqCurve? =
    firstOrNull { it.model == model }

private const val MAX_CURVE_BYTES = 256 * 1024
internal const val MAX_IMPORTS = 12

/** Never silently truncate an FFT export or replace a working import with an invalid file. */
internal fun readAutoEqImport(
    input: InputStream,
    displayName: String?,
    model: String?,
    limits: TargetLimits,
): AutoEqCurve {
    val bytes = ByteArray(MAX_CURVE_BYTES + 1)
    var size = 0
    while (size < bytes.size) {
        val n = input.read(bytes, size, bytes.size - size)
        if (n < 0) break
        require(n > 0) { "Could not read the file." }
        size += n
    }
    require(size <= MAX_CURVE_BYTES) { "Choose a file up to 256 KiB." }
    val text = bytes.decodeToString(0, size, throwOnInvalidSequence = true).removePrefix("\uFEFF")
    require('\u0000' !in text) { "Choose a UTF-8 text file." }
    // A zero-band preview validates with the Rust parser before either input is saved.
    fitAutoeqTarget(text, "20 0\n10000 0", 0u, limits)
    val name = displayName.orEmpty().substringAfterLast('/').filterNot(Char::isISOControl).trim().take(80)
    return AutoEqCurve(name.ifEmpty { "Imported curve" }, text, model)
}

/** Most recent first. Distinct files with the same display name never overwrite each other. */
internal fun List<AutoEqCurve>.withImport(curve: AutoEqCurve): List<AutoEqCurve> {
    val other = filterNot { it.model == curve.model && it.text == curve.text }
    require(other.size < MAX_IMPORTS) { "Remove a saved curve before importing another." }
    var candidate = curve
    var suffix = 2
    while (other.any { it.label == candidate.label }) {
        candidate = curve.copy(name = "${curve.name} (${suffix++})")
    }
    return listOf(candidate) + other
}
