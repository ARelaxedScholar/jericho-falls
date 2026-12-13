package com.jerichofalls.ai

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder

/**
 * Enforces the A2DP Preservation Invariant (`SPEC.md` §5.5, `AGENTS.md` §1):
 *
 * All passive audio listeners (custom wake word, acoustic scene classifier,
 * speak-to-chat VAD) MUST bind strictly to [AudioDeviceInfo.TYPE_BUILTIN_MIC]
 * and NEVER open Bluetooth SCO / HFP so stereo A2DP playback is never degraded
 * to 16 kHz mono phone-call quality.
 */
class BuiltInMicAudioSource(private val context: Context) {

    companion object {
        const val SAMPLE_RATE_HZ = 16_000
    }

    @Volatile
    private var recorder: AudioRecord? = null

    fun findBuiltInMic(): AudioDeviceInfo? {
        val manager = context.getSystemService(AudioManager::class.java) ?: return null
        return manager
            .getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
    }

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        stop()
        val builtInMic = findBuiltInMic() ?: return false
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(SAMPLE_RATE_HZ / 5)

        val record = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE_HZ)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(minBuf * 2)
            .build()

        // Lock strictly to phone's built-in microphone; refuse if routing fails.
        if (!record.setPreferredDevice(builtInMic)) {
            record.release()
            return false
        }
        record.startRecording()
        recorder = record
        return true
    }

    fun stop() {
        val active = recorder
        recorder = null
        if (active != null) {
            runCatching { active.stop() }
            runCatching { active.release() }
        }
    }
}
