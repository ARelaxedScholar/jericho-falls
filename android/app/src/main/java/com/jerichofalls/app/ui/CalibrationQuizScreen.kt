package com.jerichofalls.app.ui

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.jerichofalls.core.DeviceSession
import com.jerichofalls.core.FfiCalibrationQuizResult
import com.jerichofalls.core.FfiListenerCalibrationProfile
import com.jerichofalls.core.synthesizeListenerCalibration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.PI
import kotlin.math.sin

/**
 * Interactive ~60-Second Ear Calibration Quiz (`SPEC.md` §5.2, Milestone 4):
 * - Plays pure sine reference tones over A2DP (`AudioTrack` on `Dispatchers.Default`,
 *   never opening the earbuds' mic so stereo A2DP is preserved).
 * - Synthesizes a non-destructive Layer 0 [FfiListenerCalibrationProfile] via
 *   `jericho-core` and applies it without mutating Layer 1.
 */
@Composable
fun CalibrationQuizScreen(
    session: DeviceSession,
    activeListener: FfiListenerCalibrationProfile?,
    onCalibrationSaved: (FfiListenerCalibrationProfile) -> Unit,
    onCalibrationCleared: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()

    var listenerName by remember { mutableStateOf(activeListener?.listenerName ?: "My Ears") }
    var lrTrim by remember { mutableFloatStateOf(0f) }
    var db60 by remember { mutableFloatStateOf(0f) }
    var db250 by remember { mutableFloatStateOf(0f) }
    var db1000 by remember { mutableFloatStateOf(0f) }
    var db4000 by remember { mutableFloatStateOf(0f) }
    var db8000 by remember { mutableFloatStateOf(0f) }
    var db12000 by remember { mutableFloatStateOf(0f) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("60-Second Ear Calibration", style = MaterialTheme.typography.headlineSmall)
        Text(
            text = "Tap any frequency to play a short stereo A2DP reference tone, then adjust until each band matches your 1 kHz anchor.",
            style = MaterialTheme.typography.bodySmall,
        )

        OutlinedTextField(
            value = listenerName,
            onValueChange = { listenerName = it },
            label = { Text("Listener Name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        CalibrationSlider("60-120 Hz L/R Balance", lrTrim, -1f..1f, onPlay = {
            scope.launch(Dispatchers.Default) { playSineTone(90.0, durationMs = 600) }
        }) { lrTrim = it }

        CalibrationSlider("60 Hz Sub-Bass (dB)", db60, -12f..12f, onPlay = {
            scope.launch(Dispatchers.Default) { playSineTone(60.0, durationMs = 500) }
        }) { db60 = it }

        CalibrationSlider("250 Hz Bass (dB)", db250, -12f..12f, onPlay = {
            scope.launch(Dispatchers.Default) { playSineTone(250.0, durationMs = 500) }
        }) { db250 = it }

        CalibrationSlider("1000 Hz Anchor (dB)", db1000, -12f..12f, onPlay = {
            scope.launch(Dispatchers.Default) { playSineTone(1000.0, durationMs = 500) }
        }) { db1000 = it }

        CalibrationSlider("4000 Hz Presence (dB)", db4000, -12f..12f, onPlay = {
            scope.launch(Dispatchers.Default) { playSineTone(4000.0, durationMs = 500) }
        }) { db4000 = it }

        CalibrationSlider("8000 Hz Brilliance (dB)", db8000, -12f..12f, onPlay = {
            scope.launch(Dispatchers.Default) { playSineTone(8000.0, durationMs = 500) }
        }) { db8000 = it }

        CalibrationSlider("12000 Hz Air (dB)", db12000, -12f..12f, onPlay = {
            scope.launch(Dispatchers.Default) { playSineTone(12000.0, durationMs = 500) }
        }) { db12000 = it }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = {
                    val quiz = FfiCalibrationQuizResult(
                        lowBassCenteringTrim = lrTrim,
                        thresholdMatch60HzDb = db60,
                        thresholdMatch250HzDb = db250,
                        thresholdMatch1000HzDb = db1000,
                        thresholdMatch4000HzDb = db4000,
                        thresholdMatch8000HzDb = db8000,
                        thresholdMatch12000HzDb = db12000,
                    )
                    val profile = synthesizeListenerCalibration(
                        profileId = activeListener?.profileId ?: UUID.randomUUID().toString(),
                        listenerName = listenerName.ifBlank { "Listener" },
                        quizResponses = quiz,
                    )
                    session.setActiveListenerCalibration(profile)
                    onCalibrationSaved(profile)
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Save Layer 0 Profile")
            }

            OutlinedButton(
                onClick = {
                    session.revertListenerCalibration()
                    onCalibrationCleared()
                },
                modifier = Modifier.weight(1f),
            ) {
                Text("Revert / Off")
            }
        }
    }
}

@Composable
private fun CalibrationSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onPlay: () -> Unit,
    onChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("$label: ${"%.1f".format(value)}", style = MaterialTheme.typography.labelLarge)
            OutlinedButton(onClick = onPlay) {
                Text("Tone")
            }
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

private fun playSineTone(freqHz: Double, durationMs: Int) {
    val sampleRate = 48_000
    val numSamples = (sampleRate * durationMs) / 1000
    val pcm = ShortArray(numSamples)
    val amplitude = 0.20 * Short.MAX_VALUE
    for (i in 0 until numSamples) {
        val sample = sin(2.0 * PI * freqHz * i / sampleRate) * amplitude
        pcm[i] = sample.toInt().toShort()
    }

    val track = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
        )
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
        )
        .setBufferSizeInBytes(pcm.size * 2)
        .setTransferMode(AudioTrack.MODE_STATIC)
        .build()

    runCatching {
        track.write(pcm, 0, pcm.size)
        track.play()
        Thread.sleep(durationMs.toLong() + 50L)
    }
    runCatching {
        track.stop()
        track.release()
    }
}
