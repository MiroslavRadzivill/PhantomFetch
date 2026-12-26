package com.neuromaniac.phantomfetch.service

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import com.neuromaniac.phantomfetch.PhantomFetchApp
import com.neuromaniac.phantomfetch.data.DownloadStatus
import com.neuromaniac.phantomfetch.data.DownloadTaskEntity
import com.neuromaniac.phantomfetch.data.FilenameSanitizer
import com.neuromaniac.phantomfetch.xposed.DOWNLOAD_PROVIDER_PKG
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.UUID

/**
 * ContentProvider bridge called by the DownloadProvider LSPosed hook.
 * Avoids HyperOS BAL blocks on startActivity() from foreign processes and exposes
 * live intercept configuration without world-readable SharedPreferences.
 */
class FetchBridgeProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: return Bundle()
        val app = ctx.applicationContext as? PhantomFetchApp ?: return Bundle()

        // Allow only the host app or com.android.providers.downloads (or system UID 1000).
        val callerUid = Binder.getCallingUid()
        val allowed = callerUid == android.os.Process.myUid() ||
            callerUid == android.os.Process.SYSTEM_UID ||
            ctx.packageManager.getPackagesForUid(callerUid)?.contains(DOWNLOAD_PROVIDER_PKG) == true
        if (!allowed) {
            return Bundle().apply { putBoolean("accepted", false) }
        }

        return when (method) {
            "get_config" -> {
                val cfg = app.prefs.current()
                Bundle().apply {
                    putBoolean("enabled", cfg.interceptEnabled)
                    putLong("pause_until_ms", cfg.pauseInterceptUntilMs)
                    putStringArrayList("extra_blacklist", ArrayList(cfg.extraBlacklist))
                }
            }
            "enqueue" -> handleEnqueue(app, extras)
            else -> Bundle()
        }
    }

    private fun handleEnqueue(app: PhantomFetchApp, extras: Bundle?): Bundle {
        val uri = extras?.getString("uri")?.takeIf { it.isNotBlank() }
            ?: return Bundle().apply { putBoolean("accepted", false) }
        val title = extras.getString("title")
        val mime = extras.getString("mime_type")
        val sourcePkg = extras.getString("source_pkg")
        val headersJson = extras.getString("headers_json") ?: "{}"
        val canonical = canonicalizeUrl(uri)

        val accepted = runCatching {
            val db = app.db
            val existing = runBlocking { db.downloadDao().findActiveByCanonicalUrl(canonical) }
            if (existing != null) {
                return@runCatching true // Deduplicate silently: already queued/running.
            }
            val fileName = FilenameSanitizer.sanitize(title, uri, mime)
            val subDir = classifySubDir(fileName, mime)
            val id = UUID.randomUUID().toString()
            val stagingDir = File(app.getExternalFilesDir("staging"), id).apply { mkdirs() }
            val partFile = File(stagingDir, "$fileName.part")

            val task = DownloadTaskEntity(
                id = id,
                url = uri,
                originalUrl = uri,
                canonicalUrl = canonical,
                fileName = fileName,
                mimeType = mime,
                sourcePackage = sourcePkg,
                subDir = subDir,
                partPath = partFile.absolutePath,
                headersJson = headersJson,
                status = DownloadStatus.QUEUED,
                isFromIntercept = true,
            )
            runBlocking { db.downloadDao().upsert(task) }
            DownloadService.start(app, DownloadService.ACTION_PROCESS_QUEUE)
            true
        }.getOrDefault(false)

        return Bundle().apply { putBoolean("accepted", accepted) }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        fun canonicalizeUrl(url: String): String = url.trim().substringBefore('#')

        fun classifySubDir(fileName: String, mime: String?): String {
            val lower = fileName.lowercase()
            val m = mime?.lowercase().orEmpty()
            return when {
                lower.endsWith(".apk") || m.contains("package-archive") -> "APK"
                m.startsWith("video/") || lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".webm") -> "Video"
                m.startsWith("audio/") || lower.endsWith(".mp3") || lower.endsWith(".m4a") -> "Audio"
                else -> "Other"
            }
        }
    }
}
