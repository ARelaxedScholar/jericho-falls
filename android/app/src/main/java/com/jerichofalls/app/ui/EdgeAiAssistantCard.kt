package com.jerichofalls.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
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
import com.jerichofalls.core.FfiFilterType
import com.jerichofalls.core.FfiPeqBand
import com.jerichofalls.core.FfiPeqDelta
import com.jerichofalls.edgeai.client.EdgeAiClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Lazy-bound Edge AI Companion Card (`SPEC.md` §5.7, Milestone 7).
 *
 * Binds to the standalone free `Jericho Falls AI` APK (`com.jerichofalls.ai`)
 * over AIDL only when Settings is opened and the companion APK is installed,
 * keeping the base APK strictly < 5 MB with zero bundled AI runtimes.
 */
@Composable
fun EdgeAiAssistantCard(
    session: DeviceSession,
    onPeqDeltaApplied: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val style = LocalJerichoStyle.current
    val cardBorder = jerichoCardBorder(style)

    val client = remember(context) { EdgeAiClient(context.applicationContext) }
    val installed = remember(client) { client.isCompanionInstalled() }
    val isBound by client.connected.collectAsState()

    var promptText by remember { mutableStateOf("") }
    var micListening by remember { mutableStateOf(false) }
    var statusMsg by remember { mutableStateOf<String?>(null) }

    DisposableEffect(client, installed) {
        if (installed) {
            client.bind()
        }
        onDispose {
            if (micListening) {
                client.stopBuiltinMicListener()
            }
            client.unbind()
        }
    }

    Card(
        modifier = modifier.fillMaxWidth(),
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
                text = formatSectionLabel("Edge AI Sound Engineer (Optional)", style),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
            )
            if (!installed) {
                Text(
                    text = "Install the free standalone Jericho Falls AI companion APK for offline natural-language EQ tuning and built-in phone-mic wake words (keeps this base app < 3 MB).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedButton(
                    onClick = {
                        runCatching {
                            val uri = Uri.parse("https://github.com/ARelaxedScholar/jericho-falls/releases")
                            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Get Jericho Falls AI Companion APK")
                }
            } else {
                Text(
                    text = if (isBound) {
                        "Connected to Jericho Falls AI (100% offline, phone mic only)."
                    } else {
                        "Binding to Jericho Falls AI companion..."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                OutlinedTextField(
                    value = promptText,
                    onValueChange = { promptText = it },
                    label = { Text("Describe tuning (e.g. \"more sub-bass, less sibilance\")") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    enabled = isBound && promptText.isNotBlank(),
                    onClick = {
                        val query = promptText.trim()
                        scope.launch {
                            val msg = withContext(Dispatchers.IO) {
                                client.proposePeqDeltaJson(query, "{}").fold(
                                    onSuccess = { json ->
                                        runCatching {
                                            val obj = JSONObject(json)
                                            val pre = obj.optDouble("preamp_delta_db", 0.0).toFloat()
                                            val arr = obj.optJSONArray("bands")
                                            val bands = if (arr != null) {
                                                List(arr.length()) { i ->
                                                    val b = arr.getJSONObject(i)
                                                    FfiPeqBand(
                                                        filterType = FfiFilterType.PEAKING,
                                                        freqHz = b.getInt("freq_hz").coerceIn(20, 20_000).toUShort(),
                                                        gainDb = b.getDouble("gain_db").toFloat().coerceIn(-12f, 12f),
                                                        q = b.getDouble("q").toFloat().coerceIn(0.3f, 8.0f),
                                                    )
                                                }
                                            } else {
                                                emptyList()
                                            }
                                            val summary = obj.optString("summary", "Applied AI PEQ delta.")
                                            if (bands.isNotEmpty()) {
                                                session.applyPeqDelta(FfiPeqDelta(pre, bands))
                                                onPeqDeltaApplied()
                                            }
                                            summary
                                        }.getOrElse { err -> "Failed to apply AI delta: ${err.message}" }
                                    },
                                    onFailure = { err -> "AI error: ${err.message}" },
                                )
                            }
                            statusMsg = msg
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Tune With Edge AI")
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Built-In Mic Wake Listener",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = "Uses phone mic only (preserves stereo A2DP).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = micListening,
                        enabled = isBound,
                        onCheckedChange = { enable ->
                            if (enable) {
                                val ok = client.startBuiltinMicListener("hey jericho")
                                micListening = ok
                                statusMsg = if (ok) "Phone-mic wake listener active." else "Mic permission required in AI companion."
                            } else {
                                client.stopBuiltinMicListener()
                                micListening = false
                                statusMsg = "Phone-mic wake listener stopped."
                            }
                        },
                    )
                }
            }

            if (statusMsg != null) {
                Text(
                    text = statusMsg.orEmpty(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
