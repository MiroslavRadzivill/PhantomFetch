package com.neuromaniac.phantomfetch.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import androidx.core.app.NotificationCompat
import com.neuromaniac.phantomfetch.PhantomFetchApp
import com.neuromaniac.phantomfetch.data.DownloadStatus
import com.neuromaniac.phantomfetch.data.DownloadTaskEntity
import com.neuromaniac.phantomfetch.data.FilenameSanitizer
import com.neuromaniac.phantomfetch.xposed.ClipboardPromptPolicy
import com.neuromaniac.phantomfetch.xposed.DOWNLOAD_PROVIDER_PKG
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * ContentProvider bridge called by the DownloadProvider and ClipboardService LSPosed hooks.
 * - Two-phase handoff (`prepare` -> sentinel -> `confirm` / `abort`) prevents double downloads.
 * - `clipboard_prompt` shows a quiet 10-second "[Download] / [Dismiss]" notification without
 *   interfering with normal copy-and-paste.
 */
class FetchBridgeProvider : ContentProvider() {

    private val lastPromptUrl = AtomicReference<String?>(null)
    private val lastPromptAtMs = AtomicLong(0L)

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: return Bundle()
        val app = ctx.applicationContext as? PhantomFetchApp ?: return Bundle()

        val callerUid = Binder.getCallingUid()
        val isTrustedCore = callerUid == android.os.Process.myUid() ||
            callerUid == android.os.Process.SYSTEM_UID ||
            ctx.packageManager.getPackagesForUid(callerUid)?.contains(DOWNLOAD_PROVIDER_PKG) == true
        val browserPkg = if (!isTrustedCore) verifiedBrowserPackage(ctx, callerUid) else null
        val browserAllowed = browserPkg != null && (
            method == "record_hook_event" ||
                method == "record_chrome_meta" ||
                method == "get_config" ||
                method == "enqueue" ||
                method == "get_task_state" ||
                method == "adopt_chrome_download"
            )
        if (!isTrustedCore && !browserAllowed) {
            return Bundle().apply {
                putBoolean("accepted", false)
                putString("reason", "caller_denied:uid=$callerUid")
            }
        }

        return when (method) {
            "get_config" -> {
                val cfg = app.prefs.current()
                Bundle().apply {
                    putBoolean("enabled", cfg.interceptEnabled)
                    putBoolean("chrome_enabled", cfg.chromeInterceptEnabled)
                    putBoolean("chrome_adopt_enabled", cfg.chromeAdoptEnabled)
                    putLong("pause_until_ms", cfg.pauseInterceptUntilMs)
                    putLong("min_size_bytes", cfg.minSizeBytes)
                    putStringArrayList("extra_blacklist", ArrayList(cfg.extraBlacklist))
                }
            }
            "prepare" -> handlePrepare(app, extras, forcedSourcePkg = null)
            "confirm" -> handleConfirm(app, extras)
            "abort" -> handleAbort(app, extras)
            "enqueue" -> handleDirectEnqueue(
                app = app,
                extras = extras,
                forcedSourcePkg = browserPkg,
                requireHttpOnly = browserPkg != null,
            )
            "get_task_state" -> handleGetTaskState(
                app = app,
                extras = extras,
                restrictToSourcePkg = browserPkg,
            )
            "adopt_chrome_download" -> handleAdoptChromeDownload(
                app = app,
                extras = extras,
                forcedSourcePkg = browserPkg,
            )
            "clipboard_prompt" -> handleClipboardPrompt(app, extras)
            "record_hook_event" -> {
                val msg = extras?.getString("msg")?.takeIf { it.isNotBlank() }
                if (msg != null) recordHookEvent(app, msg)
                Bundle().apply { putBoolean("ok", true) }
            }
            "record_chrome_meta" -> {
                val text = extras?.getString("text")
                if (text != null) recordChromeMeta(app, text, append = extras.getBoolean("append", true))
                Bundle().apply { putBoolean("ok", true) }
            }
            else -> Bundle()
        }
    }

    private fun verifiedBrowserPackage(ctx: Context, uid: Int): String? {
        val pkgs = ctx.packageManager.getPackagesForUid(uid) ?: return null
        val chromePkg = com.neuromaniac.phantomfetch.xposed.ChromeHookSpike.CHROME_PKG
        if (chromePkg in pkgs) {
            val cached = verifiedChromeUid.get()
            if (cached == uid) return chromePkg
            val ok = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                runCatching {
                    ctx.packageManager.hasSigningCertificate(
                        chromePkg,
                        CHROME_CERT_SHA256,
                        android.content.pm.PackageManager.CERT_INPUT_SHA256,
                    )
                }.getOrDefault(false)
            } else {
                false
            }
            if (ok) {
                verifiedChromeUid.set(uid)
                return chromePkg
            }
            return null
        }
        return pkgs.firstOrNull { it in com.neuromaniac.phantomfetch.xposed.ChromeInterceptPolicy.ALLOWED_BROWSER_PKGS }
    }

    private fun handleClipboardPrompt(app: PhantomFetchApp, extras: Bundle?): Bundle {
        val cfg = app.prefs.current()
        if (!cfg.clipboardPromptEnabled || cfg.isInterceptPaused()) {
            return Bundle().apply { putBoolean("shown", false) }
        }
        val url = extras?.getString("url")?.takeIf { it.isNotBlank() }
            ?: return Bundle().apply { putBoolean("shown", false) }
        if (!ClipboardPromptPolicy.isPromptableUrl(url)) {
            return Bundle().apply { putBoolean("shown", false) }
        }
        val now = System.currentTimeMillis()
        if (ClipboardPromptPolicy.shouldSkipDuplicate(url, lastPromptUrl.get(), lastPromptAtMs.get(), now)) {
            return Bundle().apply { putBoolean("shown", false) }
        }
        lastPromptUrl.set(url)
        lastPromptAtMs.set(now)

        postClipboardPromptNotification(app, url)
        return Bundle().apply { putBoolean("shown", true) }
    }

    private fun postClipboardPromptNotification(ctx: Context, url: String) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_CLIP_PROMPT, "Подсказка из буфера", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Одноразовое предложение скачать скопированную ссылку (10 сек)"
            },
        )
        val notifId = PROMPT_NOTIF_ID
        val downloadIntent = Intent(ctx, DownloadService::class.java).apply {
            action = DownloadService.ACTION_PROMPT_DOWNLOAD
            putExtra(DownloadService.EXTRA_URL, url)
            putExtra(DownloadService.EXTRA_NOTIF_ID, notifId)
        }
        val downloadPi = PendingIntent.getService(
            ctx,
            url.hashCode() and 0x7FFF,
            downloadIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val dismissIntent = Intent(ctx, DownloadService::class.java).apply {
            action = DownloadService.ACTION_DISMISS_PROMPT
            putExtra(DownloadService.EXTRA_NOTIF_ID, notifId)
        }
        val dismissPi = PendingIntent.getService(
            ctx,
            (url.hashCode() + 7) and 0x7FFF,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val label = ClipboardPromptPolicy.friendlyLabel(url)
        val notif = NotificationCompat.Builder(ctx, CHANNEL_CLIP_PROMPT)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Скачать из $label?")
            .setContentText("Ссылка остаётся в буфере")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setTimeoutAfter(10_000L)
            .addAction(0, "Скачать", downloadPi)
            .addAction(0, "Скрыть", dismissPi)
            .build()
        nm.notify(notifId, notif)
    }

    private fun handlePrepare(
        app: PhantomFetchApp,
        extras: Bundle?,
        forcedSourcePkg: String?,
        requireHttpOnly: Boolean = false,
    ): Bundle {
        val uri = extras?.getString("uri")?.takeIf { it.isNotBlank() }
            ?: return Bundle().apply {
                putBoolean("accepted", false)
                putString("reason", "empty_uri")
            }
        val lowerUri = uri.trim().lowercase(java.util.Locale.ROOT)
        if (requireHttpOnly && !lowerUri.startsWith("http://") && !lowerUri.startsWith("https://")) {
            return Bundle().apply {
                putBoolean("accepted", false)
                putString("reason", "non_http_scheme")
            }
        }
        val rawOrig = extras.getString("original_url")?.trim()
        val origUrl = if (!rawOrig.isNullOrBlank() &&
            (rawOrig.lowercase(java.util.Locale.ROOT).startsWith("http://") ||
                rawOrig.lowercase(java.util.Locale.ROOT).startsWith("https://"))
        ) {
            rawOrig
        } else {
            uri
        }
        val title = extras.getString("title")
        val mime = extras.getString("mime_type")
        val sourcePkg = forcedSourcePkg ?: extras.getString("source_pkg")
        val headersJson = extras.getString("headers_json") ?: "{}"
        val canonical = canonicalizeUrl(uri)

        return runCatching {
            val existing = runBlocking { app.db.downloadDao().findActiveByCanonicalUrl(canonical) }
            if (existing != null) {
                return Bundle().apply {
                    putBoolean("accepted", true)
                    putBoolean("deduplicated", true)
                    putString("task_id", existing.id)
                }
            }
            val fileName = FilenameSanitizer.resolveBestName(
                preferredName = title,
                url = uri,
                originalUrl = origUrl,
                mimeType = mime,
            )
            val subDir = classifySubDir(fileName, mime)
            val id = UUID.randomUUID().toString()
            val stagingDir = File(app.getExternalFilesDir("staging"), id).apply { mkdirs() }
            val task = DownloadTaskEntity(
                id = id,
                url = uri,
                originalUrl = origUrl,
                canonicalUrl = canonical,
                fileName = fileName,
                mimeType = mime,
                sourcePackage = sourcePkg,
                subDir = subDir,
                partPath = File(stagingDir, "$fileName.part").absolutePath,
                headersJson = headersJson,
                status = DownloadStatus.PAUSED,
                isFromIntercept = true,
            )
            runBlocking { app.db.downloadDao().upsert(task) }
            Bundle().apply {
                putBoolean("accepted", true)
                putBoolean("deduplicated", false)
                putString("task_id", id)
            }
        }.getOrElse { err ->
            Bundle().apply {
                putBoolean("accepted", false)
                putString("reason", "err:${err.javaClass.simpleName}:${err.message}")
            }
        }
    }

    private fun handleConfirm(app: PhantomFetchApp, extras: Bundle?): Bundle {
        val taskId = extras?.getString("task_id") ?: return Bundle()
        val dedup = extras.getBoolean("deduplicated", false)
        if (!dedup) {
            runBlocking { app.db.downloadDao().updateStatus(taskId, DownloadStatus.QUEUED) }
            DownloadService.start(app, DownloadService.ACTION_PROCESS_QUEUE)
        }
        return Bundle().apply { putBoolean("confirmed", true) }
    }

    private fun handleAbort(app: PhantomFetchApp, extras: Bundle?): Bundle {
        val taskId = extras?.getString("task_id") ?: return Bundle()
        val dedup = extras.getBoolean("deduplicated", false)
        if (!dedup) {
            runBlocking {
                app.db.downloadDao().getById(taskId)?.let { File(it.partPath).parentFile?.deleteRecursively() }
                app.db.downloadDao().deleteById(taskId)
            }
        }
        return Bundle().apply { putBoolean("aborted", true) }
    }

    private fun handleDirectEnqueue(
        app: PhantomFetchApp,
        extras: Bundle?,
        forcedSourcePkg: String? = null,
        requireHttpOnly: Boolean = false,
    ): Bundle {
        val prepared = handlePrepare(app, extras, forcedSourcePkg, requireHttpOnly)
        if (prepared.getBoolean("accepted", false)) {
            handleConfirm(app, prepared)
        }
        return prepared
    }

    private fun handleGetTaskState(
        app: PhantomFetchApp,
        extras: Bundle?,
        restrictToSourcePkg: String?,
    ): Bundle {
        val taskId = extras?.getString("task_id")?.takeIf { it.isNotBlank() }
            ?: return Bundle().apply { putString("status", "UNKNOWN") }
        val task = runBlocking { app.db.downloadDao().getById(taskId) }
            ?: return Bundle().apply { putString("status", "MISSING") }
        if (restrictToSourcePkg != null && task.sourcePackage != restrictToSourcePkg) {
            return Bundle().apply { putString("status", "DENIED") }
        }
        val shouldFallback = task.status == DownloadStatus.FAILED &&
            com.neuromaniac.phantomfetch.xposed.ChromeInterceptPolicy.isAuthOrTokenError(task.errorMessage)
        if (shouldFallback && restrictToSourcePkg != null) {
            runBlocking {
                File(task.partPath).parentFile?.deleteRecursively()
                app.db.downloadDao().deleteById(task.id)
            }
        }
        return Bundle().apply {
            putString("status", task.status.name)
            putLong("downloaded_bytes", task.downloadedBytes)
            putString("error_message", task.errorMessage.orEmpty())
            putBoolean("fallback_to_chrome", shouldFallback)
        }
    }

    private fun handleAdoptChromeDownload(
        app: PhantomFetchApp,
        extras: Bundle?,
        forcedSourcePkg: String? = null,
    ): Bundle {
        if (!app.prefs.current().chromeAdoptEnabled) {
            return Bundle().apply {
                putBoolean("adopted", false)
                putString("reason", "adopt_off")
            }
        }
        val contentUri = extras?.getString("content_uri")?.trim().orEmpty()
        if (!contentUri.startsWith("content://media/external/downloads/")) {
            return Bundle().apply {
                putBoolean("adopted", false)
                putString("reason", "invalid_uri")
            }
        }
        val updateOnly = extras?.getBoolean("update_only", false) == true
        val rawTitle = extras?.getString("title")?.trim().orEmpty()
        val rawMime = extras?.getString("mime_type")?.trim()?.takeIf { it.isNotBlank() }
        val rawUrl = extras?.getString("url")?.trim().orEmpty()
        val incomingBytes = extras?.getLong("bytes_total", -1L) ?: -1L

        return runCatching {
            val dao = app.db.downloadDao()
            val existing = runBlocking { dao.findByPublishedUri(contentUri) }
            if (existing != null) {
                val bestBytes = if (existing.totalBytes <= 0L && incomingBytes > 0L) incomingBytes else existing.totalBytes
                val bestName = if (existing.fileName.startsWith("download_") && rawTitle.isNotBlank()) rawTitle else existing.fileName
                if (bestBytes != existing.totalBytes || bestName != existing.fileName) {
                    runBlocking {
                        dao.upsert(
                            existing.copy(
                                fileName = bestName,
                                totalBytes = bestBytes,
                                downloadedBytes = if (bestBytes > 0L) bestBytes else existing.downloadedBytes,
                                updatedAtMs = System.currentTimeMillis(),
                            ),
                        )
                    }
                }
                return Bundle().apply {
                    putBoolean("adopted", false)
                    putString("reason", if (updateOnly) "enriched" else "duplicate_uri")
                }
            }
            if (updateOnly) {
                return Bundle().apply {
                    putBoolean("adopted", false)
                    putString("reason", "not_found_update_only")
                }
            }

            // Enrich from MediaStore when Scoped Storage permits reading Chrome's row.
            var resolvedName = rawTitle
            var resolvedSize = incomingBytes
            var resolvedMime = rawMime
            runCatching {
                val parsed = Uri.parse(contentUri)
                if (resolvedMime == null) {
                    resolvedMime = app.contentResolver.getType(parsed)?.takeIf { it.isNotBlank() }
                }
                app.contentResolver.query(
                    parsed,
                    arrayOf(
                        android.provider.OpenableColumns.DISPLAY_NAME,
                        android.provider.OpenableColumns.SIZE,
                    ),
                    null,
                    null,
                    null,
                )?.use { cur ->
                    if (cur.moveToFirst()) {
                        val nIdx = cur.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        val sIdx = cur.getColumnIndex(android.provider.OpenableColumns.SIZE)
                        if (nIdx >= 0) {
                            cur.getString(nIdx)?.takeIf { it.isNotBlank() }?.let { resolvedName = it }
                        }
                        if (sIdx >= 0 && !cur.isNull(sIdx)) {
                            val sz = cur.getLong(sIdx)
                            if (sz > 0L) resolvedSize = sz
                        }
                    }
                }
            }

            val safeUrl = rawUrl.ifBlank { contentUri }
            val fileName = FilenameSanitizer.sanitize(resolvedName.ifBlank { null }, safeUrl, resolvedMime)
            val subDir = classifySubDir(fileName, resolvedMime)
            val now = System.currentTimeMillis()
            val entity = DownloadTaskEntity(
                id = UUID.randomUUID().toString(),
                url = safeUrl,
                originalUrl = safeUrl,
                canonicalUrl = canonicalizeUrl(safeUrl),
                fileName = fileName,
                mimeType = resolvedMime,
                sourcePackage = forcedSourcePkg ?: com.neuromaniac.phantomfetch.xposed.ChromeHookSpike.CHROME_PKG,
                subDir = subDir,
                partPath = "",
                publishedUri = contentUri,
                totalBytes = resolvedSize,
                downloadedBytes = resolvedSize.coerceAtLeast(0L),
                status = DownloadStatus.COMPLETED,
                isFromIntercept = false,
                createdAtMs = now,
                updatedAtMs = now,
            )
            runBlocking { dao.upsert(entity) }
            Bundle().apply {
                putBoolean("adopted", true)
                putString("file_name", fileName)
                putLong("bytes", resolvedSize)
            }
        }.getOrElse { err ->
            Bundle().apply {
                putBoolean("adopted", false)
                putString("reason", "err:${err.javaClass.simpleName}")
            }
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private const val CHANNEL_CLIP_PROMPT = "pf_clip_prompt"
        private const val PROMPT_NOTIF_ID = 4209
        private const val PREFS_DIAG = "phantomfetch_diag"
        private const val KEY_EVENTS = "hook_events"
        private const val KEY_CHROME_META = "chrome_meta"
        private const val MAX_EVENTS = 40
        private val verifiedChromeUid = java.util.concurrent.atomic.AtomicInteger(-1)
        private val CHROME_CERT_SHA256: ByteArray =
            "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83"
                .chunked(2)
                .map { it.toInt(16).toByte() }
                .toByteArray()

        fun recordHookEvent(context: Context, message: String) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_DIAG, Context.MODE_PRIVATE)
            val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
            val line = "$stamp · $message"
            val prev = getHookEvents(context)
            val next = (listOf(line) + prev).take(MAX_EVENTS)
            prefs.edit().putString(KEY_EVENTS, next.joinToString("\n")).apply()
        }

        fun getHookEvents(context: Context): List<String> {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_DIAG, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_EVENTS, "").orEmpty()
            return if (raw.isBlank()) emptyList() else raw.lines().filter { it.isNotBlank() }
        }

        fun clearHookEvents(context: Context) {
            context.applicationContext.getSharedPreferences(PREFS_DIAG, Context.MODE_PRIVATE)
                .edit().remove(KEY_EVENTS).apply()
        }

        @Synchronized
        fun recordChromeMeta(context: Context, text: String, append: Boolean) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_DIAG, Context.MODE_PRIVATE)
            val next = if (!append) {
                text
            } else {
                val prev = prefs.getString(KEY_CHROME_META, "").orEmpty()
                val combined = if (prev.isBlank()) text else "$prev\n$text"
                combined.lines().takeLast(60).joinToString("\n")
            }
            prefs.edit().putString(KEY_CHROME_META, next).apply()
        }

        fun getChromeMeta(context: Context): String =
            context.applicationContext.getSharedPreferences(PREFS_DIAG, Context.MODE_PRIVATE)
                .getString(KEY_CHROME_META, "").orEmpty()

        fun clearChromeMeta(context: Context) {
            context.applicationContext.getSharedPreferences(PREFS_DIAG, Context.MODE_PRIVATE)
                .edit().remove(KEY_CHROME_META).apply()
        }

        fun canonicalizeUrl(url: String): String = url.trim().substringBefore('#')

        fun classifySubDir(fileName: String, mime: String?): String {
            val lower = fileName.lowercase()
            val m = mime?.lowercase().orEmpty()
            return when {
                lower.endsWith(".apk") || m.contains("package-archive") -> "APK"
                m.startsWith("video/") || lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".webm") -> "Video"
                m.startsWith("audio/") || lower.endsWith(".mp3") || lower.endsWith(".m4a") -> "Audio"
                lower.endsWith(".zip") || lower.endsWith(".7z") || lower.endsWith(".rar") || lower.endsWith(".tar") || lower.endsWith(".gz") -> "Archives"
                lower.endsWith(".torrent") || m.contains("bittorrent") -> "Torrents"
                else -> "Other"
            }
        }
    }
}
