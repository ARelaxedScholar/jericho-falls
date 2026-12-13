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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.jerichofalls.core.DeviceSession

/**
 * Contributor Reverse-Engineering Suite: Protocol Lab (`SPEC.md` §5.9).
 *
 * Allows feeding raw hex frames into `jericho-core` to inspect decoded events
 * or `[VERIFY]` refusals, and exports sanitized JSON traces (never including
 * raw Bluetooth MAC addresses or keys) for community `PROTOCOL_VECTORS.md` PRs.
 */
@Composable
fun ProtocolLabScreen(
    session: DeviceSession,
    modifier: Modifier = Modifier,
) {
    var hexInput by remember { mutableStateOf("") }
    var decodeOutput by remember { mutableStateOf("Paste a hex frame or refresh the sanitized trace.") }
    var sanitizedTrace by remember { mutableStateOf(session.exportSanitizedTrace()) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Protocol Lab", style = MaterialTheme.typography.headlineSmall)
        Text(
            text = "Decode captured Bluetooth frames against jericho-core and export sanitized traces (no MAC addresses or secrets).",
            style = MaterialTheme.typography.bodySmall,
        )

        OutlinedTextField(
            value = hexInput,
            onValueChange = { hexInput = it },
            label = { Text("Raw Hex Frame (e.g. FF 04 00 04 00 1D 1B 01 01 5A 02 00)") },
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    val parsed = parseHexBytes(hexInput)
                    if (parsed == null) {
                        decodeOutput = "Invalid hex input (expected even number of hex digits)."
                    } else {
                        runCatching { session.onFrameReceived(parsed) }
                            .onSuccess { effects ->
                                decodeOutput = "Decoded OK (${parsed.size} bytes), effects=${effects.size}"
                                sanitizedTrace = session.exportSanitizedTrace()
                            }
                            .onFailure { err ->
                                decodeOutput = "Codec response: ${err.message}"
                                sanitizedTrace = session.exportSanitizedTrace()
                            }
                    }
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Decode Frame")
            }

            OutlinedButton(
                onClick = { sanitizedTrace = session.exportSanitizedTrace() },
                modifier = Modifier.weight(1f),
            ) {
                Text("Refresh Trace")
            }
        }

        Text(text = decodeOutput, style = MaterialTheme.typography.labelLarge)

        Card(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = sanitizedTrace,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(12.dp),
            )
        }
    }
}

private fun parseHexBytes(input: String): ByteArray? {
    val cleaned = input.filter { !it.isWhitespace() && it != ':' && it != '-' }
    if (cleaned.isEmpty() || cleaned.length % 2 != 0) return null
    val out = ByteArray(cleaned.length / 2)
    for (i in out.indices) {
        val byteVal = cleaned.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
        out[i] = byteVal.toByte()
    }
    return out
}
