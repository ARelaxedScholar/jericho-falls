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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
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
 * - Real-time 64-point log-frequency curve canvas with gradient fill.
 * - Live hardware 39-byte 5-band PEQ apply (`0A 03 3F -> 0A 06 -> 0A 05 00 04`).
 * - Instant multi-step Undo, ISO 226 loudness, and AutoEq `.txt` import/export.
 */
@Composable
fun PeqEditorScreen(
    session: DeviceSession,
    activeListener: FfiListenerCalibrationProfile?,
    isConnected: Boolean,
    onSendPeqFrames: (List<ByteArray>) -> Unit,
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
    var statusText by remember {
        mutableStateOf(
            if (isConnected) "Ready to write 5-band PEQ to Space Travel 2"
            else "Connect earbuds on Home to push PEQ live",
        )
    }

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
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Parametric EQ",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )

        // Log-frequency curve canvas (20 Hz - 20 kHz, -12 to +12 dB).
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Composite Curve · 20 Hz – 20 kHz (±12 dB)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                PeqCurveCanvas(
                    responseDb = responseDb,
                    lineColor = MaterialTheme.colorScheme.primary,
                    gridColor = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(170.dp)
                        .padding(top = 10.dp),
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
                        preampDeltaDb = -1.5f,
                        bands = listOf(
                            FfiPeqBand(
                                filterType = FfiFilterType.PEAKING,
                                freqHz = 80u,
                                gainDb = 3.0f,
                                q = 0.71f,
                            ),
                        ),
                    )
                    composite = session.applyPeqDelta(delta)
                    statusText = "Added +3.0 dB sub-bass boost (undoable)"
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("+3dB Bass")
            }
            OutlinedButton(
                onClick = {
                    val delta = FfiPeqDelta(
                        preampDeltaDb = -1.0f,
                        bands = listOf(
                            FfiPeqBand(
                                filterType = FfiFilterType.PEAKING,
                                freqHz = 3000u,
                                gainDb = 2.0f,
                                q = 1.2f,
                            ),
                        ),
                    )
                    composite = session.applyPeqDelta(delta)
                    statusText = "Added +2.0 dB vocal clarity (undoable)"
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("+2dB Vocals")
            }
            OutlinedButton(
                onClick = {
                    val undone = session.undoPeqStep()
                    if (undone != null) {
                        composite = undone
                        statusText = "Reverted last edit"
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
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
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
                        text = "ISO 226:2023 Loudness",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = "Dynamic bass & treble compensation at low volume.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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

        // Refit to 5 hardware bands & transmit live 3-step PEQ write pipeline.
        Button(
            onClick = {
                runCatching { session.encodeApplyCompositeEq() }
                    .onSuccess { res ->
                        composite = res.composite
                        onSendPeqFrames(res.frames)
                        val count = res.composite.fittedHardware?.bands?.size ?: 0
                        statusText = "Sent $count-band PEQ to Space Travel 2 (0A 03 -> 0A 06 -> 0A 05)"
                    }
                    .onFailure { err ->
                        statusText = "PEQ error: ${err.message}"
                    }
            },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
        ) {
            Text("Apply 5-Band PEQ to Earbuds")
        }

        Text(
            text = statusText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // AutoEq `.txt` import/export.
        OutlinedTextField(
            value = autoeqInput,
            onValueChange = { autoeqInput = it },
            label = { Text("AutoEq .txt (paste to import or tap Export)") },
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
                    statusText = "Exported composite curve"
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Export AutoEq")
            }
        }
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
        // Horizontal reference lines (+6 dB, 0 dB, -6 dB).
        for (factor in listOf(0.25f, 0.5f, 0.75f)) {
            val y = size.height * factor
            drawLine(
                color = gridColor.copy(alpha = if (factor == 0.5f) 0.9f else 0.4f),
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = if (factor == 0.5f) 1.5f else 1f,
            )
        }
        if (responseDb.size < 2) return@Canvas

        val strokePath = Path()
        val fillPath = Path()
        responseDb.forEachIndexed { idx, db ->
            val x = size.width * (idx.toFloat() / (responseDb.size - 1).toFloat())
            val clamped = db.coerceIn(-12.0, 12.0).toFloat()
            val y = midY - (clamped / 12f) * (size.height * 0.45f)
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
                colors = listOf(
                    lineColor.copy(alpha = 0.25f),
                    Color.Transparent,
                ),
            ),
        )
        drawPath(
            path = strokePath,
            color = lineColor,
            style = Stroke(width = 3.5f, cap = StrokeCap.Round),
        )
    }
}
