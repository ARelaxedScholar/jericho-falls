package com.jerichofalls.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jerichofalls.app.data.ListeningInsightsStore
import com.jerichofalls.app.media.TrackAwareMediaObserver
import com.jerichofalls.app.voice.MultiAgentDispatcher
import com.jerichofalls.app.voice.StoredAgentEndpoint
import com.jerichofalls.core.FfiAgentEndpointConfig
import com.jerichofalls.core.decryptVaultSnapshotJson
import com.jerichofalls.core.deriveRelayCredentials
import com.jerichofalls.core.encryptVaultSnapshotJson
import com.jerichofalls.core.mergeVaultSnapshotsJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom

private const val SYNC_PREFS_NAME = "jericho_e2ee_sync"
private const val KEY_MASTER_HEX = "master_sync_key_hex"
private const val KEY_RELAY_URL = "relay_base_url"
private const val KEY_LAST_ETAG = "last_vault_etag"
private const val KEY_LAST_SYNC_TS = "last_sync_epoch_sec"
private const val KEY_LOCAL_VAULT_JSON = "local_vault_snapshot_json"

private const val EMPTY_VAULT_JSON =
    """{"schema_version":1,"peq_presets":{},"listener_profiles":{},"agents":{},"listening_stats":{"buckets":{}}}"""

private fun hexToBytesOrNull(hex: String): ByteArray? {
    val clean = hex.trim().replace(" ", "").replace("-", "")
    if (clean.length != 64) return null
    val out = ByteArray(32)
    for (i in 0 until 32) {
        val byteVal = clean.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
        out[i] = byteVal.toByte()
    }
    return out
}

private fun generateMasterKeyHex(): String {
    val bytes = ByteArray(32)
    SecureRandom().nextBytes(bytes)
    return bytes.joinToString("") { "%02x".format(it) }
}

/**
 * Lazy-loaded Zero-Knowledge E2EE Sync & Track-Aware Insights Card
 * (`SPEC.md` §5.4, §5.6, Milestones 5 & 6).
 */
@Composable
fun SyncAndInsightsCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val style = LocalJerichoStyle.current
    val cardBorder = jerichoCardBorder(style)
    val prefs = remember { context.getSharedPreferences(SYNC_PREFS_NAME, Context.MODE_PRIVATE) }

    val scope = rememberCoroutineScope()
    val insightsStore = remember { ListeningInsightsStore(context) }
    val insights = remember { insightsStore.summary() }
    var storedKeyHex by remember { mutableStateOf(prefs.getString(KEY_MASTER_HEX, null)) }
    var relayUrl by remember { mutableStateOf(prefs.getString(KEY_RELAY_URL, "") ?: "") }
    var lastEtag by remember { mutableStateOf(prefs.getString(KEY_LAST_ETAG, null)) }
    var isSyncing by remember { mutableStateOf(false) }
    var pairInput by remember { mutableStateOf("") }
    var agentNameInput by remember { mutableStateOf("") }
    var agentUrlInput by remember { mutableStateOf("") }
    var voiceTestInput by remember { mutableStateOf("") }
    var savedAgents by remember { mutableStateOf(MultiAgentDispatcher.loadAgents(context)) }
    var feedback by remember { mutableStateOf<String?>(null) }

    val credentials = remember(storedKeyHex) {
        val bytes = storedKeyHex?.let { hexToBytesOrNull(it) } ?: return@remember null
        runCatching { deriveRelayCredentials(bytes) }.getOrNull()
    }
    val vaultId = credentials?.vaultId

    val nowPlaying by TrackAwareMediaObserver.nowPlaying.collectAsState()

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
                text = formatSectionLabel("Zero-Knowledge E2EE Sync & Insights", style),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = "End-to-end encrypted with HKDF-SHA256 + XChaCha20-Poly1305. Your encryption key never leaves this device.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (vaultId != null) {
                Text(
                    text = "Vault ID: ${vaultId.take(16)}…${vaultId.takeLast(8)}",
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            val key = storedKeyHex ?: return@OutlinedButton
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            clipboard?.setPrimaryClip(ClipData.newPlainText("Jericho Sync Key", key))
                            feedback = "Sync key copied. Run `jericho sync pair --key <key>` on desktop."
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Copy Sync Key")
                    }
                    OutlinedButton(
                        onClick = {
                            prefs.edit().remove(KEY_MASTER_HEX).remove(KEY_LAST_ETAG).apply()
                            storedKeyHex = null
                            lastEtag = null
                            feedback = "Local sync key cleared."
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Unpair")
                    }
                }
                OutlinedTextField(
                    value = relayUrl,
                    onValueChange = {
                        relayUrl = it
                        prefs.edit().putString(KEY_RELAY_URL, it.trim()).apply()
                    },
                    label = { Text("Relay URL (self-hosted jericho-syncd)") },
                    placeholder = { Text("https://sync.example.com") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        enabled = !isSyncing && relayUrl.trim().startsWith("http") && credentials != null,
                        onClick = {
                            val creds = credentials ?: return@Button
                            val base = relayUrl.trim().trimEnd('/')
                            isSyncing = true
                            feedback = "Pushing encrypted vault..."
                            scope.launch {
                                val msg = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val endpoint = URL("$base/v1/vaults/${creds.vaultId}")
                                        val conn = (endpoint.openConnection() as HttpURLConnection).apply {
                                            requestMethod = "PUT"
                                            doOutput = true
                                            connectTimeout = 5_000
                                            readTimeout = 5_000
                                            setRequestProperty("Authorization", "Bearer ${creds.authToken}")
                                            setRequestProperty("Content-Type", "application/octet-stream")
                                            lastEtag?.let { et -> setRequestProperty("If-Match", et) }
                                        }
                                        try {
                                            val masterBytes = storedKeyHex?.let { hexToBytesOrNull(it) }
                                                ?: error("missing master sync key")
                                            val nonce = ByteArray(24).also { SecureRandom().nextBytes(it) }
                                            val localJson = prefs.getString(KEY_LOCAL_VAULT_JSON, null)
                                                ?: EMPTY_VAULT_JSON
                                            val ciphertext = encryptVaultSnapshotJson(masterBytes, nonce, localJson)
                                            conn.outputStream.use { it.write(ciphertext) }
                                            val code = conn.responseCode
                                            val newEtag = conn.getHeaderField("ETag")
                                            if (code in 200..299) {
                                                if (!newEtag.isNullOrBlank()) {
                                                    lastEtag = newEtag
                                                    prefs.edit()
                                                        .putString(KEY_LAST_ETAG, newEtag)
                                                        .putLong(KEY_LAST_SYNC_TS, System.currentTimeMillis() / 1000L)
                                                        .apply()
                                                }
                                                "Encrypted & pushed ${ciphertext.size} B vault (HTTP $code)."
                                            } else {
                                                "Relay rejected push (HTTP $code)."
                                            }
                                        } finally {
                                            conn.disconnect()
                                        }
                                    }.getOrElse { err -> "Sync failed: ${err.message}" }
                                }
                                feedback = msg
                                isSyncing = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (isSyncing) "Syncing..." else "Push")
                    }
                    OutlinedButton(
                        enabled = !isSyncing && relayUrl.trim().startsWith("http") && credentials != null,
                        onClick = {
                            val creds = credentials ?: return@OutlinedButton
                            val base = relayUrl.trim().trimEnd('/')
                            isSyncing = true
                            feedback = "Pulling encrypted vault..."
                            scope.launch {
                                val msg = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val endpoint = URL("$base/v1/vaults/${creds.vaultId}")
                                        val conn = (endpoint.openConnection() as HttpURLConnection).apply {
                                            requestMethod = "GET"
                                            connectTimeout = 5_000
                                            readTimeout = 5_000
                                            setRequestProperty("Authorization", "Bearer ${creds.authToken}")
                                        }
                                        try {
                                            val code = conn.responseCode
                                            if (code == 200) {
                                                val masterBytes = storedKeyHex?.let { hexToBytesOrNull(it) }
                                                    ?: error("missing master sync key")
                                                val bytes = conn.inputStream.use { it.readBytes() }
                                                val remoteJson = decryptVaultSnapshotJson(masterBytes, bytes)
                                                val localJson = prefs.getString(KEY_LOCAL_VAULT_JSON, null)
                                                    ?: EMPTY_VAULT_JSON
                                                val mergedJson = mergeVaultSnapshotsJson(localJson, remoteJson)
                                                val etag = conn.getHeaderField("ETag")
                                                lastEtag = etag
                                                prefs.edit()
                                                    .putString(KEY_LOCAL_VAULT_JSON, mergedJson)
                                                    .putString(KEY_LAST_ETAG, etag)
                                                    .putLong(KEY_LAST_SYNC_TS, System.currentTimeMillis() / 1000L)
                                                    .apply()
                                                "Decrypted & CRDT-merged ${bytes.size} B vault."
                                            } else {
                                                "Relay returned HTTP $code."
                                            }
                                        } finally {
                                            conn.disconnect()
                                        }
                                    }.getOrElse { err -> "Pull failed: ${err.message}" }
                                }
                                feedback = msg
                                isSyncing = false
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Pull")
                    }
                }
            } else {
                Button(
                    onClick = {
                        val fresh = generateMasterKeyHex()
                        prefs.edit().putString(KEY_MASTER_HEX, fresh).apply()
                        storedKeyHex = fresh
                        feedback = "Generated 256-bit Master Sync Key."
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Initialize E2EE Vault")
                }
                OutlinedTextField(
                    value = pairInput,
                    onValueChange = { pairInput = it },
                    label = { Text("Or paste 64-hex Sync Key from desktop") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    onClick = {
                        val bytes = hexToBytesOrNull(pairInput)
                        if (bytes == null) {
                            feedback = "Expected a 64-character hex Master Sync Key."
                        } else {
                            val normalized = bytes.joinToString("") { "%02x".format(it) }
                            prefs.edit().putString(KEY_MASTER_HEX, normalized).apply()
                            storedKeyHex = normalized
                            pairInput = ""
                            feedback = "Paired with existing E2EE Vault."
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Pair Device")
                }
            }

            // Listening Insights Breakdown (Milestone 6).
            Text(
                text = formatSectionLabel("Listening Insights", style),
                style = MaterialTheme.typography.labelMedium,
                fontFamily = style.readoutFontFamily,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = if (insights.totalMinutes > 0L) {
                    "Total: ${insights.totalMinutes} min · ANC ${insights.ancMinutes}m · Ambient ${insights.ambientMinutes}m · Off ${insights.offMinutes}m"
                } else {
                    "No connected listening minutes recorded yet."
                },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = style.readoutFontFamily,
            )

            // Voice & Multi-Agent Webhook Bridge (Milestone 5).
            Text(
                text = formatSectionLabel("Voice & Multi-Agent Bridge", style),
                style = MaterialTheme.typography.labelMedium,
                fontFamily = style.readoutFontFamily,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = agentNameInput,
                    onValueChange = { agentNameInput = it },
                    label = { Text("Agent name") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = agentUrlInput,
                    onValueChange = { agentUrlInput = it },
                    label = { Text("Webhook URL") },
                    singleLine = true,
                    modifier = Modifier.weight(1.4f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val name = agentNameInput.trim()
                        val url = agentUrlInput.trim()
                        if (name.isNotBlank() && url.startsWith("http")) {
                            val next = savedAgents.filterNot { it.config.displayName.equals(name, true) } +
                                StoredAgentEndpoint(
                                    config = FfiAgentEndpointConfig(
                                        agentId = name.lowercase().replace(" ", "_"),
                                        displayName = name,
                                        aliases = listOf(name.lowercase()),
                                        callEndpoint = url,
                                        messageEndpoint = url,
                                        callEarbudPreAction = true,
                                    ),
                                )
                            MultiAgentDispatcher.saveAgents(context, next)
                            savedAgents = next
                            agentNameInput = ""
                            agentUrlInput = ""
                            feedback = "Saved agent endpoint: $name"
                        } else {
                            feedback = "Enter an agent name and http(s) webhook URL."
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Add Agent (${savedAgents.size})")
                }
                OutlinedButton(
                    onClick = {
                        scope.launch { MultiAgentDispatcher.playMinimalistChime(ascending = true) }
                        feedback = "Played stereo A2DP minimalist chime."
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Test Chime")
                }
            }
            OutlinedTextField(
                value = voiceTestInput,
                onValueChange = { voiceTestInput = it },
                label = { Text("Test utterance (e.g. \"message Jarvis hello\")") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(
                enabled = voiceTestInput.isNotBlank(),
                onClick = {
                    val text = voiceTestInput.trim()
                    scope.launch {
                        val (_, summary) = MultiAgentDispatcher.routeAndDispatch(
                            context = context,
                            transcript = text,
                            presetNames = emptyList(),
                        )
                        feedback = summary
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Route Utterance")
            }

            // Track-Aware EQ & Listening Insights (MediaSession-only opt-in).
            Text(
                text = if (nowPlaying != null) {
                    "Now Playing: ${nowPlaying?.title} — ${nowPlaying?.artist}"
                } else {
                    "Track-Aware EQ & Insights: opt-in MediaSession metadata only (notifications are never read)."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                onClick = {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Configure Media Session Access")
            }

            if (feedback != null) {
                Text(
                    text = feedback.orEmpty(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
