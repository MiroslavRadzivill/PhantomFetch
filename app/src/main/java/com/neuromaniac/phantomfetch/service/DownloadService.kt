package com.neuromaniac.phantomfetch.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.neuromaniac.phantomfetch.PhantomFetchApp
import com.neuromaniac.phantomfetch.R
import com.neuromaniac.phantomfetch.data.DownloadStatus
import com.neuromaniac.phantomfetch.data.DownloadTaskEntity
import com.neuromaniac.phantomfetch.data.FilenameSanitizer
import com.neuromaniac.phantomfetch.engine.AdaptiveDownloader
import com.neuromaniac.phantomfetch.engine.Aria2Engine
import com.neuromaniac.phantomfetch.engine.FileHostResolver
import com.neuromaniac.phantomfetch.engine.HlsDownloader
import com.neuromaniac.phantomfetch.engine.LinkExpiredException
import com.neuromaniac.phantomfetch.engine.MediaPublisher
import com.neuromaniac.phantomfetch.engine.NetworkLostException
import com.neuromaniac.phantomfetch.engine.VideoExtractor
import com.neuromaniac.phantomfetch.engine.YtDlpEngine
import com.neuromaniac.phantomfetch.ui.MainActivity
import com.neuromaniac.phantomfetch.ui.util.DisplayFormatters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queueMutex = Mutex()
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val cancelFlags = ConcurrentHashMap<String, AtomicBoolean>()
    private val canceledIds = ConcurrentHashMap.newKeySet<String>()
    private val lastNotifMs = ConcurrentHashMap<String, Long>()
    private val pendingOps = AtomicInteger(0)
    @Volatile private var fgOwnerTaskId: String? = null
    @Volatile private var detachFgOnIdle: Boolean = false

    private lateinit var app: PhantomFetchApp
    private lateinit var notifManager: NotificationManager
    private lateinit var httpClient: OkHttpClient
    private lateinit var downloader: AdaptiveDownloader

    override fun onCreate() {
        super.onCreate()
        app = applicationContext as PhantomFetchApp
        notifManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        httpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
        downloader = AdaptiveDownloader(httpClient, app.db.downloadDao(), app.db.chunkDao(), app.prefs)
        createChannels()
        // Recover only tasks left in RUNNING from a previous dead process (never touch live activeJobs!).
        scope.launch {
            var needSchedule = false
            queueMutex.withLock {
                val stuck = app.db.downloadDao().getByStatus(DownloadStatus.RUNNING)
                    .filterNot { activeJobs.containsKey(it.id) || it.id in canceledIds }
                if (stuck.isNotEmpty()) {
                    stuck.forEach { app.db.downloadDao().updateStatus(it.id, DownloadStatus.QUEUED) }
                    needSchedule = true
                }
            }
            if (needSchedule) scheduleQueue()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_PROCESS_QUEUE
        val taskId = intent?.getStringExtra(EXTRA_TASK_ID)

        when (action) {
            ACTION_PROCESS_QUEUE -> {
                if (activeJobs.isEmpty()) {
                    startForegroundCompat(getString(R.string.notif_processing))
                }
                scheduleQueue()
            }
            ACTION_RESUME_WAITING -> {
                if (app.prefs.current().autoResumeOnNetwork) {
                    scope.launch {
                        val waiting = app.db.downloadDao().getByStatus(DownloadStatus.WAITING_NETWORK)
                        waiting.forEach { app.db.downloadDao().updateStatus(it.id, DownloadStatus.QUEUED) }
                        scheduleQueue()
                    }
                }
            }
            ACTION_POLICY_BLOCKED -> {
                scope.launch {
                    activeJobs.keys.toList().forEach { id ->
                        val task = app.db.downloadDao().getById(id) ?: return@forEach
                        if (!task.forceOverridePolicy) {
                            cancelFlags[id]?.set(true)
                            Aria2Engine.pause(this@DownloadService, id)
                            activeJobs[id]?.cancel()
                            app.db.downloadDao().updateStatus(id, DownloadStatus.WAITING_NETWORK)
                            notifyWaiting(task)
                        }
                    }
                    stopForegroundIfIdle()
                }
            }
            ACTION_PAUSE_TASK -> if (taskId != null) {
                val wasFgOwner = fgOwnerTaskId == taskId
                cancelFlags[taskId]?.set(true)
                activeJobs[taskId]?.cancel()
                pendingOps.incrementAndGet()
                scope.launch {
                    try {
                        queueMutex.withLock {
                            val current = app.db.downloadDao().getById(taskId)
                            app.db.downloadDao().updateStatus(taskId, DownloadStatus.PAUSED)
                            val reuseFgSlot = wasFgOwner && activeJobs.size <= 1
                            if (reuseFgSlot) {
                                detachFgOnIdle = true
                            }
                            if (current != null && current.id !in canceledIds) {
                                notifyPaused(current, targetNotifId = if (reuseFgSlot) FG_NOTIF_ID else taskNotifId(current.id))
                            }
                            if (!reuseFgSlot && fgOwnerTaskId == taskId) {
                                fgOwnerTaskId = null
                            }
                            Aria2Engine.pause(this@DownloadService, taskId)
                            YtDlpEngine.cancel(taskId)
                        }
                    } finally {
                        pendingOps.decrementAndGet()
                        scheduleQueue()
                    }
                }
            }
            ACTION_RESUME_TASK, ACTION_FORCE_START -> if (taskId != null) {
                detachFgOnIdle = false
                canceledIds.remove(taskId)
                notifManager.cancel(taskNotifId(taskId))
                val force = action == ACTION_FORCE_START
                if (activeJobs.isEmpty()) {
                    startForegroundCompat(getString(R.string.notif_preparing))
                }
                pendingOps.incrementAndGet()
                scope.launch {
                    try {
                        val task = app.db.downloadDao().getById(taskId) ?: return@launch
                        app.db.downloadDao().upsert(
                            task.copy(
                                status = DownloadStatus.QUEUED,
                                forceOverridePolicy = force || task.forceOverridePolicy,
                                errorMessage = null,
                            ),
                        )
                    } finally {
                        pendingOps.decrementAndGet()
                        scheduleQueue()
                    }
                }
            }
            ACTION_CANCEL_TASK -> if (taskId != null) {
                val deleteFiles = intent?.getBooleanExtra(EXTRA_DELETE_FILES, false) == true
                val wasFgOwner = fgOwnerTaskId == taskId
                if (wasFgOwner) {
                    detachFgOnIdle = false
                    fgOwnerTaskId = null
                }
                canceledIds.add(taskId)
                cancelFlags[taskId]?.set(true)
                activeJobs[taskId]?.cancel()
                notifManager.cancel(taskNotifId(taskId))
                pendingOps.incrementAndGet()
                scope.launch {
                    try {
                        queueMutex.withLock {
                            val task = app.db.downloadDao().getById(taskId)
                            app.db.downloadDao().deleteById(taskId)
                            Aria2Engine.remove(this@DownloadService, taskId)
                            YtDlpEngine.cancel(taskId)
                            if (deleteFiles && task != null) {
                                if (task.partPath.isNotBlank()) {
                                    runCatching { File(task.partPath).parentFile?.deleteRecursively() }
                                }
                                task.publishedUri?.let { uriStr ->
                                    runCatching {
                                        contentResolver.delete(android.net.Uri.parse(uriStr), null, null)
                                    }
                                }
                            }
                            activeJobs.remove(taskId)
                            cancelFlags.remove(taskId)
                            lastNotifMs.remove(taskId)
                            notifManager.cancel(taskNotifId(taskId))
                            if (wasFgOwner && activeJobs.isEmpty()) {
                                notifManager.cancel(FG_NOTIF_ID)
                            }
                        }
                    } finally {
                        canceledIds.remove(taskId)
                        pendingOps.decrementAndGet()
                        scheduleQueue()
                    }
                }
            }
            ACTION_PAUSE_INTERCEPT_10M -> {
                app.prefs.pauseInterceptFor10Minutes()
                FetchTileService.requestRefresh(this)
                stopForegroundIfIdle()
            }
            ACTION_DISMISS_PROMPT -> {
                val nId = intent?.getIntExtra(EXTRA_NOTIF_ID, -1) ?: -1
                if (nId != -1) notifManager.cancel(nId)
                stopForegroundIfIdle()
            }
            ACTION_PROMPT_DOWNLOAD -> {
                val nId = intent?.getIntExtra(EXTRA_NOTIF_ID, -1) ?: -1
                if (nId != -1) notifManager.cancel(nId)
                val promptUrl = intent?.getStringExtra(EXTRA_URL)
                if (!promptUrl.isNullOrBlank()) {
                    startForegroundCompat(getString(R.string.notif_preparing))
                    scope.launch { enqueueFromPrompt(promptUrl) }
                } else {
                    stopForegroundIfIdle()
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun enqueueFromPrompt(url: String) {
        try {
            var streamUrl = url
            var title: String? = null
            var mime: String? = null
            var headersJson = "{}"
            var isHls = HlsDownloader.isHlsUrl(url)
            var useYtDlp = false

            if (VideoExtractor.isYtDlpPlatformUrl(url) && YtDlpEngine.isAvailable) {
                useYtDlp = true
                mime = "video/mp4"
            } else if (VideoExtractor.isSupportedUrl(url)) {
                val extracted = runCatching { VideoExtractor.extract(url, httpClient) }.getOrNull()
                val best = extracted?.streams?.firstOrNull { !it.isAudioOnly } ?: extracted?.streams?.firstOrNull()
                if (extracted != null && best != null) {
                    streamUrl = best.url
                    title = extracted.title
                    mime = best.mimeType
                    headersJson = org.json.JSONObject(best.headers).toString()
                    isHls = best.isHls
                } else if (YtDlpEngine.isAvailable) {
                    useYtDlp = true
                    mime = "video/mp4"
                } else {
                    val failNotif = NotificationCompat.Builder(this, CHANNEL_DONE)
                        .setSmallIcon(android.R.drawable.stat_notify_error)
                        .setContentTitle(getString(R.string.notif_extract_fail_title))
                        .setContentText(getString(R.string.notif_extract_fail_sub))
                        .setAutoCancel(true)
                        .build()
                    notifManager.notify((url.hashCode() and 0x7FFF) + 1000, failNotif)
                    return
                }
            } else if (VideoExtractor.isYtDlpPlatformUrl(url)) {
                val failNotif = NotificationCompat.Builder(this, CHANNEL_DONE)
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle(getString(R.string.notif_need_ytdlp_title))
                    .setContentText(getString(R.string.notif_need_ytdlp_sub))
                    .setAutoCancel(true)
                    .build()
                notifManager.notify((url.hashCode() and 0x7FFF) + 1000, failNotif)
                return
            }

            val canonical = FetchBridgeProvider.canonicalizeUrl(streamUrl)
            if (app.db.downloadDao().findActiveByCanonicalUrl(canonical) == null) {
                val fileName = FilenameSanitizer.sanitize(title, streamUrl, mime)
                val subDir = FetchBridgeProvider.classifySubDir(fileName, mime)
                val id = java.util.UUID.randomUUID().toString()
                val stagingDir = File(getExternalFilesDir("staging"), id).apply { mkdirs() }
                app.db.downloadDao().upsert(
                    DownloadTaskEntity(
                        id = id,
                        url = streamUrl,
                        originalUrl = url,
                        canonicalUrl = canonical,
                        fileName = fileName,
                        mimeType = mime,
                        subDir = subDir,
                        partPath = File(stagingDir, "$fileName.part").absolutePath,
                        headersJson = headersJson,
                        isHls = isHls,
                        useYtDlp = useYtDlp,
                        status = DownloadStatus.QUEUED,
                    ),
                )
            }
            scheduleQueue()
        } finally {
            stopForegroundIfIdle()
        }
    }

    private fun scheduleQueue() {
        scope.launch {
            queueMutex.withLock {
                val maxParallel = app.prefs.current().maxParallelFiles.coerceIn(1, 4)
                val queued = app.db.downloadDao().getByStatus(DownloadStatus.QUEUED)
                for (task in queued) {
                    if (activeJobs.size >= maxParallel) break
                    if (activeJobs.containsKey(task.id) || task.id in canceledIds) continue
                    if (!app.networkWatchdog.isAllowedNow(task.forceOverridePolicy)) {
                        app.db.downloadDao().updateStatus(task.id, DownloadStatus.WAITING_NETWORK)
                        notifyWaiting(task)
                        continue
                    }
                    app.db.downloadDao().updateStatus(task.id, DownloadStatus.RUNNING)
                    if (fgOwnerTaskId == null) {
                        fgOwnerTaskId = task.id
                    }
                    startForegroundCompat(getString(R.string.notif_downloading_fmt, activeJobs.size + 1, task.fileName))
                    val flag = AtomicBoolean(false)
                    cancelFlags[task.id] = flag
                    val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                        runTask(task, flag)
                    }
                    activeJobs[task.id] = job
                    job.start()
                }
                stopForegroundIfIdle()
            }
        }
    }

    private suspend fun runTask(initialTask: DownloadTaskEntity, cancelled: AtomicBoolean) {
        val currentJob = kotlin.coroutines.coroutineContext[Job]
        var task = initialTask
        try {
            app.db.downloadDao().updateStatus(task.id, DownloadStatus.RUNNING)

            // Resolve file hosts transparently before downloading.
            if (!task.useYtDlp && FileHostResolver.canResolve(task.url)) {
                FileHostResolver.resolve(task.url, httpClient)?.let { resolved ->
                    task = task.copy(url = resolved.directUrl)
                    app.db.downloadDao().upsert(task)
                }
            }

            val aria2OutDir = File(File(task.partPath).parentFile, "aria2").apply { mkdirs() }
            val completedFiles: List<File> = if (!task.useYtDlp && Aria2Engine.isAvailable && Aria2Engine.supportsUrl(task.url)) {
                try {
                    Aria2Engine.download(
                        context = this,
                        task = task,
                        headers = downloader.parseHeaders(task.headersJson),
                        outputDir = aria2OutDir,
                        maxThreads = app.prefs.current().maxThreadsPerFile,
                        cancelled = cancelled,
                        onProgress = { downloaded, total, speed, hint ->
                            if (cancelled.get() || task.id in canceledIds) return@download
                            app.db.downloadDao().updateProgress(task.id, downloaded, total, speed)
                            val label = if (hint != null) "${task.fileName} ($hint)" else task.fileName
                            notifyProgress(task.id, label, downloaded, total, speed)
                        },
                    )
                } catch (err: IllegalStateException) {
                    val isHls = task.isHls || HlsDownloader.isHlsUrl(task.url)
                    val msg = err.message.orEmpty().lowercase()
                    val isAmbiguous = msg.contains("ambiguous identities") ||
                        (msg.contains("ambiguous") && msg.contains("representation"))
                    if (!isHls || !isAmbiguous) throw err
                    Aria2Engine.remove(this, task.id)
                    val segDir = File(File(task.partPath).parentFile, "hls_segs")
                    val baseName = task.fileName
                        .removeSuffix(".m3u8")
                        .removeSuffix(".mp4")
                        .removeSuffix(".ts")
                        .ifBlank { "video" }
                    val outTs = File(File(task.partPath).parentFile, "$baseName.ts")
                    task = task.copy(fileName = outTs.name, mimeType = "video/mp2t", subDir = "Video")
                    app.db.downloadDao().upsert(task)
                    var lastBytes = 0L
                    var lastAt = System.currentTimeMillis()
                    listOf(
                        HlsDownloader.download(
                            playlistUrl = task.url,
                            headers = downloader.parseHeaders(task.headersJson),
                            outputDir = segDir,
                            outputFile = outTs,
                            client = httpClient,
                            cancelled = cancelled,
                            onProgress = { bytes, done, total ->
                                val nowMs = System.currentTimeMillis()
                                val dt = (nowMs - lastAt).coerceAtLeast(1L)
                                val spd = if (bytes > lastBytes) ((bytes - lastBytes) * 1000L) / dt else 0L
                                lastBytes = bytes
                                lastAt = nowMs
                                val syntheticTotal = if (done > 0) (bytes * total) / done else -1L
                                scope.launch { app.db.downloadDao().updateProgress(task.id, bytes, syntheticTotal, spd) }
                                notifyProgress(task.id, "${task.fileName} ($done/$total)", bytes, syntheticTotal, spd)
                            },
                        ),
                    )
                }
            } else if (task.useYtDlp && YtDlpEngine.isAvailable) {
                val outDir = File(File(task.partPath).parentFile, "ytdlp").apply { mkdirs() }
                val res = YtDlpEngine.download(
                    context = this,
                    url = task.originalUrl,
                    outputDir = outDir,
                    preferredQuality = app.prefs.current().preferredQuality,
                    processId = task.id,
                    ignoreSslErrors = app.prefs.current().ytDlpIgnoreSsl,
                    onProgress = { pct, line ->
                        if (!cancelled.get()) {
                            notifyYtDlpProgress(task.id, task.fileName, pct, line)
                        }
                    },
                )
                val produced = res.getOrThrow()
                task = task.copy(fileName = produced.name, mimeType = "video/mp4", totalBytes = produced.length(), downloadedBytes = produced.length())
                app.db.downloadDao().upsert(task)
                listOf(produced)
            } else if (task.isHls || HlsDownloader.isHlsUrl(task.url)) {
                val segDir = File(File(task.partPath).parentFile, "hls_segs")
                val baseName = task.fileName
                    .removeSuffix(".m3u8")
                    .removeSuffix(".mp4")
                    .removeSuffix(".ts")
                    .ifBlank { "video" }
                val outTs = File(File(task.partPath).parentFile, "$baseName.ts")
                listOf(
                    HlsDownloader.download(
                        playlistUrl = task.url,
                        headers = downloader.parseHeaders(task.headersJson),
                        outputDir = segDir,
                        outputFile = outTs,
                        client = httpClient,
                        cancelled = cancelled,
                        onProgress = { bytes, done, total ->
                            val syntheticTotal = if (done > 0) (bytes * total) / done else -1L
                            scope.launch { app.db.downloadDao().updateProgress(task.id, bytes, syntheticTotal, 0L) }
                            notifyProgress(task.id, task.fileName, bytes, syntheticTotal, 0L)
                        },
                    ),
                )
            } else {
                listOf(
                    try {
                        downloader.download(task, cancelled) { downloaded, total, speed ->
                            app.db.downloadDao().updateProgress(task.id, downloaded, total, speed)
                            notifyProgress(task.id, task.fileName, downloaded, total, speed)
                        }
                    } catch (expired: LinkExpiredException) {
                        if (VideoExtractor.isSupportedUrl(task.originalUrl)) {
                            val reextracted = VideoExtractor.extract(task.originalUrl, httpClient)
                            val replacement = reextracted?.streams?.firstOrNull()
                            if (replacement != null) {
                                task = task.copy(url = replacement.url)
                                app.db.downloadDao().upsert(task)
                                downloader.download(task, cancelled) { downloaded, total, speed ->
                                    app.db.downloadDao().updateProgress(task.id, downloaded, total, speed)
                                    notifyProgress(task.id, task.fileName, downloaded, total, speed)
                                }
                            } else {
                                throw expired
                            }
                        } else {
                            throw expired
                        }
                    },
                )
            }

            val current = app.db.downloadDao().getById(task.id) ?: task
            val primaryFile = completedFiles.first()
            val candidateHint = if (
                completedFiles.size == 1 &&
                Aria2Engine.isAvailable &&
                primaryFile.name.isNotBlank() &&
                !FilenameSanitizer.looksLikeOpaqueId(primaryFile.name)
            ) {
                primaryFile.name
            } else {
                current.fileName
            }
            val resolvedMimeInitial = current.mimeType?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            var sanitizedName = FilenameSanitizer.resolveBestName(
                preferredName = candidateHint,
                url = current.url,
                originalUrl = current.originalUrl,
                mimeType = resolvedMimeInitial ?: current.mimeType,
            )
            var finalMime = resolvedMimeInitial ?: current.mimeType
            if (completedFiles.size == 1) {
                val dot = sanitizedName.lastIndexOf('.')
                val currentExt = if (dot > 0 && dot < sanitizedName.length - 1 && (sanitizedName.length - dot - 1) in 1..6) {
                    sanitizedName.substring(dot + 1).lowercase()
                } else {
                    ""
                }
                if (currentExt.isEmpty() || currentExt == "bin") {
                    val sniffedExt = FilenameSanitizer.sniffExtensionFromMagic(primaryFile)
                    if (!sniffedExt.isNullOrBlank()) {
                        val stem = if (currentExt == "bin") sanitizedName.substring(0, dot) else sanitizedName
                        sanitizedName = "$stem.$sniffedExt"
                        if (finalMime.isNullOrBlank() || finalMime == "application/octet-stream") {
                            finalMime = FilenameSanitizer.mimeForExtension(sniffedExt) ?: finalMime
                        }
                    }
                } else if (finalMime.isNullOrBlank() || finalMime == "application/octet-stream") {
                    finalMime = FilenameSanitizer.mimeForExtension(currentExt) ?: finalMime
                }
            }
            val finalSubDir = FetchBridgeProvider.classifySubDir(sanitizedName, finalMime)
            val pubSettings = app.prefs.current()
            var publishedUri: android.net.Uri? = null
            if (completedFiles.size == 1) {
                publishedUri = MediaPublisher.publish(
                    context = this,
                    sourceFile = primaryFile,
                    fileName = sanitizedName,
                    mimeType = finalMime,
                    subDir = finalSubDir,
                    settings = pubSettings,
                )
            } else {
                val baseDir = FilenameSanitizer.sanitize(current.fileName, current.url, null).substringBeforeLast('.')
                    .ifBlank { "Torrent_${current.id.take(6)}" }
                completedFiles.forEach { file ->
                    val uri = MediaPublisher.publish(
                        context = this,
                        sourceFile = file,
                        fileName = file.name,
                        mimeType = null,
                        subDir = "Torrents/$baseDir",
                        settings = pubSettings,
                    )
                    if (publishedUri == null) publishedUri = uri
                }
            }
            val totalFinalBytes = completedFiles.sumOf { it.length() }
            // Clean staging dir after successful MediaStore publication.
            File(task.partPath).parentFile?.deleteRecursively()
            app.db.downloadDao().upsert(
                current.copy(
                    fileName = if (completedFiles.size > 1) getString(R.string.notif_files_count_fmt, sanitizedName, completedFiles.size) else sanitizedName,
                    mimeType = finalMime,
                    subDir = if (completedFiles.size == 1) finalSubDir else current.subDir,
                    publishedUri = publishedUri?.toString(),
                    totalBytes = if (totalFinalBytes > 0L) totalFinalBytes else current.totalBytes,
                    downloadedBytes = if (totalFinalBytes > 0L) totalFinalBytes else current.downloadedBytes,
                    headersJson = "{}",
                    status = DownloadStatus.COMPLETED,
                    speedBps = 0L,
                    errorMessage = null,
                    updatedAtMs = System.currentTimeMillis(),
                ),
            )
            notifyCompleted(current.id, sanitizedName, publishedUri, finalMime)
        } catch (_: CancellationException) {
            // Pause/cancel handler updates status.
        } catch (net: NetworkLostException) {
            val latest = app.db.downloadDao().getById(task.id) ?: task
            app.db.downloadDao().upsert(
                latest.copy(
                    status = if (app.prefs.current().autoResumeOnNetwork) DownloadStatus.WAITING_NETWORK else DownloadStatus.FAILED,
                    speedBps = 0L,
                    errorMessage = net.message,
                    updatedAtMs = System.currentTimeMillis(),
                ),
            )
            if (app.prefs.current().autoResumeOnNetwork) notifyWaiting(latest)
        } catch (t: Throwable) {
            val latest = app.db.downloadDao().getById(task.id) ?: task
            app.db.downloadDao().upsert(
                latest.copy(
                    status = DownloadStatus.FAILED,
                    speedBps = 0L,
                    errorMessage = t.message ?: getString(R.string.task_download_error),
                    updatedAtMs = System.currentTimeMillis(),
                ),
            )
        } finally {
            if (currentJob != null) {
                activeJobs.remove(task.id, currentJob)
            } else {
                activeJobs.remove(task.id)
            }
            cancelFlags.remove(task.id, cancelled)
            lastNotifMs.remove(task.id)
            if (fgOwnerTaskId == task.id) fgOwnerTaskId = null
            scheduleQueue()
        }
    }

    private fun resolveProgressNotifId(taskId: String): Int {
        val owner = fgOwnerTaskId
        if (owner == null || owner == taskId || !activeJobs.containsKey(owner)) {
            fgOwnerTaskId = taskId
            notifManager.cancel(taskId.hashCode())
            return FG_NOTIF_ID
        }
        return taskId.hashCode()
    }

    private fun notifyProgress(id: String, name: String, downloaded: Long, total: Long, speedBps: Long) {
        if (id in canceledIds || cancelFlags[id]?.get() == true) return
        val now = System.currentTimeMillis()
        val prev = lastNotifMs[id] ?: 0L
        if (now - prev < 250L) return
        lastNotifMs[id] = now

        val cleanName = if (name.contains(" (") && (name.contains("п") || name.contains("сиды") || name.contains("seeds") || name.contains("Проверка") || name.contains("Checking"))) {
            DisplayFormatters.humanize(name.substringBeforeLast(" (")).title + " (${name.substringAfterLast(" (")}"
        } else {
            DisplayFormatters.humanize(name).title
        }
        val percent = if (total > 0L) ((downloaded * 100L) / total).toInt().coerceIn(0, 100) else -1
        val speedText = if (speedBps > 0L) " • ${DisplayFormatters.formatSpeed(speedBps)}" else ""
        val eta = DisplayFormatters.formatEta(downloaded, total, speedBps)?.let { " • ~$it" }.orEmpty()
        val sizeText = if (total > 0L) {
            getString(R.string.notif_progress_of_fmt, DisplayFormatters.formatBytes(downloaded), DisplayFormatters.formatBytes(total), speedText, eta)
        } else {
            "${DisplayFormatters.formatBytes(downloaded)}$speedText"
        }

        val pausePi = actionPendingIntent(id, ACTION_PAUSE_TASK, 1)
        val cancelPi = actionPendingIntent(id, ACTION_CANCEL_TASK, 2, deleteFiles = true)

        val notif = NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notif_fetch)
            .setColor(0xFF38BDF8.toInt())
            .setContentTitle(cleanName)
            .setContentText(sizeText)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(100, if (percent >= 0) percent else 0, percent < 0)
            .addAction(0, getString(R.string.btn_pause), pausePi)
            .addAction(0, getString(R.string.btn_cancel), cancelPi)
            .build()
        notifManager.notify(resolveProgressNotifId(id), notif)
    }

    private fun notifyYtDlpProgress(id: String, name: String, percent: Float, line: String) {
        if (id in canceledIds || cancelFlags[id]?.get() == true) return
        val now = System.currentTimeMillis()
        val prev = lastNotifMs[id] ?: 0L
        if (now - prev < 250L) return
        lastNotifMs[id] = now

        val pct = percent.toInt().coerceIn(0, 100)
        val pausePi = actionPendingIntent(id, ACTION_PAUSE_TASK, 1)
        val cancelPi = actionPendingIntent(id, ACTION_CANCEL_TASK, 2, deleteFiles = true)
        val notif = NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notif_fetch)
            .setColor(0xFF38BDF8.toInt())
            .setContentTitle(DisplayFormatters.humanize(name).title)
            .setContentText(line.take(80).ifBlank { "$pct%" })
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(100, pct, percent <= 0f)
            .addAction(0, getString(R.string.btn_pause), pausePi)
            .addAction(0, getString(R.string.btn_cancel), cancelPi)
            .build()
        notifManager.notify(resolveProgressNotifId(id), notif)
    }

    private fun taskNotifId(taskId: String): Int =
        taskId.hashCode().let { if (it == FG_NOTIF_ID) it + 1 else it }

    private fun notifyWaiting(task: DownloadTaskEntity) {
        val forcePi = actionPendingIntent(task.id, ACTION_FORCE_START, 4)
        val cleanName = DisplayFormatters.humanize(task.fileName, task.url, task.mimeType).title
        val notif = NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notif_fetch)
            .setColor(0xFFFBBF24.toInt())
            .setContentTitle(getString(R.string.notif_wait_net_fmt, cleanName))
            .setContentText(getString(R.string.notif_wait_net_sub))
            .setContentIntent(openAppIntent())
            .setSilent(true)
            .addAction(0, getString(R.string.notif_download_now), forcePi)
            .build()
        notifManager.notify(taskNotifId(task.id), notif)
    }

    private fun notifyPaused(task: DownloadTaskEntity, targetNotifId: Int = taskNotifId(task.id)) {
        val resumePi = actionPendingIntent(task.id, ACTION_RESUME_TASK, 5)
        val cancelPi = actionPendingIntent(task.id, ACTION_CANCEL_TASK, 2, deleteFiles = true)
        val cleanName = DisplayFormatters.humanize(task.fileName, task.url, task.mimeType).title
        val progressText = if (task.totalBytes > 0L) {
            getString(R.string.notif_progress_of_fmt, DisplayFormatters.formatBytes(task.downloadedBytes), DisplayFormatters.formatBytes(task.totalBytes), "", "")
        } else {
            DisplayFormatters.formatBytes(task.downloadedBytes)
        }
        val notif = NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notif_fetch)
            .setColor(0xFF94A3B8.toInt())
            .setContentTitle(getString(R.string.notif_paused_fmt, cleanName))
            .setContentText(progressText)
            .setContentIntent(openAppIntent())
            .setOngoing(false)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .addAction(0, getString(R.string.btn_resume), resumePi)
            .addAction(0, getString(R.string.btn_cancel), cancelPi)
            .build()
        notifManager.notify(targetNotifId, notif)
    }

    private fun resolveMimeType(fileName: String, rawMime: String?): String {
        if (fileName.endsWith(".apk", ignoreCase = true)) {
            return "application/vnd.android.package-archive"
        }
        val clean = rawMime?.trim()?.takeIf { it.isNotEmpty() && it != "application/octet-stream" }
        if (clean != null) return clean
        val ext = fileName.substringAfterLast('.', "").lowercase()
        if (ext.isNotEmpty()) {
            android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        }
        return "*/*"
    }

    private fun notifyCompleted(
        id: String,
        name: String,
        publishedUri: android.net.Uri? = null,
        mimeType: String? = null,
    ) {
        val cleanName = DisplayFormatters.humanize(name).title
        val resolvedMime = resolveMimeType(name, mimeType)
        val openPi = if (publishedUri != null) {
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(publishedUri, resolvedMime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            PendingIntent.getActivity(
                this,
                (id.hashCode() * 31) + 11,
                viewIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        } else {
            openAppIntent()
        }
        val sharePi = if (publishedUri != null) {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = resolvedMime
                putExtra(Intent.EXTRA_STREAM, publishedUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, getString(R.string.btn_share)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            PendingIntent.getActivity(
                this,
                (id.hashCode() * 31) + 12,
                chooser,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        } else {
            null
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_notif_fetch)
            .setColor(0xFF34D399.toInt())
            .setContentTitle(getString(R.string.notif_done))
            .setContentText(cleanName)
            .setContentIntent(openPi)
            .setAutoCancel(true)
        if (publishedUri != null) {
            builder.addAction(0, getString(if (resolvedMime == "application/vnd.android.package-archive") R.string.btn_install else R.string.btn_open), openPi)
            if (sharePi != null) {
                builder.addAction(0, getString(R.string.btn_share), sharePi)
            }
        }
        notifManager.notify(taskNotifId(id), builder.build())
    }

    private fun actionPendingIntent(
        taskId: String,
        action: String,
        salt: Int,
        deleteFiles: Boolean = false,
    ): PendingIntent {
        val intent = Intent(this, DownloadService::class.java).apply {
            this.action = action
            putExtra(EXTRA_TASK_ID, taskId)
            if (action == ACTION_CANCEL_TASK) {
                putExtra(EXTRA_DELETE_FILES, deleteFiles)
            }
        }
        return PendingIntent.getService(
            this,
            (taskId.hashCode() * 31) + salt,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun startForegroundCompat(text: String) {
        val notif = NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notif_fetch)
            .setColor(0xFF38BDF8.toInt())
            .setContentTitle("PhantomFetch")
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(FG_NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(FG_NOTIF_ID, notif)
        }
    }

    private fun stopForegroundIfIdle() {
        if (activeJobs.isEmpty() && pendingOps.get() <= 0) {
            val detach = detachFgOnIdle
            detachFgOnIdle = false
            fgOwnerTaskId = null
            if (detach) {
                stopForeground(STOP_FOREGROUND_DETACH)
            } else {
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
            stopSelf()
        }
    }

    private fun createChannels() {
        val progress = NotificationChannel(CHANNEL_PROGRESS, getString(R.string.notif_ch_active), NotificationManager.IMPORTANCE_LOW)
        val done = NotificationChannel(CHANNEL_DONE, getString(R.string.notif_ch_done), NotificationManager.IMPORTANCE_DEFAULT)
        notifManager.createNotificationChannel(progress)
        notifManager.createNotificationChannel(done)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15/16 enforces a 6h/24h quota for FOREGROUND_SERVICE_TYPE_DATA_SYNC.
        // Pause active tasks safely so Room chunk offsets survive, then exit cleanly.
        val ids = activeJobs.keys.toList()
        ids.forEach { id ->
            cancelFlags[id]?.set(true)
            activeJobs[id]?.cancel()
        }
        scope.launch {
            ids.forEach { id ->
                runCatching { app.db.downloadDao().updateStatus(id, DownloadStatus.WAITING_NETWORK) }
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onDestroy() {
        Aria2Engine.saveSession(this)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_PROCESS_QUEUE = "com.neuromaniac.phantomfetch.PROCESS_QUEUE"
        const val ACTION_RESUME_WAITING = "com.neuromaniac.phantomfetch.RESUME_WAITING"
        const val ACTION_POLICY_BLOCKED = "com.neuromaniac.phantomfetch.POLICY_BLOCKED"
        const val ACTION_PAUSE_TASK = "com.neuromaniac.phantomfetch.PAUSE_TASK"
        const val ACTION_RESUME_TASK = "com.neuromaniac.phantomfetch.RESUME_TASK"
        const val ACTION_FORCE_START = "com.neuromaniac.phantomfetch.FORCE_START"
        const val ACTION_CANCEL_TASK = "com.neuromaniac.phantomfetch.CANCEL_TASK"
        const val ACTION_PAUSE_INTERCEPT_10M = "com.neuromaniac.phantomfetch.PAUSE_INTERCEPT_10M"
        const val ACTION_PROMPT_DOWNLOAD = "com.neuromaniac.phantomfetch.PROMPT_DOWNLOAD"
        const val ACTION_DISMISS_PROMPT = "com.neuromaniac.phantomfetch.DISMISS_PROMPT"
        const val EXTRA_TASK_ID = "task_id"
        const val EXTRA_URL = "url"
        const val EXTRA_NOTIF_ID = "notif_id"
        const val EXTRA_DELETE_FILES = "delete_files"

        private const val CHANNEL_PROGRESS = "pf_progress"
        private const val CHANNEL_DONE = "pf_done"
        private const val FG_NOTIF_ID = 4201

        fun start(
            context: Context,
            action: String,
            taskId: String? = null,
            deleteFiles: Boolean = false,
        ) {
            val intent = Intent(context, DownloadService::class.java).apply {
                this.action = action
                if (taskId != null) putExtra(EXTRA_TASK_ID, taskId)
                if (action == ACTION_CANCEL_TASK) putExtra(EXTRA_DELETE_FILES, deleteFiles)
            }
            if (action == ACTION_PROCESS_QUEUE || action == ACTION_RESUME_TASK || action == ACTION_FORCE_START) {
                runCatching { ContextCompat.startForegroundService(context, intent) }
            } else {
                runCatching { context.startService(intent) }
            }
        }

        fun formatBytes(bytes: Long): String {
            if (bytes < 0L) return "—"
            val kb = bytes / 1024.0
            val mb = kb / 1024.0
            val gb = mb / 1024.0
            return when {
                gb >= 1.0 -> "%.2f GB".format(gb)
                mb >= 1.0 -> "%.1f MB".format(mb)
                kb >= 1.0 -> "%.0f KB".format(kb)
                else -> "$bytes B"
            }
        }
    }
}
