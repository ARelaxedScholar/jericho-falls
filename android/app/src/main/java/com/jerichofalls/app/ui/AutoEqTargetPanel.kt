package com.jerichofalls.app.ui

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.jerichofalls.app.R
import com.jerichofalls.app.bluetooth.DeviceMatcher
import com.jerichofalls.app.data.AutoEqCurve
import com.jerichofalls.app.data.CurveKind
import com.jerichofalls.app.data.LocalProfileStore
import com.jerichofalls.app.data.forModel
import com.jerichofalls.app.data.readAutoEqImport
import com.jerichofalls.app.data.withImport
import com.jerichofalls.core.FfiPeqProfile
import com.jerichofalls.core.FfiTargetFit
import com.jerichofalls.core.JerichoException
import com.jerichofalls.core.TargetLimits
import com.jerichofalls.core.fitAutoeqTarget
import java.io.InputStream
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Read bundled curves off the UI thread, expanding delta-coded tenths of a dB. */
internal fun readCurves(input: InputStream): List<AutoEqCurve> =
    input.bufferedReader().readLines().filterNot { it.startsWith("#") }.map {
        val (model, name, data) = it.split('\t')
        var level = 0
        val text = data.split(' ').mapIndexed { i, step ->
            level += step.toInt()
            "${20 * 500.0.pow(i / 127.0)} ${level / 10.0}"
        }.joinToString("\n")
        AutoEqCurve(name, text, model.takeUnless { it == "Target" })
    }

/** Fits an EQ from a measurement to a target. Nothing reaches the earbuds until [onLoad]. */
@Composable
internal fun AutoEqTargetPanel(bandCount: Int, deviceName: String?, onLoad: (FfiPeqProfile) -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { LocalProfileStore(context) }
    var curves by remember { mutableStateOf(emptyList<AutoEqCurve>()) }
    var limits by remember { mutableStateOf(TargetLimits()) }
    var advanced by remember { mutableStateOf(false) }
    val model = remember(deviceName) { DeviceMatcher.autoEqModel(deviceName) }

    LaunchedEffect(store) {
        val (bundled, saved) = withContext(Dispatchers.IO) {
            context.resources.openRawResource(R.raw.autoeq_curves).use(::readCurves) to store.loadAutoEqLimits()
        }
        limits = saved
        curves = bundled
    }
    if (advanced) {
        TargetLimitsDialog(limits, onDismiss = { advanced = false }) {
            store.saveAutoEqLimits(it)
            limits = it
            advanced = false
        }
    }

    val style = LocalJerichoStyle.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = style.cardShape,
        border = jerichoCardBorder(style),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Match a target", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            if (curves.isEmpty()) {
                Text("Loading curves…")
                return@Column
            }
            val (targets, measurements) = remember(curves) { curves.partition { it.model == null } }
            val source = CurveMenu(CurveKind.Measurement, store, limits, measurements, model)
            val target = CurveMenu(CurveKind.Target, store, limits, targets)
            var result by remember(source, target, bandCount, limits) { mutableStateOf<Result<FfiTargetFit>?>(null) }
            LaunchedEffect(source, target, bandCount, limits) {
                if (source == null || target == null) return@LaunchedEffect
                val constraints = limits
                result = withContext(Dispatchers.Default) {
                    runCatching { fitAutoeqTarget(source.text, target.text, bandCount.toUByte(), constraints) }
                }
            }
            val fit = result?.getOrNull()
            TextButton(
                onClick = { advanced = true },
                enabled = curves.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                val lift = limits.trebleLiftDb?.let { "$it dB" } ?: "Off"
                Text("Advanced · ${limits.minHz}–${limits.maxHz} Hz · Treble limit: $lift")
            }
            Text(
                text = when {
                    source == null -> "Choose your headphones or import a measurement."
                    fit != null -> "Fit error %.1f → %.1f dB. Cuts only. Check volume before switching EQs."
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

/** Edit a draft. Refit updates the preview, never the active EQ. */
@Composable
private fun TargetLimitsDialog(current: TargetLimits, onDismiss: () -> Unit, onRefit: (TargetLimits) -> Unit) {
    var minHz by remember { mutableStateOf(current.minHz.toString()) }
    var maxHz by remember { mutableStateOf(current.maxHz.toString()) }
    var minQ by remember { mutableStateOf(current.minQ.toString()) }
    var maxQ by remember { mutableStateOf(current.maxQ.toString()) }
    var cut by remember { mutableStateOf(current.maxCutDb.toInt()) }
    var lift by remember { mutableStateOf(current.trebleLiftDb?.toInt()) }
    val low = minHz.toIntOrNull() ?: 0
    val high = maxHz.toIntOrNull() ?: 0
    val wide = minQ.replace(',', '.').toFloatOrNull() ?: 0f
    val narrow = maxQ.replace(',', '.').toFloatOrNull() ?: 0f
    val error = when {
        low !in 20..9999 || high !in (low + 1)..10000 -> "Choose increasing frequencies from 20 to 10000 Hz."
        wide !in 0.4f..4f || narrow !in wide..4f -> "Choose a Q range within 0.4 to 4.0."
        else -> null
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Advanced AutoEq") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Treble lift limit: ${lift?.let { "$it dB" } ?: "Off"}")
                Slider(
                    value = (lift ?: 7).toFloat(), valueRange = 0f..7f, steps = 6,
                    onValueChange = { lift = it.roundToInt().takeIf { db -> db <= 6 } },
                )
                Text(
                    "Limits the requested lift relative to the mids, gradually from 3 to 6 kHz. Slide right to Off for the original target.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text("Max cut per band: $cut dB")
                Slider(value = cut.toFloat(), onValueChange = { cut = it.roundToInt() }, valueRange = 1f..12f, steps = 10)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LimitField("Min Hz", minHz, Modifier.weight(1f)) { minHz = it }
                    LimitField("Max Hz", maxHz, Modifier.weight(1f)) { maxHz = it }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LimitField("Min Q", minQ, Modifier.weight(1f), decimal = true) { minQ = it }
                    LimitField("Max Q", maxQ, Modifier.weight(1f), decimal = true) { maxQ = it }
                }
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = {
                    val defaults = TargetLimits()
                    minHz = defaults.minHz.toString()
                    maxHz = defaults.maxHz.toString()
                    minQ = defaults.minQ.toString()
                    maxQ = defaults.maxQ.toString()
                    cut = defaults.maxCutDb.toInt()
                    lift = defaults.trebleLiftDb?.toInt()
                }) { Text("Reset to defaults") }
            }
        },
        confirmButton = {
            Button(enabled = error == null, onClick = {
                onRefit(TargetLimits(low.toUShort(), high.toUShort(), wide, narrow, cut.toUByte(), lift?.toUByte()))
            }) { Text("Refit") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun LimitField(label: String, value: String, modifier: Modifier, decimal: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = onChange, modifier = modifier, label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number),
    )
}

@Composable
private fun CurveMenu(
    kind: CurveKind,
    store: LocalProfileStore,
    limits: TargetLimits,
    bundled: List<AutoEqCurve>,
    model: String? = null,
): AutoEqCurve? {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf(emptyList<AutoEqCurve>()) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var manual by remember(model) { mutableStateOf<AutoEqCurve?>(null) }
    val selected = manual ?: saved.forModel(model) ?: bundled.forModel(model)
    var open by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<AutoEqCurve?>(null) }
    var linkTo by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(store, kind) {
        try {
            saved = withContext(Dispatchers.IO) { store.loadAutoEqImports(kind) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Could not read saved curves."
        } finally {
            busy = false
        }
    }

    fun update(importing: Boolean, change: () -> List<AutoEqCurve>) {
        busy = true
        error = null
        scope.launch {
            try {
                saved = withContext(Dispatchers.IO) { change() }
                manual = if (importing) saved.first() else null
            } catch (e: CancellationException) {
                throw e
            } catch (_: JerichoException.Parse) {
                error = "Choose increasing Hz/dB data covering ${limits.minHz}–${limits.maxHz} Hz."
            } catch (e: IllegalArgumentException) {
                error = e.message ?: "Invalid file."
            } catch (_: Exception) {
                error = "Could not read or save the curve. Choose a UTF-8 text file."
            } finally {
                busy = false
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val linkedModel = linkTo
            update(importing = true) {
                val column = OpenableColumns.DISPLAY_NAME
                val name = runCatching {
                    resolver.query(uri, arrayOf(column), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(it.getColumnIndexOrThrow(column)) else null
                    }
                }.getOrNull()
                val curve = checkNotNull(resolver.openInputStream(uri)).use {
                    readAutoEqImport(it, name, linkedModel, limits)
                }
                store.updateAutoEqImports(kind) { it.withImport(curve) }
            }
        }
    }
    Box {
        OutlinedButton(
            onClick = { open = true },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            shape = LocalJerichoStyle.current.buttonShape,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(kind.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(if (busy) "Reading…" else selected?.label ?: "Choose…", color = MaterialTheme.colorScheme.onSurface)
            }
            Icon(Icons.Rounded.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (model != null) {
                DropdownMenuItem(text = { Text("Import for $model…") }, onClick = {
                    open = false
                    linkTo = model
                    picker.launch(arrayOf("*/*"))
                })
            }
            DropdownMenuItem(text = { Text("Import file…", color = MaterialTheme.colorScheme.primary) }, onClick = {
                open = false
                linkTo = null
                picker.launch(arrayOf("*/*"))
            })
            if (selected != null && selected in saved) {
                DropdownMenuItem(text = { Text("Remove saved copy…") }, onClick = {
                    open = false
                    removing = selected
                })
            }
            (saved + bundled).forEach { curve ->
                DropdownMenuItem(text = { Text(curve.label) }, onClick = {
                    open = false
                    error = null
                    manual = curve
                })
            }
        }
    }
    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    removing?.let { curve ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${curve.label}?") },
            text = { Text("Only the saved copy is removed. Your file and active EQ won’t change.") },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    update(importing = false) { store.updateAutoEqImports(kind) { it - curve } }
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } },
        )
    }
    return selected.takeUnless { busy }
}
