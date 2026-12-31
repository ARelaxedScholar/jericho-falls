package com.jerichofalls.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jerichofalls.core.DeviceSession
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Tucked-away Settings, Themify Appearance Studio & 1-Tap Device Mapping Sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsBottomSheet(
    session: DeviceSession,
    deviceName: String,
    isConnected: Boolean,
    discoveredUuids: List<String>,
    followsSystemTheme: Boolean,
    onUpdateTheme: (JerichoThemeSpec?) -> Unit,
    devLabEnabled: Boolean,
    onToggleDevLab: (Boolean) -> Unit,
    onOpenDevLab: () -> Unit,
    onRunAutoProbe: suspend () -> String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val activeTheme = LocalJerichoStyle.current
    val cardBorder = jerichoCardBorder(activeTheme)

    var showCustomThemeBuilder by remember { mutableStateOf(false) }
    var hexInput by remember(activeTheme.accentHex) { mutableStateOf(activeTheme.accentHex) }
    var importCodeInput by remember { mutableStateOf("") }
    var themeFeedback by remember { mutableStateOf<String?>(null) }

    var isProbing by remember { mutableStateOf(false) }
    var probeStatus by remember { mutableStateOf<String?>(null) }
    var lastReportMarkdown by remember { mutableStateOf<String?>(null) }

    fun buildSanitizedIssueBody(probeMarkdown: String): String {
        val uuidList = if (discoveredUuids.isEmpty()) "None" else discoveredUuids.joinToString(", ") { "`$it`" }
        return buildString {
            appendLine("### Device Mapping (Lightspeed)")
            appendLine("- **Model:** $deviceName | **Android:** ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) | **Phone:** ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("- **Privacy:** MAC address stripped automatically.")
            appendLine()
            appendLine("### SDP UUIDs")
            appendLine(uuidList)
            if (probeMarkdown.isNotBlank()) {
                appendLine()
                appendLine(probeMarkdown.trim())
            }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = formatSectionLabel("Settings", activeTheme),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )

            // Themify Appearance Engine (10 Curated Styles + Custom Builder + Share Code).
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = activeTheme.cardShape,
                border = cardBorder,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = formatSectionLabel("Themify · Appearance", activeTheme),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "${activeTheme.name} · ${activeTheme.tagline}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = { showCustomThemeBuilder = !showCustomThemeBuilder }) {
                            Text(if (showCustomThemeBuilder) "Done" else "Customize")
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .toggleable(
                                value = followsSystemTheme,
                                role = Role.Switch,
                                onValueChange = { follow ->
                                    onUpdateTheme(if (follow) null else activeTheme)
                                    themeFeedback = null
                                },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Follow system theme",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Switch(checked = followsSystemTheme, onCheckedChange = null)
                    }

                    // Curated styles horizontal carousel.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CuratedThemes.ALL.forEach { preset ->
                            val isSelected = !followsSystemTheme && activeTheme.id == preset.id
                            val previewBg = when (preset.base) {
                                ThemeBaseSurface.OBSIDIAN -> Color(0xFF121215)
                                ThemeBaseSurface.OLED_BLACK -> Color(0xFF000000)
                                ThemeBaseSurface.CUPERTINO_DARK -> Color(0xFF1C1C1E)
                                ThemeBaseSurface.NORDIC_SLATE -> Color(0xFF131C31)
                                ThemeBaseSurface.MATERIAL_DARK -> Color(0xFF191C24)
                                ThemeBaseSurface.ALABASTER_LIGHT -> Color(0xFFF5F4F0)
                                ThemeBaseSurface.PAPER_BRUTAL -> Color(0xFFF4F4EE)
                                ThemeBaseSurface.WARM_TAPE -> Color(0xFFECE7DC)
                            }
                            val previewInk = if (preset.base.isDark) Color(0xFFF5F5F7) else Color(0xFF111114)
                            Card(
                                modifier = Modifier
                                    .widthIn(min = 148.dp)
                                    .clickable {
                                        onUpdateTheme(preset)
                                        themeFeedback = "Applied ${preset.name}"
                                    },
                                shape = RoundedCornerShape(preset.cornerRadiusDp.coerceAtMost(16).dp),
                                border = BorderStroke(
                                    width = if (isSelected) 2.dp else 1.dp,
                                    color = if (isSelected) preset.accentColor else MaterialTheme.colorScheme.outlineVariant,
                                ),
                                colors = CardDefaults.cardColors(containerColor = previewBg),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(12.dp)
                                                .clip(CircleShape)
                                                .background(preset.accentColor),
                                        )
                                        Text(
                                            text = preset.name,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = previewInk,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                    Text(
                                        text = "${preset.base.label} · ${preset.cornerRadiusDp}dp",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = previewInk.copy(alpha = 0.65f),
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                    }

                    if (showCustomThemeBuilder) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Base Surface",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ThemeBaseSurface.entries.forEach { base ->
                                FilterChip(
                                    selected = activeTheme.base == base,
                                    onClick = {
                                        onUpdateTheme(
                                            activeTheme.copy(
                                                id = "custom",
                                                name = "Custom ${base.label}",
                                                tagline = "User customized style",
                                                base = base,
                                            ),
                                        )
                                    },
                                    label = { Text(base.label) },
                                )
                            }
                        }

                        Text(
                            text = "Accent Color",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CuratedThemes.ACCENT_SWATCHES.forEach { (_, hex) ->
                                val c = parseHexColor(hex) ?: Color.Red
                                val selected = activeTheme.accentHex.equals(hex, ignoreCase = true)
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .background(c)
                                        .border(
                                            width = if (selected) 2.5.dp else 1.dp,
                                            color = if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                            shape = CircleShape,
                                        )
                                        .clickable {
                                            hexInput = hex
                                            onUpdateTheme(
                                                activeTheme.copy(
                                                    id = "custom",
                                                    name = "Custom Theme",
                                                    tagline = "Accent $hex",
                                                    accentHex = hex,
                                                ),
                                            )
                                        },
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = hexInput,
                                onValueChange = { hexInput = it.take(7) },
                                label = { Text("Custom Hex (#RRGGBB)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                onClick = {
                                    val normalized = if (hexInput.startsWith("#")) hexInput else "#$hexInput"
                                    if (parseHexColor(normalized) != null) {
                                        onUpdateTheme(
                                            activeTheme.copy(
                                                id = "custom",
                                                name = "Custom Theme",
                                                tagline = "Accent ${normalized.uppercase()}",
                                                accentHex = normalized.uppercase(),
                                            ),
                                        )
                                        themeFeedback = "Accent set to ${normalized.uppercase()}"
                                    } else {
                                        themeFeedback = "Enter a valid 6-digit hex (e.g. #E63946)"
                                    }
                                },
                            ) {
                                Text("Apply")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Corner Radius", style = MaterialTheme.typography.labelLarge)
                            Text("${activeTheme.cornerRadiusDp} dp", style = MaterialTheme.typography.labelMedium)
                        }
                        Slider(
                            value = activeTheme.cornerRadiusDp.toFloat(),
                            onValueChange = { v ->
                                onUpdateTheme(
                                    activeTheme.copy(
                                        id = "custom",
                                        name = "Custom Theme",
                                        cornerRadiusDp = v.roundToInt().coerceIn(0, 26),
                                    ),
                                )
                            },
                            valueRange = 0f..26f,
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Hairline Industrial Borders", style = MaterialTheme.typography.bodyMedium)
                            Switch(
                                checked = activeTheme.borderWidthDp > 0f,
                                onCheckedChange = { enabled ->
                                    onUpdateTheme(
                                        activeTheme.copy(
                                            id = "custom",
                                            name = "Custom Theme",
                                            borderWidthDp = if (enabled) 1f else 0f,
                                        ),
                                    )
                                },
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Monospace Technical Readouts", style = MaterialTheme.typography.bodyMedium)
                            Switch(
                                checked = activeTheme.useMonospaceReadouts,
                                onCheckedChange = { enabled ->
                                    onUpdateTheme(
                                        activeTheme.copy(
                                            id = "custom",
                                            name = "Custom Theme",
                                            useMonospaceReadouts = enabled,
                                        ),
                                    )
                                },
                            )
                        }

                        // Share / Import JFT1 theme code.
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    val code = activeTheme.encodeShareCode()
                                    val cm = context.getSystemService(ClipboardManager::class.java)
                                    cm?.setPrimaryClip(ClipData.newPlainText("Jericho Theme Code", code))
                                    themeFeedback = "Copied theme code: $code"
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Copy Code")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = importCodeInput,
                                onValueChange = { importCodeInput = it },
                                label = { Text("Paste JFT1:... theme code") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                onClick = {
                                    val decoded = JerichoThemeSpec.decodeShareCode(importCodeInput)
                                    if (decoded != null) {
                                        onUpdateTheme(decoded)
                                        themeFeedback = "Imported custom theme!"
                                    } else {
                                        themeFeedback = "Invalid JFT1 theme code"
                                    }
                                },
                            ) {
                                Text("Load")
                            }
                        }
                    }

                    if (themeFeedback != null) {
                        Text(
                            text = themeFeedback.orEmpty(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            // 1-Tap Auto-Probe & GitHub Issue Contribution Card.
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = activeTheme.cardShape,
                border = cardBorder,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                ),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = formatSectionLabel("Help Map My Earbuds", activeTheme),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Runs a safe 2-second read-only probe, strips your MAC address, copies the report to your clipboard, and opens a GitHub issue form. Paste the report into the Report box, then tap Submit.",
                        style = MaterialTheme.typography.bodySmall,
                    )

                    Button(
                        enabled = !isProbing,
                        onClick = {
                            isProbing = true
                            probeStatus = if (isConnected) {
                                "Running safe read-only probe..."
                            } else {
                                "Packaging sanitized snapshot..."
                            }
                            scope.launch {
                                val probeMarkdown = runCatching { onRunAutoProbe() }.getOrDefault("")
                                val fullBody = buildSanitizedIssueBody(probeMarkdown)
                                lastReportMarkdown = fullBody
                                // Always copy full capture to clipboard so nothing is ever lost.
                                runCatching {
                                    val cm = context.getSystemService(ClipboardManager::class.java)
                                    cm?.setPrimaryClip(
                                        ClipData.newPlainText("Jericho Falls Device Report", fullBody),
                                    )
                                }
                                probeStatus = "Report copied to clipboard. On GitHub, long-press the Report box, tap Paste, then Submit."
                                isProbing = false

                                // The report is never put in the URL: long ?body= queries break
                                // GitHub's login redirect and the GitHub Android app ("Whoops,
                                // something went wrong"). Open the short issue-form URL instead;
                                // the full report is already on the clipboard.
                                val title = "Device Mapping: $deviceName"
                                val issueUri = Uri.parse("https://github.com/ARelaxedScholar/jericho-falls/issues/new")
                                    .buildUpon()
                                    .appendQueryParameter("template", "device-mapping.yml")
                                    .appendQueryParameter("title", title)
                                    .appendQueryParameter("model", deviceName)
                                    .appendQueryParameter(
                                        "phone",
                                        "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
                                    )
                                    .build()
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, issueUri))
                                }.onFailure {
                                    probeStatus = "Report ready. Tap Copy Report below."
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = activeTheme.buttonShape,
                    ) {
                        Text(if (isProbing) "Probing Earbuds..." else "Probe, Copy Report & Open GitHub")
                    }

                    if (lastReportMarkdown != null) {
                        OutlinedButton(
                            onClick = {
                                val cm = context.getSystemService(ClipboardManager::class.java)
                                cm?.setPrimaryClip(
                                    ClipData.newPlainText("Jericho Falls Device Report", lastReportMarkdown),
                                )
                                probeStatus = "Sanitized report copied to clipboard"
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Copy Sanitized Report")
                        }
                    }

                    if (probeStatus != null) {
                        Text(
                            text = probeStatus.orEmpty(),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            // Zero-Knowledge E2EE Sync & Track-Aware Insights (Milestones 5 & 6).
            SyncAndInsightsCard()

            // Optional Standalone Free Edge AI Companion (Milestone 7).
            EdgeAiAssistantCard(session = session)

            // Opt-In Developer Protocol Lab Toggle.
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = activeTheme.cardShape,
                border = cardBorder,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = formatSectionLabel("Developer Protocol Lab", activeTheme),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Opt-in raw hex frame decoder for contributors.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = devLabEnabled,
                            onCheckedChange = onToggleDevLab,
                        )
                    }

                    if (devLabEnabled) {
                        OutlinedButton(
                            onClick = {
                                onDismiss()
                                onOpenDevLab()
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Open Raw Protocol Lab")
                        }
                    }
                }
            }

            TextButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.End),
            ) {
                Text("Done")
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
