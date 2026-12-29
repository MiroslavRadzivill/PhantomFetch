package com.neuromaniac.phantomfetch.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ClearAll
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.TimerOff
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.neuromaniac.phantomfetch.PhantomFetchApp
import com.neuromaniac.phantomfetch.data.DownloadChunkEntity
import com.neuromaniac.phantomfetch.data.DownloadStatus
import com.neuromaniac.phantomfetch.data.DownloadTaskEntity
import com.neuromaniac.phantomfetch.data.FilenameSanitizer
import com.neuromaniac.phantomfetch.data.GlassLevel
import com.neuromaniac.phantomfetch.data.NetworkPolicy
import com.neuromaniac.phantomfetch.engine.AdaptiveDownloader
import com.neuromaniac.phantomfetch.engine.Aria2Engine
import com.neuromaniac.phantomfetch.engine.HlsDownloader
import com.neuromaniac.phantomfetch.engine.VideoExtractor
import com.neuromaniac.phantomfetch.engine.YtDlpEngine
import com.neuromaniac.phantomfetch.service.DownloadService
import com.neuromaniac.phantomfetch.service.FetchBridgeProvider
import com.neuromaniac.phantomfetch.service.FetchTileService
import com.neuromaniac.phantomfetch.ui.theme.AmbientGlassBackdrop
import com.neuromaniac.phantomfetch.ui.theme.FetchPalette
import com.neuromaniac.phantomfetch.ui.theme.GlassCard
import com.neuromaniac.phantomfetch.ui.theme.PhantomFetchTheme
import com.neuromaniac.phantomfetch.ui.theme.staticGlassBar
import com.neuromaniac.phantomfetch.xposed.DOWNLOAD_PROVIDER_PKG
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        val app = applicationContext as PhantomFetchApp
        val openPaste = intent?.getBooleanExtra(EXTRA_OPEN_PASTE, false) == true

        setContent {
            PhantomFetchTheme {
                MainScreen(
                    app = app,
                    initialOpenPaste = openPaste,
                    onEnqueueUrl = { rawUrl -> enqueueUrl(app, rawUrl) },
                    onPickTorrent = {
                        if (!Aria2Engine.isAvailable) {
                            Toast.makeText(this, "Для .torrent нужна сборка aria2", Toast.LENGTH_SHORT).show()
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
                    Toast.makeText(this@MainActivity, "Не удалось прочитать .torrent файл", Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            val md = java.security.MessageDigest.getInstance("SHA-256")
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
                    Toast.makeText(this@MainActivity, "Уже в очереди: ${existing.fileName}", Toast.LENGTH_SHORT).show()
                }
                return@launch
            }
            val displayName = runCatching {
                contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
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
                Toast.makeText(this@MainActivity, "Торрент добавлен в очередь", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        (applicationContext as PhantomFetchApp).xposed.refreshStatus()
    }

    private fun enqueueUrl(app: PhantomFetchApp, rawUrl: String) {
        val url = rawUrl.trim()
        val lower = url.lowercase()
        val isSpecial = lower.startsWith("magnet:") || lower.startsWith("ed2k://") || lower.startsWith("sftp://")
        if (!lower.startsWith("http://") && !lower.startsWith("https://") && !isSpecial) {
            Toast.makeText(this, "Вставь http/https/magnet/sftp/ed2k ссылку", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val existing = app.db.downloadDao().findActiveByCanonicalUrl(FetchBridgeProvider.canonicalizeUrl(url))
            if (existing != null) {
                Toast.makeText(this@MainActivity, "Уже в очереди: ${existing.fileName}", Toast.LENGTH_SHORT).show()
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
            Toast.makeText(this@MainActivity, "Добавлено в очередь", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openPublished(uriStr: String, mime: String?) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(uriStr), mime ?: "*/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(intent)
        }.onFailure {
            Toast.makeText(this, "Не удалось открыть файл", Toast.LENGTH_SHORT).show()
        }
    }

    private fun sharePublished(uriStr: String, mime: String?) {
        runCatching {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime ?: "*/*"
                putExtra(Intent.EXTRA_STREAM, Uri.parse(uriStr))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Поделиться"))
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
private fun MainScreen(
    app: PhantomFetchApp,
    initialOpenPaste: Boolean,
    onEnqueueUrl: (String) -> Unit,
    onPickTorrent: () -> Unit,
    onOpenPublished: (String, String?) -> Unit,
    onSharePublished: (String, String?) -> Unit,
    onOpenAppSettings: (String) -> Unit,
    onOpenBatterySettings: () -> Unit,
) {
    val settings by app.prefs.state.collectAsState()
    val queue by app.db.downloadDao().observeQueue().collectAsState(initial = emptyList())
    val history by app.db.downloadDao().observeHistory().collectAsState(initial = emptyList())
    val allChunks by app.db.chunkDao().observeAllChunks().collectAsState(initial = emptyList())
    val xposedStatus by app.xposed.status.collectAsState()

    val chunksByTask = remember(allChunks) { allChunks.groupBy { it.taskId } }
    val hazeState = remember { HazeState() }
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableIntStateOf(0) }
    var showAddDialog by remember { mutableStateOf(initialOpenPaste) }
    var hotSwapTarget by remember { mutableStateOf<DownloadTaskEntity?>(null) }
    var aria2Version by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        if (Aria2Engine.isAvailable) {
            aria2Version = withContext(Dispatchers.IO) { Aria2Engine.version(app) }
        }
    }

    val glass = settings.glassLevel
    val isPaused10m = settings.isInterceptPaused()
    val activeCount = queue.count { it.status == DownloadStatus.RUNNING }
    val totalSpeed = queue.sumOf { if (it.status == DownloadStatus.RUNNING) it.speedBps else 0L }

    Box(modifier = Modifier.fillMaxSize()) {
        AmbientGlassBackdrop(glassLevel = glass)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .hazeSource(state = hazeState),
        ) {
            when (selectedTab) {
                0 -> QueueTab(
                    tasks = queue,
                    chunksByTask = chunksByTask,
                    glassLevel = glass,
                    isPaused10m = isPaused10m,
                    totalSpeedBps = totalSpeed,
                    activeCount = activeCount,
                    onTogglePause10m = {
                        if (isPaused10m) app.prefs.resumeInterceptNow() else app.prefs.pauseInterceptFor10Minutes()
                        FetchTileService.requestRefresh(app)
                    },
                    onAddLink = { showAddDialog = true },
                    onPickTorrent = onPickTorrent,
                    onPause = { DownloadService.start(app, DownloadService.ACTION_PAUSE_TASK, it) },
                    onResume = { DownloadService.start(app, DownloadService.ACTION_RESUME_TASK, it) },
                    onForceStart = { DownloadService.start(app, DownloadService.ACTION_FORCE_START, it) },
                    onCancel = { DownloadService.start(app, DownloadService.ACTION_CANCEL_TASK, it) },
                    onPauseAll = {
                        queue.filter { it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED }
                            .forEach { DownloadService.start(app, DownloadService.ACTION_PAUSE_TASK, it.id) }
                    },
                    onResumeAll = {
                        queue.filter { it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.FAILED || it.status == DownloadStatus.WAITING_NETWORK }
                            .forEach { DownloadService.start(app, DownloadService.ACTION_RESUME_TASK, it.id) }
                    },
                    onClearFailed = {
                        scope.launch {
                            queue.filter { it.status == DownloadStatus.FAILED }.forEach {
                                DownloadService.start(app, DownloadService.ACTION_CANCEL_TASK, it.id)
                            }
                        }
                    },
                    onHotSwap = { hotSwapTarget = it },
                )
                1 -> HistoryTab(
                    items = history,
                    glassLevel = glass,
                    onOpen = onOpenPublished,
                    onShare = onSharePublished,
                    onRedownload = { task ->
                        onEnqueueUrl(task.originalUrl)
                        selectedTab = 0
                    },
                    onDelete = { task ->
                        scope.launch { app.db.downloadDao().deleteById(task.id) }
                    },
                    onClearAll = {
                        scope.launch { history.forEach { app.db.downloadDao().deleteById(it.id) } }
                    },
                    onAddLink = { showAddDialog = true },
                    onPickTorrent = onPickTorrent,
                )
                2 -> SettingsAndStatusTab(
                    app = app,
                    glassLevel = glass,
                    aria2Version = aria2Version,
                    onRefreshAria2 = {
                        scope.launch {
                            aria2Version = withContext(Dispatchers.IO) {
                                Aria2Engine.ensureReady(app, settings.maxThreadsPerFile)
                                Aria2Engine.version(app)
                            }
                        }
                    },
                    xposedStatus = xposedStatus,
                    onOpenAppSettings = onOpenAppSettings,
                    onOpenBatterySettings = onOpenBatterySettings,
                )
            }
        }

        // Static Glass Top Bar.
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .staticGlassBar(hazeState, glass)
                .statusBarsPadding()
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "PhantomFetch",
                        color = FetchPalette.TextPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (Aria2Engine.isAvailable) {
                        val ok = aria2Version != null
                        StatusBadgePill(
                            label = if (ok) "aria2 $aria2Version" else "aria2 off",
                            color = if (ok) FetchPalette.AccentEmerald else FetchPalette.AccentRose,
                        )
                    } else if (YtDlpEngine.isAvailable) {
                        StatusBadgePill(label = "full", color = FetchPalette.AccentViolet)
                    }
                }
                Text(
                    text = when {
                        totalSpeed > 0L -> "Качается: $activeCount • ${DownloadService.formatBytes(totalSpeed)}/с"
                        !settings.interceptEnabled -> "Перехват выключен"
                        isPaused10m -> "Перехват на паузе"
                        xposedStatus.downloadProviderInScope -> "Перехват DownloadManager активен"
                        else -> "Режим ссылок, Magnet и Поделиться"
                    },
                    color = if (totalSpeed > 0L) FetchPalette.AccentCyan else FetchPalette.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (selectedTab != 2) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (Aria2Engine.isAvailable) {
                        IconButton(onClick = onPickTorrent) {
                            Icon(
                                Icons.Rounded.FolderOpen,
                                contentDescription = "Открыть .torrent",
                                tint = FetchPalette.TextSecondary,
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(FetchPalette.AccentCyan.copy(alpha = 0.18f))
                            .clickable { showAddDialog = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.Add,
                            contentDescription = "Добавить ссылку",
                            tint = FetchPalette.AccentCyan,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }

        // Static Glass Bottom Navigation Bar (3 clear tabs).
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .staticGlassBar(hazeState, glass)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            val qLabel = if (queue.isNotEmpty()) "Загрузки (${queue.size})" else "Загрузки"
            val hLabel = if (history.isNotEmpty()) "История (${history.size})" else "История"
            GlassNavItem(qLabel, Icons.Rounded.Download, selectedTab == 0) { selectedTab = 0 }
            GlassNavItem(hLabel, Icons.Rounded.History, selectedTab == 1) { selectedTab = 1 }
            GlassNavItem("Настройки", Icons.Rounded.Settings, selectedTab == 2) { selectedTab = 2 }
        }
    }

    if (showAddDialog) {
        AddUrlDialog(
            context = app,
            onDismiss = { showAddDialog = false },
            onSubmit = { url ->
                showAddDialog = false
                onEnqueueUrl(url)
                selectedTab = 0
            },
        )
    }

    hotSwapTarget?.let { target ->
        HotSwapUrlDialog(
            task = target,
            app = app,
            onDismiss = { hotSwapTarget = null },
        )
    }
}

@Composable
private fun StatusBadgePill(label: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(color.copy(alpha = 0.16f))
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(label, color = color, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun GlassNavItem(label: String, icon: ImageVector, selected: Boolean, onClick: () -> Unit) {
    val tint = if (selected) FetchPalette.AccentCyan else FetchPalette.TextSecondary
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) FetchPalette.AccentCyan.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(2.dp))
        Text(label, color = tint, fontSize = 11.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
    }
}

@Composable
private fun QueueTab(
    tasks: List<DownloadTaskEntity>,
    chunksByTask: Map<String, List<DownloadChunkEntity>>,
    glassLevel: GlassLevel,
    isPaused10m: Boolean,
    totalSpeedBps: Long,
    activeCount: Int,
    onTogglePause10m: () -> Unit,
    onAddLink: () -> Unit,
    onPickTorrent: () -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onForceStart: (String) -> Unit,
    onCancel: (String) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onClearFailed: () -> Unit,
    onHotSwap: (DownloadTaskEntity) -> Unit,
) {
    val hasFailed = tasks.any { it.status == DownloadStatus.FAILED }
    val hasPaused = tasks.any { it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.WAITING_NETWORK || it.status == DownloadStatus.FAILED }
    val hasActive = tasks.any { it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.QUEUED }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 112.dp, bottom = 104.dp, start = 16.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = isPaused10m,
                    onClick = onTogglePause10m,
                    leadingIcon = { Icon(Icons.Rounded.TimerOff, null, modifier = Modifier.size(16.dp)) },
                    label = { Text(if (isPaused10m) "Пауза перехвата (вкл.)" else "Пауза перехвата 10м") },
                )
                if (hasActive) {
                    FilterChip(
                        selected = false,
                        onClick = onPauseAll,
                        leadingIcon = { Icon(Icons.Rounded.Pause, null, modifier = Modifier.size(16.dp)) },
                        label = { Text("Пауза всем") },
                    )
                }
                if (hasPaused) {
                    FilterChip(
                        selected = false,
                        onClick = onResumeAll,
                        leadingIcon = { Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(16.dp)) },
                        label = { Text("Пуск всем") },
                    )
                }
                if (hasFailed) {
                    FilterChip(
                        selected = false,
                        onClick = onClearFailed,
                        leadingIcon = { Icon(Icons.Rounded.ClearAll, null, modifier = Modifier.size(16.dp)) },
                        label = { Text("Убрать ошибки") },
                    )
                }
            }
        }
        if (activeCount > 0) {
            item {
                GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Активных загрузок: $activeCount", color = FetchPalette.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Text(
                            "${DownloadService.formatBytes(totalSpeedBps)}/с",
                            color = FetchPalette.AccentCyan,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
        if (tasks.isEmpty()) {
            item {
                EmptyStateCard(
                    glassLevel = glassLevel,
                    icon = Icons.Rounded.Download,
                    title = "Активных загрузок нет",
                    subtitle = "Вставь прямую ссылку, magnet или выбери .torrent.\nЗагрузки из 4PDA и приложений с DownloadManager перехватываются сами.",
                    onAddLink = onAddLink,
                    onPickTorrent = onPickTorrent,
                )
            }
        }
        items(tasks, key = { it.id }) { task ->
            QueueCard(
                task = task,
                chunks = chunksByTask[task.id].orEmpty(),
                glassLevel = glassLevel,
                onPause = { onPause(task.id) },
                onResume = { onResume(task.id) },
                onForceStart = { onForceStart(task.id) },
                onCancel = { onCancel(task.id) },
                onHotSwap = { onHotSwap(task) },
            )
        }
    }
}

@Composable
private fun EmptyStateCard(
    glassLevel: GlassLevel,
    icon: ImageVector,
    title: String,
    subtitle: String,
    onAddLink: () -> Unit,
    onPickTorrent: () -> Unit,
) {
    GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(FetchPalette.AccentCyan.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, tint = FetchPalette.AccentCyan, modifier = Modifier.size(30.dp))
            }
            Spacer(Modifier.height(14.dp))
            Text(title, color = FetchPalette.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Spacer(Modifier.height(6.dp))
            Text(subtitle, color = FetchPalette.TextSecondary, fontSize = 13.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = onAddLink,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = FetchPalette.AccentCyan, contentColor = Color(0xFF06131C)),
                ) {
                    Icon(Icons.Rounded.Add, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Ссылка", maxLines = 1, softWrap = false)
                }
                if (Aria2Engine.isAvailable) {
                    OutlinedButton(
                        onClick = onPickTorrent,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Icon(Icons.Rounded.FolderOpen, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(".torrent", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

private fun protocolLabel(url: String): String {
    val l = url.trim().lowercase()
    return when {
        l.startsWith("magnet:") -> "MAGNET"
        l.endsWith(".torrent") || l.contains(".torrent?") || l.startsWith("file://") -> "TORRENT"
        l.startsWith("sftp://") -> "SFTP"
        l.startsWith("ed2k://") -> "ED2K"
        l.contains(".m3u8") -> "HLS"
        l.contains(".mpd") -> "DASH"
        l.endsWith(".meta4") || l.endsWith(".metalink") -> "META4"
        else -> "HTTP"
    }
}

private fun fileIcon(fileName: String, mime: String?): Pair<ImageVector, Color> {
    val l = fileName.lowercase()
    val m = mime?.lowercase().orEmpty()
    return when {
        l.endsWith(".apk") || m.contains("package-archive") -> Icons.Rounded.Android to FetchPalette.AccentEmerald
        m.startsWith("video/") || l.endsWith(".mp4") || l.endsWith(".mkv") || l.endsWith(".webm") -> Icons.Rounded.VideoFile to FetchPalette.AccentViolet
        m.startsWith("audio/") || l.endsWith(".mp3") || l.endsWith(".m4a") || l.endsWith(".flac") -> Icons.Rounded.AudioFile to FetchPalette.AccentAmber
        l.endsWith(".zip") || l.endsWith(".7z") || l.endsWith(".rar") || l.endsWith(".tar") || l.endsWith(".gz") -> Icons.Rounded.Archive to FetchPalette.AccentCyan
        l.endsWith(".torrent") || m.contains("bittorrent") -> Icons.Rounded.FolderOpen to FetchPalette.AccentCyan
        else -> Icons.Rounded.InsertDriveFile to FetchPalette.TextSecondary
    }
}

private fun formatEta(downloaded: Long, total: Long, speedBps: Long): String? {
    if (total <= 0L || speedBps <= 0L || downloaded >= total) return null
    val sec = ((total - downloaded) / speedBps).coerceAtLeast(1L)
    return when {
        sec < 60L -> "${sec}с"
        sec < 600L -> "${sec / 60L}м ${sec % 60L}с"
        sec < 3600L -> "${sec / 60L}м"
        else -> "${sec / 3600L}ч ${(sec % 3600L) / 60L}м"
    }
}

private fun formatTimestamp(ms: Long): String =
    SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault()).format(Date(ms))

@Composable
private fun QueueCard(
    task: DownloadTaskEntity,
    chunks: List<DownloadChunkEntity>,
    glassLevel: GlassLevel,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onForceStart: () -> Unit,
    onCancel: () -> Unit,
    onHotSwap: () -> Unit,
) {
    val pct = if (task.totalBytes > 0L) (task.downloadedBytes.toFloat() / task.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
    val statusColor = when (task.status) {
        DownloadStatus.RUNNING -> FetchPalette.AccentCyan
        DownloadStatus.WAITING_NETWORK -> FetchPalette.AccentAmber
        DownloadStatus.FAILED -> FetchPalette.AccentRose
        DownloadStatus.PAUSED -> FetchPalette.TextSecondary
        else -> FetchPalette.AccentViolet
    }
    val statusText = when (task.status) {
        DownloadStatus.RUNNING -> "Качается"
        DownloadStatus.QUEUED -> "В очереди"
        DownloadStatus.PAUSED -> "На паузе"
        DownloadStatus.WAITING_NETWORK -> "Ждёт сеть"
        DownloadStatus.FAILED -> task.errorMessage ?: "Ошибка"
        DownloadStatus.COMPLETED -> "Готово"
    }
    val (fIcon, fColor) = remember(task.fileName, task.mimeType) { fileIcon(task.fileName, task.mimeType) }
    val proto = remember(task.url) { protocolLabel(task.url) }
    val eta = formatEta(task.downloadedBytes, task.totalBytes, task.speedBps)

    val context = LocalContext.current
    var expandError by remember { mutableStateOf(false) }

    GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(fColor.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(fIcon, null, tint = fColor, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = task.fileName,
                        color = FetchPalette.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        StatusBadgePill(label = proto, color = statusColor)
                        task.sourcePackage?.takeIf { it.isNotBlank() }?.let { pkg ->
                            Text(
                                pkg.substringAfterLast('.'),
                                color = FetchPalette.TextSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                            )
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (task.totalBytes > 0L) "${(pct * 100).toInt()}%" else "—",
                    color = statusColor,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                )
            }
            Spacer(Modifier.height(10.dp))
            SegmentedChunkBar(chunks = chunks, fallbackProgress = pct, activeColor = statusColor)
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(enabled = task.status == DownloadStatus.FAILED) { expandError = !expandError },
                ) {
                    val sizeLine = buildString {
                        append(DownloadService.formatBytes(task.downloadedBytes))
                        if (task.totalBytes > 0L) append(" / ${DownloadService.formatBytes(task.totalBytes)}")
                        if (task.speedBps > 0L) append(" • ${DownloadService.formatBytes(task.speedBps)}/с")
                        if (eta != null) append(" • ~$eta")
                    }
                    Text(
                        text = sizeLine,
                        color = FetchPalette.TextSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                    )
                    Text(
                        statusText,
                        color = statusColor,
                        fontSize = 11.sp,
                        maxLines = if (expandError) 12 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (task.status == DownloadStatus.FAILED) {
                        Spacer(Modifier.height(4.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clickable {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("error", statusText))
                                Toast.makeText(context, "Ошибка скопирована", Toast.LENGTH_SHORT).show()
                            },
                        ) {
                            Icon(Icons.Rounded.ContentCopy, "Скопировать ошибку", tint = FetchPalette.AccentCyan, modifier = Modifier.size(13.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Скопировать ошибку", color = FetchPalette.AccentCyan, fontSize = 11.sp)
                        }
                    }
                }
                Row {
                    when (task.status) {
                        DownloadStatus.RUNNING -> IconButton(onClick = onPause) {
                            Icon(Icons.Rounded.Pause, "Пауза", tint = FetchPalette.TextPrimary)
                        }
                        DownloadStatus.WAITING_NETWORK -> IconButton(onClick = onForceStart) {
                            Icon(Icons.Rounded.PlayArrow, "Скачать сейчас", tint = FetchPalette.AccentAmber)
                        }
                        DownloadStatus.FAILED -> {
                            IconButton(onClick = onHotSwap) {
                                Icon(Icons.Rounded.Link, "Подставить ссылку", tint = FetchPalette.AccentCyan)
                            }
                            IconButton(onClick = onResume) {
                                Icon(Icons.Rounded.Refresh, "Повторить", tint = FetchPalette.TextPrimary)
                            }
                        }
                        else -> IconButton(onClick = onResume) {
                            Icon(Icons.Rounded.PlayArrow, "Продолжить", tint = FetchPalette.AccentCyan)
                        }
                    }
                    IconButton(onClick = onCancel) {
                        Icon(Icons.Rounded.Close, "Отмена", tint = FetchPalette.TextSecondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun SegmentedChunkBar(
    chunks: List<DownloadChunkEntity>,
    fallbackProgress: Float,
    activeColor: Color,
) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(4.dp)),
    ) {
        val track = Color(0x26FFFFFF)
        drawRoundRect(track, Offset.Zero, size, CornerRadius(4.dp.toPx(), 4.dp.toPx()))
        if (chunks.isEmpty()) {
            val fillW = size.width * fallbackProgress.coerceIn(0f, 1f)
            if (fillW > 0f) {
                drawRoundRect(activeColor, Offset.Zero, Size(fillW, size.height), CornerRadius(4.dp.toPx(), 4.dp.toPx()))
            }
        } else {
            val total = chunks.maxOf { it.endByte + 1L }.coerceAtLeast(1L).toFloat()
            for (c in chunks) {
                val startX = (c.startByte.toFloat() / total) * size.width
                val doneW = (c.downloadedBytes.toFloat() / total) * size.width
                if (doneW > 0.5f) {
                    drawRect(
                        color = if (c.done) FetchPalette.AccentEmerald else activeColor,
                        topLeft = Offset(startX, 0f),
                        size = Size((doneW - 1f).coerceAtLeast(1f), size.height),
                    )
                }
            }
        }
    }
}

@Composable
private fun HistoryTab(
    items: List<DownloadTaskEntity>,
    glassLevel: GlassLevel,
    onOpen: (String, String?) -> Unit,
    onShare: (String, String?) -> Unit,
    onRedownload: (DownloadTaskEntity) -> Unit,
    onDelete: (DownloadTaskEntity) -> Unit,
    onClearAll: () -> Unit,
    onAddLink: () -> Unit,
    onPickTorrent: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("Все") }
    var confirmClear by remember { mutableStateOf(false) }

    val categories = listOf("Все", "APK", "Video", "Archives", "Torrents", "Other")
    val categoryLabels = mapOf(
        "Все" to "Все",
        "APK" to "APK",
        "Video" to "Видео",
        "Archives" to "Архивы",
        "Torrents" to "Торренты",
        "Other" to "Прочее",
    )
    val filtered = remember(items, query, category) {
        items.filter { task ->
            val matchCat = category == "Все" || task.subDir.startsWith(category, ignoreCase = true)
            val q = query.trim().lowercase()
            val matchQ = q.isEmpty() ||
                task.fileName.lowercase().contains(q) ||
                task.sourcePackage?.lowercase()?.contains(q) == true ||
                task.originalUrl.lowercase().contains(q)
            matchCat && matchQ
        }
    }
    val totalBytes = remember(filtered) {
        filtered.sumOf { it.totalBytes.takeIf { b -> b > 0L } ?: it.downloadedBytes }
    }
    val chipColors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = FetchPalette.AccentCyan.copy(alpha = 0.22f),
        selectedLabelColor = FetchPalette.AccentCyan,
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 112.dp, bottom = 104.dp, start = 16.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (items.isNotEmpty()) {
            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Поиск по имени или приложению") },
                    leadingIcon = { Icon(Icons.Rounded.Search, null, tint = FetchPalette.TextSecondary) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Rounded.Close, "Очистить", tint = FetchPalette.TextSecondary)
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    categories.forEach { cat ->
                        FilterChip(
                            selected = category == cat,
                            onClick = { category = cat },
                            colors = chipColors,
                            label = { Text(categoryLabels[cat] ?: cat) },
                        )
                    }
                }
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "${filtered.size} файлов • ${DownloadService.formatBytes(totalBytes)}",
                        color = FetchPalette.TextSecondary,
                        fontSize = 12.sp,
                    )
                    Text(
                        "Очистить историю",
                        color = FetchPalette.AccentRose,
                        fontSize = 12.sp,
                        modifier = Modifier.clickable { confirmClear = true },
                    )
                }
            }
        }
        if (items.isEmpty()) {
            item {
                EmptyStateCard(
                    glassLevel = glassLevel,
                    icon = Icons.Rounded.History,
                    title = "История пока пуста",
                    subtitle = "Все завершённые файлы и торренты сохраняются здесь\nс быстрым открытием, отправкой и повтором.",
                    onAddLink = onAddLink,
                    onPickTorrent = onPickTorrent,
                )
            }
        } else if (filtered.isEmpty()) {
            item {
                GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Ничего не найдено по фильтру.",
                        color = FetchPalette.TextSecondary,
                        modifier = Modifier.padding(20.dp),
                    )
                }
            }
        }
        items(filtered, key = { it.id }) { task ->
            val (fIcon, fColor) = remember(task.fileName, task.mimeType) { fileIcon(task.fileName, task.mimeType) }
            GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(fColor.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(fIcon, null, tint = fColor, modifier = Modifier.size(22.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            task.fileName,
                            color = FetchPalette.TextPrimary,
                            fontWeight = FontWeight.Medium,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(2.dp))
                        val sizeStr = DownloadService.formatBytes(task.totalBytes.takeIf { it > 0 } ?: task.downloadedBytes)
                        val src = task.sourcePackage?.substringAfterLast('.')?.let { " • $it" }.orEmpty()
                        Text(
                            "$sizeStr • ${formatTimestamp(task.updatedAtMs)}$src",
                            color = FetchPalette.TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    task.publishedUri?.let { uri ->
                        IconButton(onClick = { onOpen(uri, task.mimeType) }) {
                            Icon(Icons.Rounded.OpenInNew, "Открыть", tint = FetchPalette.AccentCyan, modifier = Modifier.size(20.dp))
                        }
                        IconButton(onClick = { onShare(uri, task.mimeType) }) {
                            Icon(Icons.Rounded.Share, "Поделиться", tint = FetchPalette.TextSecondary, modifier = Modifier.size(19.dp))
                        }
                    } ?: run {
                        if (task.originalUrl.startsWith("http") || task.originalUrl.startsWith("magnet:")) {
                            IconButton(onClick = { onRedownload(task) }) {
                                Icon(Icons.Rounded.Refresh, "Скачать снова", tint = FetchPalette.AccentCyan, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                    IconButton(onClick = { onDelete(task) }) {
                        Icon(Icons.Rounded.DeleteOutline, "Удалить", tint = FetchPalette.TextSecondary, modifier = Modifier.size(19.dp))
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Очистить историю?") },
            text = { Text("Записи исчезнут из списка, сами скачанные файлы останутся в Загрузках.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmClear = false
                        onClearAll()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = FetchPalette.AccentRose),
                ) { Text("Очистить") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Отмена") } },
        )
    }
}

@Composable
private fun SettingsAndStatusTab(
    app: PhantomFetchApp,
    glassLevel: GlassLevel,
    aria2Version: String?,
    onRefreshAria2: () -> Unit,
    xposedStatus: com.neuromaniac.phantomfetch.xposed.XposedStatus,
    onOpenAppSettings: (String) -> Unit,
    onOpenBatterySettings: () -> Unit,
) {
    val cfg by app.prefs.state.collectAsState()
    val scope = rememberCoroutineScope()
    var hookEvents by remember { mutableStateOf(FetchBridgeProvider.getHookEvents(app)) }
    var scopeMsg by remember { mutableStateOf<String?>(null) }
    var sessionMsg by remember { mutableStateOf<String?>(null) }

    val chipColors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = FetchPalette.AccentCyan.copy(alpha = 0.24f),
        selectedLabelColor = FetchPalette.AccentCyan,
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 112.dp, bottom = 104.dp, start = 16.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Engine card (aria2-next or yt-dlp depending on flavor)
        if (Aria2Engine.isAvailable) {
            item {
                GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                            Text("Движок aria2-next", color = FetchPalette.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                            StatusBadgePill(
                                label = if (aria2Version != null) "Готов ($aria2Version)" else "Не запущен",
                                color = if (aria2Version != null) FetchPalette.AccentEmerald else FetchPalette.AccentRose,
                            )
                        }
                        Text(
                            "HTTP(S) • Magnet • .torrent • SFTP • eD2k • HLS • DASH • Metalink 4\nСессия и докачка сохраняются автоматически.",
                            color = FetchPalette.TextSecondary,
                            fontSize = 12.sp,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    onRefreshAria2()
                                    sessionMsg = "Проверка выполнена"
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = FetchPalette.AccentCyan, contentColor = Color(0xFF06131C)),
                            ) { Text("Проверить") }
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { Aria2Engine.saveSession(app) }
                                        sessionMsg = "Сессия сохранена"
                                    }
                                },
                            ) { Text("Сохранить сессию") }
                        }
                        sessionMsg?.let { Text(it, color = FetchPalette.AccentCyan, fontSize = 12.sp) }
                    }
                }
            }
        } else if (YtDlpEngine.isAvailable) {
            item { YtDlpSettingsCard(app = app, glassLevel = glassLevel) }
        }

        // 2. LSPosed & Hook Status
        item {
            GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("Статус перехвата", color = FetchPalette.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        TextButton(onClick = {
                            app.xposed.refreshStatus()
                            hookEvents = FetchBridgeProvider.getHookEvents(app)
                        }) { Text("Обновить") }
                    }
                    StatusCheckRow(
                        ok = xposedStatus.connected,
                        title = "Модуль LSPosed",
                        subtitle = if (xposedStatus.connected) "Подключён" else "Включи PhantomFetch в LSPosed Manager",
                    )
                    StatusCheckRow(
                        ok = xposedStatus.downloadProviderInScope,
                        title = "DownloadManager (4PDA, Grok и др.)",
                        subtitle = if (xposedStatus.downloadProviderInScope) {
                            "В скоупе ($DOWNLOAD_PROVIDER_PKG). Chrome качает сам — используй Поделиться."
                        } else {
                            "Добавь $DOWNLOAD_PROVIDER_PKG в LSPosed Scope"
                        },
                    )
                    if (!xposedStatus.downloadProviderInScope) {
                        Button(
                            onClick = {
                                app.xposed.requestDownloadProviderScope { ok, msg ->
                                    scopeMsg = if (ok) "Готово — перезапусти Загрузки" else (msg ?: "Отклонено")
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = FetchPalette.AccentCyan, contentColor = Color(0xFF06131C)),
                        ) { Text("Запросить скоуп") }
                    }
                    StatusCheckRow(
                        ok = xposedStatus.clipboardInScope,
                        title = "Подсказка из буфера (10 сек)",
                        subtitle = if (xposedStatus.clipboardInScope) "Активна" else "Опционально: нужен системный скоуп android",
                    )
                    if (!xposedStatus.clipboardInScope) {
                        OutlinedButton(
                            onClick = {
                                app.xposed.requestClipboardScope { ok, msg ->
                                    scopeMsg = if (ok) "Готово (нужна перезагрузка)" else (msg ?: "Отклонено")
                                }
                            },
                        ) { Text("Включить подсказку") }
                    }
                    scopeMsg?.let { Text(it, color = FetchPalette.AccentCyan, fontSize = 12.sp) }
                }
            }
        }

        // 3. Live Hook Event Diagnostics
        item {
            GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("Журнал хука", color = FetchPalette.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Row {
                            TextButton(onClick = { hookEvents = FetchBridgeProvider.getHookEvents(app) }) { Text("Обновить") }
                            if (hookEvents.isNotEmpty()) {
                                TextButton(onClick = {
                                    FetchBridgeProvider.clearHookEvents(app)
                                    hookEvents = emptyList()
                                }) { Text("Очистить", color = FetchPalette.AccentRose) }
                            }
                        }
                    }
                    if (hookEvents.isEmpty()) {
                        Text(
                            "Событий пока нет. Если качал в 4PDA и здесь пусто — перезапусти процесс «Загрузки» (com.android.providers.downloads) или проверь галочку в LSPosed.",
                            color = FetchPalette.TextSecondary,
                            fontSize = 12.sp,
                        )
                    } else {
                        hookEvents.forEach { ev ->
                            val c = when {
                                ev.contains("перехвачен") -> FetchPalette.AccentEmerald
                                ev.contains("таймаут") || ev.contains("ошибка") -> FetchPalette.AccentRose
                                else -> FetchPalette.TextSecondary
                            }
                            Text(ev, color = c, fontSize = 11.sp)
                        }
                    }
                }
            }
        }

        // 4. Intercept & Behavior Switches
        item {
            GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Перехват и поведение", color = FetchPalette.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    SettingSwitchRow(
                        title = "Перехватывать DownloadManager",
                        subtitle = "4PDA, Grok, Claude и другие приложения",
                        checked = cfg.interceptEnabled,
                        onCheckedChange = {
                            app.prefs.update { s -> s.copy(interceptEnabled = it) }
                            FetchTileService.requestRefresh(app)
                        },
                    )
                    SettingSwitchRow(
                        title = "Уведомление при копировании",
                        subtitle = "Тихий вопрос «Скачать?» на 10 секунд",
                        checked = cfg.clipboardPromptEnabled,
                        onCheckedChange = { app.prefs.update { s -> s.copy(clipboardPromptEnabled = it) } },
                    )
                    SettingSwitchRow(
                        title = "Автодокачка при появлении сети",
                        subtitle = "Возобновлять после обрыва Wi-Fi / LTE",
                        checked = cfg.autoResumeOnNetwork,
                        onCheckedChange = { app.prefs.update { s -> s.copy(autoResumeOnNetwork = it) } },
                    )
                    SettingSwitchRow(
                        title = "Только на зарядке",
                        subtitle = "Ждать подключения кабеля",
                        checked = cfg.onlyWhileCharging,
                        onCheckedChange = {
                            app.prefs.update { s -> s.copy(onlyWhileCharging = it) }
                            app.networkWatchdog.evaluateNow()
                        },
                    )
                }
            }
        }

        // 5. Network & Threads
        item {
            GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Сеть и потоки", color = FetchPalette.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            NetworkPolicy.ANY to "Любая",
                            NetworkPolicy.WIFI_ONLY to "Только Wi-Fi",
                            NetworkPolicy.UNMETERED to "Безлимит",
                        ).forEach { (policy, label) ->
                            FilterChip(
                                selected = cfg.networkPolicy == policy,
                                onClick = {
                                    app.prefs.update { it.copy(networkPolicy = policy) }
                                    app.networkWatchdog.evaluateNow()
                                },
                                colors = chipColors,
                                label = { Text(label) },
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("Одновременно файлов: ${cfg.maxParallelFiles}", color = FetchPalette.TextSecondary, fontSize = 13.sp)
                    Slider(
                        value = cfg.maxParallelFiles.toFloat(),
                        onValueChange = { v -> app.prefs.update { it.copy(maxParallelFiles = v.toInt()) } },
                        valueRange = 1f..4f,
                        steps = 2,
                    )
                    Text("Потоков / сегментов на файл: ${cfg.maxThreadsPerFile}", color = FetchPalette.TextSecondary, fontSize = 13.sp)
                    Slider(
                        value = cfg.maxThreadsPerFile.toFloat(),
                        onValueChange = { v -> app.prefs.update { it.copy(maxThreadsPerFile = v.toInt()) } },
                        valueRange = 1f..32f,
                        steps = 6,
                    )
                }
            }
        }

        // 6. Appearance & Background
        item {
            GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Оформление и фон", color = FetchPalette.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            GlassLevel.FULL to "Полное",
                            GlassLevel.LIGHT to "Лёгкое",
                            GlassLevel.OFF to "Без блюра",
                        ).forEach { (lvl, label) ->
                            FilterChip(
                                selected = cfg.glassLevel == lvl,
                                onClick = { app.prefs.update { it.copy(glassLevel = lvl) } },
                                colors = chipColors,
                                label = { Text(label) },
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onOpenBatterySettings, modifier = Modifier.weight(1f)) {
                            Text("Батарея", maxLines = 1)
                        }
                        OutlinedButton(onClick = { onOpenAppSettings(app.packageName) }, modifier = Modifier.weight(1f)) {
                            Text("О приложении", maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusCheckRow(ok: Boolean, title: String, subtitle: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Icon(
            imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
            contentDescription = null,
            tint = if (ok) FetchPalette.AccentEmerald else FetchPalette.AccentAmber,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = FetchPalette.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = FetchPalette.TextSecondary, fontSize = 11.sp)
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, color = FetchPalette.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = FetchPalette.TextSecondary, fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun YtDlpSettingsCard(app: PhantomFetchApp, glassLevel: GlassLevel) {
    val cfg by app.prefs.state.collectAsState()
    val scope = rememberCoroutineScope()
    var ver by remember { mutableStateOf<String?>(null) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        ver = withContext(Dispatchers.IO) { YtDlpEngine.version(app) }
    }

    GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Движок yt-dlp", color = FetchPalette.TextPrimary, fontWeight = FontWeight.SemiBold)
            Text("Версия: ${ver ?: "инициализация при первом запуске"}", color = FetchPalette.TextSecondary, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = FetchPalette.AccentCyan, contentColor = Color(0xFF06131C)),
                    onClick = {
                        busy = true
                        statusText = "Обновляю..."
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { YtDlpEngine.update(app, nightly = false) }
                            busy = false
                            statusText = res.getOrElse { "Ошибка: ${it.message}" }
                            ver = withContext(Dispatchers.IO) { YtDlpEngine.version(app) }
                        }
                    },
                ) { Text("Обновить") }
                OutlinedButton(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        statusText = "Обновляю nightly..."
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { YtDlpEngine.update(app, nightly = true) }
                            busy = false
                            statusText = res.getOrElse { "Ошибка: ${it.message}" }
                            ver = withContext(Dispatchers.IO) { YtDlpEngine.version(app) }
                        }
                    },
                ) { Text("Nightly") }
            }
            statusText?.let { Text(it, color = FetchPalette.AccentCyan, fontSize = 12.sp) }
            SettingSwitchRow(
                title = "Игнорировать ошибки SSL",
                subtitle = "Только если мешает VPN или фильтр",
                checked = cfg.ytDlpIgnoreSsl,
                onCheckedChange = { v -> app.prefs.update { it.copy(ytDlpIgnoreSsl = v) } },
            )
        }
    }
}

@Composable
private fun AddUrlDialog(context: Context, onDismiss: () -> Unit, onSubmit: (String) -> Unit) {
    val cm = remember { context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager }
    val clipText = remember {
        runCatching { cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty() }.getOrDefault("")
    }
    val clipLower = clipText.lowercase()
    val clipSupported = clipLower.startsWith("http") || clipLower.startsWith("magnet:") ||
        clipLower.startsWith("ed2k://") || clipLower.startsWith("sftp://")
    var url by remember { mutableStateOf(if (clipSupported) clipText else "") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Добавить ссылку") },
        text = {
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                placeholder = { Text("https://, magnet:?, sftp://, ed2k://") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { Button(onClick = { onSubmit(url) }) { Text("Скачать") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
private fun HotSwapUrlDialog(task: DownloadTaskEntity, app: PhantomFetchApp, onDismiss: () -> Unit) {
    var newUrl by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Подставить свежую ссылку") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Проверим Content-Length + ETag / первые 64 КБ и докачаем остаток без перезапуска.", fontSize = 12.sp, color = FetchPalette.TextSecondary)
                OutlinedTextField(
                    value = newUrl,
                    onValueChange = { newUrl = it },
                    placeholder = { Text("https://...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, color = FetchPalette.AccentRose, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && newUrl.startsWith("http"),
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        val res = withContext(Dispatchers.IO) {
                            val verifier = AdaptiveDownloader(OkHttpClient(), app.db.downloadDao(), app.db.chunkDao(), app.prefs)
                            verifier.verifyReplacementUrl(task, newUrl.trim())
                        }
                        busy = false
                        res.onSuccess { probe ->
                            app.db.downloadDao().upsert(
                                task.copy(
                                    url = probe.finalUrl,
                                    etag = probe.etag ?: task.etag,
                                    status = DownloadStatus.QUEUED,
                                    errorMessage = null,
                                ),
                            )
                            DownloadService.start(app, DownloadService.ACTION_RESUME_TASK, task.id)
                            onDismiss()
                        }.onFailure {
                            error = it.message ?: "Ссылка не подходит"
                        }
                    }
                },
            ) {
                Text(if (busy) "Проверка..." else "Проверить и докачать")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
