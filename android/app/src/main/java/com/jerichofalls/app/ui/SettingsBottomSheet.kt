package com.jerichofalls.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jerichofalls.core.DeviceSession
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Tucked-away Settings & 1-Tap Device Mapping Contribution Sheet.
 *
 * Keeps the main 3-tab UI (`Home | PEQ | Ear Profiles`) clean for 99% of users,
 * while letting anyone tap one button to run safe read-only probes, auto-sanitize
 * the trace (no MAC addresses or secrets), and open a pre-filled GitHub issue.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsBottomSheet(
    session: DeviceSession,
    deviceName: String,
    isConnected: Boolean,
    discoveredUuids: List<String>,
    devLabEnabled: Boolean,
    onToggleDevLab: (Boolean) -> Unit,
    onOpenDevLab: () -> Unit,
    onRunAutoProbe: suspend () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isProbing by remember { mutableStateOf(false) }
    var probeStatus by remember { mutableStateOf<String?>(null) }
    var lastReportMarkdown by remember { mutableStateOf<String?>(null) }

    fun buildSanitizedIssueBody(): String {
        val traceJson = session.exportSanitizedTrace().take(3500)
        val uuidList = if (discoveredUuids.isEmpty()) "None reported" else discoveredUuids.joinToString("\n") { "- `$it`" }
        return buildString {
            appendLine("### Device Mapping Capture (Auto-Sanitized)")
            appendLine("- **Earbud Model:** $deviceName")
            appendLine("- **Android:** ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("- **Phone:** ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("- **Privacy:** MAC address and personal identifiers stripped automatically.")
            appendLine()
            appendLine("### Discovered Bluetooth Service UUIDs")
            appendLine(uuidList)
            appendLine()
            appendLine("### Sanitized Session Trace")
            appendLine("```json")
            appendLine(traceJson)
            appendLine("```")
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
                text = "Settings",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )

            // 1-Tap Auto-Probe & GitHub Issue Contribution Card.
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                ),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Help Map My Earbuds",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Runs a safe 2-second read-only probe, strips your MAC address automatically, and opens a pre-filled GitHub issue so we can support your model.",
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
                                if (isConnected) {
                                    runCatching { onRunAutoProbe() }
                                    delay(900L)
                                }
                                val body = buildSanitizedIssueBody()
                                lastReportMarkdown = body
                                probeStatus = "Sanitized report ready! Opening GitHub..."
                                isProbing = false

                                val title = "Device Mapping: $deviceName"
                                val issueUri = Uri.parse("https://github.com/ARelaxedScholar/jericho-falls/issues/new")
                                    .buildUpon()
                                    .appendQueryParameter("title", title)
                                    .appendQueryParameter("body", body)
                                    .build()
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, issueUri))
                                }.onFailure {
                                    probeStatus = "Report ready — tap Copy Report below."
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text(if (isProbing) "Probing Earbuds..." else "Auto-Probe & Open GitHub Issue")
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

            // Opt-In Developer Protocol Lab Toggle.
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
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
                                text = "Developer Protocol Lab",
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
