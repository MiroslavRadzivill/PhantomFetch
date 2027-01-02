package com.neuromaniac.phantomfetch.ui.screens

import androidx.compose.ui.res.stringResource
import com.neuromaniac.phantomfetch.R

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
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import com.neuromaniac.phantomfetch.BuildConfig
import com.neuromaniac.phantomfetch.PhantomFetchApp
import com.neuromaniac.phantomfetch.data.AccentStyle
import com.neuromaniac.phantomfetch.data.DownloadFolderMode
import com.neuromaniac.phantomfetch.data.GlassLevel
import com.neuromaniac.phantomfetch.data.NetworkPolicy
import com.neuromaniac.phantomfetch.data.ThemeMode
import com.neuromaniac.phantomfetch.engine.Aria2Engine
import com.neuromaniac.phantomfetch.engine.MediaPublisher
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
    var showSubdirDialog by remember { mutableStateOf(false) }
    var subdirInput by remember { mutableStateOf(cfg.customSubdir) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            val uriStr = uri.toString()
            app.prefs.update {
                it.copy(
                    folderMode = DownloadFolderMode.CUSTOM,
                    customTreeUri = uriStr,
                    customTreeLabel = MediaPublisher.decodeTreeLabel(uriStr),
                )
            }
        }
    }

    LaunchedEffect(Unit) {
        if (YtDlpEngine.isAvailable) {
            ytVersion = withContext(Dispatchers.IO) { YtDlpEngine.version(app) }
        }
    }

    val diagHealthy = xposedStatus.connected && xposedStatus.downloadProviderInScope
    val diagSummary = when {
        diagHealthy && Aria2Engine.isAvailable -> {
            if (aria2Version != null) stringResource(R.string.diag_ok_aria2_fmt, aria2Version) else stringResource(R.string.diag_ok_aria2_sleep)
        }
        diagHealthy -> stringResource(R.string.diag_ok_variant_fmt, currentVariant.label)
        !xposedStatus.connected -> stringResource(R.string.diag_lsp_disconnected)
        !xposedStatus.downloadProviderInScope -> stringResource(R.string.diag_need_dm_scope)
        else -> stringResource(R.string.diag_check_needed)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = topPadding, bottom = bottomPadding, start = 16.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // 1. Intercept
        item(key = "sec_intercept") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeader(stringResource(R.string.settings_sec_intercept))
                GroupedListContainer {
                    SwitchRow(
                        title = stringResource(R.string.settings_intercept_dm),
                        subtitle = stringResource(R.string.settings_intercept_dm_sub),
                        checked = cfg.interceptEnabled,
                        onCheckedChange = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            app.prefs.update { s -> s.copy(interceptEnabled = it) }
                            FetchTileService.requestRefresh(app)
                        },
                    )
                    GroupHairline()
                    SwitchRow(
                        title = stringResource(R.string.settings_intercept_chrome),
                        subtitle = stringResource(R.string.settings_intercept_chrome_sub),
                        checked = cfg.chromeInterceptEnabled,
                        onCheckedChange = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            app.prefs.update { s -> s.copy(chromeInterceptEnabled = it) }
                        },
                    )
                    GroupHairline()
                    SwitchRow(
                        title = stringResource(R.string.settings_chrome_adopt),
                        subtitle = stringResource(R.string.settings_chrome_adopt_sub),
                        checked = cfg.chromeAdoptEnabled,
                        onCheckedChange = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            app.prefs.update { s -> s.copy(chromeAdoptEnabled = it) }
                        },
                    )
                    GroupHairline()
                    SwitchRow(
                        title = stringResource(R.string.settings_pause_10m),
                        subtitle = stringResource(if (isPaused10m) R.string.settings_pause_active else R.string.settings_pause_sub),
                        checked = isPaused10m,
                        onCheckedChange = { pause ->
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (pause) app.prefs.pauseInterceptFor10Minutes() else app.prefs.resumeInterceptNow()
                            FetchTileService.requestRefresh(app)
                        },
                    )
                    GroupHairline()
                    SwitchRow(
                        title = stringResource(R.string.settings_clipboard),
                        subtitle = stringResource(R.string.settings_clipboard_sub),
                        checked = cfg.clipboardPromptEnabled,
                        onCheckedChange = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            app.prefs.update { s -> s.copy(clipboardPromptEnabled = it) }
                        },
                    )
                }
            }
        }

        // 1b. Save folder
        item(key = "sec_folder") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeader(stringResource(R.string.settings_save_folder))
                GroupedListContainer {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        SegmentedToggle(
                            options = listOf(
                                DownloadFolderMode.DEFAULT to stringResource(R.string.settings_folder_default),
                                DownloadFolderMode.DOWNLOADS to stringResource(R.string.settings_folder_downloads),
                                DownloadFolderMode.CUSTOM to stringResource(R.string.settings_folder_custom),
                            ),
                            selected = cfg.folderMode,
                            onSelect = { mode ->
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                app.prefs.update { it.copy(folderMode = mode) }
                            },
                        )
                        Text(
                            text = MediaPublisher.describeFolder(cfg, "…"),
                            style = MaterialTheme.typography.bodySmall,
                            color = c.accent,
                            fontWeight = FontWeight.Medium,
                        )
                        if (cfg.folderMode == DownloadFolderMode.CUSTOM) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = { folderPicker.launch(null) },
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.onAccent),
                                ) {
                                    Text(stringResource(R.string.settings_folder_pick_btn), maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = {
                                        subdirInput = cfg.customSubdir
                                        showSubdirDialog = true
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(stringResource(R.string.settings_folder_subdir_btn), color = c.textPrimary, maxLines = 1)
                                }
                            }
                            if (cfg.customTreeUri.isNotBlank()) {
                                TextButton(
                                    onClick = {
                                        app.prefs.update { it.copy(customTreeUri = "", customTreeLabel = "") }
                                    },
                                ) {
                                    Text(stringResource(R.string.settings_folder_clear_saf), color = c.textSecondary)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Downloads & Network
        item(key = "sec_network") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionHeader(stringResource(R.string.settings_sec_network))
                GroupedListContainer {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(stringResource(R.string.settings_net_policy), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = c.textPrimary)
                        SegmentedToggle(
                            options = listOf(
                                NetworkPolicy.ANY to stringResource(R.string.settings_net_any),
                                NetworkPolicy.WIFI_ONLY to "Wi-Fi",
                                NetworkPolicy.UNMETERED to stringResource(R.string.settings_net_unmetered),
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
                        title = stringResource(R.string.settings_auto_resume),
                        subtitle = stringResource(R.string.settings_auto_resume_sub),
                        checked = cfg.autoResumeOnNetwork,
                        onCheckedChange = { app.prefs.update { s -> s.copy(autoResumeOnNetwork = it) } },
                    )
                    GroupHairline()
                    SwitchRow(
                        title = stringResource(R.string.settings_charging_only),
                        subtitle = stringResource(R.string.settings_charging_only_sub),
                        checked = cfg.onlyWhileCharging,
                        onCheckedChange = {
                            app.prefs.update { s -> s.copy(onlyWhileCharging = it) }
                            app.networkWatchdog.evaluateNow()
                        },
                    )
                    GroupHairline()
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stringResource(R.string.settings_parallel_files), style = MaterialTheme.typography.bodyMedium, color = c.textPrimary)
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
                            Text(stringResource(R.string.settings_threads_per_file), style = MaterialTheme.typography.bodyMedium, color = c.textPrimary)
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
                SectionHeader(stringResource(R.string.settings_sec_appearance))
                GroupedListContainer {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(stringResource(R.string.settings_theme), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = c.textPrimary)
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
                                label = stringResource(R.string.settings_theme_light),
                                bg = Color(0xFFF4F5F7),
                                card = Color(0xFFFFFFFF),
                                selected = cfg.themeMode == ThemeMode.LIGHT,
                                modifier = Modifier.weight(1f),
                            ) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                app.prefs.update { it.copy(themeMode = ThemeMode.LIGHT) }
                            }
                        }

                        Text(stringResource(R.string.settings_accent), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = c.textPrimary)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AccentSwatch(Color(0xFF38BDF8), stringResource(R.string.settings_accent_ice), cfg.accentStyle == AccentStyle.ICE) {
                                app.prefs.update { it.copy(accentStyle = AccentStyle.ICE) }
                            }
                            AccentSwatch(Color(0xFF818CF8), stringResource(R.string.settings_accent_indigo), cfg.accentStyle == AccentStyle.INDIGO) {
                                app.prefs.update { it.copy(accentStyle = AccentStyle.INDIGO) }
                            }
                            AccentSwatch(Color(0xFF34D399), stringResource(R.string.settings_accent_emerald), cfg.accentStyle == AccentStyle.EMERALD) {
                                app.prefs.update { it.copy(accentStyle = AccentStyle.EMERALD) }
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                AccentSwatch(MaterialTheme.colorScheme.primary, stringResource(R.string.settings_accent_system), cfg.accentStyle == AccentStyle.DYNAMIC) {
                                    app.prefs.update { it.copy(accentStyle = AccentStyle.DYNAMIC) }
                                }
                            }
                        }

                        Text(stringResource(R.string.settings_glass), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = c.textPrimary)
                        SegmentedToggle(
                            options = listOf(
                                GlassLevel.FULL to stringResource(R.string.settings_glass_full),
                                GlassLevel.LIGHT to stringResource(R.string.settings_glass_light),
                                GlassLevel.OFF to stringResource(R.string.settings_glass_off),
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
                SectionHeader(stringResource(R.string.settings_sec_engine))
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
                                stringResource(R.string.settings_cur_build),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = c.textPrimary,
                            )
                            TinyBadge(label = currentVariant.label, color = c.accent)
                        }
                        Text(
                            stringResource(currentVariant.summaryResId),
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
                                            .onFailure { e -> upgradeStatus = e.message ?: context.getString(R.string.upgrade_install_err) }
                                        return@Button
                                    }
                                    downloadingUpgrade = true
                                    upgradeProgress = -1f
                                    upgradeStatus = context.getString(R.string.upgrade_searching_fmt, recommendedTarget.label)
                                    scope.launch {
                                        val asset = VariantUpdater.fetchLatestVariantAsset(recommendedTarget).getOrElse { err ->
                                            downloadingUpgrade = false
                                            upgradeStatus = err.message ?: context.getString(R.string.upgrade_release_err)
                                            return@launch
                                        }
                                        upgradeStatus = context.getString(R.string.upgrade_downloading_fmt, asset.variant.label, asset.tag)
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
                                            upgradeStatus = context.getString(R.string.upgrade_sha_ok)
                                            VariantUpdater.launchInstall(context, apk)
                                                .onSuccess { hint -> if (hint != null) upgradeStatus = hint }
                                                .onFailure { e -> upgradeStatus = e.message ?: context.getString(R.string.upgrade_install_err) }
                                        }.onFailure { err ->
                                            upgradeStatus = err.message ?: context.getString(R.string.upgrade_dl_err)
                                        }
                                    }
                                },
                            ) {
                                Text(
                                    when {
                                        downloadedApk != null -> stringResource(R.string.upgrade_btn_install_fmt, recommendedTarget.label)
                                        downloadingUpgrade -> stringResource(R.string.upgrade_btn_downloading)
                                        else -> stringResource(R.string.upgrade_btn_download_fmt, recommendedTarget.label, recommendedTarget.approxSize)
                                    },
                                )
                            }
                            Text(
                                stringResource(R.string.upgrade_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = c.textSecondary,
                            )
                        } else {
                            Text(
                                stringResource(R.string.settings_ytdlp_ver_fmt, ytVersion ?: stringResource(R.string.settings_ytdlp_lazy)),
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
                                        ytFeedback = context.getString(R.string.settings_ytdlp_updating_stable)
                                        scope.launch {
                                            val res = withContext(Dispatchers.IO) { YtDlpEngine.update(app, nightly = false) }
                                            ytVersion = withContext(Dispatchers.IO) { YtDlpEngine.version(app) }
                                            ytUpdating = false
                                            ytFeedback = res.getOrElse { it.message ?: context.getString(R.string.settings_ytdlp_update_err) }
                                        }
                                    },
                                ) { Text(stringResource(if (ytUpdating) R.string.settings_ytdlp_updating else R.string.settings_ytdlp_update_btn)) }
                                OutlinedButton(
                                    enabled = !ytUpdating,
                                    shape = RoundedCornerShape(12.dp),
                                    onClick = {
                                        ytUpdating = true
                                        ytFeedback = context.getString(R.string.settings_ytdlp_updating_nightly)
                                        scope.launch {
                                            val res = withContext(Dispatchers.IO) { YtDlpEngine.update(app, nightly = true) }
                                            ytVersion = withContext(Dispatchers.IO) { YtDlpEngine.version(app) }
                                            ytUpdating = false
                                            ytFeedback = res.getOrElse { it.message ?: context.getString(R.string.settings_ytdlp_update_err) }
                                        }
                                    },
                                ) { Text("Nightly") }
                            }
                        }
                    }
                    if (YtDlpEngine.isAvailable) {
                        GroupHairline()
                        SwitchRow(
                            title = stringResource(R.string.settings_ytdlp_ignore_ssl),
                            subtitle = stringResource(R.string.settings_ytdlp_ignore_ssl_sub),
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
                SectionHeader(stringResource(R.string.settings_sec_system))
                GroupedListContainer {
                    GroupedNavRow(
                        title = stringResource(R.string.settings_diagnostics),
                        subtitle = diagSummary,
                        dotColor = if (diagHealthy) c.success else c.warning,
                        onClick = onOpenDiagnostics,
                    )
                    GroupHairline()
                    GroupedNavRow(
                        title = stringResource(R.string.settings_battery),
                        subtitle = stringResource(R.string.settings_battery_sub),
                        onClick = onOpenBatterySettings,
                    )
                    GroupHairline()
                    GroupedNavRow(
                        title = stringResource(R.string.settings_about),
                        subtitle = "PhantomFetch v${BuildConfig.VERSION_NAME}",
                        trailingText = currentVariant.label,
                        onClick = { onOpenAppSettings(app.packageName) },
                    )
                }
            }
        }
    }

    if (showSubdirDialog) {
        AlertDialog(
            onDismissRequest = { showSubdirDialog = false },
            containerColor = c.surfaceElevated,
            title = {
                Text(stringResource(R.string.settings_folder_dialog_title), color = c.textPrimary)
            },
            text = {
                OutlinedTextField(
                    value = subdirInput,
                    onValueChange = { subdirInput = it },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.settings_folder_subdir_hint)) },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val clean = MediaPublisher.sanitizeCustomSubdir(subdirInput)
                        app.prefs.update {
                            it.copy(
                                folderMode = DownloadFolderMode.CUSTOM,
                                customSubdir = clean,
                                customTreeUri = "",
                                customTreeLabel = "",
                            )
                        }
                        showSubdirDialog = false
                    },
                ) {
                    Text(stringResource(R.string.settings_folder_save), color = c.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSubdirDialog = false }) {
                    Text(stringResource(R.string.settings_folder_cancel), color = c.textSecondary)
                }
            },
        )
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
