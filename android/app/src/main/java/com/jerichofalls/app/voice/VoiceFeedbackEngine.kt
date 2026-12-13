package com.jerichofalls.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.speech.tts.TextToSpeech
import com.jerichofalls.core.FfiAgentEndpointConfig
import com.jerichofalls.core.FfiAncMode
import com.jerichofalls.core.FfiVoiceIntentDecision
import com.jerichofalls.core.routeVoiceUtterance
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Validated `.jfvoice` audio pack metadata (`SPEC.md` §5.3, Milestone 5).
 */
data class LoadedVoicePack(
    val id: String,
    val name: String,
    val version: String,
    val events: Map<String, File>,
)

/**
 * Event Voice Feedback & Intent Router (`SPEC.md` §5.3, Milestone 5).
 *
 * Plays custom `.jfvoice` audio clips when loaded or falls back to on-device
 * Android `TextToSpeech` strictly over stereo A2DP (`USAGE_MEDIA`), never
 * opening the earbuds' HFP/SCO microphone.
 */
class VoiceFeedbackEngine(context: Context) {

    private val appContext = context.applicationContext
    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady: Boolean = false
    @Volatile
    private var activePack: LoadedVoicePack? = null
    private var activePlayer: MediaPlayer? = null

    private val mediaAudioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    fun ensureInitialized() {
        if (tts != null) return
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.getDefault()
                tts?.setAudioAttributes(mediaAudioAttributes)
                ttsReady = true
            }
        }
    }

    /**
     * Safely unpack a `.jfvoice` ZIP archive into app cache, rejecting any path
     * traversal entries (`..`, leading `/`, or backslashes).
     */
    fun loadVoicePack(zipStream: InputStream): Result<LoadedVoicePack> = runCatching {
        val stagingRoot = File(appContext.cacheDir, "jfvoice_active").apply {
            deleteRecursively()
            mkdirs()
        }
        val canonicalRoot = stagingRoot.canonicalPath
        var manifestJson: String? = null

        ZipInputStream(zipStream).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name
                require(!name.startsWith("/") && !name.contains("..") && !name.contains("\\")) {
                    "Rejected unsafe archive entry: $name"
                }
                if (!entry.isDirectory) {
                    val outFile = File(stagingRoot, name)
                    require(outFile.canonicalPath.startsWith(canonicalRoot + File.separator)) {
                        "Archive entry escapes target directory: $name"
                    }
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream().use { out -> zis.copyTo(out) }
                    if (name == "manifest.json") {
                        manifestJson = outFile.readText()
                    }
                }
                zis.closeEntry()
            }
        }

        val rawManifest = manifestJson ?: error("Missing manifest.json in .jfvoice pack")
        val root = JSONObject(rawManifest)
        val id = root.optString("id").ifBlank { error("Missing pack id") }
        val packName = root.optString("name").ifBlank { id }
        val version = root.optString("version").ifBlank { "1.0.0" }
        val eventsObj = root.optJSONObject("events") ?: JSONObject()

        val resolvedEvents = mutableMapOf<String, File>()
        val keys = eventsObj.keys()
        while (keys.hasNext()) {
            val eventKey = keys.next()
            val relPath = eventsObj.optString(eventKey)
            if (relPath.isNotBlank() && !relPath.contains("..") && !relPath.startsWith("/")) {
                val clip = File(stagingRoot, relPath)
                if (clip.exists() && clip.canonicalPath.startsWith(canonicalRoot + File.separator)) {
                    resolvedEvents[eventKey] = clip
                }
            }
        }

        LoadedVoicePack(
            id = id,
            name = packName,
            version = version,
            events = resolvedEvents,
        ).also { activePack = it }
    }

    fun clearVoicePack() {
        activePack = null
    }

    fun announceAncMode(mode: FfiAncMode) {
        val (eventKey, fallbackText) = when (mode) {
            FfiAncMode.ANC_ON -> "anc_on" to "Noise cancelling on"
            FfiAncMode.TRANSPARENCY -> "anc_transparency" to "Ambient mode"
            FfiAncMode.OFF -> "anc_off" to "Noise cancelling off"
            FfiAncMode.WIND_REDUCTION -> "anc_wind" to "Wind reduction on"
        }
        playOrSpeak(eventKey, fallbackText)
    }

    fun announceBattery(leftLabel: String, rightLabel: String) {
        playOrSpeak("battery_status", "Battery left $leftLabel, right $rightLabel")
    }

    fun playOrSpeak(eventKey: String, fallbackText: String) {
        val clip = activePack?.events?.get(eventKey)
        if (clip != null && clip.exists()) {
            runCatching {
                activePlayer?.release()
                activePlayer = MediaPlayer().apply {
                    setAudioAttributes(mediaAudioAttributes)
                    setDataSource(clip.absolutePath)
                    setOnCompletionListener { it.release() }
                    prepare()
                    start()
                }
            }.onSuccess { return }
        }
        speak(fallbackText)
    }

    fun speak(text: String) {
        if (text.isBlank()) return
        ensureInitialized()
        if (!ttsReady) return
        val params = Bundle()
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, "jf_voice_${System.currentTimeMillis()}")
    }

    /**
     * Route a spoken or typed command through the pure Rust `jericho-core`
     * voice intent router (`SPEC.md` §5.3).
     */
    fun routeUtterance(
        transcript: String,
        agents: List<FfiAgentEndpointConfig> = emptyList(),
        presetNames: List<String> = emptyList(),
    ): FfiVoiceIntentDecision = routeVoiceUtterance(transcript, agents, presetNames)

    fun release() {
        runCatching { activePlayer?.release() }
        activePlayer = null
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        ttsReady = false
    }
}
