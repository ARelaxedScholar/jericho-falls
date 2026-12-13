package com.jerichofalls.ai

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * Bound AIDL service exposed by the standalone free `Jericho Falls AI` APK
 * (`com.jerichofalls.ai`).
 */
class EdgeAiService : Service() {

    private lateinit var downloader: ModelWeightDownloader
    private lateinit var micSource: BuiltInMicAudioSource

    override fun onCreate() {
        super.onCreate()
        downloader = ModelWeightDownloader(applicationContext)
        micSource = BuiltInMicAudioSource(applicationContext)
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        micSource.stop()
        super.onDestroy()
    }

    private val binder = object : IEdgeAiService.Stub() {
        override fun listInstalledWeights(): MutableList<String> =
            downloader.listInstalledModelIds().toMutableList()

        override fun proposePeqDeltaJson(userPrompt: String?, currentCurveJson: String?): String {
            val prompt = userPrompt.orEmpty()
            return NaturalLanguagePeqEngine.proposeDeltaJson(
                userPrompt = prompt,
                installedModelIds = downloader.listInstalledModelIds(),
            )
        }

        override fun startBuiltinMicListener(wakePhrase: String?): Boolean {
            if (wakePhrase.isNullOrBlank()) return false
            return micSource.start()
        }

        override fun stopBuiltinMicListener() {
            micSource.stop()
        }
    }
}
