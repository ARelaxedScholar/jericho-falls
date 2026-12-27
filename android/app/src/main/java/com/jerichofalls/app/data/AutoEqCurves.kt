package com.jerichofalls.app.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.jerichofalls.core.parseResponseCurve
import java.io.ByteArrayOutputStream
import java.io.InputStream

internal data class ResponseCurve(val name: String, val levels: List<Double>)

// A document provider need not report a size. Bound the stream itself before
// decoding or copying it across UniFFI. No broad storage permission needed.
internal fun InputStream.readCurve(): List<Double> {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(bytes.size() + count <= 256 * 1024) { "File exceeds 256 KiB" }
        bytes.write(buffer, 0, count)
    }
    return parseResponseCurve(bytes.toByteArray().decodeToString(throwOnInvalidSequence = true))
}

/** Called on Dispatchers.IO. Only explicitly imported targets are retained. */
internal class AutoEqCurves(private val context: Context) {
    private val saved by lazy { context.getSharedPreferences("autoeq-targets-v1", Context.MODE_PRIVATE) }

    fun read(uri: Uri): ResponseCurve {
        val resolver = context.contentResolver
        val levels = requireNotNull(resolver.openInputStream(uri)) { "Cannot open file" }.use { it.readCurve() }
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }.orEmpty().trim().take(80).ifBlank { "Imported curve" }
        return ResponseCurve(name, levels)
    }

    // Keep only the validated analysis grid, not the file, URI or a persistent grant.
    fun save(curve: ResponseCurve) {
        require(!saved.contains(curve.name)) { "Target already exists. Remove it first or rename the file." }
        require(saved.all.size < 16) { "Remove a saved target before importing another." }
        check(saved.edit().putString(curve.name, curve.levels.joinToString(",")).commit())
    }

    fun remove(curve: ResponseCurve) {
        check(saved.edit().remove(curve.name).commit())
    }

    fun load(): List<ResponseCurve> = saved.all.mapNotNull { (name, value) ->
        val levels = (value as? String)?.split(',')?.map { it.toDoubleOrNull() ?: return@mapNotNull null }
            ?: return@mapNotNull null
        ResponseCurve(name, levels)
    }.sortedBy { it.name }
}
