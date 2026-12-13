package com.jerichofalls.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.jerichofalls.core.FfiAgentEndpointConfig
import com.jerichofalls.core.FfiVoiceIntentDecision
import com.jerichofalls.core.routeVoiceUtterance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.PI
import kotlin.math.sin

data class StoredAgentEndpoint(
    val config: FfiAgentEndpointConfig,
    val bearerToken: String = "",
    val readBackReply: Boolean = true,
)

/**
 * Multi-Agent Voice Bridge dispatcher & built-in Minimalist Chimes synthesizer
 * (`SPEC.md` §5.4, Milestone 5).
 *
 * - Strictly routes chimes and spoken replies over `USAGE_MEDIA` (stereo A2DP),
 *   never opening the earbuds' mic (HFP/SCO).
 * - Dispatches `CallAgent` / `MessageAgent` intents asynchronously to user-configured
 *   HTTP webhooks with optional Bearer auth.
 */
object MultiAgentDispatcher {
    private const val PREFS_NAME = "jericho_voice_agents"
    private const val KEY_AGENTS_JSON = "agents_v1"
    private const val TIMEOUT_MS = 6_000

    fun loadAgents(context: Context): List<StoredAgentEndpoint> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_AGENTS_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val obj = arr.getJSONObject(i)
                val aliasArr = obj.optJSONArray("aliases")
                val aliases = if (aliasArr != null) {
                    List(aliasArr.length()) { j -> aliasArr.getString(j) }
                } else {
                    emptyList()
                }
                StoredAgentEndpoint(
                    config = FfiAgentEndpointConfig(
                        agentId = obj.getString("agentId"),
                        displayName = obj.getString("displayName"),
                        aliases = aliases,
                        callEndpoint = obj.optString("callEndpoint", "").ifBlank { null },
                        messageEndpoint = obj.optString("messageEndpoint", "").ifBlank { null },
                        callEarbudPreAction = obj.optBoolean("callEarbudPreAction", true),
                    ),
                    bearerToken = obj.optString("bearerToken", ""),
                    readBackReply = obj.optBoolean("readBackReply", true),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun saveAgents(context: Context, agents: List<StoredAgentEndpoint>) {
        val arr = JSONArray()
        for (a in agents) {
            val aliases = JSONArray()
            a.config.aliases.forEach { aliases.put(it) }
            arr.put(
                JSONObject()
                    .put("agentId", a.config.agentId)
                    .put("displayName", a.config.displayName)
                    .put("aliases", aliases)
                    .put("callEndpoint", a.config.callEndpoint ?: "")
                    .put("messageEndpoint", a.config.messageEndpoint ?: "")
                    .put("callEarbudPreAction", a.config.callEarbudPreAction)
                    .put("bearerToken", a.bearerToken)
                    .put("readBackReply", a.readBackReply),
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_AGENTS_JSON, arr.toString())
            .apply()
    }

    /**
     * Route a transcript via `jericho-core` and dispatch webhook calls when matched.
     */
    suspend fun routeAndDispatch(
        context: Context,
        transcript: String,
        presetNames: List<String>,
    ): Pair<FfiVoiceIntentDecision, String> {
        val stored = loadAgents(context)
        val decision = routeVoiceUtterance(
            transcript = transcript,
            agents = stored.map { it.config },
            presetNames = presetNames,
        )
        val summary = when (decision) {
            is FfiVoiceIntentDecision.CallAgent -> {
                val target = stored.firstOrNull { it.config.agentId == decision.agentId }
                val url = target?.config?.callEndpoint
                if (url.isNullOrBlank()) {
                    "No call endpoint configured for ${decision.displayName}."
                } else {
                    postWebhook(url, target?.bearerToken.orEmpty(), "call", decision.displayName, transcript)
                }
            }
            is FfiVoiceIntentDecision.MessageAgent -> {
                val target = stored.firstOrNull { it.config.agentId == decision.agentId }
                val url = target?.config?.messageEndpoint ?: target?.config?.callEndpoint
                if (url.isNullOrBlank()) {
                    "No message endpoint configured for ${decision.displayName}."
                } else {
                    postWebhook(url, target?.bearerToken.orEmpty(), "message", decision.displayName, decision.message)
                }
            }
            is FfiVoiceIntentDecision.SetAnc -> "Routed hardware ANC -> ${decision.mode}"
            is FfiVoiceIntentDecision.ReportBattery -> "Routed hardware battery readout"
            is FfiVoiceIntentDecision.SwitchPreset -> "Routed preset -> ${decision.presetName}"
            is FfiVoiceIntentDecision.Unrecognized -> "Unrecognized utterance: ${decision.transcript}"
            else -> "Routed local voice intent: $decision"
        }
        return decision to summary
    }

    private suspend fun postWebhook(
        endpointUrl: String,
        bearerToken: String,
        mode: String,
        agentName: String,
        message: String,
    ): String = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Content-Type", "application/json")
                if (bearerToken.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer $bearerToken")
                }
            }
            try {
                val payload = JSONObject()
                    .put("agent", agentName)
                    .put("mode", mode)
                    .put("message", message)
                    .toString()
                    .toByteArray()
                conn.outputStream.use { it.write(payload) }
                val code = conn.responseCode
                val resp = runCatching {
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    stream?.bufferedReader()?.use { it.readText() }?.take(280).orEmpty()
                }.getOrDefault("")
                if (code in 200..299) {
                    if (resp.isNotBlank()) "$agentName: $resp" else "Delivered to $agentName (HTTP $code)"
                } else {
                    "$agentName webhook failed (HTTP $code)"
                }
            } finally {
                conn.disconnect()
            }
        }.getOrElse { err -> "Webhook error: ${err.message}" }
    }

    /**
     * Play a clean, 0-KB synthesized minimalist two-tone chime strictly over stereo A2DP
     * (`USAGE_MEDIA`), never triggering HFP/SCO.
     */
    suspend fun playMinimalistChime(ascending: Boolean = true) = withContext(Dispatchers.IO) {
        runCatching {
            val sampleRate = 24_000
            val noteSamples = (sampleRate * 0.085).toInt()
            val totalSamples = noteSamples * 2
            val pcm = ShortArray(totalSamples)
            val f1 = if (ascending) 587.33 else 880.0
            val f2 = if (ascending) 880.0 else 587.33

            for (i in 0 until totalSamples) {
                val inSecond = i >= noteSamples
                val localIdx = if (inSecond) i - noteSamples else i
                val freq = if (inSecond) f2 else f1
                val env = sin(PI * localIdx.toDouble() / noteSamples.toDouble())
                val sample = sin(2.0 * PI * freq * localIdx / sampleRate) * env * 0.25
                pcm[i] = (sample * Short.MAX_VALUE).toInt().toShort()
            }

            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            val track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(pcm.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            try {
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep(210L)
            } finally {
                runCatching { track.stop() }
                runCatching { track.release() }
            }
        }
    }
}
