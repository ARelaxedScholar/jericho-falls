package com.jerichofalls.app.system

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

data class AvailableUpdate(
    val latestTag: String,
    val releaseName: String,
    val downloadUrl: String,
)

/**
 * Lightweight, zero-dependency GitHub Releases update checker.
 *
 * Runs asynchronously off the main thread, fails silently when offline, and
 * opens the GitHub Release page / APK URL in the system browser (requiring no
 * `REQUEST_INSTALL_PACKAGES` permission, keeping Play Store & F-Droid compliant).
 */
object UpdateChecker {
    private const val RELEASES_API_URL =
        "https://api.github.com/repos/ARelaxedScholar/jericho-falls/releases?per_page=1"
    private const val TIMEOUT_MS = 4_000

    fun currentVersionName(context: Context): String = runCatching {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                context.packageName,
                android.content.pm.PackageManager.PackageInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
        info.versionName ?: "0.1.0"
    }.getOrDefault("0.1.0")

    suspend fun checkForUpdate(context: Context): AvailableUpdate? = withContext(Dispatchers.IO) {
        if (!com.jerichofalls.app.BuildConfig.ENABLE_UPDATE_CHECK) return@withContext null
        val installed = currentVersionName(context)
        runCatching {
            val conn = (URL(RELEASES_API_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "JerichoFalls/$installed")
            }
            try {
                if (conn.responseCode != HttpURLConnection.HTTP_OK) return@withContext null
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val arr = JSONArray(body)
                if (arr.length() == 0) return@withContext null
                val latest = arr.getJSONObject(0)
                val tag = latest.optString("tag_name", "").trim()
                if (tag.isEmpty() || !isNewerVersion(installed, tag)) return@withContext null

                val htmlUrl = latest.optString(
                    "html_url",
                    "https://github.com/ARelaxedScholar/jericho-falls/releases",
                )
                val releaseName = latest.optString("name", tag).ifBlank { tag }
                AvailableUpdate(
                    latestTag = tag,
                    releaseName = releaseName,
                    downloadUrl = htmlUrl,
                )
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    fun openReleasePage(context: Context, update: AvailableUpdate) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(update.downloadUrl))
            context.startActivity(intent)
        }
    }

    internal fun isNewerVersion(installed: String, remoteTag: String): Boolean {
        val instNorm = installed.trim().removePrefix("v").removePrefix("V")
        val remNorm = remoteTag.trim().removePrefix("v").removePrefix("V")
        if (instNorm.equals(remNorm, ignoreCase = true)) return false

        val instNums = parseCoreSemver(instNorm)
        val remNums = parseCoreSemver(remNorm)
        for (i in 0 until 3) {
            if (remNums[i] != instNums[i]) return remNums[i] > instNums[i]
        }
        // Same core semver: stable release (no `-`) is newer than prerelease (e.g., `0.1.1` > `0.1.1-alpha`).
        return ('-' in instNorm) && ('-' !in remNorm)
    }

    private fun parseCoreSemver(version: String): IntArray {
        val core = version.substringBefore('-')
        val parts = core.split('.')
        return IntArray(3) { idx -> parts.getOrNull(idx)?.toIntOrNull() ?: 0 }
    }
}
