package com.jerichofalls.edgeai.client

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.jerichofalls.ai.IEdgeAiService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lazy AIDL client living inside the base APK (`SPEC.md` §5.7).
 *
 * Never bundles native AI `.so` libraries and never binds at startup; only
 * connects when the user explicitly opens or enables an Edge AI feature.
 */
class EdgeAiClient(private val context: Context) {

    companion object {
        const val COMPANION_PACKAGE = "com.jerichofalls.ai"
        const val ACTION_BIND_EDGE_AI = "com.jerichofalls.ai.action.BIND_EDGE_AI"
    }

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    @Volatile
    private var service: IEdgeAiService? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = IEdgeAiService.Stub.asInterface(binder)
            _connected.value = (service != null)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            _connected.value = false
        }
    }

    /** Returns true if the standalone `Jericho Falls AI` companion APK is installed. */
    fun isCompanionInstalled(): Boolean = runCatching {
        context.packageManager.getPackageInfo(COMPANION_PACKAGE, 0)
        true
    }.getOrDefault(false)

    /** Lazily bind to `com.jerichofalls.ai`. Returns false if not installed or bind rejected. */
    fun bind(): Boolean {
        if (!isCompanionInstalled()) return false
        val intent = Intent(ACTION_BIND_EDGE_AI).setPackage(COMPANION_PACKAGE)
        return runCatching {
            context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
    }

    fun unbind() {
        runCatching { context.unbindService(connection) }
        service = null
        _connected.value = false
    }

    fun proposePeqDeltaJson(userPrompt: String, currentCurveJson: String): Result<String> {
        val active = service ?: return Result.failure(IllegalStateException("Edge AI service not bound"))
        return runCatching { active.proposePeqDeltaJson(userPrompt, currentCurveJson) }
    }

    fun startBuiltinMicListener(wakePhrase: String): Boolean =
        runCatching { service?.startBuiltinMicListener(wakePhrase) == true }.getOrDefault(false)

    fun stopBuiltinMicListener() {
        runCatching { service?.stopBuiltinMicListener() }
    }
}
