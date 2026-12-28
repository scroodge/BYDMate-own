package com.bydmate.app.service

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UpdateChecker @Inject constructor(
    private val httpClient: OkHttpClient
) {
    companion object {
        private const val GITHUB_API = "https://api.github.com/repos/scroodge/BYDMate-own/releases/latest"
        private const val PREFS_NAME = "update_prefs"
        private const val KEY_LAST_CHECK = "last_check"
        private const val KEY_AUTO_CHECK = "auto_check_enabled"
        private const val KEY_LAST_SEEN_VERSION = "last_seen_version"
        private const val CHECK_INTERVAL_MS = 10 * 60 * 1000L // 10 minutes (protects only against repeated launches within one session)
        private val VERSION_PART_REGEX = Regex("""^(\d+)(.*)$""")

        fun isAutoCheckEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_CHECK, true)

        fun setAutoCheckEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTO_CHECK, enabled).apply()
        }

        fun getLastSeenVersion(context: Context): String? =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_LAST_SEEN_VERSION, null)

        fun setLastSeenVersion(context: Context, version: String) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_LAST_SEEN_VERSION, version).apply()
        }

        /**
         * Compares dot-separated versions that may carry a letter suffix after any numeric part
         * (`0.6.8`, `0.6.8a` … `0.6.8d`, `0.6.8.1`). A plain numeric part sorts before the same
         * number with a suffix (`0.6.8` < `0.6.8a` < `0.6.8b`), and an extra numeric component
         * sorts above any letter suffix of the preceding component (`0.6.8c` < `0.6.8.1`).
         */
        internal fun isNewerVersion(remote: String, local: String): Boolean {
            val r = parseVersionParts(remote)
            val l = parseVersionParts(local)
            // Numeric parts first, so 0.6.8.1 is newer than 0.6.8c (numeric 4th part 1 > 0).
            for (i in 0 until maxOf(r.size, l.size)) {
                val rv = r.getOrNull(i)?.number ?: 0
                val lv = l.getOrNull(i)?.number ?: 0
                if (rv != lv) return rv > lv
            }
            // Numeric parts equal: compare letter suffixes; empty suffix sorts before any letter.
            for (i in 0 until maxOf(r.size, l.size)) {
                val rs = r.getOrNull(i)?.suffix.orEmpty()
                val ls = l.getOrNull(i)?.suffix.orEmpty()
                val cmp = rs.compareTo(ls)
                if (cmp != 0) return cmp > 0
            }
            return false
        }

        private data class VersionPart(val number: Int, val suffix: String)

        private fun parseVersionParts(version: String): List<VersionPart> {
            val cleaned = version.trim().removePrefix("v").removePrefix("V")
            return cleaned.split('.').mapNotNull { raw ->
                val part = raw.trim()
                val match = VERSION_PART_REGEX.matchEntire(part) ?: return@mapNotNull null
                val number = match.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                VersionPart(number, match.groupValues[2].lowercase())
            }
        }
    }

    data class UpdateInfo(
        val version: String,
        val downloadUrl: String,
        val releaseNotes: String
    )

    suspend fun checkForUpdate(context: Context, forceCheck: Boolean = false): UpdateInfo? = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastCheck = prefs.getLong(KEY_LAST_CHECK, 0)
        val now = System.currentTimeMillis()

        if (!forceCheck && now - lastCheck < CHECK_INTERVAL_MS) return@withContext null

        prefs.edit().putLong(KEY_LAST_CHECK, now).apply()

        val request = Request.Builder()
            .url(GITHUB_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "VoltFlow-Mate-UpdateCheck")
            .build()
        val response = httpClient.newCall(request).execute()
        if (!response.isSuccessful) {
            throw Exception("GitHub API: HTTP ${response.code}")
        }
        val body = response.body?.string()
            ?: throw Exception("Пустой ответ от GitHub")

        val json = JSONObject(body)
        val tagName = json.optString("tag_name", "").removePrefix("v")
        val currentVersion = getAppVersion(context)

        if (tagName.isEmpty()) throw Exception("Нет tag_name в ответе GitHub")
        if (tagName == currentVersion || !isNewerVersion(tagName, currentVersion)) {
            return@withContext null // genuinely up to date
        }

        val assets = json.optJSONArray("assets")
            ?: throw Exception("Нет assets в релизе $tagName")
        var apkUrl: String? = null
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            val name = asset.optString("name", "")
            if (name.endsWith(".apk")) {
                apkUrl = asset.optString("browser_download_url")
                break
            }
        }

        if (apkUrl == null) throw Exception("Нет APK в релизе $tagName")

        UpdateInfo(
            version = tagName,
            downloadUrl = apkUrl,
            releaseNotes = json.optString("body", "")
        )
    }

    /**
     * Download APK and report progress via [onProgress] callback.
     * Calls [onProgress] with status strings like "Скачивание: 45%".
     * When done, triggers the install dialog.
     */
    suspend fun downloadAndInstall(
        context: Context,
        update: UpdateInfo,
        onProgress: (String) -> Unit = {}
    ) = withContext(Dispatchers.IO) {
        val downloadManager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

        // Delete old file if exists
        val destFile = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "VoltFlow-Mate-${update.version}.apk"
        )
        if (destFile.exists()) destFile.delete()

        val request = DownloadManager.Request(Uri.parse(update.downloadUrl))
            .setTitle("VoltFlow Mate ${update.version}")
            .setDescription("Обновление VoltFlow Mate")
            .setDestinationInExternalPublicDir(
                Environment.DIRECTORY_DOWNLOADS,
                "VoltFlow-Mate-${update.version}.apk"
            )
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)

        val downloadId = downloadManager.enqueue(request)
        onProgress("Скачивание: 0%")

        // Poll download progress
        var finished = false
        while (!finished) {
            val query = DownloadManager.Query().setFilterById(downloadId)
            val cursor = downloadManager.query(query)
            if (cursor != null && cursor.moveToFirst()) {
                val status = cursor.getInt(
                    cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                )
                when (status) {
                    DownloadManager.STATUS_RUNNING -> {
                        val total = cursor.getLong(
                            cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                        )
                        val downloaded = cursor.getLong(
                            cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                        )
                        if (total > 0) {
                            val pct = (downloaded * 100 / total).toInt()
                            onProgress("Скачивание: $pct%")
                        }
                    }
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        finished = true
                        onProgress("Скачано. Установка...")
                    }
                    DownloadManager.STATUS_FAILED -> {
                        finished = true
                        val reason = cursor.getInt(
                            cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
                        )
                        throw Exception("Ошибка скачивания (код $reason)")
                    }
                    DownloadManager.STATUS_PAUSED -> {
                        onProgress("Пауза...")
                    }
                }
                cursor.close()
            }
            if (!finished) {
                kotlinx.coroutines.delay(500)
            }
        }

        // Trigger install
        withContext(Dispatchers.Main) {
            installApk(context, update.version)
        }
    }

    private fun installApk(context: Context, version: String) {
        val file = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "VoltFlow-Mate-$version.apk"
        )
        if (!file.exists()) return

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    private fun getAppVersion(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0.0.0"
        } catch (e: Exception) {
            "0.0.0"
        }
    }
}
