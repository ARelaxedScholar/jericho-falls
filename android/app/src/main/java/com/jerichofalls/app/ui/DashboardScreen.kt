package com.jerichofalls.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jerichofalls.core.DeviceSession
import com.jerichofalls.core.FfiAncMode
import com.jerichofalls.core.FfiBudBattery
import com.jerichofalls.core.FfiGainLevel
import com.jerichofalls.core.FfiListenerCalibrationProfile
import com.jerichofalls.core.FfiSessionInput

/**
 * Daily-Driver Dashboard (`SPEC.md` §5.1):
 * - Single-bud battery readout rendering "In Case" / "Offline" (never `0%`).
 * - Non-blocking Ear Calibration invite banner.
 * - ANC mode switcher, Gain selector, and Spatial Audio toggle (30° default).
 */
@Composable
fun DashboardScreen(
    session: DeviceSession,
    activeListener: FfiListenerCalibrationProfile?,
    onOpenCalibration: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var sessionState by remember { mutableStateOf(session.currentState()) }
    var selectedAnc by remember { mutableStateOf(FfiAncMode.OFF) }
    var selectedGain by remember { mutableStateOf(FfiGainLevel.MEDIUM) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Jericho Falls",
            style = MaterialTheme.typography.headlineSmall,
        )

        // Non-blocking first-open Ear Calibration banner (SPEC §5.1 / Milestone 4).
        if (activeListener == null) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "60-Second Ear Calibration",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            text = "Optional non-destructive Layer 0 profile tailored to your ears.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    OutlinedButton(onClick = onOpenCalibration) {
                        Text("Start")
                    }
                }
            }
        } else {
            Text(
                text = "Active Listener: ${activeListener.listenerName} (L/R trim: ${"%.1f".format(activeListener.leftRightBalanceTrimDb)} dB)",
                style = MaterialTheme.typography.labelLarge,
            )
        }

        // Battery Card (SPEC §2.5.2: never coerce InCase or Unknown to 0%).
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Battery", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    BatteryColumn("Left", formatBattery(sessionState.leftBattery))
                    BatteryColumn("Right", formatBattery(sessionState.rightBattery))
                    BatteryColumn(
                        "Case",
                        sessionState.caseBattery?.let(::formatBattery) ?: "N/A",
                    )
                }
            }
        }

        // ANC Switcher Card.
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Noise Control (ANC)", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FfiAncMode.entries.forEach { mode ->
                        FilterChip(
                            selected = selectedAnc == mode,
                            onClick = { selectedAnc = mode },
                            label = { Text(ancLabel(mode)) },
                        )
                    }
                }
            }
        }

        // Gain Card.
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Hardware Gain", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FfiGainLevel.entries.forEach { level ->
                        FilterChip(
                            selected = selectedGain == level,
                            onClick = { selectedGain = level },
                            label = { Text(level.name.lowercase().replaceFirstChar(Char::uppercase)) },
                        )
                    }
                }
            }
        }

        // Spatial Audio Card (SPEC §2.5.5: enabling defaults head-tracking to 30°).
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text("Spatial Audio", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = if (sessionState.spatialAudioEnabled) {
                            "Head tracking: ${sessionState.headTrackingAngleDeg}°"
                        } else {
                            "Off"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = sessionState.spatialAudioEnabled,
                    onCheckedChange = { enabled ->
                        session.step(
                            FfiSessionInput.SetSpatialAudio(
                                enabled = enabled,
                                angleOverride = null,
                            ),
                        )
                        sessionState = session.currentState()
                    },
                )
            }
        }

        // Quick session status footer.
        Button(
            onClick = { sessionState = session.currentState() },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                "Primary: ${sessionState.primaryTransport.name} | " +
                    "PEQ Cap: ${sessionState.peqBandCap} bands",
            )
        }
    }
}

@Composable
private fun BatteryColumn(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Text(value, style = MaterialTheme.typography.titleMedium)
    }
}

fun formatBattery(battery: FfiBudBattery): String = when (battery) {
    is FfiBudBattery.Percentage -> "${battery.percent}%"
    FfiBudBattery.InCase -> "In Case"
    FfiBudBattery.Unknown -> "Offline"
}

private fun ancLabel(mode: FfiAncMode): String = when (mode) {
    FfiAncMode.OFF -> "Off"
    FfiAncMode.ANC_ON -> "ANC"
    FfiAncMode.WIND_REDUCTION -> "Wind"
    FfiAncMode.TRANSPARENCY -> "Ambient"
}
