package com.jerichofalls.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
    val filterType: FfiFilterType = FfiFilterType.PEAKING,
)

private enum class PeqViewMode(val label: String) {
    Curve("Parametric"),
    Faders("Faders"),
}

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
        "$hz"
    }

private fun formatHzFull(hz: Int): String =
    if (hz >= 1000) "${"%.1f".format(hz / 1000f)} kHz" else "$hz Hz"

private fun computeAutoPreamp(bands: List<EditableBand>): Float {
    val maxBoost = bands.maxOfOrNull { it.gainDb }?.coerceAtLeast(0f) ?: 0f
    return ((-maxBoost).coerceIn(-12f, 0f) * 2f).roundToInt() / 2f
}

/**
 * Lightspeed Hardware Parametric EQ Editor (`SPEC.md` §5.2):
 * - Direct-drag interactive log-frequency curve with selected-band shaded bell overlay.
 * - Dual views: Parametric curve fine-tuning + 5-channel vertical console fader bank.
 * - Double-tap any node or fader to zero instantly.
 * - Auto-Preamp headroom protection + Live 3-layer composite response (Layer 0 + PEQ + ISO 226).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PeqEditorScreen(
    session: DeviceSession,
    activeListener: FfiListenerCalibrationProfile?,
    initialProfile: FfiPeqProfile?,
    customPresets: List<SavedPeqPreset>,
    isConnected: Boolean,
    isAudioOnly: Boolean = false,
    softwareDspEnabled: Boolean = false,
    hardwareBandCount: Int = 5,
    onPersistPeq: (FfiPeqProfile) -> Unit,
    onSaveCustomPreset: (SavedPeqPreset) -> Unit,
    onDeleteCustomPreset: (String) -> Unit,
    onSendPeqFrames: (List<ByteArray>) -> Unit,
    onApplySoftwareDsp: (FfiPeqProfile?, Boolean) -> Unit = { _, _ -> },
    onReconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    fun default10Bands(): List<EditableBand> = listOf(
        EditableBand("31 Hz", 31, 0f, 1.41f),
        EditableBand("62 Hz", 62, 0f, 1.41f),
        EditableBand("125 Hz", 125, 0f, 1.41f),
        EditableBand("250 Hz", 250, 0f, 1.41f),
        EditableBand("500 Hz", 500, 0f, 1.41f),
        EditableBand("1 kHz", 1000, 0f, 1.41f),
        EditableBand("2 kHz", 2000, 0f, 1.41f),
        EditableBand("4 kHz", 4000, 0f, 1.41f),
        EditableBand("8 kHz", 8000, 0f, 1.41f),
        EditableBand("16 kHz", 16000, 0f, 1.41f),
    )

    fun profileToEditableBands(profile: FfiPeqProfile?, tenBand: Boolean): List<EditableBand> {
        val defaults = if (tenBand) default10Bands() else defaultFlatBands()
        if (profile == null) return defaults
        return defaults.mapIndexed { i, fallback ->
            val src = profile.bands.getOrNull(i)
            if (src != null) {
                fallback.copy(
                    freqHz = src.freqHz.toInt().coerceIn(20, 16000),
                    gainDb = src.gainDb.coerceIn(-12f, 12f),
                    q = src.q.coerceIn(0.4f, 4.0f),
                    filterType = src.filterType,
                )
            } else {
                fallback
            }
        }
    }

    var use10BandMode by remember(initialProfile, isAudioOnly, hardwareBandCount) {
        mutableStateOf(isAudioOnly || hardwareBandCount >= 10 || (initialProfile?.bands?.size ?: 5) > 5)
    }
    var useAndroidSoftwareDsp by remember(softwareDspEnabled) {
        mutableStateOf(softwareDspEnabled)
    }
    var bands by remember(initialProfile, isAudioOnly, hardwareBandCount) {
        mutableStateOf(
            profileToEditableBands(
                initialProfile,
                isAudioOnly || hardwareBandCount >= 10 || (initialProfile?.bands?.size ?: 5) > 5,
            ),
        )
    }
    var preampDb by remember(initialProfile) {
        mutableFloatStateOf(initialProfile?.preampDb?.coerceIn(-12f, 6f) ?: 0f)
    }
    var selectedBandIndex by remember { mutableIntStateOf(0) }
    var viewMode by remember { mutableStateOf(PeqViewMode.Curve) }
    var activePresetId by remember { mutableStateOf<String?>(null) }
    var liveAutoApply by remember { mutableStateOf(true) }
    var autoPreamp by remember { mutableStateOf(true) }
    var iso226Enabled by remember { mutableStateOf(false) }
    var showAutoEq by remember { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var newPresetName by remember { mutableStateOf("") }
    var autoeqInput by remember { mutableStateOf("") }
    val dspActive = isConnected || useAndroidSoftwareDsp
    var statusText by remember(isConnected, isAudioOnly, useAndroidSoftwareDsp) {
        mutableStateOf(
            when {
                useAndroidSoftwareDsp -> "Active via Android 10-Band DSP (this phone)"
                isConnected -> "Live hardware DSP"
                isAudioOnly -> "Audio-only · Enable Phone DSP to hear EQ"
                else -> "OFFLINE · Not connected"
            },
        )
    }
    val peqAlpha = if (dspActive) 1f else 0.45f

    val style = LocalJerichoStyle.current
    val cardBorder = jerichoCardBorder(style)

    val allPresets = remember(customPresets) { CommunityPresets.ALL + customPresets }
    val selectedCustomPreset = remember(activePresetId, customPresets) {
        customPresets.firstOrNull { it.id == activePresetId }
    }

    fun buildProfile(bList: List<EditableBand>, pre: Float): FfiPeqProfile = FfiPeqProfile(
        preampDb = pre,
        bands = bList.map { b ->
            FfiPeqBand(
                filterType = b.filterType,
                freqHz = b.freqHz.toUShort(),
                gainDb = b.gainDb,
                q = b.q,
            )
        },
    )

    val currentProfile = remember(preampDb, bands) { buildProfile(bands, preampDb) }
    val safeBandIndex = selectedBandIndex.coerceIn(0, bands.lastIndex)
    val activeBand = bands[safeBandIndex]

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
    // Poweramp-style shaded bell curve for the currently selected band.
    val selectedBandBellDb = remember(activeBand) {
        val solo = FfiPeqProfile(
            preampDb = 0f,
            bands = listOf(
                FfiPeqBand(
                    filterType = activeBand.filterType,
                    freqHz = activeBand.freqHz.toUShort(),
                    gainDb = activeBand.gainDb,
                    q = activeBand.q,
                ),
            ),
        )
        computePeqResponseDb(solo, logGrid)
    }
    val activeLayersSummary = remember(use10BandMode, activeListener, iso226Enabled) {
        formatActiveLayersSummary(
            use10BandMode = use10BandMode,
            listenerName = activeListener?.listenerName,
            iso226Enabled = iso226Enabled,
        )
    }

    fun updateBands(nextBands: List<EditableBand>, commitNow: Boolean = false) {
        bands = nextBands
        val nextPre = if (autoPreamp) computeAutoPreamp(nextBands) else preampDb
        preampDb = nextPre
        if (commitNow) {
            val profile = buildProfile(nextBands, nextPre)
            onPersistPeq(profile)
            session.setLayer1Profile(profile)
            if (useAndroidSoftwareDsp) {
                onApplySoftwareDsp(profile, true)
                statusText = "Active via Android 10-Band DSP (this phone)"
            } else {
                onApplySoftwareDsp(null, false)
                if (liveAutoApply && isConnected) {
                    runCatching { session.encodeApplyCompositeEq() }
                        .onSuccess { res ->
                            onSendPeqFrames(res.frames)
                            statusText = when {
                                use10BandMode && hardwareBandCount >= 10 -> "Synced 10 bands to earbuds"
                                use10BandMode -> "Refitted to 5 HW bands & synced"
                                else -> "Synced to earbuds"
                            }
                        }
                        .onFailure { err -> statusText = "PEQ error: ${err.message}" }
                }
            }
        }
    }

    fun commitProfile(profile: FfiPeqProfile, forceSend: Boolean = false) {
        onPersistPeq(profile)
        session.setLayer1Profile(profile)
        if (useAndroidSoftwareDsp) {
            onApplySoftwareDsp(profile, true)
            statusText = "Active via Android 10-Band DSP (this phone)"
            return
        }
        onApplySoftwareDsp(null, false)
        if ((liveAutoApply || forceSend) && isConnected) {
            runCatching { session.encodeApplyCompositeEq() }
                .onSuccess { res ->
                    onSendPeqFrames(res.frames)
                    statusText = when {
                        use10BandMode && hardwareBandCount >= 10 -> "Synced 10 bands to earbuds"
                        use10BandMode -> "Refitted to 5 HW bands & synced"
                        else -> "Synced to earbuds"
                    }
                }
                .onFailure { err -> statusText = "PEQ error: ${err.message}" }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Header + Live toggle + Flat reset.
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
                        val flatBands = if (use10BandMode) default10Bands() else defaultFlatBands()
                        bands = flatBands
                        preampDb = 0f
                        activePresetId = "builtin_flat"
                        iso226Enabled = false
                        val flat = buildProfile(flatBands, 0f)
                        onPersistPeq(flat)
                        session.resetEqFlat()
                        if (useAndroidSoftwareDsp) {
                            onApplySoftwareDsp(flat, true)
                            statusText = "Flat (0.0 dB · Phone DSP)"
                        } else if (isConnected) {
                            runCatching { session.encodeApplyCompositeEq() }
                                .onSuccess { res ->
                                    onSendPeqFrames(res.frames)
                                    statusText = "Flat (0.0 dB)"
                                }
                        } else {
                            statusText = "Flat (0.0 dB)"
                        }
                    },
                ) {
                    Text("Flat")
                }
            }
        }

        // Unmistakable Disconnected Banner (hidden when Phone DSP is active or audio-only).
        if (!isConnected && !useAndroidSoftwareDsp && !isAudioOnly) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = style.cardShape,
                border = cardBorder,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.8f),
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Earbuds Disconnected",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            text = "EQ changes will not be heard until connected.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = onReconnect,
                        shape = style.buttonShape,
                    ) {
                        Text("Connect")
                    }
                }
            }
        }

        // Transparent Band Mode Bar (5-Band HW vs 10-Band Refit / Android Software DSP).
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = !use10BandMode,
                    onClick = {
                        if (use10BandMode) {
                            use10BandMode = false
                            useAndroidSoftwareDsp = false
                            onApplySoftwareDsp(null, false)
                            selectedBandIndex = selectedBandIndex.coerceIn(0, 4)
                            val next = profileToEditableBands(currentProfile, tenBand = false)
                            updateBands(next, commitNow = true)
                        }
                    },
                    label = { Text("5-Band HW") },
                )
                FilterChip(
                    selected = use10BandMode,
                    onClick = {
                        if (!use10BandMode) {
                            use10BandMode = true
                            val next = profileToEditableBands(currentProfile, tenBand = true)
                            updateBands(next, commitNow = true)
                        }
                    },
                    label = { Text("10-Band") },
                )
                if (use10BandMode) {
                    FilterChip(
                        selected = useAndroidSoftwareDsp,
                        onClick = {
                            useAndroidSoftwareDsp = !useAndroidSoftwareDsp
                            commitProfile(currentProfile, forceSend = true)
                        },
                        label = {
                            Text(if (useAndroidSoftwareDsp) "Phone DSP: On" else "Phone DSP: Off")
                        },
                    )
                }
            }
            if (use10BandMode) {
                Text(
                    text = when {
                        useAndroidSoftwareDsp ->
                            "Android 10-Band Software DSP active (exact 10 bands on this phone only, not stored on buds)."
                        hardwareBandCount >= 10 ->
                            "10-band native hardware buds: writes all 10 bands directly to your earbuds (persists on buds)."
                        else ->
                            "5-band hardware buds: auto-refits your 10-band curve into 5 onboard bands (persists on buds)."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Single-line Presets Bar (+ Save / Delete inline).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(peqAlpha)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            allPresets.forEach { preset ->
                FilterChip(
                    selected = activePresetId == preset.id,
                    onClick = {
                        activePresetId = preset.id
                        val nextBands = profileToEditableBands(preset.profile, tenBand = use10BandMode)
                        val nextPre = if (autoPreamp) {
                            computeAutoPreamp(nextBands)
                        } else {
                            preset.profile.preampDb.coerceIn(-12f, 6f)
                        }
                        bands = nextBands
                        preampDb = nextPre
                        commitProfile(buildProfile(nextBands, nextPre), forceSend = true)
                        statusText = preset.name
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

        // Interactive Curve Canvas with Selected-Band Shaded Bell Overlay + Double-Tap to Zero.
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(peqAlpha),
            shape = style.cardShape,
            border = cardBorder,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "$activeLayersSummary · $statusText",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "B${safeBandIndex + 1} · ${formatHzCompact(activeBand.freqHz)}Hz · ${"%+.1f".format(activeBand.gainDb)}dB",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                PeqCurveCanvas(
                    responseDb = compositeResponseDb,
                    selectedBellDb = selectedBandBellDb,
                    bands = bands,
                    selectedBandIndex = safeBandIndex,
                    lineColor = MaterialTheme.colorScheme.primary,
                    gridColor = MaterialTheme.colorScheme.outlineVariant,
                    onSelectBand = { idx -> selectedBandIndex = idx },
                    onDoubleTapBand = { idx ->
                        selectedBandIndex = idx
                        activePresetId = null
                        val updated = bands.toMutableList().also {
                            it[idx] = it[idx].copy(gainDb = 0f)
                        }
                        updateBands(updated, commitNow = true)
                        statusText = "Zeroed B${idx + 1}"
                    },
                    onDragBand = { idx, newFreqHz, newGainDb ->
                        selectedBandIndex = idx
                        activePresetId = null
                        val updated = bands.toMutableList().also {
                            it[idx] = it[idx].copy(freqHz = newFreqHz, gainDb = newGainDb)
                        }
                        updateBands(updated, commitNow = false)
                    },
                    onDragFinished = {
                        commitProfile(buildProfile(bands, preampDb))
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(185.dp)
                        .padding(top = 6.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "20Hz",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                    Text(
                        text = "Drag node · Double-tap to zero",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "20kHz",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        // Poweramp-style View Switcher: Parametric Fine-Tune vs 5-Channel Vertical Fader Console.
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            PeqViewMode.entries.forEachIndexed { idx, mode ->
                SegmentedButton(
                    shape = SegmentedButtonDefaults.itemShape(idx, PeqViewMode.entries.size),
                    onClick = { viewMode = mode },
                    selected = viewMode == mode,
                    label = { Text(mode.label) },
                )
            }
        }

        if (viewMode == PeqViewMode.Faders) {
            // 5-Channel Vertical Console Fader Bank (swipe up/down any band, double-tap to zero).
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(peqAlpha),
                shape = style.cardShape,
                border = cardBorder,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
            ) {
                val faderRowModifier = if (bands.size > 5) {
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 14.dp)
                } else {
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 14.dp)
                }
                Row(
                    modifier = faderRowModifier,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    bands.forEachIndexed { idx, band ->
                        VerticalBandFader(
                            band = band,
                            isSelected = safeBandIndex == idx,
                            accentColor = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant,
                            onSelect = { selectedBandIndex = idx },
                            onDoubleTapZero = {
                                selectedBandIndex = idx
                                activePresetId = null
                                val updated = bands.toMutableList().also {
                                    it[idx] = it[idx].copy(gainDb = 0f)
                                }
                                updateBands(updated, commitNow = true)
                                statusText = "Zeroed B${idx + 1}"
                            },
                            onGainChange = { newGain ->
                                selectedBandIndex = idx
                                activePresetId = null
                                val updated = bands.toMutableList().also {
                                    it[idx] = it[idx].copy(gainDb = newGain)
                                }
                                updateBands(updated, commitNow = false)
                            },
                            onDragFinished = {
                                commitProfile(buildProfile(bands, preampDb))
                            },
                            modifier = if (bands.size > 5) Modifier.widthIn(min = 54.dp) else Modifier.weight(1f),
                        )
                    }
                }
            }
        } else {
            // Scrollable Band Selector Strip showing real Hz + Gain (handles 5-band, 10-band, and 1.3x font scale cleanly).
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                bands.forEachIndexed { idx, band ->
                    FilterChip(
                        selected = safeBandIndex == idx,
                        onClick = { selectedBandIndex = idx },
                        modifier = Modifier.widthIn(min = 68.dp),
                        label = {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = formatHzCompact(band.freqHz),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                Text(
                                    text = "%+.1f".format(band.gainDb),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        },
                    )
                }
            }

            // Compact Parametric Band Controls (Gain, Frequency, Q + precision nudge).
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(peqAlpha),
                shape = style.cardShape,
                border = cardBorder,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Band ${safeBandIndex + 1} · ${activeBand.label}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            TextButton(
                                onClick = {
                                    val next = (activeBand.gainDb - 0.5f).coerceIn(-12f, 12f)
                                    activePresetId = null
                                    val updated = bands.toMutableList().also {
                                        it[safeBandIndex] = it[safeBandIndex].copy(gainDb = next)
                                    }
                                    updateBands(updated, commitNow = true)
                                },
                            ) { Text("-0.5", maxLines = 1, softWrap = false) }
                            TextButton(
                                onClick = {
                                    activePresetId = null
                                    val updated = bands.toMutableList().also {
                                        it[safeBandIndex] = it[safeBandIndex].copy(gainDb = 0f)
                                    }
                                    updateBands(updated, commitNow = true)
                                },
                            ) { Text("0 dB", maxLines = 1, softWrap = false) }
                            TextButton(
                                onClick = {
                                    val next = (activeBand.gainDb + 0.5f).coerceIn(-12f, 12f)
                                    activePresetId = null
                                    val updated = bands.toMutableList().also {
                                        it[safeBandIndex] = it[safeBandIndex].copy(gainDb = next)
                                    }
                                    updateBands(updated, commitNow = true)
                                },
                            ) { Text("+0.5", maxLines = 1, softWrap = false) }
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
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Slider(
                        value = activeBand.gainDb,
                        onValueChange = { raw ->
                            val snapped = (raw * 2f).roundToInt() / 2f
                            activePresetId = null
                            val updated = bands.toMutableList().also {
                                it[safeBandIndex] = it[safeBandIndex].copy(gainDb = snapped)
                            }
                            updateBands(updated, commitNow = false)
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
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Slider(
                        value = freqToSlider(activeBand.freqHz),
                        onValueChange = { pos ->
                            val hz = sliderToFreq(pos)
                            activePresetId = null
                            val updated = bands.toMutableList().also {
                                it[safeBandIndex] = it[safeBandIndex].copy(freqHz = hz)
                            }
                            updateBands(updated, commitNow = false)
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
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Slider(
                        value = activeBand.q,
                        onValueChange = { raw ->
                            val snapped = (raw * 20f).roundToInt() / 20f
                            activePresetId = null
                            val updated = bands.toMutableList().also {
                                it[safeBandIndex] = it[safeBandIndex].copy(q = snapped)
                            }
                            updateBands(updated, commitNow = false)
                        },
                        onValueChangeFinished = { commitProfile(currentProfile) },
                        valueRange = 0.4f..4.0f,
                    )
                }
            }
        }

        // Manual Apply CTA when Live Sync is off.
        if (!liveAutoApply) {
            Button(
                onClick = { commitProfile(currentProfile, forceSend = true) },
                modifier = Modifier.fillMaxWidth(),
                shape = style.buttonShape,
            ) {
                Text("Apply ${if (use10BandMode) "10-Band" else "5-Band"} PEQ to Earbuds")
            }
        }

        // Auto-Preamp Headroom Card (Poweramp-style anti-clipping).
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = style.cardShape,
            border = cardBorder,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Preamp · ${"%+.1f".format(preampDb)} dB",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = if (autoPreamp) "Auto-headroom prevents digital clipping" else "Manual preamp gain",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = autoPreamp,
                        onCheckedChange = { enabled ->
                            autoPreamp = enabled
                            if (enabled) {
                                preampDb = computeAutoPreamp(bands)
                                commitProfile(buildProfile(bands, preampDb))
                            }
                        },
                    )
                }
                if (!autoPreamp) {
                    Slider(
                        value = preampDb,
                        onValueChange = { raw -> preampDb = (raw * 2f).roundToInt() / 2f },
                        onValueChangeFinished = { commitProfile(currentProfile) },
                        valueRange = -12f..6f,
                    )
                }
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
                    .padding(14.dp),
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
                                val isTen = parsed.bands.size > 5 || use10BandMode
                                use10BandMode = isTen
                                val nextBands = profileToEditableBands(parsed, tenBand = isTen)
                                val nextPre = if (autoPreamp) {
                                    computeAutoPreamp(nextBands)
                                } else {
                                    parsed.preampDb.coerceIn(-12f, 6f)
                                }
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
                        statusText = "Exported ${currentProfile.bands.size}-band PEQ"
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
                                subtitle = "Custom ${bands.size}-band PEQ",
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
private fun VerticalBandFader(
    band: EditableBand,
    isSelected: Boolean,
    accentColor: Color,
    trackColor: Color,
    onSelect: () -> Unit,
    onDoubleTapZero: () -> Unit,
    onGainChange: (Float) -> Unit,
    onDragFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestOnSelect by rememberUpdatedState(onSelect)
    val latestOnZero by rememberUpdatedState(onDoubleTapZero)
    val latestOnGain by rememberUpdatedState(onGainChange)
    val latestOnFinish by rememberUpdatedState(onDragFinished)

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "%+.1f".format(band.gainDb),
            style = MaterialTheme.typography.labelSmall,
            color = if (isSelected) accentColor else MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
        Box(
            modifier = Modifier
                .width(38.dp)
                .height(170.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(trackColor)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { latestOnSelect() },
                        onDoubleTap = { latestOnZero() },
                    )
                }
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragStart = { offset ->
                            val frac = 1f - (offset.y / size.height.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                            val gain = (((frac * 24f) - 12f) * 2f).roundToInt() / 2f
                            latestOnGain(gain.coerceIn(-12f, 12f))
                        },
                        onVerticalDrag = { change, _ ->
                            change.consume()
                            val frac = 1f - (change.position.y / size.height.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                            val gain = (((frac * 24f) - 12f) * 2f).roundToInt() / 2f
                            latestOnGain(gain.coerceIn(-12f, 12f))
                        },
                        onDragEnd = { latestOnFinish() },
                        onDragCancel = { latestOnFinish() },
                    )
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val midY = size.height / 2f
                // 0 dB center tick.
                drawLine(
                    color = Color.Gray.copy(alpha = 0.45f),
                    start = Offset(4f, midY),
                    end = Offset(size.width - 4f, midY),
                    strokeWidth = 1.5f,
                )
                val normY = midY - (band.gainDb.coerceIn(-12f, 12f) / 12f) * (size.height * 0.44f)
                // Active bar from 0 dB to current gain.
                val topY = minOf(midY, normY)
                val barHeight = kotlin.math.abs(normY - midY)
                drawRect(
                    color = if (isSelected) accentColor.copy(alpha = 0.85f) else accentColor.copy(alpha = 0.45f),
                    topLeft = Offset(size.width * 0.28f, topY),
                    size = androidx.compose.ui.geometry.Size(size.width * 0.44f, barHeight),
                )
                // Fader cap.
                drawLine(
                    color = if (isSelected) accentColor else Color.White,
                    start = Offset(6f, normY),
                    end = Offset(size.width - 6f, normY),
                    strokeWidth = 6f,
                    cap = StrokeCap.Round,
                )
            }
        }
        Text(
            text = formatHzCompact(band.freqHz),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
        )
    }
}

internal fun formatActiveLayersSummary(
    use10BandMode: Boolean,
    listenerName: String?,
    iso226Enabled: Boolean,
): String = buildList {
    add(if (use10BandMode) "10-Band PEQ" else "5-Band PEQ")
    if (!listenerName.isNullOrBlank()) add(listenerName)
    if (iso226Enabled) add("ISO 226")
}.joinToString(" + ")

@Composable
private fun PeqCurveCanvas(
    responseDb: List<Double>,
    selectedBellDb: List<Double>,
    bands: List<EditableBand>,
    selectedBandIndex: Int,
    lineColor: Color,
    gridColor: Color,
    onSelectBand: (Int) -> Unit,
    onDoubleTapBand: (Int) -> Unit,
    onDragBand: (Int, Int, Float) -> Unit,
    onDragFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val latestBands by rememberUpdatedState(bands)
    val latestSelected by rememberUpdatedState(selectedBandIndex)
    val latestOnSelect by rememberUpdatedState(onSelectBand)
    val latestOnDoubleTap by rememberUpdatedState(onDoubleTapBand)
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
                detectTapGestures(
                    onTap = { offset ->
                        val idx = nearestBandIndex(offset, size.width.toFloat(), size.height.toFloat())
                        latestOnSelect(idx)
                    },
                    onDoubleTap = { offset ->
                        val idx = nearestBandIndex(offset, size.width.toFloat(), size.height.toFloat())
                        latestOnDoubleTap(idx)
                    },
                )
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
                        val idx = if (draggingIndex in latestBands.indices) draggingIndex else latestSelected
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

        // Poweramp-style translucent bell overlay for the currently selected band.
        if (selectedBellDb.size >= 2) {
            val bellFill = Path()
            val bellStroke = Path()
            selectedBellDb.forEachIndexed { idx, db ->
                val x = size.width * (idx.toFloat() / (selectedBellDb.size - 1).toFloat())
                val clamped = db.coerceIn(-12.0, 12.0).toFloat()
                val y = midY - (clamped / 12f) * (size.height * 0.44f)
                if (idx == 0) {
                    bellStroke.moveTo(x, y)
                    bellFill.moveTo(x, midY)
                    bellFill.lineTo(x, y)
                } else {
                    bellStroke.lineTo(x, y)
                    bellFill.lineTo(x, y)
                }
            }
            bellFill.lineTo(size.width, midY)
            bellFill.close()
            drawPath(
                path = bellFill,
                color = lineColor.copy(alpha = 0.14f),
            )
            drawPath(
                path = bellStroke,
                color = lineColor.copy(alpha = 0.45f),
                style = Stroke(width = 1.5f),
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
                    radius = 4.5f,
                    center = Offset(x, y),
                )
            }
        }
    }
}
