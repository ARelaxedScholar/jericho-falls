package com.jerichofalls.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.jerichofalls.app.R
import com.jerichofalls.app.data.AutoEqCurves
import com.jerichofalls.app.data.ResponseCurve
import com.jerichofalls.app.data.readCurve
import com.jerichofalls.core.FfiPeqProfile
import com.jerichofalls.core.FfiTargetFit
import com.jerichofalls.core.JerichoException
import com.jerichofalls.core.fitAutoeqTarget
import com.jerichofalls.core.serializeAutoeqTxt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Picking a file or changing a target never commits an EQ, even in Live mode. */
@Composable
internal fun AutoEqTargetPanel(bandCount: Int, onUseProfile: (FfiPeqProfile) -> Unit) {
    val context = LocalContext.current.applicationContext
    val store = remember { AutoEqCurves(context) }
    val scope = rememberCoroutineScope()
    var builtIns by remember { mutableStateOf(emptyList<ResponseCurve>()) }
    var custom by remember { mutableStateOf(emptyList<ResponseCurve>()) }
    var selected by remember { mutableStateOf<ResponseCurve?>(null) }
    var measurement by remember { mutableStateOf<ResponseCurve?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }

    suspend fun load(block: suspend () -> Unit) {
        busy = true
        error = null
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: JerichoException.Parse) {
            error = e.detail
        } catch (e: IllegalArgumentException) {
            error = e.message ?: "Invalid curve"
        } catch (_: Exception) {
            error = "Could not read or save this curve. Choose a UTF-8 text file."
        } finally {
            busy = false
        }
    }

    LaunchedEffect(store) {
        load {
            builtIns = withContext(Dispatchers.IO) {
                listOf(
                    "HiFiEndgame MKV" to R.raw.target_hifiendgame_mkv,
                    "PEQdB Diamond" to R.raw.target_peqdb_diamond,
                    "PEQdB Ultra" to R.raw.target_peqdb_ultra,
                ).map { (name, id) ->
                    ResponseCurve(name, context.resources.openRawResource(id).use { it.readCurve() })
                }
            }
            if (selected == null) selected = builtIns.firstOrNull()
            custom = withContext(Dispatchers.IO) { store.load() }
        }
    }

    fun importFile(uri: Uri?, asTarget: Boolean) {
        if (uri == null) return
        scope.launch {
            load {
                val curve = withContext(Dispatchers.IO) {
                    store.read(uri).also { if (asTarget) store.save(it) }
                }
                if (asTarget) {
                    custom = withContext(Dispatchers.IO) { store.load() }
                    selected = curve
                } else {
                    measurement = curve
                }
            }
        }
    }
    val pickMeasurement = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        importFile(it, asTarget = false)
    }
    val pickTarget = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        importFile(it, asTarget = true)
    }
    // Some document providers label .txt, .csv or .frd as application/octet-stream.
    val types = arrayOf("*/*")
    val target = selected
    val source = measurement
    Card(modifier = Modifier.fillMaxWidth(), shape = LocalJerichoStyle.current.cardShape) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Match a target", style = MaterialTheme.typography.titleMedium)
            Text(
                "Choose a raw measurement for your earbuds and a target from the same measuring rig. " +
                    "Use two columns (Hz, dB), covering 20 Hz–10 kHz, up to 256 KiB. Files stay on this device.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(
                onClick = { pickMeasurement.launch(types) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(source?.let { "Measurement: ${it.name}" } ?: "Choose measurement") }
            Box {
                OutlinedButton(
                    onClick = { menuOpen = true },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Target: ${target?.name ?: "Select"} ▾") }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    (builtIns + custom).forEach { curve ->
                        DropdownMenuItem(
                            text = { Text(if (curve in custom) "Custom · ${curve.name}" else curve.name) },
                            onClick = {
                                selected = curve
                                error = null
                                menuOpen = false
                            },
                        )
                    }
                }
            }
            TextButton(onClick = { pickTarget.launch(types) }, enabled = !busy) {
                Text("Import custom target")
            }
            if (target != null && target in custom) {
                TextButton(onClick = { confirmRemove = true }, enabled = !busy) { Text("Remove custom target") }
                if (confirmRemove) {
                    AlertDialog(
                        onDismissRequest = { confirmRemove = false },
                        title = { Text("Remove ${target.name}?") },
                        text = { Text("Only the saved target is removed. Your file and current EQ are unchanged.") },
                        confirmButton = {
                            TextButton(onClick = {
                                confirmRemove = false
                                scope.launch {
                                    load {
                                        withContext(Dispatchers.IO) { store.remove(target) }
                                        custom = custom - target
                                        selected = builtIns.firstOrNull()
                                    }
                                }
                            }) { Text("Remove") }
                        },
                        dismissButton = {
                            TextButton(onClick = { confirmRemove = false }) { Text("Cancel") }
                        },
                    )
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (busy) Text("Loading curves…")
            if (!busy && source != null && target != null) {
                // Drop any old preview immediately when an input changes, including band mode.
                key(source, target, bandCount) {
                    FitPreview(source, target, bandCount, onUseProfile)
                }
            }
        }
    }
}

@Composable
private fun FitPreview(source: ResponseCurve, target: ResponseCurve, count: Int, onUse: (FfiPeqProfile) -> Unit) {
    var preview by remember { mutableStateOf<FfiTargetFit?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var showFilters by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            preview = withContext(Dispatchers.Default) {
                fitAutoeqTarget(source.levels, target.levels, count.toUByte())
            }
        } catch (e: JerichoException.Parse) {
            error = e.detail
        }
    }
    val fit = preview
    if (fit == null) {
        Text(error ?: "Fitting $count bands…")
        return
    }
    Text("Estimated RMS error: %.2f → %.2f dB".format(fit.beforeDb, fit.afterDb))
    Text(
        "Level-matched, cuts only. This estimate excludes calibration, loudness and hardware refitting. " +
            "Loading replaces your current EQ and applies it in Live mode or with Phone DSP on.",
        style = MaterialTheme.typography.bodySmall,
    )
    TextButton(onClick = { showFilters = !showFilters }) {
        Text(if (showFilters) "Hide filters" else "Preview $count filters")
    }
    if (showFilters) {
        SelectionContainer { Text(serializeAutoeqTxt(fit.profile), style = MaterialTheme.typography.bodySmall) }
    }
    Button(
        onClick = {
            onUse(fit.profile)
            loaded = true
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(if (loaded) "Reload $count-band EQ" else "Load $count-band EQ")
    }
    if (loaded) Text("Loaded into the editor. Use + Save to keep a preset.", style = MaterialTheme.typography.bodySmall)
}
