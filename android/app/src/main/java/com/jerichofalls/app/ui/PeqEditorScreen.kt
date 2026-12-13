package com.jerichofalls.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jerichofalls.app.data.CommunityPresets
import com.jerichofalls.app.data.SavedPeqPreset
import com.jerichofalls.core.DeviceSession
import com.jerichofalls.core.FfiFilterType
import com.jerichofalls.core.FfiListenerCalibrationProfile
import com.jerichofalls.core.FfiPeqBand
import com.jerichofalls.core.FfiPeqProfile
import com.jerichofalls.core.computeIso226CompensationBands
import com.jerichofalls.core.computePeqResponseDb
import com.jerichofalls.core.parseAutoeqTxt
import com.jerichofalls.core.serializeAutoeqTxt
import java.util.UUID
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

private data class EditableBand(
    val label: String,
    val freqHz: Int,
    val gainDb: Float,
    val q: Float,
)

private fun defaultFlatBands(): List<EditableBand> = listOf(
    EditableBand("Sub", 60, 0f, 0.71f),
    EditableBand("Bass", 250, 0f, 1.0f),
    EditableBand("Mid", 1000, 0f, 1.0f),
    EditableBand("Upper", 4000, 0f, 1.0f),
    EditableBand("Treble", 10000, 0f, 0.71f),
)

private fun freqToSlider(freqHz: Int): Float {
    val clamped = freqHz.coerceIn(20, 16000).toFloat()
    return (ln(clamped / 20f) / ln(16000f / 20f)).coerceIn(0f, 1f)
}

private fun sliderToFreq(pos: Float): Int {
    val hz = 20.0 * (800.0).pow(pos.coerceIn(0f, 1f).toDouble())
    return hz.roundToInt().coerceIn(20, 16000)
}

private fun formatHzCompact(hz: Int): String =
    if (hz >= 1000) {
        val khz = hz / 1000f
        if (khz == khz.roundToInt().toFloat()) "${khz.roundToInt()}k" else "${"%.1f".format(khz)}k"
    } else {
        "${hz}"
    }

private fun formatHzFull(hz: Int): String =
    if (hz >= 1000) "${"%.1f".format(hz / 1000f)} kHz" else "$hz Hz"

/**
 * Lightspeed 5-Band Parametric EQ Editor (`SPEC.md` §5.2):
 * - Instant Auto-Apply on slider release (`onValueChangeFinished`) so you hear
 *   every tweak live on your Space Travel 2 with zero extra Apply tap.
 * - Band markers plotted directly on the live 64-point log-frequency canvas.
 * - Separate Preamp bar with 1-tap Auto-Headroom (prevents clipping).
 * - Built-in + Custom Presets bar with save & delete.
 */
@Composable
fun PeqEditorScreen(
    session: DeviceSession,
    activeListener: FfiListenerCalibrationProfile?,
    initialProfile: FfiPeqProfile?,
    customPresets: List<SavedPeqPreset>,
    isConnected: Boolean,
    onPersistPeq: (FfiPeqProfile) -> Unit,
    onSaveCustomPreset: (SavedPeqPreset) -> Unit,
    onDeleteCustomPreset: (String) -> Unit,
    onSendPeqFrames: (List<ByteArray>) -> Unit,
    modifier: Modifier = Modifier,
) {
    fun profileToEditableBands(profile: FfiPeqProfile?): List<EditableBand> {
        val defaults = defaultFlatBands()
        if (profile == null) return defaults
        return defaults.mapIndexed { i, fallback ->
            val src = profile.bands.getOrNull(i)
            if (src != null) {
                fallback.copy(
                    freqHz = src.freqHz.toInt().coerceIn(20, 16000),
                    gainDb = src.gainDb.coerceIn(-12f, 12f),
                    q = src.q.coerceIn(0.4f, 4.0f),
                )
            } else {
                fallback
            }
        }
    }

    var bands by remember(initialProfile) { mutableStateOf(profileToEditableBands(initialProfile)) }
    var preampDb by remember(initialProfile) {
        mutableFloatStateOf(initialProfile?.preampDb?.coerceIn(-12f, 6f) ?: 0f)
    }
    var selectedBandIndex by remember { mutableIntStateOf(0) }
    var activePresetId by remember { mutableStateOf<String?>(null) }
    var liveAutoApply by remember { mutableStateOf(true) }
    var iso226Enabled by remember { mutableStateOf(false) }
    var showAutoEq by remember { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var newPresetName by remember { mutableStateOf("") }
    var autoeqInput by remember { mutableStateOf("") }
    var statusText by remember {
        mutableStateOf(
            if (isConnected) "Live sync on · release any slider to hear it immediately"
            else "Connect earbuds on Home to hear live changes",
        )
    }

    val allPresets = remember(customPresets) { CommunityPresets.ALL + customPresets }
    val selectedCustomPreset = remember(activePresetId, customPresets) {
        customPresets.firstOrNull { it.id == activePresetId }
    }

    fun buildProfile(bList: List<EditableBand>, pre: Float): FfiPeqProfile = FfiPeqProfile(
        preampDb = pre,
        bands = bList.map { b ->
            FfiPeqBand(
                filterType = FfiFilterType.PEAKING,
                freqHz = b.freqHz.toUShort(),
                gainDb = b.gainDb,
                q = b.q,
            )
        },
    )

    val currentProfile = remember(preampDb, bands) { buildProfile(bands, preampDb) }

    val logGrid = remember {
        List(64) { idx -> 20.0 * (1000.0).pow(idx.toDouble() / 63.0) }
    }
    // Live 3-layer composite response: Layer 0 (Ear Calibration) + Layer 1 (PEQ) + Layer 2 (ISO 226).
    val compositeResponseDb = remember(currentProfile, activeListener, iso226Enabled) {
        val layer0Bands = activeListener?.bands.orEmpty()
        val layer2Bands = if (iso226Enabled) computeIso226CompensationBands(65.0f, 80.0f) else emptyList()
        val combined = FfiPeqProfile(
            preampDb = currentProfile.preampDb,
            bands = currentProfile.bands + layer0Bands + layer2Bands,
        )
        computePeqResponseDb(combined, logGrid)
    }
    val activeLayersSummary = remember(activeListener, iso226Enabled) {
        buildList {
            add("5-Band PEQ")
            if (activeListener != null) add(activeListener.listenerName)
            if (iso226Enabled) add("ISO 226")
        }.joinToString(" + ")
    }

    fun commitProfile(profile: FfiPeqProfile, forceSend: Boolean = false) {
        onPersistPeq(profile)
        session.setLayer1Profile(profile)
        if ((liveAutoApply || forceSend) && isConnected) {
            runCatching { session.encodeApplyCompositeEq() }
                .onSuccess { res ->
                    onSendPeqFrames(res.frames)
                    statusText = "Synced live to Space Travel 2"
                }
                .onFailure { err -> statusText = "PEQ error: ${err.message}" }
        }
    }

    val activeBand = bands[selectedBandIndex]
    val style = LocalJerichoStyle.current
    val cardBorder = jerichoCardBorder(style)

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Header + Reset Flat + Live Sync pill (compact, never wraps).
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = formatSectionLabel("Parametric EQ", style),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = liveAutoApply,
                    onClick = { liveAutoApply = !liveAutoApply },
                    label = { Text(if (liveAutoApply) "Live" else "Manual") },
                )
                OutlinedButton(
                    onClick = {
                        val flatBands = defaultFlatBands()
                        bands = flatBands
                        preampDb = 0f
                        activePresetId = "builtin_flat"
                        iso226Enabled = false
                        val flat = buildProfile(flatBands, 0f)
                        onPersistPeq(flat)
                        session.resetEqFlat()
                        if (isConnected) {
                            runCatching { session.encodeApplyCompositeEq() }
                                .onSuccess { res ->
                                    onSendPeqFrames(res.frames)
                                    statusText = "Reset to Flat (0.0 dB)"
                                }
                        } else {
                            statusText = "Reset to Flat (0.0 dB)"
                        }
                    },
                ) {
                    Text("Flat")
                }
            }
        }

        // Single-line Presets Bar (+ Save chip inline for zero vertical waste).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            allPresets.forEach { preset ->
                FilterChip(
                    selected = activePresetId == preset.id,
                    onClick = {
                        activePresetId = preset.id
                        val nextBands = profileToEditableBands(preset.profile)
                        val nextPre = preset.profile.preampDb.coerceIn(-12f, 6f)
                        bands = nextBands
                        preampDb = nextPre
                        commitProfile(buildProfile(nextBands, nextPre), forceSend = true)
                        statusText = "${preset.name} · ${preset.subtitle}"
                    },
                    label = { Text(preset.name) },
                )
            }
            FilterChip(
                selected = false,
                onClick = { showSaveDialog = true },
                label = { Text("+ Save") },
            )
            if (selectedCustomPreset != null) {
                FilterChip(
                    selected = false,
                    onClick = {
                        onDeleteCustomPreset(selectedCustomPreset.id)
                        activePresetId = null
                        statusText = "Deleted \"${selectedCustomPreset.name}\""
                    },
                    label = { Text("Delete") },
                )
            }
        }

        // Directly Draggable Interactive Log-Frequency Curve Canvas.
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = style.cardShape,
            border = cardBorder,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = activeLayersSummary,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "B${selectedBandIndex + 1} · ${formatHzCompact(activeBand.freqHz)}Hz · ${"%+.1f".format(activeBand.gainDb)}dB",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                PeqCurveCanvas(
                    responseDb = compositeResponseDb,
                    bands = bands,
                    selectedBandIndex = selectedBandIndex,
                    lineColor = MaterialTheme.colorScheme.primary,
                    gridColor = MaterialTheme.colorScheme.outlineVariant,
                    onSelectBand = { idx -> selectedBandIndex = idx },
                    onDragBand = { idx, newFreqHz, newGainDb ->
                        selectedBandIndex = idx
                        activePresetId = null
                        bands = bands.toMutableList().also {
                            it[idx] = it[idx].copy(freqHz = newFreqHz, gainDb = newGainDb)
                        }
                    },
                    onDragFinished = {
                        commitProfile(buildProfile(bands, preampDb))
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(195.dp)
                        .padding(top = 8.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("20Hz", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Drag any dot directly · 1kHz", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("20kHz", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        // 5-Band Selector Chips showing real Hz + Gain.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            bands.forEachIndexed { idx, band ->
                FilterChip(
                    selected = selectedBandIndex == idx,
                    onClick = { selectedBandIndex = idx },
                    modifier = Modifier.weight(1f),
                    label = {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = formatHzCompact(band.freqHz),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "%+.1f".format(band.gainDb),
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    },
                )
            }
        }

        // Active Band Controls (Gain, Frequency, Q) with Instant Auto-Apply on release.
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = style.cardShape,
            border = cardBorder,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Band ${selectedBandIndex + 1} · ${activeBand.label}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    TextButton(
                        onClick = {
                            val updated = bands.toMutableList().also {
                                it[selectedBandIndex] = it[selectedBandIndex].copy(gainDb = 0f)
                            }
                            bands = updated
                            activePresetId = null
                            commitProfile(buildProfile(updated, preampDb))
                        },
                    ) {
                        Text("Zero")
                    }
                }

                // Gain slider (-12..+12 dB in 0.5 dB steps).
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Gain", style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = "${"%+.1f".format(activeBand.gainDb)} dB",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Slider(
                    value = activeBand.gainDb,
                    onValueChange = { raw ->
                        val snapped = (raw * 2f).roundToInt() / 2f
                        activePresetId = null
                        bands = bands.toMutableList().also {
                            it[selectedBandIndex] = it[selectedBandIndex].copy(gainDb = snapped)
                        }
                    },
                    onValueChangeFinished = { commitProfile(currentProfile) },
                    valueRange = -12f..12f,
                )

                // Frequency slider (log-spaced 20 Hz..16 kHz).
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Frequency", style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = formatHzFull(activeBand.freqHz),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Slider(
                    value = freqToSlider(activeBand.freqHz),
                    onValueChange = { pos ->
                        val hz = sliderToFreq(pos)
                        activePresetId = null
                        bands = bands.toMutableList().also {
                            it[selectedBandIndex] = it[selectedBandIndex].copy(freqHz = hz)
                        }
                    },
                    onValueChangeFinished = { commitProfile(currentProfile) },
                    valueRange = 0f..1f,
                )

                // Q-factor slider (0.4..4.0).
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Width (Q)", style = MaterialTheme.typography.labelLarge)
                    Text(
                        text = "%.2f".format(activeBand.q),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Slider(
                    value = activeBand.q,
                    onValueChange = { raw ->
                        val snapped = (raw * 20f).roundToInt() / 20f
                        activePresetId = null
                        bands = bands.toMutableList().also {
                            it[selectedBandIndex] = it[selectedBandIndex].copy(q = snapped)
                        }
                    },
                    onValueChangeFinished = { commitProfile(currentProfile) },
                    valueRange = 0.4f..4.0f,
                )
            }
        }

        // Dedicated Preamp Card with 1-Tap Auto-Headroom.
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = style.cardShape,
            border = cardBorder,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Preamp · ${"%+.1f".format(preampDb)} dB",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                    )
                    TextButton(
                        onClick = {
                            val maxBoost = bands.maxOfOrNull { it.gainDb }?.coerceAtLeast(0f) ?: 0f
                            val autoPre = (-maxBoost).coerceIn(-12f, 0f)
                            preampDb = (autoPre * 2f).roundToInt() / 2f
                            commitProfile(buildProfile(bands, preampDb))
                        },
                    ) {
                        Text("Auto Headroom")
                    }
                }
                Slider(
                    value = preampDb,
                    onValueChange = { raw -> preampDb = (raw * 2f).roundToInt() / 2f },
                    onValueChangeFinished = { commitProfile(currentProfile) },
                    valueRange = -12f..6f,
                )
            }
        }

        // Manual Apply CTA when Live Sync is off.
        if (!liveAutoApply) {
            Button(
                onClick = { commitProfile(currentProfile, forceSend = true) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            ) {
                Text("Apply 5-Band PEQ to Earbuds")
            }
        }

        // ISO 226 Loudness Toggle (auto-syncs immediately).
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = style.cardShape,
            border = cardBorder,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "ISO 226 Low-Volume Boost",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Compensates bass & treble when listening quietly.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = iso226Enabled,
                    onCheckedChange = { enabled ->
                        iso226Enabled = enabled
                        if (enabled) {
                            session.setIso226Compensation(65.0f, 80.0f)
                        } else {
                            session.setIso226Compensation(80.0f, 80.0f)
                        }
                        commitProfile(currentProfile)
                    },
                )
            }
        }

        // Collapsible AutoEq `.txt` import/export.
        OutlinedButton(
            onClick = { showAutoEq = !showAutoEq },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (showAutoEq) "Hide AutoEq Import / Export" else "AutoEq .txt Import / Export")
        }

        if (showAutoEq) {
            OutlinedTextField(
                value = autoeqInput,
                onValueChange = { autoeqInput = it },
                label = { Text("Paste AutoEq .txt") },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        runCatching { parseAutoeqTxt(autoeqInput) }
                            .onSuccess { parsed ->
                                val nextPre = parsed.preampDb.coerceIn(-12f, 6f)
                                val nextBands = profileToEditableBands(parsed)
                                preampDb = nextPre
                                bands = nextBands
                                activePresetId = null
                                commitProfile(buildProfile(nextBands, nextPre), forceSend = true)
                                statusText = "Imported ${parsed.bands.size} AutoEq bands"
                            }
                            .onFailure { err -> statusText = "Parse error: ${err.message}" }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Import")
                }
                OutlinedButton(
                    onClick = {
                        autoeqInput = serializeAutoeqTxt(currentProfile)
                        statusText = "Exported current 5-band PEQ"
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Export")
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }

    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text("Save Custom Preset") },
            text = {
                OutlinedTextField(
                    value = newPresetName,
                    onValueChange = { newPresetName = it },
                    label = { Text("Preset Name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val trimmed = newPresetName.trim()
                        if (trimmed.isNotEmpty()) {
                            val preset = SavedPeqPreset(
                                id = UUID.randomUUID().toString(),
                                name = trimmed,
                                subtitle = "Custom 5-band PEQ",
                                profile = currentProfile,
                                isBuiltIn = false,
                            )
                            onSaveCustomPreset(preset)
                            activePresetId = preset.id
                            newPresetName = ""
                            statusText = "Saved \"$trimmed\""
                        }
                        showSaveDialog = false
                    },
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun PeqCurveCanvas(
    responseDb: List<Double>,
    bands: List<EditableBand>,
    selectedBandIndex: Int,
    lineColor: Color,
    gridColor: Color,
    onSelectBand: (Int) -> Unit,
    onDragBand: (Int, Int, Float) -> Unit,
    onDragFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestBands by rememberUpdatedState(bands)
    val latestSelected by rememberUpdatedState(selectedBandIndex)
    val latestOnSelect by rememberUpdatedState(onSelectBand)
    val latestOnDrag by rememberUpdatedState(onDragBand)
    val latestOnFinish by rememberUpdatedState(onDragFinished)
    var draggingIndex by remember { mutableIntStateOf(-1) }

    fun touchToBandParams(offset: Offset, width: Float, height: Float): Pair<Int, Float> {
        val w = width.coerceAtLeast(1f)
        val h = height.coerceAtLeast(1f)
        val xFrac = (offset.x / w).coerceIn(0f, 1f)
        val freqHz = (20.0 * (1000.0).pow(xFrac.toDouble())).roundToInt().coerceIn(20, 16000)
        val midY = h / 2f
        val rawGain = ((midY - offset.y) / (h * 0.44f)) * 12f
        val snappedGain = (rawGain.coerceIn(-12f, 12f) * 2f).roundToInt() / 2f
        return freqHz to snappedGain
    }

    fun nearestBandIndex(offset: Offset, width: Float, height: Float): Int {
        val logDenom = ln(20000.0 / 20.0)
        val midY = height / 2f
        var bestIdx = latestSelected
        var bestDistSq = Float.MAX_VALUE
        latestBands.forEachIndexed { idx, band ->
            val xFrac = (ln(band.freqHz.coerceIn(20, 20000) / 20.0) / logDenom).toFloat()
            val bx = width * xFrac.coerceIn(0f, 1f)
            val by = midY - (band.gainDb.coerceIn(-12f, 12f) / 12f) * (height * 0.44f)
            val dx = offset.x - bx
            val dy = offset.y - by
            val distSq = dx * dx + dy * dy
            if (distSq < bestDistSq) {
                bestDistSq = distSq
                bestIdx = idx
            }
        }
        return bestIdx
    }

    Canvas(
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val idx = nearestBandIndex(offset, size.width.toFloat(), size.height.toFloat())
                    latestOnSelect(idx)
                }
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { offset ->
                        val idx = nearestBandIndex(offset, size.width.toFloat(), size.height.toFloat())
                        draggingIndex = idx
                        val (freq, gain) = touchToBandParams(offset, size.width.toFloat(), size.height.toFloat())
                        latestOnDrag(idx, freq, gain)
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val idx = if (draggingIndex in 0..4) draggingIndex else latestSelected
                        val (freq, gain) = touchToBandParams(change.position, size.width.toFloat(), size.height.toFloat())
                        latestOnDrag(idx, freq, gain)
                    },
                    onDragEnd = {
                        draggingIndex = -1
                        latestOnFinish()
                    },
                    onDragCancel = {
                        draggingIndex = -1
                        latestOnFinish()
                    },
                )
            },
    ) {
        val midY = size.height / 2f
        for (factor in listOf(0.25f, 0.5f, 0.75f)) {
            val y = size.height * factor
            drawLine(
                color = gridColor.copy(alpha = if (factor == 0.5f) 0.9f else 0.4f),
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = if (factor == 0.5f) 1.5f else 1f,
            )
        }
        // Subtle vertical log reference lines at 100 Hz, 1 kHz, 10 kHz.
        val logDenom = ln(20000.0 / 20.0)
        for (refHz in listOf(100.0, 1000.0, 10000.0)) {
            val x = size.width * (ln(refHz / 20.0) / logDenom).toFloat()
            drawLine(
                color = gridColor.copy(alpha = 0.35f),
                start = Offset(x, 0f),
                end = Offset(x, size.height),
                strokeWidth = 1f,
            )
        }
        if (responseDb.size < 2) return@Canvas

        val strokePath = Path()
        val fillPath = Path()
        responseDb.forEachIndexed { idx, db ->
            val x = size.width * (idx.toFloat() / (responseDb.size - 1).toFloat())
            val clamped = db.coerceIn(-12.0, 12.0).toFloat()
            val y = midY - (clamped / 12f) * (size.height * 0.44f)
            if (idx == 0) {
                strokePath.moveTo(x, y)
                fillPath.moveTo(x, midY)
                fillPath.lineTo(x, y)
            } else {
                strokePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(size.width, midY)
        fillPath.close()

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(lineColor.copy(alpha = 0.22f), Color.Transparent),
            ),
        )
        drawPath(
            path = strokePath,
            color = lineColor,
            style = Stroke(width = 3.5f, cap = StrokeCap.Round),
        )

        // Plot each of the 5 draggable band nodes directly on the curve.
        bands.forEachIndexed { idx, band ->
            val xFrac = (ln(band.freqHz.coerceIn(20, 20000) / 20.0) / logDenom).toFloat()
            val x = size.width * xFrac.coerceIn(0f, 1f)
            val y = midY - (band.gainDb.coerceIn(-12f, 12f) / 12f) * (size.height * 0.44f)
            val isSelected = idx == selectedBandIndex
            if (isSelected) {
                drawCircle(
                    color = lineColor.copy(alpha = 0.22f),
                    radius = 22f,
                    center = Offset(x, y),
                )
            }
            drawCircle(
                color = if (isSelected) lineColor else lineColor.copy(alpha = 0.65f),
                radius = if (isSelected) 11f else 7f,
                center = Offset(x, y),
            )
            if (isSelected) {
                drawCircle(
                    color = Color.White,
                    radius = 4f,
                    center = Offset(x, y),
                )
            }
        }
    }
}
