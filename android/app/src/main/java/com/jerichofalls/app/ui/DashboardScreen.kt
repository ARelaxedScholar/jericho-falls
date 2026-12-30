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
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.unit.sp
import com.jerichofalls.app.bluetooth.DeviceMatcher
import com.jerichofalls.app.data.CommunityPresets
import com.jerichofalls.app.data.SavedPeqPreset
import com.jerichofalls.app.system.AvailableUpdate
import com.jerichofalls.core.DeviceSession
import com.jerichofalls.core.FfiAncMode
import com.jerichofalls.core.FfiBudBattery
import com.jerichofalls.core.FfiDeviceProfile
import com.jerichofalls.core.FfiGainLevel
import com.jerichofalls.core.FfiListenerCalibrationProfile
import com.jerichofalls.core.FfiPeqProfile
import com.jerichofalls.core.FfiSessionInput
import com.jerichofalls.core.FfiSessionState

data class BondedDeviceItem(
    val name: String,
    val address: String,
    val isMoondrop: Boolean,
    val matchScore: Int = if (isMoondrop) DeviceMatcher.SCORE_EXPLICIT_BRAND else DeviceMatcher.SCORE_NONE,
)

data class AncCycleUiState(
    val ancOn: Boolean = true,
    val ancOff: Boolean = true,
    val transparency: Boolean = true,
) {
    val enabledCount: Int
        get() = listOf(ancOn, ancOff, transparency).count { it }
}

internal fun toggleAncCycleMode(
    current: AncCycleUiState,
    mode: FfiAncMode,
): AncCycleUiState? {
    val next = when (mode) {
        FfiAncMode.ANC_ON -> current.copy(ancOn = !current.ancOn)
        FfiAncMode.OFF -> current.copy(ancOff = !current.ancOff)
        FfiAncMode.TRANSPARENCY -> current.copy(transparency = !current.transparency)
        FfiAncMode.WIND_REDUCTION -> return null
    }
    val turningOff = next.enabledCount < current.enabledCount
    if (turningOff && next.enabledCount < 2) {
        return null
    }
    return next
}

private val ST2_ANC_MODES = listOf(
    FfiAncMode.OFF,
    FfiAncMode.ANC_ON,
    FfiAncMode.TRANSPARENCY,
)

private val FULL_ANC_MODES = listOf(
    FfiAncMode.OFF,
    FfiAncMode.ANC_ON,
    FfiAncMode.WIND_REDUCTION,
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
    activeProfile: FfiDeviceProfile = FfiDeviceProfile.SPACE_TRAVEL2_RFCOMM,
    deviceName: String,
    firmwareVersion: String?,
    isConnected: Boolean,
    isConnecting: Boolean = false,
    isAudioOnly: Boolean = false,
    softwareDspEnabled: Boolean = false,
    onToggleSoftwareDsp: (Boolean) -> Unit = {},
    connectionStatus: String,
    hasBtPermission: Boolean,
    bondedDevices: List<BondedDeviceItem>,
    preferredDeviceAddress: String? = null,
    currentAncMode: FfiAncMode = FfiAncMode.OFF,
    showAncCycle: Boolean = false,
    ancCycleMask: AncCycleUiState? = null,
    onSetAncCycle: (AncCycleUiState) -> Unit = {},
    currentGain: FfiGainLevel,
    currentPeqProfile: FfiPeqProfile? = null,
    multipointEnabled: Boolean?,
    showPromptTonesToggle: Boolean = false,
    promptTonesEnabled: Boolean? = null,
    onSetPromptTones: (Boolean) -> Unit = {},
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
    onOpenPeqTab: () -> Unit = {},
    onOpenCalibration: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showDeviceSheet by remember { mutableStateOf(false) }
    var showAllBluetooth by remember { mutableStateOf(false) }
    val style = LocalJerichoStyle.current
    val cardBorder = jerichoCardBorder(style)

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, top = 16.dp, end = 20.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Studio Header: Bold device name + monospace status + crisp Switch & Settings actions.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (style.uppercaseHeaders) deviceName.uppercase() else deviceName,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = if (style.uppercaseHeaders) 0.8.sp else 0.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(3.dp))
                val statusLine = formatDashboardStatusLine(
                    isConnected = isConnected,
                    firmwareVersion = firmwareVersion,
                    isAudioOnly = isAudioOnly,
                    softwareDspEnabled = softwareDspEnabled,
                    connectionStatus = connectionStatus,
                )
                Text(
                    text = statusLine,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = style.readoutFontFamily,
                    letterSpacing = 0.4.sp,
                    color = when {
                        isConnected -> MaterialTheme.colorScheme.onSurfaceVariant
                        isAudioOnly -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.error
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            OutlinedButton(
                onClick = {
                    onRefreshDevices()
                    showDeviceSheet = true
                },
                shape = style.buttonShape,
                border = androidx.compose.foundation.BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                ),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    horizontal = 14.dp,
                    vertical = 8.dp,
                ),
            ) {
                Text(
                    text = "Switch",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Rounded.Settings, contentDescription = "Settings")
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

        if (isAudioOnly && hasBtPermission) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = style.cardShape,
                border = cardBorder,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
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
                            text = "Audio-Only Mode (Phone DSP)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        Text(
                            text = "No vendor hardware protocol detected. 10-band Phone EQ, Ear Calibration, and Listener Profiles still work over A2DP.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = softwareDspEnabled,
                        onCheckedChange = onToggleSoftwareDsp,
                    )
                }
            }
        } else if (!isConnected && hasBtPermission) {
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
                            text = if (isConnecting) "Connecting to controls…" else "Controls disconnected",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            text = connectionStatus,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            onRefreshDevices()
                            val target = DeviceMatcher.selectDefaultTarget(
                                bondedDevices,
                                preferredDeviceAddress,
                            )
                            if (target != null) onConnectDevice(target) else showDeviceSheet = true
                        },
                        enabled = !isConnecting,
                        shape = style.buttonShape,
                    ) {
                        Text(if (isConnecting) "Connecting…" else "Connect")
                    }
                }
            }
        }

        val hardwareAlpha = if (isConnected) 1f else 0.42f

        // Unified Studio Battery Card (custom vector bud/case silhouettes + horizontal bars).
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(hardwareAlpha)
                .clickable(enabled = isConnected) { onQueryBattery() },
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = formatSectionLabel("Battery", style),
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = style.readoutFontFamily,
                        letterSpacing = 1.2.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (isConnected) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh battery",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    if (activeProfile == FfiDeviceProfile.EDGE) {
                        StudioBatteryColumn(
                            label = "HEADPHONES",
                            battery = sessionState.leftBattery,
                            modifier = Modifier.weight(1f),
                            artwork = { active ->
                                OverEarHeadphoneIllustration(
                                    isActive = active && isConnected,
                                )
                            },
                        )
                    } else {
                        StudioBatteryColumn(
                            label = "LEFT",
                            battery = sessionState.leftBattery,
                            modifier = Modifier.weight(1f),
                            artwork = { active ->
                                EarbudIllustration(
                                    profile = activeProfile,
                                    isLeft = true,
                                    isActive = active && isConnected,
                                )
                            },
                        )
                        sessionState.caseBattery?.let { caseBat ->
                            StudioBatteryColumn(
                                label = "CASE",
                                battery = caseBat,
                                modifier = Modifier.weight(1f),
                                artwork = { active ->
                                    ChargingCaseIllustration(
                                        profile = activeProfile,
                                        isActive = active && isConnected,
                                    )
                                },
                            )
                        }
                        StudioBatteryColumn(
                            label = "RIGHT",
                            battery = sessionState.rightBattery,
                            modifier = Modifier.weight(1f),
                            artwork = { active ->
                                EarbudIllustration(
                                    profile = activeProfile,
                                    isLeft = false,
                                    isActive = active && isConnected,
                                )
                            },
                        )
                    }
                }
            }
        }

        // Studio Noise Control & Hardware Gain Card (sharp rectangular segmented bars).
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
                if (activeProfile != FfiDeviceProfile.EVO2) {
                    Text(
                        text = formatSectionLabel("Noise Control", style),
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = style.readoutFontFamily,
                        letterSpacing = 1.2.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val ancModes = if (
                        activeProfile == FfiDeviceProfile.GOLDEN_AGES2 ||
                        activeProfile == FfiDeviceProfile.PUDDING
                    ) {
                        FULL_ANC_MODES
                    } else {
                        ST2_ANC_MODES
                    }
                    StudioSegmentedBar(
                        items = ancModes,
                        selected = currentAncMode,
                        enabled = isConnected,
                        labelOf = { ancLabel(it) },
                        onSelect = onSetAnc,
                    )
                    if (showAncCycle) {
                        val effectiveCycle = ancCycleMask ?: AncCycleUiState()
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = formatSectionLabel("ANC Button Cycle", style),
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = style.readoutFontFamily,
                                letterSpacing = 1.2.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = if (isConnected && ancCycleMask == null) "SYNCING..." else "HOLD · MIN 2",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = style.readoutFontFamily,
                                letterSpacing = 0.6.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val cycleChips = listOf(
                                Triple(FfiAncMode.ANC_ON, "ANC", effectiveCycle.ancOn),
                                Triple(FfiAncMode.OFF, "Off", effectiveCycle.ancOff),
                                Triple(FfiAncMode.TRANSPARENCY, "Ambient", effectiveCycle.transparency),
                            )
                            cycleChips.forEach { (mode, label, selected) ->
                                FilterChip(
                                    selected = selected,
                                    enabled = isConnected,
                                    onClick = {
                                        toggleAncCycleMode(effectiveCycle, mode)?.let(onSetAncCycle)
                                    },
                                    label = {
                                        Text(
                                            text = label,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
                Text(
                    text = formatSectionLabel("Hardware Gain", style),
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = style.readoutFontFamily,
                    letterSpacing = 1.2.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                StudioSegmentedBar(
                    items = FfiGainLevel.entries,
                    selected = currentGain,
                    enabled = isConnected,
                    labelOf = { gainLabel(it) },
                    onSelect = onSetGain,
                )
            }
        }

        // Studio Sound Card: Active EQ name + live mini curve sparkline + quick presets.
        val quickPresets = remember(customPresets) { CommunityPresets.ALL + customPresets }
        val activePresetName = quickPresets.firstOrNull { it.id == activePresetId }?.name ?: "Custom EQ"
        val soundControlsEnabled = isConnected || isAudioOnly || softwareDspEnabled
        val soundCardAlpha = if (soundControlsEnabled) 1f else 0.42f
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(soundCardAlpha),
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenPeqTab() },
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = formatSectionLabel("Sound", style),
                            style = MaterialTheme.typography.labelMedium,
                            fontFamily = style.readoutFontFamily,
                            letterSpacing = 1.2.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = activePresetName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        MiniEqSparkline(profile = currentPeqProfile)
                        Text(
                            text = "›",
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    quickPresets.forEach { preset ->
                        FilterChip(
                            selected = activePresetId == preset.id,
                            enabled = soundControlsEnabled,
                            onClick = { onQuickSelectPreset(preset) },
                            label = {
                                Text(
                                    text = preset.name,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            },
                        )
                    }
                }
            }
        }

        // Clean, spacious Quick Switches Card (full-width rows, zero crowding).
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
                    text = formatSectionLabel("Quick Switches", style),
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = style.readoutFontFamily,
                    letterSpacing = 1.2.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                StudioSwitchRow(
                    title = "Dual-Device (Multipoint)",
                    subtitle = when {
                        !isConnected -> "Connect earbuds to manage dual-device mode"
                        multipointEnabled == true -> "Connected to up to two devices"
                        multipointEnabled == false -> "Single-device mode active"
                        else -> "Reading hardware state..."
                    },
                    checked = multipointEnabled == true,
                    enabled = isConnected,
                    onCheckedChange = onSetMultipoint,
                )
                if (showPromptTonesToggle) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                    StudioSwitchRow(
                        title = "Prompt Tones",
                        subtitle = when {
                            !isConnected -> "Connect earbuds to manage voice & tone prompts"
                            promptTonesEnabled == true -> "Earbud voice & status tones enabled"
                            promptTonesEnabled == false -> "Earbud prompt tones muted"
                            else -> "Reading hardware state..."
                        },
                        checked = promptTonesEnabled == true,
                        enabled = isConnected,
                        onCheckedChange = onSetPromptTones,
                    )
                }
                if (showLedToggle) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                    StudioSwitchRow(
                        title = "Indicator LED",
                        subtitle = if (ledEnabled) "Earbud status LED enabled" else "Earbud status LED off",
                        checked = ledEnabled,
                        enabled = isConnected,
                        onCheckedChange = onSetLed,
                    )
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
        Spacer(modifier = Modifier.height(16.dp))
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
                        val isCurrentDevice = isConnected && (
                            (!preferredDeviceAddress.isNullOrBlank() &&
                                device.address.equals(preferredDeviceAddress, ignoreCase = true)) ||
                                (preferredDeviceAddress.isNullOrBlank() &&
                                    device.name.equals(deviceName, ignoreCase = true))
                            )
                        val actionLabel = devicePickerActionLabel(
                            isConnecting = isConnecting,
                            isCurrentConnected = isCurrentDevice,
                        )
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !isConnecting) {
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
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = actionLabel,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (isCurrentDevice) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (isCurrentDevice) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    softWrap = false,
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

internal fun formatDashboardStatusLine(
    isConnected: Boolean,
    firmwareVersion: String?,
    isAudioOnly: Boolean,
    softwareDspEnabled: Boolean,
    connectionStatus: String,
): String = when {
    isConnected -> {
        val fw = firmwareVersion?.takeIf { it.isNotBlank() }?.let { " · FW $it" }.orEmpty()
        "CONNECTED$fw"
    }
    isAudioOnly -> {
        if (softwareDspEnabled) "AUDIO-ONLY · PHONE DSP ON" else "AUDIO-ONLY · PHONE DSP READY"
    }
    else -> connectionStatus.uppercase()
}

internal fun devicePickerActionLabel(
    isConnecting: Boolean,
    isCurrentConnected: Boolean,
): String = when {
    isConnecting -> "Connecting…"
    isCurrentConnected -> "Connected"
    else -> "Connect"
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

@Composable
private fun StudioBatteryColumn(
    label: String,
    battery: FfiBudBattery,
    artwork: @Composable (active: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val style = LocalJerichoStyle.current
    val fraction: Float? = when (battery) {
        is FfiBudBattery.Percentage -> battery.percent.toInt().coerceIn(0, 100) / 100f
        else -> null
    }
    val readout = when (battery) {
        is FfiBudBattery.Percentage -> "${battery.percent}%"
        FfiBudBattery.InCase -> "Case"
        FfiBudBattery.Unknown -> "--"
    }
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        artwork(fraction != null)
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = style.readoutFontFamily,
            letterSpacing = 1.0.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = readout,
            style = MaterialTheme.typography.titleLarge,
            fontFamily = style.readoutFontFamily,
            fontWeight = FontWeight.SemiBold,
            color = if (fraction != null) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
            },
        )
        StudioBatteryBar(fraction = fraction)
    }
}

@Composable
private fun StudioSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
        )
    }
}
