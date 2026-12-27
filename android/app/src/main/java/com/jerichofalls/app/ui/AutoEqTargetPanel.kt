package com.jerichofalls.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jerichofalls.app.R
import com.jerichofalls.core.FfiPeqProfile
import com.jerichofalls.core.FfiTargetFit
import com.jerichofalls.core.JerichoException
import com.jerichofalls.core.fitAutoeqTarget
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Measurements are named "Model · mode"; targets have no mode. */
internal data class Curve(val name: String, val text: String) {
    val isTarget get() = " · " !in name

    // Compare the end of the Bluetooth name, so "MOONDROP EDGE 2" is not taken for an Edge.
    fun isFor(device: String?) =
        !isTarget && device?.trim()?.endsWith(name.substringBefore(" · "), ignoreCase = true) == true
}

/** Split the bundled table (Hz, then one named column per curve) into Hz/dB text. */
internal fun readCurves(input: InputStream): List<Curve> {
    val rows = input.bufferedReader().readLines().filterNot { it.startsWith("#") }.map { it.split('\t') }
    return rows[0].indices.drop(1).map { i ->
        Curve(rows[0][i], rows.drop(1).joinToString("\n") { "${it[0]} ${it[i]}" })
    }
}

/** Fits an EQ from a measurement to a target. Nothing reaches the earbuds until [onLoad]. */
@Composable
internal fun AutoEqTargetPanel(bandCount: Int, deviceName: String?, onLoad: (FfiPeqProfile) -> Unit) {
    val resources = LocalContext.current.resources
    var curves by remember { mutableStateOf(emptyList<Curve>()) }
    var source by remember { mutableStateOf<Curve?>(null) }
    var target by remember { mutableStateOf<Curve?>(null) }
    var result by remember(source, target, bandCount) { mutableStateOf<Result<FfiTargetFit>?>(null) }

    LaunchedEffect(deviceName) {
        if (curves.isEmpty()) {
            curves = withContext(Dispatchers.IO) {
                resources.openRawResource(R.raw.autoeq_curves).use(::readCurves)
            }
            target = curves.first { it.isTarget }
        }
        if (source == null) source = curves.firstOrNull { it.isFor(deviceName) }
    }
    LaunchedEffect(source, target, bandCount) {
        val from = source ?: return@LaunchedEffect
        val to = target ?: return@LaunchedEffect
        result = withContext(Dispatchers.Default) {
            runCatching { fitAutoeqTarget(from.text, to.text, bandCount.toUByte()) }
        }
    }

    val style = LocalJerichoStyle.current
    val fit = result?.getOrNull()
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = style.cardShape,
        border = jerichoCardBorder(style),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Match a target", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            CurveRow(
                "Measurement · by Super* Review (squig.link)",
                curves.filterNot { it.isTarget }.sortedByDescending { it.isFor(deviceName) },
                source,
            ) { source = it }
            CurveRow("Target", curves.filter { it.isTarget }, target) { target = it }
            Text(
                text = when {
                    source == null -> "Choose your earbuds or import a measurement."
                    fit != null -> "Average error %.1f → %.1f dB. This only cuts, so music gets quieter."
                        .format(fit.beforeDb, fit.afterDb)
                    else -> result?.exceptionOrNull()?.let { (it as? JerichoException.Parse)?.detail ?: "$it" }
                        ?: "Fitting…"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = { fit?.let { onLoad(it.profile) } },
                enabled = fit != null,
                modifier = Modifier.fillMaxWidth(),
                shape = style.buttonShape,
            ) {
                Text("Load $bandCount-Band EQ")
            }
        }
    }
}

@Composable
private fun CurveRow(label: String, curves: List<Curve>, selected: Curve?, onSelect: (Curve) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val text = withContext(Dispatchers.IO) {
                    runCatching {
                        // Stop at 256 KiB in case this isn't a text file.
                        resolver.openInputStream(uri)?.use {
                            it.buffered().iterator().asSequence().take(1 shl 18).toList().toByteArray().decodeToString()
                        }
                    }.getOrNull()
                }
                onSelect(Curve("Imported", text.orEmpty()))
            }
        }
    }
    Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val imported = selected != null && selected !in curves
        FilterChip(
            selected = imported,
            onClick = { picker.launch(arrayOf("*/*")) },
            label = { Text(if (imported) "Imported" else "Import…") },
        )
        curves.forEach { curve ->
            FilterChip(selected = curve == selected, onClick = { onSelect(curve) }, label = { Text(curve.name) })
        }
    }
}
