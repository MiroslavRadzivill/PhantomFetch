package com.neuromaniac.phantomfetch.ui

import androidx.compose.ui.res.stringResource
import com.neuromaniac.phantomfetch.R

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.neuromaniac.phantomfetch.PhantomFetchApp
import com.neuromaniac.phantomfetch.data.DownloadStatus
import com.neuromaniac.phantomfetch.data.DownloadTaskEntity
import com.neuromaniac.phantomfetch.data.FilenameSanitizer
import com.neuromaniac.phantomfetch.engine.Aria2Engine
import com.neuromaniac.phantomfetch.engine.HlsDownloader
import com.neuromaniac.phantomfetch.engine.VideoExtractor
import com.neuromaniac.phantomfetch.service.DownloadService
import com.neuromaniac.phantomfetch.service.FetchBridgeProvider
import com.neuromaniac.phantomfetch.service.FetchTileService
import com.neuromaniac.phantomfetch.ui.components.DeleteConfirmDialog
import com.neuromaniac.phantomfetch.ui.components.FloatingGlassDock
import com.neuromaniac.phantomfetch.ui.screens.AddTaskSheet
import com.neuromaniac.phantomfetch.ui.screens.DiagnosticsSheet
import com.neuromaniac.phantomfetch.ui.screens.HistoryScreen
import com.neuromaniac.phantomfetch.ui.screens.HotSwapUrlSheet
import com.neuromaniac.phantomfetch.ui.screens.QueueScreen
import com.neuromaniac.phantomfetch.ui.screens.SettingsScreen
import com.neuromaniac.phantomfetch.ui.screens.TaskDetailSheet
import com.neuromaniac.phantomfetch.ui.theme.AmbientGlassBackdrop
import com.neuromaniac.phantomfetch.ui.theme.FetchTheme
import com.neuromaniac.phantomfetch.ui.theme.PhantomFetchTheme
import com.neuromaniac.phantomfetch.ui.theme.floatingGlass
import com.neuromaniac.phantomfetch.ui.util.DisplayFormatters
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.UUID

class MainActivity : ComponentActivity() {

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    private val torrentPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            enqueueTorrentUri(applicationContext as PhantomFetchApp, uri)
        }
    }

    private val clipboardPreviewState = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        val app = applicationContext as PhantomFetchApp
        val openPaste = intent?.getBooleanExtra(EXTRA_OPEN_PASTE, false) == true

        setContent {
            val settings by app.prefs.state.collectAsState()
            PhantomFetchTheme(themeMode = settings.themeMode, accentStyle = settings.accentStyle) {
                val view = LocalView.current
                val isDark = FetchTheme.colors.isDark
                DisposableEffect(isDark) {
                    WindowCompat.getInsetsController(window, view).apply {
                        isAppearanceLightStatusBars = !isDark
                        isAppearanceLightNavigationBars = !isDark
                    }
                    onDispose {}
                }

                PhantomFetchShell(
                    app = app,
                    initialOpenPaste = openPaste,
                    clipboardPreview = clipboardPreviewState.value,
                    onEnqueueUrl = { rawUrl -> enqueueUrl(app, rawUrl) },
                    onPickTorrent = {
                        if (!Aria2Engine.isAvailable) {
                            Toast.makeText(this, getString(R.string.toast_need_aria2_torrent), Toast.LENGTH_SHORT).show()
                        } else {
                            torrentPickerLauncher.launch(arrayOf("application/x-bittorrent", "*/*"))
                        }
                    },
                    onOpenPublished = { uriStr, mime -> openPublished(uriStr, mime) },
                    onSharePublished = { uriStr, mime -> sharePublished(uriStr, mime) },
                    onOpenAppSettings = { pkg -> openSystemAppDetails(pkg) },
                    onOpenBatterySettings = { openBatterySettings() },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        (applicationContext as PhantomFetchApp).xposed.refreshStatus()
        clipboardPreviewState.value = readSupportedClipboard()
    }

    private fun readSupportedClipboard(): String? = runCatching {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
        if (DisplayFormatters.clipSupported(text)) text else null
    }.getOrNull()

    private fun enqueueTorrentUri(app: PhantomFetchApp, uri: Uri) {
        lifecycleScope.launch(Dispatchers.IO) {
            val torrentDir = File(filesDir, "torrents").apply { mkdirs() }
            val tmpFile = File(torrentDir, "${UUID.randomUUID()}.torrent.tmp")
            val ok = runCatching {
                contentResolver.openInputStream(uri)?.use { inp ->
                    tmpFile.outputStream().use { out -> inp.copyTo(out) }
                } != null && tmpFile.length() > 0L
            }.getOrDefault(false)
            if (!ok) {
                tmpFile.delete()
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@MainActivity, getString(R.string.toast_torrent_read_err), Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            val md = MessageDigest.getInstance("SHA-256")
            tmpFile.inputStream().use { inp ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            val sha256 = md.digest().joinToString("") { "%02x".format(it) }
            val localFile = File(torrentDir, "$sha256.torrent")
            if (!localFile.exists()) {
                if (!tmpFile.renameTo(localFile)) {
                    tmpFile.copyTo(localFile, overwrite = true)
                    tmpFile.delete()
                }
            } else {
                tmpFile.delete()
            }
            val canonical = "torrent:$sha256"
            val existing = app.db.downloadDao().findActiveByCanonicalUrl(canonical)
            if (existing != null) {
                withContext(Dispatchers.Main) {
                    DownloadService.start(this@MainActivity, DownloadService.ACTION_PROCESS_QUEUE)
                    Toast.makeText(this@MainActivity, getString(R.string.toast_already_queued, existing.fileName), Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            val displayName = runCatching {
                contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
                }
            }.getOrNull()
                ?: uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "torrent.torrent" }
                ?: "torrent.torrent"
            val id = UUID.randomUUID().toString()
            val stagingDir = File(getExternalFilesDir("staging"), id).apply { mkdirs() }
            app.db.downloadDao().upsert(
                DownloadTaskEntity(
                    id = id,
                    url = "file://${localFile.absolutePath}",
                    originalUrl = displayName,
                    canonicalUrl = canonical,
                    fileName = displayName,
                    mimeType = "application/x-bittorrent",
                    subDir = "Torrents",
                    partPath = File(stagingDir, "$displayName.part").absolutePath,
                    status = DownloadStatus.QUEUED,
                ),
            )
            withContext(Dispatchers.Main) {
                DownloadService.start(this@MainActivity, DownloadService.ACTION_PROCESS_QUEUE)
                Toast.makeText(this@MainActivity, getString(R.string.toast_torrent_added), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun enqueueUrl(app: PhantomFetchApp, rawUrl: String) {
        val url = rawUrl.trim()
        val lower = url.lowercase()
        val isSpecial = lower.startsWith("magnet:") || lower.startsWith("ed2k://") || lower.startsWith("sftp://")
        if (!lower.startsWith("http://") && !lower.startsWith("https://") && !isSpecial) {
            Toast.makeText(this, getString(R.string.toast_invalid_url), Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val existing = app.db.downloadDao().findActiveByCanonicalUrl(FetchBridgeProvider.canonicalizeUrl(url))
            if (existing != null) {
                Toast.makeText(this@MainActivity, getString(R.string.toast_already_queued, existing.fileName), Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (!isSpecial && (VideoExtractor.isSupportedUrl(url) || VideoExtractor.isYtDlpPlatformUrl(url))) {
                startActivity(
                    Intent(this@MainActivity, ShareActivity::class.java).apply {
                        action = Intent.ACTION_SEND
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, url)
                    },
                )
                return@launch
            }
            val fileName = FilenameSanitizer.sanitize(null, url)
            val subDir = FetchBridgeProvider.classifySubDir(fileName, null)
            val id = UUID.randomUUID().toString()
            val stagingDir = File(getExternalFilesDir("staging"), id).apply { mkdirs() }
            val task = DownloadTaskEntity(
                id = id,
                url = url,
                originalUrl = url,
                canonicalUrl = FetchBridgeProvider.canonicalizeUrl(url),
                fileName = fileName,
                subDir = subDir,
                partPath = File(stagingDir, "$fileName.part").absolutePath,
                isHls = HlsDownloader.isHlsUrl(url),
                status = DownloadStatus.QUEUED,
            )
            app.db.downloadDao().upsert(task)
            DownloadService.start(this@MainActivity, DownloadService.ACTION_PROCESS_QUEUE)
            Toast.makeText(this@MainActivity, getString(R.string.toast_added_queue), Toast.LENGTH_SHORT).show()
        }
    }

    private fun openPublished(uriStr: String, mime: String?) {
        runCatching {
            val uri = Uri.parse(uriStr)
            val resolvedMime = when {
                mime != null && mime.isNotBlank() && mime != "application/octet-stream" -> mime
                uriStr.endsWith(".apk", true) -> "application/vnd.android.package-archive"
                else -> contentResolver.getType(uri) ?: "*/*"
            }
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, resolvedMime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        }.onFailure {
            Toast.makeText(this, getString(R.string.toast_open_failed), Toast.LENGTH_SHORT).show()
        }
    }

    private fun sharePublished(uriStr: String, mime: String?) {
        runCatching {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime ?: "*/*"
                putExtra(Intent.EXTRA_STREAM, Uri.parse(uriStr))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.btn_share)))
        }
    }

    private fun openSystemAppDetails(pkg: String) {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:$pkg")
                },
            )
        }
    }

    private fun openBatterySettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }.onFailure { openSystemAppDetails(packageName) }
    }

    companion object {
        const val EXTRA_OPEN_PASTE = "open_paste"
    }
}

@Composable
private fun PhantomFetchShell(
    app: PhantomFetchApp,
    initialOpenPaste: Boolean,
    clipboardPreview: String?,
    onEnqueueUrl: (String) -> Unit,
    onPickTorrent: () -> Unit,
    onOpenPublished: (String, String?) -> Unit,
    onSharePublished: (String, String?) -> Unit,
    onOpenAppSettings: (String) -> Unit,
    onOpenBatterySettings: () -> Unit,
) {
    val c = FetchTheme.colors
    val density = LocalDensity.current
    val settings by app.prefs.state.collectAsState()
    val queue by app.db.downloadDao().observeQueue().collectAsState(initial = emptyList())
    val history by app.db.downloadDao().observeHistory().collectAsState(initial = emptyList())
    val allChunks by app.db.chunkDao().observeAllChunks().collectAsState(initial = emptyList())
    val xposedStatus by app.xposed.status.collectAsState()

    val chunksByTask = remember(allChunks) { allChunks.groupBy { it.taskId } }
    val hazeState = remember { HazeState() }
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableIntStateOf(0) }
    var showAddSheet by remember { mutableStateOf(initialOpenPaste) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var showStatusMenu by remember { mutableStateOf(false) }
    var detailTaskId by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<DownloadTaskEntity?>(null) }
    var hotSwapTarget by remember { mutableStateOf<DownloadTaskEntity?>(null) }
    var aria2Version by remember { mutableStateOf(Aria2Engine.cachedVersion()) }
    var topBarHeightDp by remember { mutableStateOf(88.dp) }

    val speedHistory = remember { mutableStateListOf<Long>() }

    val activeCount = queue.count { it.status == DownloadStatus.RUNNING }
    val totalSpeed = queue.sumOf { if (it.status == DownloadStatus.RUNNING) it.speedBps else 0L }
    val latestSpeed by androidx.compose.runtime.rememberUpdatedState(totalSpeed)
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    // Sample sparkline ONLY while UI is visible (STARTED) and a download is active.
    LaunchedEffect(activeCount, lifecycleOwner) {
        if (activeCount == 0) {
            speedHistory.clear()
            return@LaunchedEffect
        }
        lifecycleOwner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) {
                speedHistory.add(latestSpeed)
                if (speedHistory.size > 48) speedHistory.removeAt(0)
                delay(1_000L)
            }
        }
    }

    val isPaused10m = settings.isInterceptPaused()
    val statusDotColor = when {
        !settings.interceptEnabled -> c.textTertiary
        isPaused10m -> c.warning
        xposedStatus.downloadProviderInScope -> c.success
        else -> c.textTertiary
    }
    val glowAlpha by animateFloatAsState(
        targetValue = if (activeCount > 0) 0.11f else 0.0f,
        animationSpec = tween(600),
        label = "ambient_glow",
    )

    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val contentBottomPad = navBottom + 96.dp

    val detailTask = remember(detailTaskId, queue, history) {
        detailTaskId?.let { id -> queue.firstOrNull { it.id == id } ?: history.firstOrNull { it.id == id } }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AmbientGlassBackdrop(glassLevel = settings.glassLevel, activeGlowAlpha = glowAlpha)

        Box(modifier = Modifier.fillMaxSize().hazeSource(state = hazeState)) {
            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                label = "tab_content",
            ) { tab ->
                when (tab) {
                    0 -> QueueScreen(
                        tasks = queue,
                        speedHistory = speedHistory,
                        totalSpeedBps = totalSpeed,
                        activeCount = activeCount,
                        clipboardPreview = clipboardPreview,
                        topPadding = topBarHeightDp + 10.dp,
                        bottomPadding = contentBottomPad,
                        onPasteClipboard = { url ->
                            onEnqueueUrl(url)
                        },
                        onAddLink = { showAddSheet = true },
                        onPickTorrent = onPickTorrent,
                        onPause = { DownloadService.start(app, DownloadService.ACTION_PAUSE_TASK, it) },
                        onResume = { DownloadService.start(app, DownloadService.ACTION_RESUME_TASK, it) },
                        onForceStart = { DownloadService.start(app, DownloadService.ACTION_FORCE_START, it) },
                        onRequestDelete = { deleteTarget = it },
                        onOpenDetails = { detailTaskId = it.id },
                    )
                    1 -> HistoryScreen(
                        items = history,
                        topPadding = topBarHeightDp + 10.dp,
                        bottomPadding = contentBottomPad,
                        onOpen = onOpenPublished,
                        onShare = onSharePublished,
                        onRedownload = { task ->
                            onEnqueueUrl(task.originalUrl)
                            selectedTab = 0
                        },
                        onRequestDelete = { deleteTarget = it },
                        onOpenDetails = { detailTaskId = it.id },
                        onClearAllRecords = {
                            scope.launch { history.forEach { app.db.downloadDao().deleteById(it.id) } }
                        },
                    )
                    2 -> SettingsScreen(
                        app = app,
                        aria2Version = aria2Version,
                        xposedStatus = xposedStatus,
                        topPadding = topBarHeightDp + 10.dp,
                        bottomPadding = contentBottomPad,
                        onOpenDiagnostics = { showDiagnostics = true },
                        onOpenAppSettings = onOpenAppSettings,
                        onOpenBatterySettings = onOpenBatterySettings,
                    )
                }
            }
        }

        // Calm minimalist header (NO duplicate speed line, NO debug aria2 badge!)
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    topBarHeightDp = with(density) { coords.size.height.toDp() }
                }
                .background(c.canvas.copy(alpha = 0.86f))
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = when (selectedTab) {
                    0 -> stringResource(R.string.tab_downloads)
                    1 -> stringResource(R.string.tab_history)
                    else -> stringResource(R.string.tab_settings)
                },
                style = MaterialTheme.typography.headlineMedium,
                color = c.textPrimary,
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (selectedTab == 0 && queue.isNotEmpty()) {
                    val hasRunning = queue.any { it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED }
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .floatingGlass(hazeState, settings.glassLevel, CircleShape, elevation = 0.dp)
                            .clickable {
                                if (hasRunning) {
                                    queue.filter { it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED }
                                        .forEach { DownloadService.start(app, DownloadService.ACTION_PAUSE_TASK, it.id) }
                                } else {
                                    queue.filter { it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.FAILED || it.status == DownloadStatus.WAITING_NETWORK }
                                        .forEach { DownloadService.start(app, DownloadService.ACTION_RESUME_TASK, it.id) }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (hasRunning) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = stringResource(if (hasRunning) R.string.btn_pause_all else R.string.btn_resume_all),
                            tint = c.textPrimary,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }

                Box {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(c.surface)
                            .border(0.75.dp, c.hairline, CircleShape)
                            .clickable { showStatusMenu = true }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(statusDotColor),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = when {
                                !settings.interceptEnabled -> stringResource(R.string.badge_off)
                                isPaused10m -> stringResource(R.string.badge_pause)
                                xposedStatus.downloadProviderInScope -> stringResource(R.string.badge_hook)
                                else -> stringResource(R.string.badge_offline)
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = c.textSecondary,
                        )
                    }
                    DropdownMenu(
                        expanded = showStatusMenu,
                        onDismissRequest = { showStatusMenu = false },
                        containerColor = c.surfaceElevated,
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(if (isPaused10m) R.string.btn_pause_10m_resume else R.string.btn_pause_10m), color = c.textPrimary) },
                            onClick = {
                                showStatusMenu = false
                                if (isPaused10m) app.prefs.resumeInterceptNow() else app.prefs.pauseInterceptFor10Minutes()
                                FetchTileService.requestRefresh(app)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(if (settings.interceptEnabled) R.string.btn_toggle_intercept_off else R.string.btn_toggle_intercept_on), color = c.textPrimary) },
                            onClick = {
                                showStatusMenu = false
                                app.prefs.update { it.copy(interceptEnabled = !it.interceptEnabled) }
                                FetchTileService.requestRefresh(app)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.btn_diagnostics_log), color = c.accent) },
                            onClick = {
                                showStatusMenu = false
                                showDiagnostics = true
                            },
                        )
                    }
                }
            }
        }

        // Floating Liquid Glass Dock in the thumb zone
        FloatingGlassDock(
            selectedTab = selectedTab,
            queueCount = queue.size,
            historyCount = history.size,
            hazeState = hazeState,
            glassLevel = settings.glassLevel,
            onSelectTab = { selectedTab = it },
            onAddClick = { showAddSheet = true },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    if (showAddSheet) {
        AddTaskSheet(
            clipboardPreview = clipboardPreview,
            onDismiss = { showAddSheet = false },
            onSubmitUrl = { url ->
                showAddSheet = false
                onEnqueueUrl(url)
                selectedTab = 0
            },
            onPickTorrent = onPickTorrent,
        )
    }

    detailTask?.let { t ->
        TaskDetailSheet(
            app = app,
            task = t,
            chunks = chunksByTask[t.id].orEmpty(),
            speedHistory = speedHistory,
            onDismiss = { detailTaskId = null },
            onPause = { DownloadService.start(app, DownloadService.ACTION_PAUSE_TASK, t.id) },
            onResume = { DownloadService.start(app, DownloadService.ACTION_RESUME_TASK, t.id) },
            onHotSwap = {
                detailTaskId = null
                hotSwapTarget = t
            },
            onOpen = onOpenPublished,
            onShare = onSharePublished,
            onRequestDelete = {
                detailTaskId = null
                deleteTarget = t
            },
        )
    }

    deleteTarget?.let { target ->
        val isCompleted = target.status == DownloadStatus.COMPLETED
        val humanized = DisplayFormatters.humanize(target.fileName, target.url, target.mimeType)
        DeleteConfirmDialog(
            displayTitle = humanized.title,
            isCompleted = isCompleted,
            hasFiles = true,
            onDismiss = { deleteTarget = null },
            onConfirm = { deleteFiles ->
                deleteTarget = null
                if (isCompleted) {
                    scope.launch(Dispatchers.IO) {
                        if (deleteFiles) {
                            target.publishedUri?.let { uriStr ->
                                runCatching { app.contentResolver.delete(Uri.parse(uriStr), null, null) }
                            }
                            runCatching { File(target.partPath).parentFile?.deleteRecursively() }
                        }
                        app.db.downloadDao().deleteById(target.id)
                    }
                } else {
                    DownloadService.start(app, DownloadService.ACTION_CANCEL_TASK, target.id, deleteFiles = deleteFiles)
                }
            },
        )
    }

    if (showDiagnostics) {
        DiagnosticsSheet(
            app = app,
            aria2Version = aria2Version,
            xposedStatus = xposedStatus,
            onRefreshAria2 = {
                scope.launch {
                    aria2Version = withContext(Dispatchers.IO) {
                        Aria2Engine.ensureReady(app, settings.maxThreadsPerFile)
                        Aria2Engine.version(app)
                    }
                }
            },
            onDismiss = { showDiagnostics = false },
        )
    }

    hotSwapTarget?.let { target ->
        HotSwapUrlSheet(
            task = target,
            app = app,
            onDismiss = { hotSwapTarget = null },
        )
    }
}
