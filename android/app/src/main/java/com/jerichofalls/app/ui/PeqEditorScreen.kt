package com.jerichofalls.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.jerichofalls.core.DeviceSession
import com.jerichofalls.core.FfiCompositeEqResult
import com.jerichofalls.core.FfiFilterType
import com.jerichofalls.core.FfiListenerCalibrationProfile
import com.jerichofalls.core.FfiPeqBand
import com.jerichofalls.core.FfiPeqDelta
import com.jerichofalls.core.FfiPeqProfile
import com.jerichofalls.core.computePeqResponseDb
import com.jerichofalls.core.parseAutoeqTxt
import com.jerichofalls.core.serializeAutoeqTxt
import kotlin.math.pow

/**
 * 3-Layer Non-Destructive PEQ Editor (`SPEC.md` §5.2):
 * - Real-time 64-point log-frequency response canvas (`20 Hz..20 kHz`, `±12 dB`).
 * - Iterative Layer 1 deltas with instant multi-step Undo (`undoPeqStep`).
 * - ISO 226:2023 dynamic loudness toggle (Layer 2).
 * - AutoEq `.txt` import/export (`parseAutoeqTxt` / `serializeAutoeqTxt`).
 * - Verified hardware fit + 3-step PEQ pipeline trigger (`applyCompositeEq`).
 */
@Composable
fun PeqEditorScreen(
    session: DeviceSession,
    activeListener: FfiListenerCalibrationProfile?,
    modifier: Modifier = Modifier,
) {
    var composite by remember {
        mutableStateOf(
            FfiCompositeEqResult(
                target = FfiPeqProfile(0.0f, emptyList()),
                leftRightBalanceDb = activeListener?.leftRightBalanceTrimDb ?: 0.0f,
                fittedHardware = null,
            ),
        )
    }
    var iso226Enabled by remember { mutableStateOf(false) }
    var autoeqInput by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("Ready (3-layer non-destructive DSP)") }

    val logGrid = remember {
        List(64) { idx ->
            20.0 * (1000.0).pow(idx.toDouble() / 63.0)
        }
    }
    val responseDb = remember(composite.target) {
        computePeqResponseDb(composite.target, logGrid)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Parametric EQ (3-Layer)", style = MaterialTheme.typography.headlineSmall)

        // Log-frequency curve canvas (20 Hz - 20 kHz, -12 to +12 dB).
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text("Composite Response (20 Hz - 20 kHz, ±12 dB)", style = MaterialTheme.typography.labelMedium)
                PeqCurveCanvas(
                    responseDb = responseDb,
                    lineColor = MaterialTheme.colorScheme.primary,
                    gridColor = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp)
                        .padding(top = 8.dp),
                )
            }
        }

        // Quick Layer 1 non-destructive deltas + instant Undo.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = {
                    val delta = FfiPeqDelta(
                        preampDeltaDb = -1.0f,
                        bands = listOf(
                            FfiPeqBand(
                                filterType = FfiFilterType.LOW_SHELF,
                                freqHz = 100u,
                                gainDb = 2.0f,
                                q = 0.71f,
                            ),
                        ),
                    )
                    composite = session.applyPeqDelta(delta)
                    statusText = "Applied +2 dB bass shelf (undoable)"
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("+2dB Bass")
            }
            OutlinedButton(
                onClick = {
                    val undone = session.undoPeqStep()
                    if (undone != null) {
                        composite = undone
                        statusText = "Reverted last Layer 1 edit"
                    } else {
                        statusText = "Undo stack is empty"
                    }
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Undo")
            }
        }

        // Layer 2: ISO 226:2023 Dynamic Loudness Compensation.
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("ISO 226:2023 Loudness", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "Compensates bass & treble at quiet listening levels (65 vs 80 dB SPL).",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = iso226Enabled,
                    onCheckedChange = { enabled ->
                        iso226Enabled = enabled
                        composite = if (enabled) {
                            session.setIso226Compensation(65.0f, 80.0f)
                        } else {
                            session.setIso226Compensation(80.0f, 80.0f)
                        }
                        statusText = if (enabled) "ISO 226 active" else "ISO 226 flat"
                    },
                )
            }
        }

        // AutoEq `.txt` import/export.
        OutlinedTextField(
            value = autoeqInput,
            onValueChange = { autoeqInput = it },
            label = { Text("AutoEq .txt (import or exported curve)") },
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
                            composite = session.applyPeqDelta(
                                FfiPeqDelta(parsed.preampDb, parsed.bands),
                            )
                            statusText = "Imported ${parsed.bands.size} AutoEq bands"
                        }
                        .onFailure { err ->
                            statusText = "Parse error: ${err.message}"
                        }
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Import AutoEq")
            }
            OutlinedButton(
                onClick = {
                    autoeqInput = serializeAutoeqTxt(composite.target)
                    statusText = "Exported current composite target"
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Export AutoEq")
            }
        }

        // Refit to hardware cap & emit verified 3-step PEQ pipeline.
        Button(
            onClick = {
                runCatching { session.applyCompositeEq() }
                    .onSuccess { res ->
                        composite = res.composite
                        val fittedCount = res.composite.fittedHardware?.bands?.size ?: 0
                        statusText = "Refitted to $fittedCount hw bands; pipeline=${res.effects.size} steps"
                    }
                    .onFailure { err ->
                        statusText = "Fail-closed: ${err.message}"
                    }
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Refit & Apply to Earbuds")
        }

        Text(text = statusText, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun PeqCurveCanvas(
    responseDb: List<Double>,
    lineColor: Color,
    gridColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val midY = size.height / 2f
        drawLine(
            color = gridColor,
            start = Offset(0f, midY),
            end = Offset(size.width, midY),
            strokeWidth = 1.5f,
        )
        if (responseDb.size < 2) return@Canvas

        val path = Path()
        responseDb.forEachIndexed { idx, db ->
            val x = size.width * (idx.toFloat() / (responseDb.size - 1).toFloat())
            val clamped = db.coerceIn(-12.0, 12.0).toFloat()
            val y = midY - (clamped / 12f) * (size.height * 0.45f)
            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path = path, color = lineColor, style = Stroke(width = 3f))
    }
}
