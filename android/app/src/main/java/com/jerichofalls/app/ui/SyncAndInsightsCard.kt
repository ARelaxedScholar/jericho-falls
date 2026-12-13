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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jerichofalls.app.media.TrackAwareMediaObserver
import com.jerichofalls.core.deriveRelayCredentials
import java.security.SecureRandom

private const val SYNC_PREFS_NAME = "jericho_e2ee_sync"
private const val KEY_MASTER_HEX = "master_sync_key_hex"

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

    var storedKeyHex by remember { mutableStateOf(prefs.getString(KEY_MASTER_HEX, null)) }
    var pairInput by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf<String?>(null) }

    val vaultId = remember(storedKeyHex) {
        val bytes = storedKeyHex?.let { hexToBytesOrNull(it) } ?: return@remember null
        runCatching { deriveRelayCredentials(bytes).vaultId }.getOrNull()
    }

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
                            prefs.edit().remove(KEY_MASTER_HEX).apply()
                            storedKeyHex = null
                            feedback = "Local sync key cleared."
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Unpair")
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
