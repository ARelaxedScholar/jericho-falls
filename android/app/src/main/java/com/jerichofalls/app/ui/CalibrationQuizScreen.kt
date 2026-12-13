package com.jerichofalls.app.ui

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jerichofalls.core.DeviceSession
import com.jerichofalls.core.FfiCalibrationQuizResult
import com.jerichofalls.core.FfiListenerCalibrationProfile
import com.jerichofalls.core.synthesizeListenerCalibration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

private data class QuizBandStep(
    val title: String,
    val freqHz: Double,
    val description: String,
)

private val QUIZ_STEPS = listOf(
    QuizBandStep(
        title = "Sub-Bass Rumble (60 Hz)",
        freqHz = 60.0,
        description = "Tap 'Play A -> B'. You will hear the 1 kHz reference tone, then a deep 60 Hz rumble. Slide until both tones sound equally loud.",
    ),
    QuizBandStep(
        title = "Warmth & Punch (250 Hz)",
        freqHz = 250.0,
        description = "Tap 'Play A -> B'. Adjust the slider until the warm 250 Hz tone matches the loudness of the 1 kHz reference.",
    ),
    QuizBandStep(
        title = "Vocal Presence (4 kHz)",
        freqHz = 4000.0,
        description = "Tap 'Play A -> B'. Adjust until the bright 4 kHz tone sounds just as loud as the 1 kHz reference (neither harsh nor quiet).",
    ),
    QuizBandStep(
        title = "Crisp Detail (8 kHz)",
        freqHz = 8000.0,
        description = "Tap 'Play A -> B'. Adjust until the crisp 8 kHz tone matches the loudness of the 1 kHz reference.",
    ),
    QuizBandStep(
        title = "Air & Sparkle (12 kHz)",
        freqHz = 12000.0,
        description = "Tap 'Play A -> B'. High frequencies fade naturally with ear shape and age. Slide until 12 kHz feels balanced with 1 kHz.",
    ),
)

/**
 * Guided Step-by-Step 60-Second Ear Calibration Wizard (`SPEC.md` §5.2):
 * - Step 0: Stereo 90 Hz L/R Bass Centering (you literally hear the pan shift).
 * - Steps 1..5: Real A/B Loudness Matching (plays 1 kHz Reference -> Test Tone
 *   scaled by your current slider gain so you hear the two tones match!).
 * - Step 6: Plain-English summary + Save & Apply Layer 0 (non-destructive).
 */
@Composable
fun CalibrationQuizScreen(
    session: DeviceSession,
    savedListeners: List<FfiListenerCalibrationProfile>,
    activeListener: FfiListenerCalibrationProfile?,
    onSelectListener: (FfiListenerCalibrationProfile?) -> Unit,
    onCalibrationSaved: (FfiListenerCalibrationProfile) -> Unit,
    onDeleteListener: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val totalSteps = 7 // 0 = L/R, 1..5 = 5 frequencies, 6 = Summary

    var inWizard by remember { mutableStateOf(savedListeners.isEmpty()) }
    var isPlayingTone by remember { mutableStateOf(false) }
    var stepIndex by remember { mutableIntStateOf(0) }
    var listenerName by remember { mutableStateOf("My Ears") }
    var lrTrim by remember { mutableFloatStateOf(0f) }
    var bandBoosts by remember { mutableStateOf(listOf(0f, 0f, 0f, 0f, 0f)) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (inWizard) "60s Ear Calibration" else "Ear Profiles",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            if (!inWizard) {
                Button(
                    onClick = {
                        stepIndex = 0
                        lrTrim = 0f
                        bandBoosts = listOf(0f, 0f, 0f, 0f, 0f)
                        listenerName = "Listener ${savedListeners.size + 1}"
                        inWizard = true
                    },
                ) {
                    Text("+ New")
                }
            } else if (savedListeners.isNotEmpty()) {
                OutlinedButton(onClick = { inWizard = false }) {
                    Text("Saved (${savedListeners.size})")
                }
            }
        }

        if (!inWizard) {
            Text(
                text = "Saved Layer 0 profiles persist across restarts and sit non-destructively beneath your PEQ.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (activeListener != null) {
                OutlinedButton(
                    onClick = { onSelectListener(null) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Turn Off Active Calibration (${activeListener.listenerName})")
                }
            }

            savedListeners.forEach { profile ->
                val isActive = activeListener?.profileId == profile.profileId
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isActive) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = profile.listenerName,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "${if (isActive) "Active · " else ""}${profile.bands.size} correction bands · L/R ${"%+.1f".format(profile.leftRightBalanceTrimDb)} dB",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { onSelectListener(profile) },
                                enabled = !isActive,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(if (isActive) "Active" else "Use Profile")
                            }
                            OutlinedButton(
                                onClick = { onDeleteListener(profile.profileId) },
                            ) {
                                Text("Delete")
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            return
        }

        LinearProgressIndicator(
            progress = { (stepIndex + 1).toFloat() / totalSteps.toFloat() },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = "Step ${stepIndex + 1} of $totalSteps",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        when (stepIndex) {
            // Step 0: L/R Centering.
            0 -> {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "Center Your Bass (Left vs. Right)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Put both earbuds in. Tap 'Play Bass Tone' and slide until the sound feels dead-center between your ears (not pulled left or right).",
                            style = MaterialTheme.typography.bodyMedium,
                        )

                        Button(
                            enabled = !isPlayingTone,
                            onClick = {
                                val pan = lrTrim
                                isPlayingTone = true
                                scope.launch(Dispatchers.Default) {
                                    try {
                                        playStereoTone(freqHz = 90.0, durationMs = 800, gainDb = 0f, panLR = pan)
                                    } finally {
                                        isPlayingTone = false
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text(if (isPlayingTone) "Playing..." else "Play 90 Hz Bass Tone")
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("More Left", style = MaterialTheme.typography.labelMedium)
                            Text(
                                text = if (lrTrim == 0f) "Centered" else "%+.2f".format(lrTrim),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text("More Right", style = MaterialTheme.typography.labelMedium)
                        }
                        Slider(
                            value = lrTrim,
                            onValueChange = { raw -> lrTrim = (raw * 20f).roundToInt() / 20f },
                            valueRange = -1f..1f,
                        )
                    }
                }
            }

            // Steps 1..5: A/B Loudness Match.
            in 1..5 -> {
                val bandIdx = stepIndex - 1
                val spec = QUIZ_STEPS[bandIdx]
                val currentGain = bandBoosts[bandIdx]

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = spec.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = spec.description,
                            style = MaterialTheme.typography.bodyMedium,
                        )

                        // Primary A -> B comparison button.
                        Button(
                            enabled = !isPlayingTone,
                            onClick = {
                                val boost = currentGain
                                isPlayingTone = true
                                scope.launch(Dispatchers.Default) {
                                    try {
                                        playStereoTone(freqHz = 1000.0, durationMs = 550, gainDb = 0f, panLR = 0f)
                                        Thread.sleep(200L)
                                        playStereoTone(freqHz = spec.freqHz, durationMs = 600, gainDb = boost, panLR = 0f)
                                    } finally {
                                        isPlayingTone = false
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text(if (isPlayingTone) "Playing A -> B..." else "Play A (1 kHz) -> B (${spec.freqHz.toInt()} Hz)")
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch(Dispatchers.Default) {
                                        playStereoTone(freqHz = 1000.0, durationMs = 500, gainDb = 0f, panLR = 0f)
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("A: 1 kHz")
                            }
                            OutlinedButton(
                                onClick = {
                                    val boost = currentGain
                                    scope.launch(Dispatchers.Default) {
                                        playStereoTone(freqHz = spec.freqHz, durationMs = 500, gainDb = boost, panLR = 0f)
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("B: ${spec.freqHz.toInt()} Hz")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Quieter B", style = MaterialTheme.typography.labelMedium)
                            Text(
                                text = "${"%+.1f".format(currentGain)} dB",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text("Louder B", style = MaterialTheme.typography.labelMedium)
                        }
                        Slider(
                            value = currentGain,
                            onValueChange = { raw ->
                                val snapped = (raw * 2f).roundToInt() / 2f
                                bandBoosts = bandBoosts.toMutableList().also { it[bandIdx] = snapped }
                            },
                            valueRange = -12f..12f,
                        )
                    }
                }
            }

            // Step 6: Review & Save.
            else -> {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Your Personal Ear Profile",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "This saves as Layer 0 beneath your PEQ. You can toggle it off or revert at any time without losing your EQ presets.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = listenerName,
                            onValueChange = { listenerName = it },
                            label = { Text("Profile Name") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = "Sub-Bass (60 Hz): ${"%+.1f".format(bandBoosts[0])} dB · " +
                                "Bass (250 Hz): ${"%+.1f".format(bandBoosts[1])} dB\n" +
                                "Presence (4 kHz): ${"%+.1f".format(bandBoosts[2])} dB · " +
                                "Detail (8 kHz): ${"%+.1f".format(bandBoosts[3])} dB · " +
                                "Air (12 kHz): ${"%+.1f".format(bandBoosts[4])} dB",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }

        // Wizard Navigation Footer.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (stepIndex > 0) {
                OutlinedButton(
                    onClick = { stepIndex -= 1 },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Back")
                }
            } else {
                OutlinedButton(
                    onClick = {
                        onSelectListener(null)
                        if (savedListeners.isNotEmpty()) inWizard = false
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (savedListeners.isNotEmpty()) "Cancel" else "Turn Off")
                }
            }

            if (stepIndex < totalSteps - 1) {
                Button(
                    onClick = { stepIndex += 1 },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text("Next")
                }
            } else {
                Button(
                    onClick = {
                        val quiz = FfiCalibrationQuizResult(
                            lowBassCenteringTrim = lrTrim,
                            thresholdMatch60HzDb = bandBoosts[0],
                            thresholdMatch250HzDb = bandBoosts[1],
                            thresholdMatch1000HzDb = 0f,
                            thresholdMatch4000HzDb = bandBoosts[2],
                            thresholdMatch8000HzDb = bandBoosts[3],
                            thresholdMatch12000HzDb = bandBoosts[4],
                        )
                        val profile = synthesizeListenerCalibration(
                            profileId = UUID.randomUUID().toString(),
                            listenerName = listenerName.ifBlank { "My Ears" },
                            quizResponses = quiz,
                        )
                        onCalibrationSaved(profile)
                        inWizard = false
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text("Save & Activate")
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

/**
 * Plays a smooth, click-free stereo A2DP sine tone scaled by [gainDb] and panned
 * by [panLR] (`-1.0` = left, `0.0` = center, `+1.0` = right).
 * Never opens the earbuds' microphone (preserves stereo A2DP).
 */
private fun playStereoTone(
    freqHz: Double,
    durationMs: Int,
    gainDb: Float,
    panLR: Float,
) {
    val sampleRate = 48_000
    val numFrames = (sampleRate * durationMs) / 1000
    val pcm = ShortArray(numFrames * 2)

    // Base amplitude leaves plenty of headroom for up to +12 dB slider boost without clipping.
    val linearGain = 10.0.pow(gainDb.coerceIn(-12f, 12f).toDouble() / 20.0)
    val baseAmp = (0.12 * linearGain).coerceAtMost(0.55) * Short.MAX_VALUE
    val pan = panLR.coerceIn(-1f, 1f).toDouble()
    val leftScale = ((1.0 - pan) / 2.0).coerceIn(0.0, 1.0) * 1.414
    val rightScale = ((1.0 + pan) / 2.0).coerceIn(0.0, 1.0) * 1.414
    val fadeFrames = (sampleRate * 0.015).toInt().coerceAtLeast(1)

    for (i in 0 until numFrames) {
        val env = when {
            i < fadeFrames -> i.toDouble() / fadeFrames.toDouble()
            i >= numFrames - fadeFrames -> (numFrames - 1 - i).toDouble() / fadeFrames.toDouble()
            else -> 1.0
        }
        val s = sin(2.0 * PI * freqHz * i / sampleRate) * baseAmp * env
        pcm[i * 2] = (s * leftScale).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        pcm[i * 2 + 1] = (s * rightScale).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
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
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build(),
        )
        .setBufferSizeInBytes(pcm.size * 2)
        .setTransferMode(AudioTrack.MODE_STATIC)
        .build()

    runCatching {
        track.write(pcm, 0, pcm.size)
        track.play()
        Thread.sleep(durationMs.toLong() + 40L)
    }
    runCatching {
        track.stop()
        track.release()
    }
}
