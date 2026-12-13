package com.jerichofalls.app.data

import android.content.Context
import com.jerichofalls.core.FfiAncMode

data class ListeningInsightsSummary(
    val totalMinutes: Long,
    val ancMinutes: Long,
    val ambientMinutes: Long,
    val offMinutes: Long,
)

/**
 * Lightweight local Listening Insights store (`SPEC.md` §5.6.2, Milestone 6).
 *
 * Counts connected listening minutes split by ANC / Ambient / Off with zero
 * background wakeups (only ticks while connected in-session).
 */
class ListeningInsightsStore(context: Context) {
    private val prefs = context.getSharedPreferences("jericho_listening_insights", Context.MODE_PRIVATE)

    fun recordMinute(mode: FfiAncMode) {
        val key = when (mode) {
            FfiAncMode.ANC_ON, FfiAncMode.WIND_REDUCTION -> "mins_anc"
            FfiAncMode.TRANSPARENCY -> "mins_ambient"
            FfiAncMode.OFF -> "mins_off"
        }
        val current = prefs.getLong(key, 0L)
        prefs.edit().putLong(key, current + 1L).apply()
    }

    fun summary(): ListeningInsightsSummary {
        val anc = prefs.getLong("mins_anc", 0L)
        val amb = prefs.getLong("mins_ambient", 0L)
        val off = prefs.getLong("mins_off", 0L)
        return ListeningInsightsSummary(
            totalMinutes = anc + amb + off,
            ancMinutes = anc,
            ambientMinutes = amb,
            offMinutes = off,
        )
    }
}
