package com.jerichofalls.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.jerichofalls.app.data.CommunityPresets
import com.jerichofalls.app.data.SavedPeqPreset
import com.jerichofalls.app.system.AvailableUpdate
import com.jerichofalls.core.DeviceSession
import com.jerichofalls.core.FfiAncMode
import com.jerichofalls.core.FfiBudBattery
import com.jerichofalls.core.FfiGainLevel
import com.jerichofalls.core.FfiListenerCalibrationProfile
import com.jerichofalls.core.FfiSessionInput
import com.jerichofalls.core.FfiSessionState

data class BondedDeviceItem(
    val name: String,
    val address: String,
    val isMoondrop: Boolean,
)

private val ST2_ANC_MODES = listOf(
    FfiAncMode.OFF,
    FfiAncMode.ANC_ON,
    FfiAncMode.TRANSPARENCY,
)

/**
 * Sleek Material 3 Daily-Driver Dashboard (`SPEC.md` §5.1).
 *
 * Auto-connects to paired Moondrop earbuds; tapping the top status pill opens
 * a clean bottom-sheet device picker filtered to Moondrop devices by default.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    session: DeviceSession,
    sessionState: FfiSessionState,
    deviceName: String,
    firmwareVersion: String?,
    isConnected: Boolean,
    connectionStatus: String,
    hasBtPermission: Boolean,
    bondedDevices: List<BondedDeviceItem>,
    currentGain: FfiGainLevel,
    multipointEnabled: Boolean?,
    customPresets: List<SavedPeqPreset>,
    activePresetId: String?,
    activeListener: FfiListenerCalibrationProfile?,
    onRequestPermissions: () -> Unit,
    onRefreshDevices: () -> Unit,
    onConnectDevice: (BondedDeviceItem) -> Unit,
    onQueryBattery: () -> Unit,
    onSetAnc: (FfiAncMode) -> Unit,
    onSetGain: (FfiGainLevel) -> Unit,
    onSetMultipoint: (Boolean) -> Unit,
    showLedToggle: Boolean = false,
    ledEnabled: Boolean = true,
    onSetLed: (Boolean) -> Unit = {},
    availableUpdate: AvailableUpdate? = null,
    onDownloadUpdate: (AvailableUpdate) -> Unit = {},
    onDismissUpdate: () -> Unit = {},
    onQuickSelectPreset: (SavedPeqPreset) -> Unit,
    onOpenCalibration: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedAnc by remember { mutableStateOf(FfiAncMode.OFF) }
    var showDeviceSheet by remember { mutableStateOf(false) }
    var showAllBluetooth by remember { mutableStateOf(false) }
    val style = LocalJerichoStyle.current
    val cardBorder = jerichoCardBorder(style)

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Header + Compact Connection Pill + Pinned Action Buttons (never clips in portrait).
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = deviceName,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    shape = CircleShape,
                    color = if (isConnected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    modifier = Modifier.clickable {
                        onRefreshDevices()
                        showDeviceSheet = true
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isConnected) Color(0xFF22C55E)
                                    else MaterialTheme.colorScheme.outline,
                                ),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (isConnected) {
                                val fw = firmwareVersion?.let { " · v$it" }.orEmpty()
                                "Connected$fw"
                            } else {
                                connectionStatus
                            },
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = {
                    if (isConnected) onQueryBattery() else {
                        onRefreshDevices()
                        showDeviceSheet = true
                    }
                }) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh")
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Rounded.Settings, contentDescription = "Settings")
                }
            }
        }

        if (!hasBtPermission) {
            Button(
                onClick = onRequestPermissions,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
            ) {
                Text("Allow Bluetooth Access")
            }
        }

        if (availableUpdate != null) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = style.cardShape,
                border = cardBorder,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Update Available (${availableUpdate.latestTag})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            text = "New device fixes & features on GitHub Releases.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { onDownloadUpdate(availableUpdate) },
                        shape = style.buttonShape,
                    ) {
                        Text("Update")
                    }
                    TextButton(onClick = onDismissUpdate) {
                        Text("Later")
                    }
                }
            }
        }

        if (!isConnected && hasBtPermission) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = style.cardShape,
                border = cardBorder,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.75f),
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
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
                            text = "Hardware controls are paused until connected.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            onRefreshDevices()
                            val target = bondedDevices.firstOrNull { it.isMoondrop }
                            if (target != null) onConnectDevice(target) else showDeviceSheet = true
                        },
                        shape = style.buttonShape,
                    ) {
                        Text("Connect")
                    }
                }
            }
        }

        val hardwareAlpha = if (isConnected) 1f else 0.42f

        // Visual Left / Right (/ Case on 3-way devices like Pudding) Battery Ring Cards.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(hardwareAlpha),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BatteryRingCard(
                side = "Left",
                battery = sessionState.leftBattery,
                modifier = Modifier.weight(1f),
            )
            BatteryRingCard(
                side = "Right",
                battery = sessionState.rightBattery,
                modifier = Modifier.weight(1f),
            )
            sessionState.caseBattery?.let { caseBat ->
                BatteryRingCard(
                    side = "Case",
                    battery = caseBat,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Noise Control Segmented Card.
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(hardwareAlpha),
            shape = style.cardShape,
            border = cardBorder,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = formatSectionLabel("Noise Control", style),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    ST2_ANC_MODES.forEachIndexed { idx, mode ->
                        SegmentedButton(
                            shape = SegmentedButtonDefaults.itemShape(idx, ST2_ANC_MODES.size),
                            enabled = isConnected,
                            onClick = {
                                selectedAnc = mode
                                onSetAnc(mode)
                            },
                            selected = selectedAnc == mode,
                            label = { Text(ancLabel(mode)) },
                        )
                    }
                }
            }
        }

        // Hardware Gain Segmented Card.
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(hardwareAlpha),
            shape = style.cardShape,
            border = cardBorder,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = formatSectionLabel("Hardware Gain", style),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                )
                val levels = FfiGainLevel.entries
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    levels.forEachIndexed { idx, level ->
                        SegmentedButton(
                            shape = SegmentedButtonDefaults.itemShape(idx, levels.size),
                            enabled = isConnected,
                            onClick = { onSetGain(level) },
                            selected = currentGain == level,
                            label = { Text(gainLabel(level)) },
                        )
                    }
                }
            }
        }

        // Dual-Device (Multipoint) Hardware Toggle Card.
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(hardwareAlpha),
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
                        text = formatSectionLabel("Dual-Device (Multipoint)", style),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = when {
                            !isConnected -> "Connect earbuds to manage dual-device mode."
                            multipointEnabled == true -> "Connected to up to two devices simultaneously."
                            multipointEnabled == false -> "Single-device mode active."
                            else -> "Reading hardware state..."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = multipointEnabled == true,
                    enabled = isConnected,
                    onCheckedChange = onSetMultipoint,
                )
            }
        }

        if (showLedToggle) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .alpha(hardwareAlpha),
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
                            text = formatSectionLabel("Indicator LED", style),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = if (ledEnabled) "Earbud status LED enabled." else "Earbud status LED off.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Switch(
                        checked = ledEnabled,
                        enabled = isConnected,
                        onCheckedChange = onSetLed,
                    )
                }
            }
        }

        // 1-Tap Quick EQ Preset Card (zero tab switching needed).
        val quickPresets = remember(customPresets) { CommunityPresets.ALL + customPresets }
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(hardwareAlpha),
            shape = style.cardShape,
            border = cardBorder,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = formatSectionLabel("Quick EQ Preset", style),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    quickPresets.forEach { preset ->
                        FilterChip(
                            selected = activePresetId == preset.id,
                            enabled = isConnected,
                            onClick = { onQuickSelectPreset(preset) },
                            label = { Text(preset.name) },
                        )
                    }
                }
            }
        }

        // Non-blocking Ear Calibration Invite / Active Listener Card.
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = style.cardShape,
            border = cardBorder,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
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
                        text = if (activeListener == null) "60s Ear Calibration" else "Listener: ${activeListener.listenerName}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (activeListener == null) {
                            "Optional Layer 0 profile tailored to your hearing."
                        } else {
                            "L/R trim: ${"%.1f".format(activeListener.leftRightBalanceTrimDb)} dB · Non-destructive"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                OutlinedButton(onClick = onOpenCalibration) {
                    Text(if (activeListener == null) "Start" else "Switch")
                }
            }
        }
    }

    // Clean Bottom Sheet Device Picker (Moondrop-only by default).
    if (showDeviceSheet) {
        val visibleDevices = if (showAllBluetooth) {
            bondedDevices
        } else {
            bondedDevices.filter { it.isMoondrop }
        }

        ModalBottomSheet(onDismissRequest = { showDeviceSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Select Moondrop Earbuds",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )

                if (visibleDevices.isEmpty()) {
                    Text(
                        text = "No paired Moondrop earbuds found. Pair your Space Travel 2 in Android Bluetooth settings first.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    visibleDevices.forEach { device ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    showDeviceSheet = false
                                    onConnectDevice(device)
                                },
                            shape = RoundedCornerShape(16.dp),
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
                                        text = device.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = device.address,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = "Connect",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Show non-Moondrop devices",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Switch(
                        checked = showAllBluetooth,
                        onCheckedChange = { showAllBluetooth = it },
                    )
                }

                TextButton(
                    onClick = { showDeviceSheet = false },
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text("Close")
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun BatteryRingCard(
    side: String,
    battery: FfiBudBattery,
    modifier: Modifier = Modifier,
) {
    val style = LocalJerichoStyle.current
    val progress = when (battery) {
        is FfiBudBattery.Percentage -> (battery.percent.toFloat() / 100f).coerceIn(0f, 1f)
        FfiBudBattery.InCase, FfiBudBattery.Unknown -> 0f
    }

    Card(
        modifier = modifier,
        shape = style.cardShape,
        border = jerichoCardBorder(style),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = formatSectionLabel(side, style),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(72.dp)) {
                CircularProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxSize(),
                    strokeWidth = 5.dp,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
                Text(
                    text = formatBattery(battery),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = style.readoutFontFamily,
                    ),
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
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

private fun gainLabel(level: FfiGainLevel): String = when (level) {
    FfiGainLevel.LOW -> "Low"
    FfiGainLevel.MEDIUM -> "Med"
    FfiGainLevel.HIGH -> "High"
}
