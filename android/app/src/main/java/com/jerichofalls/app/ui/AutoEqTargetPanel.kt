package com.jerichofalls.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import kotlin.math.pow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A bundled measurement or target. Imported files have no [model], and their [data] is already text. */
internal data class Curve(val model: String?, val name: String, private val data: String) {
    val isTarget get() = model == "Target"

    // Compare the end of the Bluetooth name, so "MOONDROP EDGE 2" is not taken for an Edge.
    fun isFor(device: String?) = model != null && device?.trim()?.endsWith(model, ignoreCase = true) == true

    /** Hz and dB on each line. Bundled curves are stored as 0.1 dB steps between log-spaced points. */
    fun text(): String {
        if (model == null) return data
        var level = 0
        return data.split(' ').mapIndexed { i, step ->
            level += step.toInt()
            "${20 * 500.0.pow(i / 127.0)} ${level / 10.0}"
        }.joinToString("\n")
    }
}

/** Read the bundled table. Each model's first measurement is its default. */
internal fun readCurves(input: InputStream): List<Curve> =
    input.bufferedReader().readLines().filterNot { it.startsWith("#") }.map {
        val (model, name, data) = it.split('\t')
        Curve(model, name, data)
    }

/** Fits an EQ from a measurement to a target. Nothing reaches the earbuds until [onLoad]. */
@Composable
internal fun AutoEqTargetPanel(bandCount: Int, deviceName: String?, onLoad: (FfiPeqProfile) -> Unit) {
    val resources = LocalContext.current.resources
    var curves by remember { mutableStateOf(emptyList<Curve>()) }
    var source by remember { mutableStateOf<Curve?>(null) }
    var target by remember { mutableStateOf<Curve?>(null) }
    var connectedModel by remember { mutableStateOf<String?>(null) }
    var result by remember(source, target, bandCount) { mutableStateOf<Result<FfiTargetFit>?>(null) }

    LaunchedEffect(deviceName) {
        if (curves.isEmpty()) {
            curves = withContext(Dispatchers.IO) {
                resources.openRawResource(R.raw.autoeq_curves).use(::readCurves)
            }
            target = curves.first { it.isTarget }
        }
        // Follow the connected headphones, unless the user picked other ones or a file.
        val match = curves.firstOrNull { it.isFor(deviceName) }
        if (match != null && match.model != connectedModel) {
            if (source == null || (connectedModel != null && source?.model == connectedModel)) source = match
            connectedModel = match.model
        }
    }
    LaunchedEffect(source, target, bandCount) {
        val from = source ?: return@LaunchedEffect
        val to = target ?: return@LaunchedEffect
        result = withContext(Dispatchers.Default) {
            runCatching { fitAutoeqTarget(from.text(), to.text(), bandCount.toUByte()) }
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
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Match a target", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            val (targets, measurements) = curves.partition { it.isTarget }
            CurveMenu("Headphones", source, measurements.distinctBy { it.model }, { it.model ?: it.name }) { source = it }
            source?.model?.let { model ->
                CurveMenu("Measurement", source, measurements.filter { it.model == model }, canImport = false) { source = it }
            }
            CurveMenu("Target", target, targets) { target = it }
            Text(
                text = when {
                    source == null -> "Choose your headphones or import a measurement."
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
            Text(
                text = "Measurements by Super* Review (squig.link)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CurveMenu(
    label: String,
    selected: Curve?,
    curves: List<Curve>,
    title: (Curve) -> String = { it.name },
    canImport: Boolean = true,
    onSelect: (Curve) -> Unit,
) {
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
                onSelect(Curve(null, "Imported file", text.orEmpty()))
            }
        }
    }
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(
            onClick = { open = true },
            modifier = Modifier.fillMaxWidth(),
            shape = LocalJerichoStyle.current.buttonShape,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(selected?.let(title) ?: "Choose…", color = MaterialTheme.colorScheme.onSurface)
            }
            Icon(Icons.Rounded.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (canImport) {
                DropdownMenuItem(
                    text = { Text("Import file…", color = MaterialTheme.colorScheme.primary) },
                    onClick = {
                        open = false
                        picker.launch(arrayOf("*/*"))
                    },
                )
            }
            curves.forEach { curve ->
                DropdownMenuItem(
                    text = { Text(title(curve)) },
                    onClick = {
                        open = false
                        onSelect(curve)
                    },
                )
            }
        }
    }
}
