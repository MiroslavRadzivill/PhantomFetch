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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.TimerOff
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
import com.neuromaniac.phantomfetch.engine.HlsDownloader
import com.neuromaniac.phantomfetch.engine.VideoExtractor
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
import java.util.UUID

class MainActivity : ComponentActivity() {

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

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

    val glass = settings.glassLevel
    val isPaused10m = settings.isInterceptPaused()

    Box(modifier = Modifier.fillMaxSize()) {
        AmbientGlassBackdrop(glassLevel = glass)

        // Content behind static glass top/bottom bars.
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
                    onTogglePause10m = {
                        if (isPaused10m) app.prefs.resumeInterceptNow() else app.prefs.pauseInterceptFor10Minutes()
                        FetchTileService.requestRefresh(app)
                    },
                    onPause = { DownloadService.start(app, DownloadService.ACTION_PAUSE_TASK, it) },
                    onResume = { DownloadService.start(app, DownloadService.ACTION_RESUME_TASK, it) },
                    onForceStart = { DownloadService.start(app, DownloadService.ACTION_FORCE_START, it) },
                    onCancel = { DownloadService.start(app, DownloadService.ACTION_CANCEL_TASK, it) },
                    onHotSwap = { hotSwapTarget = it },
                )
                1 -> HistoryTab(
                    items = history,
                    glassLevel = glass,
                    onOpen = onOpenPublished,
                    onShare = onSharePublished,
                    onDelete = { task ->
                        scope.launch { app.db.downloadDao().deleteById(task.id) }
                    },
                )
                2 -> SettingsTab(
                    app = app,
                    glassLevel = glass,
                )
                3 -> StatusTab(
                    app = app,
                    glassLevel = glass,
                    xposedStatus = xposedStatus,
                    onOpenAppSettings = onOpenAppSettings,
                    onOpenBatterySettings = onOpenBatterySettings,
                )
            }
        }

        // Static Glass Top Bar (Haze 14dp only here + bottom bar).
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .staticGlassBar(hazeState, glass)
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(
                    text = "PhantomFetch",
                    color = FetchPalette.TextPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = when {
                        !settings.interceptEnabled -> "Перехват выключен"
                        isPaused10m -> "Перехват на паузе"
                        xposedStatus.downloadProviderInScope -> "Перехват включён"
                        else -> "Режим ссылок и Поделиться"
                    },
                    color = FetchPalette.TextSecondary,
                    fontSize = 12.sp,
                )
            }
            if (selectedTab == 0) {
                IconButton(onClick = { showAddDialog = true }) {
                    Icon(Icons.Rounded.Add, contentDescription = "Добавить", tint = FetchPalette.AccentCyan)
                }
            }
        }

        // Static Glass Bottom Navigation Bar.
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .staticGlassBar(hazeState, glass)
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            GlassNavItem("Очередь", Icons.Rounded.Download, selectedTab == 0) { selectedTab = 0 }
            GlassNavItem("История", Icons.Rounded.History, selectedTab == 1) { selectedTab = 1 }
            GlassNavItem("Настройки", Icons.Rounded.Settings, selectedTab == 2) { selectedTab = 2 }
            GlassNavItem("Статус", Icons.Rounded.Shield, selectedTab == 3) { selectedTab = 3 }
        }
    }

    if (showAddDialog) {
        AddUrlDialog(
            context = app,
            onDismiss = { showAddDialog = false },
            onSubmit = { url ->
                showAddDialog = false
                onEnqueueUrl(url)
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
private fun GlassNavItem(label: String, icon: ImageVector, selected: Boolean, onClick: () -> Unit) {
    val tint = if (selected) FetchPalette.AccentCyan else FetchPalette.TextSecondary
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) FetchPalette.AccentCyan.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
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
    onTogglePause10m: () -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onForceStart: (String) -> Unit,
    onCancel: (String) -> Unit,
    onHotSwap: (DownloadTaskEntity) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 124.dp, bottom = 104.dp, start = 16.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            FilterChip(
                selected = isPaused10m,
                onClick = onTogglePause10m,
                leadingIcon = { Icon(Icons.Rounded.TimerOff, null, modifier = Modifier.size(16.dp)) },
                label = {
                    Text(if (isPaused10m) "Пауза перехвата активна — возобновить" else "Пауза перехвата на 10 мин")
                },
            )
        }
        if (tasks.isEmpty()) {
            item {
                GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(Icons.Rounded.Download, null, tint = FetchPalette.AccentCyan, modifier = Modifier.size(40.dp))
                        Spacer(Modifier.height(10.dp))
                        Text("Очередь пуста", color = FetchPalette.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Скачай файл в браузере, 4PDA, Grok или поделись ссылкой на видео — задача появится здесь автоматически.",
                            color = FetchPalette.TextSecondary,
                            fontSize = 13.sp,
                        )
                    }
                }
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

    val context = LocalContext.current
    var expandError by remember { mutableStateOf(false) }

    GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = task.fileName,
                    color = FetchPalette.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (task.totalBytes > 0L) "${(pct * 100).toInt()}%" else "—",
                    color = statusColor,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                )
            }
            Spacer(Modifier.height(6.dp))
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
                    }
                    Text(sizeLine, color = FetchPalette.TextSecondary, fontSize = 12.sp)
                    Text(
                        statusText,
                        color = statusColor,
                        fontSize = 11.sp,
                        maxLines = if (expandError) 10 else 2,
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
                            Icon(
                                Icons.Rounded.ContentCopy,
                                contentDescription = "Скопировать ошибку",
                                tint = FetchPalette.AccentCyan,
                                modifier = Modifier.size(13.dp),
                            )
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
    onDelete: (DownloadTaskEntity) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 124.dp, bottom = 104.dp, start = 16.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (items.isEmpty()) {
            item {
                GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Завершённых загрузок пока нет.",
                        color = FetchPalette.TextSecondary,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            }
        }
        items(items, key = { it.id }) { task ->
            GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(FetchPalette.AccentEmerald.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.CheckCircle, null, tint = FetchPalette.AccentEmerald)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(task.fileName, color = FetchPalette.TextPrimary, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            "${DownloadService.formatBytes(task.totalBytes.takeIf { it > 0 } ?: task.downloadedBytes)} • ${task.subDir}",
                            color = FetchPalette.TextSecondary,
                            fontSize = 12.sp,
                        )
                    }
                    task.publishedUri?.let { uri ->
                        IconButton(onClick = { onOpen(uri, task.mimeType) }) {
                            Icon(Icons.Rounded.OpenInNew, "Открыть", tint = FetchPalette.AccentCyan)
                        }
                    }
                    IconButton(onClick = { onDelete(task) }) {
                        Icon(Icons.Rounded.DeleteOutline, "Удалить", tint = FetchPalette.TextSecondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTab(app: PhantomFetchApp, glassLevel: GlassLevel) {
    val cfg by app.prefs.state.collectAsState()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 124.dp, bottom = 104.dp, start = 16.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Перехват", color = FetchPalette.TextPrimary, fontWeight = FontWeight.SemiBold)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Перехватывать загрузки", color = FetchPalette.TextSecondary, fontSize = 13.sp)
                        Switch(
                            checked = cfg.interceptEnabled,
                            onCheckedChange = { enabled ->
                                app.prefs.update { it.copy(interceptEnabled = enabled) }
                                FetchTileService.requestRefresh(app)
                            },
                        )
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Качать видео сразу (лучшее)", color = FetchPalette.TextSecondary, fontSize = 13.sp)
                        Switch(
                            checked = cfg.autoDownloadBest,
                            onCheckedChange = { v -> app.prefs.update { it.copy(autoDownloadBest = v) } },
                        )
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Предлагать скачать при копировании", color = FetchPalette.TextSecondary, fontSize = 13.sp)
                        Switch(
                            checked = cfg.clipboardPromptEnabled,
                            onCheckedChange = { v -> app.prefs.update { it.copy(clipboardPromptEnabled = v) } },
                        )
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Автодокачка при появлении сети", color = FetchPalette.TextSecondary, fontSize = 13.sp)
                        Switch(
                            checked = cfg.autoResumeOnNetwork,
                            onCheckedChange = { v -> app.prefs.update { it.copy(autoResumeOnNetwork = v) } },
                        )
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Только на зарядке", color = FetchPalette.TextSecondary, fontSize = 13.sp)
                        Switch(
                            checked = cfg.onlyWhileCharging,
                            onCheckedChange = { v ->
                                app.prefs.update { it.copy(onlyWhileCharging = v) }
                                app.networkWatchdog.evaluateNow()
                            },
                        )
                    }
                }
            }
        }
        item {
            val chipColors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = FetchPalette.AccentCyan.copy(alpha = 0.24f),
                selectedLabelColor = FetchPalette.AccentCyan,
            )
            GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Сеть и потоки", color = FetchPalette.TextPrimary, fontWeight = FontWeight.SemiBold)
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
                        valueRange = 1f..3f,
                        steps = 1,
                    )
                    Text("Макс. потоков: ${cfg.maxThreadsPerFile}", color = FetchPalette.TextSecondary, fontSize = 13.sp)
                    Slider(
                        value = cfg.maxThreadsPerFile.toFloat(),
                        onValueChange = { v -> app.prefs.update { it.copy(maxThreadsPerFile = v.toInt()) } },
                        valueRange = 4f..16f,
                        steps = 2,
                    )
                }
            }
        }
        item {
            val chipColors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = FetchPalette.AccentCyan.copy(alpha = 0.24f),
                selectedLabelColor = FetchPalette.AccentCyan,
            )
            GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Оформление", color = FetchPalette.TextPrimary, fontWeight = FontWeight.SemiBold)
                    Text("Размытие панелей", color = FetchPalette.TextSecondary, fontSize = 12.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            GlassLevel.FULL to "Полное",
                            GlassLevel.LIGHT to "Лёгкое",
                            GlassLevel.OFF to "Выкл",
                        ).forEach { (lvl, label) ->
                            FilterChip(
                                selected = cfg.glassLevel == lvl,
                                onClick = { app.prefs.update { it.copy(glassLevel = lvl) } },
                                colors = chipColors,
                                label = { Text(label) },
                            )
                        }
                    }
                }
            }
        }
        item {
            YtDlpSettingsCard(app = app, glassLevel = glassLevel)
        }
    }
}

@Composable
private fun YtDlpSettingsCard(app: PhantomFetchApp, glassLevel: GlassLevel) {
    val cfg by app.prefs.state.collectAsState()
    val scope = rememberCoroutineScope()
    var ver by remember { mutableStateOf<String?>(null) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val hasYtDlp = com.neuromaniac.phantomfetch.engine.YtDlpEngine.isAvailable

    LaunchedEffect(hasYtDlp) {
        if (hasYtDlp) {
            ver = withContext(Dispatchers.IO) {
                com.neuromaniac.phantomfetch.engine.YtDlpEngine.version(app)
            }
        }
    }

    GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Движок yt-dlp", color = FetchPalette.TextPrimary, fontWeight = FontWeight.SemiBold)
            if (!hasYtDlp) {
                Text(
                    "Не встроен (установлена лёгкая версия lite). Для YouTube, Instagram и упрямых площадок ставь сборку full.",
                    color = FetchPalette.TextSecondary,
                    fontSize = 12.sp,
                )
            } else {
                Text(
                    "Версия: ${ver ?: "инициализация при первом запуске"}",
                    color = FetchPalette.TextSecondary,
                    fontSize = 13.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !busy,
                        colors = ButtonDefaults.buttonColors(containerColor = FetchPalette.AccentCyan, contentColor = Color(0xFF06131C)),
                        onClick = {
                            busy = true
                            statusText = "Обновляю..."
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    com.neuromaniac.phantomfetch.engine.YtDlpEngine.update(app, nightly = false)
                                }
                                busy = false
                                statusText = res.getOrElse { "Ошибка: ${it.message}" }
                                ver = withContext(Dispatchers.IO) { com.neuromaniac.phantomfetch.engine.YtDlpEngine.version(app) }
                            }
                        },
                    ) { Text("Обновить") }
                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            statusText = "Обновляю nightly..."
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    com.neuromaniac.phantomfetch.engine.YtDlpEngine.update(app, nightly = true)
                                }
                                busy = false
                                statusText = res.getOrElse { "Ошибка: ${it.message}" }
                                ver = withContext(Dispatchers.IO) { com.neuromaniac.phantomfetch.engine.YtDlpEngine.version(app) }
                            }
                        },
                    ) { Text("Nightly") }
                }
                statusText?.let { Text(it, color = FetchPalette.AccentCyan, fontSize = 12.sp) }
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Игнорировать ошибки SSL", color = FetchPalette.TextPrimary, fontSize = 13.sp)
                        Text(
                            "Только если мешает VPN или фильтр",
                            color = FetchPalette.TextSecondary,
                            fontSize = 11.sp,
                        )
                    }
                    Switch(
                        checked = cfg.ytDlpIgnoreSsl,
                        onCheckedChange = { v -> app.prefs.update { it.copy(ytDlpIgnoreSsl = v) } },
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusTab(
    app: PhantomFetchApp,
    glassLevel: GlassLevel,
    xposedStatus: com.neuromaniac.phantomfetch.xposed.XposedStatus,
    onOpenAppSettings: (String) -> Unit,
    onOpenBatterySettings: () -> Unit,
) {
    val scopeMsg = remember { mutableStateOf<String?>(null) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 124.dp, bottom = 104.dp, start = 16.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            StepCard(
                glassLevel = glassLevel,
                ok = xposedStatus.connected,
                title = "1. Модуль LSPosed",
                subtitle = if (xposedStatus.connected) {
                    "Подключён"
                } else {
                    "Включи PhantomFetch в LSPosed Manager."
                },
                actionLabel = "Проверить снова",
                onAction = { app.xposed.refreshStatus() },
            )
        }
        item {
            StepCard(
                glassLevel = glassLevel,
                ok = xposedStatus.downloadProviderInScope,
                title = "2. Системный перехват",
                subtitle = if (xposedStatus.downloadProviderInScope) {
                    "Активен — ловит загрузки из браузеров и приложений."
                } else {
                    "Добавь $DOWNLOAD_PROVIDER_PKG в Scope (остальные не нужны)."
                },
                actionLabel = "Запросить доступ",
                onAction = {
                    app.xposed.requestDownloadProviderScope { approved, msg ->
                        scopeMsg.value = if (approved) "Готово" else (msg ?: "Отклонено")
                    }
                },
            )
            scopeMsg.value?.let {
                Text(it, color = FetchPalette.AccentCyan, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp, top = 4.dp))
            }
        }
        item {
            StepCard(
                glassLevel = glassLevel,
                ok = xposedStatus.clipboardInScope,
                title = "3. Подсказка при копировании",
                subtitle = if (xposedStatus.clipboardInScope) {
                    "Активна — при копировании ссылки появится тихое уведомление на 10 сек."
                } else {
                    "Необязательно: разреши системный доступ для уведомления «Скачать?» из любого приложения."
                },
                actionLabel = "Включить подсказку",
                onAction = {
                    app.xposed.requestClipboardScope { approved, msg ->
                        scopeMsg.value = if (approved) "Готово (нужна перезагрузка)" else (msg ?: "Отклонено")
                    }
                },
            )
        }
        item {
            StepCard(
                glassLevel = glassLevel,
                ok = true,
                title = "4. Работа в фоне",
                subtitle = "Отключи экономию батареи и разреши автозапуск, чтобы загрузка не обрывалась при закрытии приложения.",
                actionLabel = "Настройки батареи",
                onAction = onOpenBatterySettings,
            )
        }
        item {
            OutlinedButton(
                onClick = { onOpenAppSettings(app.packageName) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Открыть настройки приложения")
            }
        }
    }
}

@Composable
private fun StepCard(
    glassLevel: GlassLevel,
    ok: Boolean,
    title: String,
    subtitle: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    GlassCard(glassLevel = glassLevel, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = if (ok) FetchPalette.AccentEmerald else FetchPalette.AccentAmber,
                )
                Spacer(Modifier.width(10.dp))
                Text(title, color = FetchPalette.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            }
            Spacer(Modifier.height(6.dp))
            Text(subtitle, color = FetchPalette.TextSecondary, fontSize = 13.sp)
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onAction,
                colors = ButtonDefaults.buttonColors(containerColor = FetchPalette.AccentCyan, contentColor = Color(0xFF06131C)),
            ) {
                Text(actionLabel)
            }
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
