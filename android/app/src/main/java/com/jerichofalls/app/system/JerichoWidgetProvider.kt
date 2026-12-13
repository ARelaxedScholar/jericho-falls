package com.jerichofalls.app.system

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.jerichofalls.app.MainActivity
import com.jerichofalls.app.R
import com.jerichofalls.core.FfiAncMode

/**
 * Zero-dependency Home Screen Widget (`SPEC.md` §5.8, Milestone 4).
 *
 * Uses native `AppWidgetProvider` + `RemoteViews` (keeping the base APK well
 * below the 5 MB budget) to display Left/Right battery percentages (`"In Case"`
 * aware) and one-tap ANC / Ambient / Off buttons.
 */
class JerichoWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        val snapshot = SystemControlBridge.status.value
        for (widgetId in appWidgetIds) {
            appWidgetManager.updateAppWidget(widgetId, buildRemoteViews(context, snapshot))
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val mode = when (intent.action) {
            ACTION_SET_ANC_ON -> FfiAncMode.ANC_ON
            ACTION_SET_TRANSPARENCY -> FfiAncMode.TRANSPARENCY
            ACTION_SET_ANC_OFF -> FfiAncMode.OFF
            else -> null
        }
        if (mode != null) {
            SystemControlBridge.requestAncMode(context, mode)
        }
    }

    companion object {
        private const val ACTION_SET_ANC_ON = "com.jerichofalls.app.widget.ACTION_ANC_ON"
        private const val ACTION_SET_TRANSPARENCY = "com.jerichofalls.app.widget.ACTION_TRANSPARENCY"
        private const val ACTION_SET_ANC_OFF = "com.jerichofalls.app.widget.ACTION_ANC_OFF"

        fun updateAll(context: Context, snapshot: SystemStatusSnapshot) {
            runCatching {
                val manager = AppWidgetManager.getInstance(context.applicationContext)
                val ids = manager.getAppWidgetIds(
                    ComponentName(context.applicationContext, JerichoWidgetProvider::class.java),
                )
                if (ids.isEmpty()) return
                val views = buildRemoteViews(context.applicationContext, snapshot)
                for (id in ids) {
                    manager.updateAppWidget(id, views)
                }
            }
        }

        private fun buildRemoteViews(context: Context, snapshot: SystemStatusSnapshot): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_jericho_status)
            views.setTextViewText(R.id.widget_device_name, snapshot.deviceName)
            views.setTextViewText(R.id.widget_battery_summary, snapshot.batterySummary())

            val launchIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val openPending = PendingIntent.getActivity(
                context,
                0,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            views.setOnClickPendingIntent(R.id.widget_header_row, openPending)

            views.setOnClickPendingIntent(
                R.id.widget_btn_anc,
                ancPendingIntent(context, ACTION_SET_ANC_ON, 1),
            )
            views.setOnClickPendingIntent(
                R.id.widget_btn_ambient,
                ancPendingIntent(context, ACTION_SET_TRANSPARENCY, 2),
            )
            views.setOnClickPendingIntent(
                R.id.widget_btn_off,
                ancPendingIntent(context, ACTION_SET_ANC_OFF, 3),
            )

            val ancText = if (snapshot.ancMode == FfiAncMode.ANC_ON) "● ANC" else "ANC"
            val ambText = if (snapshot.ancMode == FfiAncMode.TRANSPARENCY) "● Ambient" else "Ambient"
            val offText = if (snapshot.ancMode == FfiAncMode.OFF) "● Off" else "Off"
            views.setTextViewText(R.id.widget_btn_anc, ancText)
            views.setTextViewText(R.id.widget_btn_ambient, ambText)
            views.setTextViewText(R.id.widget_btn_off, offText)

            return views
        }

        private fun ancPendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
            val intent = Intent(context, JerichoWidgetProvider::class.java).apply {
                this.action = action
            }
            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}
