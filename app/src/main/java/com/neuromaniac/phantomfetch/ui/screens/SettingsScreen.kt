package com.neuromaniac.phantomfetch.ui.screens

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neuromaniac.phantomfetch.BuildConfig
import com.neuromaniac.phantomfetch.PhantomFetchApp
import com.neuromaniac.phantomfetch.data.AccentStyle
import com.neuromaniac.phantomfetch.data.GlassLevel
import com.neuromaniac.phantomfetch.data.NetworkPolicy
import com.neuromaniac.phantomfetch.data.ThemeMode
import com.neuromaniac.phantomfetch.engine.Aria2Engine
import com.neuromaniac.phantomfetch.engine.VariantUpdater
import com.neuromaniac.phantomfetch.engine.YtDlpEngine
import com.neuromaniac.phantomfetch.service.DownloadService
import com.neuromaniac.phantomfetch.service.FetchTileService
import com.neuromaniac.phantomfetch.ui.components.GroupHairline
import com.neuromaniac.phantomfetch.ui.components.GroupedListContainer
import com.neuromaniac.phantomfetch.ui.components.GroupedNavRow
import com.neuromaniac.phantomfetch.ui.components.SectionHeader
import com.neuromaniac.phantomfetch.ui.components.SegmentedToggle
import com.neuromaniac.phantomfetch.ui.components.TinyBadge
import com.neuromaniac.phantomfetch.ui.theme.FetchTheme
import com.neuromaniac.phantomfetch.xposed.XposedStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun SettingsScreen(
    app: PhantomFetchApp,
    aria2Version: String?,
    xposedStatus: XposedStatus,
    topPadding: Dp,
    bottomPadding: Dp,
    onOpenDiagnostics: () -> Unit,
    onOpenAppSettings: (String) -> Unit,
    onOpenBatterySettings: () -> Unit,
) {
    val c = FetchTheme.colors
    val cfg by app.prefs.state.collectAsState()
    val haptic = LocalHapticFeedback.current
    val isPaused10m = cfg.isInterceptPaused()

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentVariant = remember { VariantUpdater.currentVariant() }
    val recommendedTarget = remember { VariantUpdater.recommendedYtDlpTarget() }
    var ytVersion by remember { mutableStateOf<String?>(null) }
    var ytUpdating by remember { mutableStateOf(false) }
    var ytFeedback by remember { mutableStateOf<String?>(null) }
    var downloadingUpgrade by remember { mutableStateOf(false) }
    var upgradeProgress by remember { mutableFloatStateOf(-1f) }
    var upgradeStatus by remember { mutableStateOf<String?>(null) }
    var downloadedApk by remember { mutableStateOf<File?>(null) }

    LaunchedEffect(Unit) {
        if (YtDlpEngine.isAvailable) {
            ytVersion = withContext(Dispatchers.IO) { YtDlpEngine.version(app) }
        }
    }

    val diagHealthy = xposedStatus.connected && xposedStatus.downloadProviderInScope
    val diagSummary = when {
        diagHealthy && Aria2Engine.isAvailable -> {
            if (aria2Version != null) "Всё работает • aria2 $aria2Version" else "Всё работает • aria2 спит"
        }
        diagHealthy -> "Всё работает • ${currentVariant.label}"
        !xposedStatus.connected -> "LSPosed не подключён"
        !xposedStatus.downloadProviderInScope -> "Нужен скоуп Загрузок"
        else -> "Требуется проверка"
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = topPadding, bottom = bottomPadding, start = 16.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // 1. Intercept
        item(key = "sec_intercept") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeader("ПЕРЕХВАТ")
                GroupedListContainer {
                    SwitchRow(
                        title = "Перехватывать DownloadManager",
                        subtitle = "Браузеры и любые приложения с системным загрузчиком",
                        checked = cfg.interceptEnabled,
                        onCheckedChange = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            app.prefs.update { s -> s.copy(interceptEnabled = it) }
                            FetchTileService.requestRefresh(app)
                        },
                    )
                    GroupHairline()
                    SwitchRow(
                        title = "Перехватывать Chrome",
                        subtitle = "Спрашивать перед передачей в PhantomFetch",
                        checked = cfg.chromeInterceptEnabled,
                        onCheckedChange = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            app.prefs.update { s -> s.copy(chromeInterceptEnabled = it) }
                        },
                    )
                    GroupHairline()
                    SwitchRow(
                        title = "Добавлять загрузки Chrome в историю",
                        subtitle = "Картинки, blob-видео, POST и файлы после 401/403",
                        checked = cfg.chromeAdoptEnabled,
                        onCheckedChange = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            app.prefs.update { s -> s.copy(chromeAdoptEnabled = it) }
                        },
                    )
                    GroupHairline()
                    SwitchRow(
                        title = "Пауза перехвата на 10 минут",
                        subtitle = if (isPaused10m) "Сейчас приостановлен" else "Временно отдавать файлы системе",
                        checked = isPaused10m,
                        onCheckedChange = { pause ->
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (pause) app.prefs.pauseInterceptFor10Minutes() else app.prefs.resumeInterceptNow()
                            FetchTileService.requestRefresh(app)
                        },
                    )
                    GroupHairline()
                    SwitchRow(
                        title = "Вопрос при копировании ссылки",
                        subtitle = "Тихое уведомление «Скачать?» на 10 сек",
                        checked = cfg.clipboardPromptEnabled,
                        onCheckedChange = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            app.prefs.update { s -> s.copy(clipboardPromptEnabled = it) }
                        },
                    )
                }
            }
        }

        // 2. Downloads & Network
        item(key = "sec_network") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeader("ЗАГРУЗКИ И СЕТЬ")
                GroupedListContainer {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("Разрешённая сеть", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = c.textPrimary)
                        SegmentedToggle(
                            options = listOf(
                                NetworkPolicy.ANY to "Любая",
                                NetworkPolicy.WIFI_ONLY to "Wi-Fi",
                                NetworkPolicy.UNMETERED to "Безлимит",
                            ),
                            selected = cfg.networkPolicy,
                            onSelect = { policy ->
                                app.prefs.update { it.copy(networkPolicy = policy) }
                                app.networkWatchdog.evaluateNow()
                            },
                        )
                    }
                    GroupHairline()
                    SwitchRow(
                        title = "Автодокачка при появлении сети",
                        subtitle = "Продолжать после обрыва Wi-Fi / LTE",
                        checked = cfg.autoResumeOnNetwork,
                        onCheckedChange = { app.prefs.update { s -> s.copy(autoResumeOnNetwork = it) } },
                    )
                    GroupHairline()
                    SwitchRow(
                        title = "Только на зарядке",
                        subtitle = "Ждать подключения кабеля",
                        checked = cfg.onlyWhileCharging,
                        onCheckedChange = {
                            app.prefs.update { s -> s.copy(onlyWhileCharging = it) }
                            app.networkWatchdog.evaluateNow()
                        },
                    )
                    GroupHairline()
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Файлов одновременно", style = MaterialTheme.typography.bodyMedium, color = c.textPrimary)
                            Text("${cfg.maxParallelFiles}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = c.accent)
                        }
                        Slider(
                            value = cfg.maxParallelFiles.toFloat(),
                            onValueChange = { v ->
                                val next = v.toInt().coerceIn(1, 4)
                                if (next != cfg.maxParallelFiles) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    app.prefs.update { it.copy(maxParallelFiles = next) }
                                }
                            },
                            valueRange = 1f..4f,
                            steps = 2,
                            colors = SliderDefaults.colors(
                                thumbColor = c.accent,
                                activeTrackColor = c.accent,
                                inactiveTrackColor = c.track,
                            ),
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Потоков / соединений на файл", style = MaterialTheme.typography.bodyMedium, color = c.textPrimary)
                            Text("${cfg.maxThreadsPerFile}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = c.accent)
                        }
                        Slider(
                            value = cfg.maxThreadsPerFile.toFloat(),
                            onValueChange = { v ->
                                val next = v.toInt().coerceIn(1, 32)
                                if (next != cfg.maxThreadsPerFile) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    app.prefs.update { it.copy(maxThreadsPerFile = next) }
                                }
                            },
                            valueRange = 1f..32f,
                            steps = 6,
                            colors = SliderDefaults.colors(
                                thumbColor = c.accent,
                                activeTrackColor = c.accent,
                                inactiveTrackColor = c.track,
                            ),
                        )
                    }
                }
            }
        }

        // 3. Appearance
        item(key = "sec_appearance") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeader("ВНЕШНИЙ ВИД")
                GroupedListContainer {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text("Тема", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = c.textPrimary)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            ThemePreviewTile(
                                label = "Obsidian",
                                bg = Color(0xFF0B0C10),
                                card = Color(0xFF1A1D26),
                                selected = cfg.themeMode == ThemeMode.OBSIDIAN,
                                modifier = Modifier.weight(1f),
                            ) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                app.prefs.update { it.copy(themeMode = ThemeMode.OBSIDIAN) }
                            }
                            ThemePreviewTile(
                                label = "OLED",
                                bg = Color(0xFF000000),
                                card = Color(0xFF12141A),
                                selected = cfg.themeMode == ThemeMode.OLED,
                                modifier = Modifier.weight(1f),
                            ) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                app.prefs.update { it.copy(themeMode = ThemeMode.OLED) }
                            }
                            ThemePreviewTile(
                                label = "Светлая",
                                bg = Color(0xFFF4F5F7),
                                card = Color(0xFFFFFFFF),
                                selected = cfg.themeMode == ThemeMode.LIGHT,
                                modifier = Modifier.weight(1f),
                            ) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                app.prefs.update { it.copy(themeMode = ThemeMode.LIGHT) }
                            }
                        }

                        Text("Акцент", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = c.textPrimary)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AccentSwatch(Color(0xFF38BDF8), "Лёд", cfg.accentStyle == AccentStyle.ICE) {
                                app.prefs.update { it.copy(accentStyle = AccentStyle.ICE) }
                            }
                            AccentSwatch(Color(0xFF818CF8), "Индиго", cfg.accentStyle == AccentStyle.INDIGO) {
                                app.prefs.update { it.copy(accentStyle = AccentStyle.INDIGO) }
                            }
                            AccentSwatch(Color(0xFF34D399), "Изумруд", cfg.accentStyle == AccentStyle.EMERALD) {
                                app.prefs.update { it.copy(accentStyle = AccentStyle.EMERALD) }
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                AccentSwatch(MaterialTheme.colorScheme.primary, "Система", cfg.accentStyle == AccentStyle.DYNAMIC) {
                                    app.prefs.update { it.copy(accentStyle = AccentStyle.DYNAMIC) }
                                }
                            }
                        }

                        Text("Эффект стекла (панель вкладок)", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = c.textPrimary)
                        SegmentedToggle(
                            options = listOf(
                                GlassLevel.FULL to "Полный",
                                GlassLevel.LIGHT to "Лёгкий",
                                GlassLevel.OFF to "Выкл",
                            ),
                            selected = cfg.glassLevel,
                            onSelect = { lvl -> app.prefs.update { it.copy(glassLevel = lvl) } },
                        )
                    }
                }
            }
        }

        // 4. Engine & optional yt-dlp
        item(key = "sec_engine") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeader("ДВИЖОК И YT-DLP")
                GroupedListContainer {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Текущая сборка",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = c.textPrimary,
                            )
                            TinyBadge(label = currentVariant.label, color = c.accent)
                        }
                        Text(
                            currentVariant.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = c.textSecondary,
                        )

                        if (!YtDlpEngine.isAvailable) {
                            if (downloadingUpgrade) {
                                if (upgradeProgress >= 0f) {
                                    LinearProgressIndicator(
                                        progress = { upgradeProgress.coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth(),
                                        color = c.accent,
                                    )
                                } else {
                                    LinearProgressIndicator(
                                        modifier = Modifier.fillMaxWidth(),
                                        color = c.accent,
                                    )
                                }
                            }
                            upgradeStatus?.let { msg ->
                                Text(msg, style = MaterialTheme.typography.bodySmall, color = c.accent)
                            }
                            Button(
                                enabled = !downloadingUpgrade,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.onAccent),
                                onClick = {
                                    val readyApk = downloadedApk
                                    if (readyApk != null && readyApk.exists()) {
                                        VariantUpdater.launchInstall(context, readyApk)
                                            .onSuccess { hint -> if (hint != null) upgradeStatus = hint }
                                            .onFailure { e -> upgradeStatus = e.message ?: "Ошибка запуска установщика" }
                                        return@Button
                                    }
                                    downloadingUpgrade = true
                                    upgradeProgress = -1f
                                    upgradeStatus = "Ищем ${recommendedTarget.label} в GitHub Releases..."
                                    scope.launch {
                                        val asset = VariantUpdater.fetchLatestVariantAsset(recommendedTarget).getOrElse { err ->
                                            downloadingUpgrade = false
                                            upgradeStatus = err.message ?: "Не удалось получить релиз"
                                            return@launch
                                        }
                                        upgradeStatus = "Скачиваем ${asset.variant.label} (${asset.tag})..."
                                        val dlRes = VariantUpdater.downloadAndVerify(context, asset) { done, total ->
                                            scope.launch(Dispatchers.Main) {
                                                if (total > 0L) {
                                                    upgradeProgress = done.toFloat() / total.toFloat()
                                                    upgradeStatus = "${DownloadService.formatBytes(done)} / ${DownloadService.formatBytes(total)}"
                                                } else {
                                                    upgradeStatus = DownloadService.formatBytes(done)
                                                }
                                            }
                                        }
                                        downloadingUpgrade = false
                                        dlRes.onSuccess { apk ->
                                            downloadedApk = apk
                                            upgradeProgress = 1f
                                            upgradeStatus = "SHA-256 проверен. Открываем установщик..."
                                            VariantUpdater.launchInstall(context, apk)
                                                .onSuccess { hint -> if (hint != null) upgradeStatus = hint }
                                                .onFailure { e -> upgradeStatus = e.message ?: "Ошибка запуска установщика" }
                                        }.onFailure { err ->
                                            upgradeStatus = err.message ?: "Ошибка загрузки"
                                        }
                                    }
                                },
                            ) {
                                Text(
                                    when {
                                        downloadedApk != null -> "Установить ${recommendedTarget.label}"
                                        downloadingUpgrade -> "Скачиваем..."
                                        else -> "Скачать yt-dlp (${recommendedTarget.label}, ${recommendedTarget.approxSize})"
                                    },
                                )
                            }
                            Text(
                                "Обновление ставится поверх текущей сборки с проверкой SHA-256 — история, настройки и хуки сохраняются.",
                                style = MaterialTheme.typography.bodySmall,
                                color = c.textSecondary,
                            )
                        } else {
                            Text(
                                "yt-dlp: ${ytVersion ?: "инициализация при первом запуске"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = c.textSecondary,
                            )
                            ytFeedback?.let { msg ->
                                Text(msg, style = MaterialTheme.typography.bodySmall, color = c.accent)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    enabled = !ytUpdating,
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.onAccent),
                                    onClick = {
                                        ytUpdating = true
                                        ytFeedback = "Обновляем yt-dlp (Stable)..."
                                        scope.launch {
                                            val res = withContext(Dispatchers.IO) { YtDlpEngine.update(app, nightly = false) }
                                            ytVersion = withContext(Dispatchers.IO) { YtDlpEngine.version(app) }
                                            ytUpdating = false
                                            ytFeedback = res.getOrElse { it.message ?: "Ошибка обновления" }
                                        }
                                    },
                                ) { Text(if (ytUpdating) "Обновляем..." else "Обновить yt-dlp") }
                                OutlinedButton(
                                    enabled = !ytUpdating,
                                    shape = RoundedCornerShape(12.dp),
                                    onClick = {
                                        ytUpdating = true
                                        ytFeedback = "Обновляем yt-dlp (Nightly)..."
                                        scope.launch {
                                            val res = withContext(Dispatchers.IO) { YtDlpEngine.update(app, nightly = true) }
                                            ytVersion = withContext(Dispatchers.IO) { YtDlpEngine.version(app) }
                                            ytUpdating = false
                                            ytFeedback = res.getOrElse { it.message ?: "Ошибка обновления" }
                                        }
                                    },
                                ) { Text("Nightly") }
                            }
                        }
                    }
                    if (YtDlpEngine.isAvailable) {
                        GroupHairline()
                        SwitchRow(
                            title = "Игнорировать ошибки SSL в yt-dlp",
                            subtitle = "Только если сайт не проходит проверку сертификата",
                            checked = cfg.ytDlpIgnoreSsl,
                            onCheckedChange = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                app.prefs.update { s -> s.copy(ytDlpIgnoreSsl = it) }
                            },
                        )
                    }
                }
            }
        }

        // 5. System & Diagnostics (all dev logs neatly tucked inside DiagnosticsSheet!)
        item(key = "sec_system") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeader("СИСТЕМА")
                GroupedListContainer {
                    GroupedNavRow(
                        title = "Диагностика и журнал хука",
                        subtitle = diagSummary,
                        dotColor = if (diagHealthy) c.success else c.warning,
                        onClick = onOpenDiagnostics,
                    )
                    GroupHairline()
                    GroupedNavRow(
                        title = "Батарея и работа в фоне",
                        subtitle = "Разреши «Без ограничений» для HyperOS",
                        onClick = onOpenBatterySettings,
                    )
                    GroupHairline()
                    GroupedNavRow(
                        title = "О приложении",
                        subtitle = "PhantomFetch v${BuildConfig.VERSION_NAME}",
                        trailingText = currentVariant.label,
                        onClick = { onOpenAppSettings(app.packageName) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val c = FetchTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = c.textPrimary)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = c.onAccent,
                checkedTrackColor = c.accent,
                uncheckedThumbColor = c.textSecondary,
                uncheckedTrackColor = c.track,
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

@Composable
private fun ThemePreviewTile(
    label: String,
    bg: Color,
    card: Color,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = FetchTheme.colors
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .border(
                width = if (selected) 1.5.dp else 0.75.dp,
                color = if (selected) c.accent else c.hairline,
                shape = RoundedCornerShape(14.dp),
            )
            .clickable(onClick = onClick)
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(bg)
                .padding(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(14.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(card),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .width(24.dp)
                    .height(5.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(c.accent),
            )
        }
        Spacer(Modifier.height(5.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) c.accent else c.textSecondary,
        )
    }
}

@Composable
private fun AccentSwatch(
    color: Color,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val c = FetchTheme.colors
    val haptic = LocalHapticFeedback.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(color)
                .border(
                    width = if (selected) 2.dp else 0.dp,
                    color = if (selected) c.textPrimary else Color.Transparent,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(16.dp))
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(label, fontSize = 10.sp, color = if (selected) c.textPrimary else c.textTertiary)
    }
}
