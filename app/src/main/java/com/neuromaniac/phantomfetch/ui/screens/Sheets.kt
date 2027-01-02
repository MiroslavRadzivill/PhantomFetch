package com.neuromaniac.phantomfetch.ui.screens

import androidx.compose.ui.res.stringResource
import com.neuromaniac.phantomfetch.R

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neuromaniac.phantomfetch.PhantomFetchApp
import com.neuromaniac.phantomfetch.data.DownloadChunkEntity
import com.neuromaniac.phantomfetch.data.DownloadStatus
import com.neuromaniac.phantomfetch.data.DownloadTaskEntity
import com.neuromaniac.phantomfetch.engine.AdaptiveDownloader
import com.neuromaniac.phantomfetch.engine.Aria2Engine
import com.neuromaniac.phantomfetch.engine.TaskLiveDetails
import com.neuromaniac.phantomfetch.engine.YtDlpEngine
import com.neuromaniac.phantomfetch.service.DownloadService
import com.neuromaniac.phantomfetch.service.FetchBridgeProvider
import com.neuromaniac.phantomfetch.ui.components.GroupHairline
import com.neuromaniac.phantomfetch.ui.components.GroupedListContainer
import com.neuromaniac.phantomfetch.ui.components.PieceMapBar
import com.neuromaniac.phantomfetch.ui.components.SectionHeader
import com.neuromaniac.phantomfetch.ui.components.SegmentedToggle
import com.neuromaniac.phantomfetch.ui.components.SpeedSparkline
import com.neuromaniac.phantomfetch.ui.components.TinyBadge
import com.neuromaniac.phantomfetch.ui.theme.FetchTheme
import com.neuromaniac.phantomfetch.ui.util.DisplayFormatters
import com.neuromaniac.phantomfetch.xposed.XposedStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

private const val DM_PROVIDER_PKG = "com.android.providers.downloads"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddTaskSheet(
    clipboardPreview: String?,
    onDismiss: () -> Unit,
    onSubmitUrl: (String) -> Unit,
    onPickTorrent: () -> Unit,
) {
    val c = FetchTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var url by remember { mutableStateOf("") }
    var showAdvanced by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.surfaceElevated,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.sheet_new_download), style = MaterialTheme.typography.titleLarge, color = c.textPrimary)

            if (!clipboardPreview.isNullOrBlank() && url.isBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.accentSoft)
                        .border(0.75.dp, c.accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                        .clickable { onSubmitUrl(clipboardPreview) }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.ContentPaste, null, tint = c.accent, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.clip_from_fmt, DisplayFormatters.protocolLabel(clipboardPreview)),
                            style = MaterialTheme.typography.labelMedium,
                            color = c.accent,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = clipboardPreview,
                            style = MaterialTheme.typography.bodySmall,
                            color = c.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(stringResource(R.string.btn_add), style = MaterialTheme.typography.labelMedium, color = c.accent, fontWeight = FontWeight.Bold)
                }
            }

            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                placeholder = { Text("https://, magnet:?, sftp://, ed2k://") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            )

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    enabled = url.isNotBlank(),
                    onClick = { onSubmitUrl(url.trim()) },
                    shape = RoundedCornerShape(14.dp),
                    contentPadding = PaddingValues(vertical = 13.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.onAccent),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.btn_download), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                }
                if (Aria2Engine.isAvailable) {
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            onPickTorrent()
                        },
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(vertical = 13.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.FolderOpen, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(".torrent", maxLines = 1, softWrap = false)
                    }
                }
            }

            Text(
                text = stringResource(if (showAdvanced) R.string.sheet_url_hint_hide else R.string.sheet_url_hint_show),
                style = MaterialTheme.typography.labelMedium,
                color = c.textTertiary,
                modifier = Modifier
                    .clickable { showAdvanced = !showAdvanced }
                    .padding(vertical = 2.dp),
            )
            AnimatedVisibility(visible = showAdvanced) {
                Text(
                    text = stringResource(R.string.sheet_url_hint_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = c.textSecondary,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskDetailSheet(
    app: PhantomFetchApp,
    task: DownloadTaskEntity,
    chunks: List<DownloadChunkEntity>,
    speedHistory: List<Long>,
    onDismiss: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onHotSwap: () -> Unit,
    onOpen: (String, String?) -> Unit,
    onShare: (String, String?) -> Unit,
    onRequestDelete: () -> Unit,
) {
    val c = FetchTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var subTab by remember { mutableIntStateOf(0) }
    var live by remember { mutableStateOf<TaskLiveDetails?>(null) }
    val selectedOverride = remember { mutableStateMapOf<Int, Boolean>() }
    var applyingFiles by remember { mutableStateOf(false) }

    val humanized = remember(task.fileName, task.url, task.mimeType) {
        DisplayFormatters.humanize(task.fileName, task.url, task.mimeType)
    }
    val proto = remember(task.url) { DisplayFormatters.protocolLabel(task.url) }
    val pct = if (task.totalBytes > 0L) (task.downloadedBytes.toFloat() / task.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f

    LaunchedEffect(task.id, task.status) {
        if (!Aria2Engine.isAvailable) return@LaunchedEffect
        while (true) {
            val res = withContext(Dispatchers.IO) { Aria2Engine.inspectTask(app, task.id) }
            if (res != null) live = res
            if (task.status != DownloadStatus.RUNNING) break
            delay(1_000L)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.surfaceElevated,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Header
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TinyBadge(proto, c.accent)
                    humanized.detail?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Text(
                    text = humanized.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = c.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Segmented tabs inside detail sheet
            val fileCount = live?.files?.size ?: 0
            SegmentedToggle(
                options = listOf(
                    0 to stringResource(R.string.sheet_tab_overview),
                    1 to if (fileCount > 0) stringResource(R.string.sheet_tab_files_fmt, fileCount) else stringResource(R.string.sheet_tab_files),
                    2 to stringResource(R.string.sheet_tab_network),
                ),
                selected = subTab,
                onSelect = { subTab = it },
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 170.dp, max = 330.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (subTab) {
                    0 -> {
                        if (task.status == DownloadStatus.RUNNING) {
                            SpeedSparkline(
                                samples = speedHistory,
                                lineColor = c.accent,
                                modifier = Modifier.fillMaxWidth().height(48.dp),
                            )
                        }
                        PieceMapBar(
                            bitfieldHex = live?.bitfield,
                            chunks = chunks,
                            fallbackProgress = pct,
                        )
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(
                                "${DisplayFormatters.formatBytes(task.downloadedBytes)} / ${DisplayFormatters.formatBytes(task.totalBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = c.textPrimary,
                            )
                            Text(
                                if (task.totalBytes > 0L) "${(pct * 100).toInt()}%" else "—",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = c.accent,
                            )
                        }
                        GroupedListContainer {
                            DetailMetaRow(stringResource(R.string.sheet_label_file), task.fileName, copyable = true, context = context)
                            GroupHairline()
                            DetailMetaRow(
                                stringResource(R.string.sheet_label_folder),
                                com.neuromaniac.phantomfetch.engine.MediaPublisher.describeFolder(app.prefs.current(), task.subDir),
                            )
                            task.sourcePackage?.takeIf { it.isNotBlank() }?.let { pkg ->
                                GroupHairline()
                                DetailMetaRow(stringResource(R.string.sheet_label_source), pkg)
                            }
                            if (task.status == DownloadStatus.FAILED && !task.errorMessage.isNullOrBlank()) {
                                GroupHairline()
                                DetailMetaRow(stringResource(R.string.sheet_label_error), task.errorMessage, valueColor = c.danger, copyable = true, context = context)
                            }
                        }
                    }

                    1 -> {
                        val files = live?.files.orEmpty()
                        if (files.isEmpty()) {
                            Text(
                                text = stringResource(R.string.sheet_files_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = c.textSecondary,
                                modifier = Modifier.padding(vertical = 12.dp),
                            )
                        } else {
                            files.forEach { entry ->
                                val checked = selectedOverride[entry.index] ?: entry.selected
                                val shortPath = entry.path.substringAfterLast('/')
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable(enabled = files.size > 1) { selectedOverride[entry.index] = !checked }
                                        .padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (files.size > 1) {
                                        Checkbox(
                                            checked = checked,
                                            onCheckedChange = { selectedOverride[entry.index] = it },
                                            colors = CheckboxDefaults.colors(checkedColor = c.accent, uncheckedColor = c.textSecondary),
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(shortPath, style = MaterialTheme.typography.bodySmall, color = c.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "${DisplayFormatters.formatBytes(entry.completed)} / ${DisplayFormatters.formatBytes(entry.length)}",
                                            fontSize = 11.sp,
                                            color = c.textTertiary,
                                            style = FetchTheme.tnumStyle,
                                        )
                                    }
                                }
                            }
                            if (files.size > 1 && selectedOverride.isNotEmpty()) {
                                Button(
                                    enabled = !applyingFiles,
                                    onClick = {
                                        val picked = files.mapNotNull { f ->
                                            val sel = selectedOverride[f.index] ?: f.selected
                                            if (sel) f.index else null
                                        }
                                        if (picked.isEmpty()) {
                                            Toast.makeText(context, context.getString(R.string.sheet_pick_one_file), Toast.LENGTH_SHORT).show()
                                            return@Button
                                        }
                                        applyingFiles = true
                                        scope.launch {
                                            val ok = withContext(Dispatchers.IO) {
                                                Aria2Engine.setSelectedFiles(app, task.id, picked)
                                            }
                                            applyingFiles = false
                                            selectedOverride.clear()
                                            Toast.makeText(
                                                context,
                                                context.getString(if (ok) R.string.sheet_files_applied else R.string.sheet_files_apply_err),
                                                Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.onAccent),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(stringResource(if (applyingFiles) R.string.btn_applying else R.string.btn_apply_files))
                                }
                            }
                        }
                    }

                    2 -> {
                        GroupedListContainer {
                            DetailMetaRow(stringResource(R.string.sheet_dl_speed), DisplayFormatters.formatSpeed(task.speedBps))
                            GroupHairline()
                            DetailMetaRow(stringResource(R.string.sheet_ul_speed), DisplayFormatters.formatSpeed(live?.uploadSpeedBps ?: 0L))
                            GroupHairline()
                            DetailMetaRow(stringResource(R.string.sheet_peers_seeds), "${live?.peers ?: 0} / ${live?.seeders ?: 0}")
                            GroupHairline()
                            DetailMetaRow(stringResource(R.string.sheet_uploaded), DisplayFormatters.formatBytes(live?.uploadedBytes ?: 0L))
                            live?.torrentState?.let { st ->
                                GroupHairline()
                                DetailMetaRow(stringResource(R.string.sheet_bt_state), st)
                            }
                            live?.infoHash?.let { hash ->
                                GroupHairline()
                                DetailMetaRow("Info hash", hash, copyable = true, context = context)
                            }
                        }
                    }
                }
            }

            // Sticky bottom action cluster
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val uri = task.publishedUri
                when {
                    task.status == DownloadStatus.COMPLETED && uri != null -> {
                        Button(
                            onClick = { onOpen(uri, task.mimeType) },
                            colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.onAccent),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.OpenInNew, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_open), maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(
                            onClick = { onShare(uri, task.mimeType) },
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Icon(Icons.Rounded.Share, null, modifier = Modifier.size(18.dp))
                        }
                    }
                    task.status == DownloadStatus.RUNNING || task.status == DownloadStatus.QUEUED -> {
                        Button(
                            onClick = {
                                onPause()
                                onDismiss()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = c.surface, contentColor = c.textPrimary),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Pause, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_pause), maxLines = 1, softWrap = false)
                        }
                    }
                    else -> {
                        Button(
                            onClick = {
                                onResume()
                                onDismiss()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.onAccent),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.btn_resume), maxLines = 1, softWrap = false)
                        }
                        if (task.status == DownloadStatus.FAILED && task.url.startsWith("http")) {
                            OutlinedButton(onClick = onHotSwap, shape = RoundedCornerShape(14.dp)) {
                                Icon(Icons.Rounded.Link, stringResource(R.string.btn_replace_url), modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
                OutlinedButton(
                    onClick = onRequestDelete,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = c.danger),
                ) {
                    Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.btn_delete), modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun DetailMetaRow(
    label: String,
    value: String,
    valueColor: Color? = null,
    copyable: Boolean = false,
    context: Context? = null,
) {
    val c = FetchTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = copyable && context != null) {
                if (context != null) {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText(label, value))
                    Toast.makeText(context, context.getString(R.string.toast_copied), Toast.LENGTH_SHORT).show()
                }
            }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = c.textTertiary, modifier = Modifier.padding(end = 12.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                color = valueColor ?: c.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (copyable) {
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Rounded.ContentCopy, null, tint = c.textTertiary, modifier = Modifier.size(13.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsSheet(
    app: PhantomFetchApp,
    aria2Version: String?,
    xposedStatus: XposedStatus,
    onRefreshAria2: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = FetchTheme.colors
    val diagContext = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var hookEvents by remember { mutableStateOf(FetchBridgeProvider.getHookEvents(app)) }
    var feedback by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.surfaceElevated,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.diag_title), style = MaterialTheme.typography.titleLarge, color = c.textPrimary)

            if (Aria2Engine.isAvailable) {
                GroupedListContainer {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.diag_aria2_title), style = MaterialTheme.typography.titleMedium, color = c.textPrimary)
                            TinyBadge(
                                label = if (aria2Version != null) "v$aria2Version" else stringResource(R.string.badge_sleep),
                                color = if (aria2Version != null) c.success else c.textSecondary,
                            )
                        }
                        Text(
                            if (aria2Version != null) {
                                "HTTP(S) • Magnet • .torrent • SFTP • eD2k • HLS • DASH • Metalink 4"
                            } else {
                                stringResource(R.string.diag_aria2_sleep_desc)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = c.textSecondary,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    onRefreshAria2()
                                    feedback = diagContext.getString(R.string.diag_check_started)
                                },
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.onAccent),
                            ) { Text(stringResource(R.string.btn_check)) }
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { Aria2Engine.saveSession(app) }
                                        feedback = diagContext.getString(R.string.diag_session_saved)
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                            ) { Text(stringResource(R.string.btn_save_session)) }
                        }
                    }
                }
            }
            if (YtDlpEngine.isAvailable) {
                var ytVersion by remember { mutableStateOf<String?>(null) }
                var ytUpdating by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    ytVersion = withContext(Dispatchers.IO) { YtDlpEngine.version(app) }
                }
                GroupedListContainer {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.diag_ytdlp_title), style = MaterialTheme.typography.titleMedium, color = c.textPrimary)
                            TinyBadge(
                                label = ytVersion ?: stringResource(R.string.badge_ready),
                                color = c.success,
                            )
                        }
                        Text(
                            stringResource(R.string.diag_ytdlp_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = c.textSecondary,
                        )
                        Button(
                            enabled = !ytUpdating,
                            onClick = {
                                ytUpdating = true
                                scope.launch {
                                    val res = withContext(Dispatchers.IO) { YtDlpEngine.update(app, nightly = false) }
                                    ytVersion = withContext(Dispatchers.IO) { YtDlpEngine.version(app) }
                                    ytUpdating = false
                                    feedback = res.getOrElse { it.message ?: diagContext.getString(R.string.settings_ytdlp_update_err) }
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.onAccent),
                        ) { Text(stringResource(if (ytUpdating) R.string.settings_ytdlp_updating else R.string.settings_ytdlp_update_btn)) }
                    }
                }
            }

            GroupedListContainer {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    DiagStatusRow(
                        ok = xposedStatus.connected,
                        title = stringResource(R.string.diag_lsp_title),
                        subtitle = stringResource(if (xposedStatus.connected) R.string.diag_lsp_ok else R.string.diag_lsp_off),
                    )
                    DiagStatusRow(
                        ok = xposedStatus.downloadProviderInScope,
                        title = "DownloadManager ($DM_PROVIDER_PKG)",
                        subtitle = if (xposedStatus.downloadProviderInScope) {
                            stringResource(R.string.diag_dm_ok)
                        } else {
                            stringResource(R.string.diag_dm_off)
                        },
                    )
                    if (!xposedStatus.downloadProviderInScope) {
                        Button(
                            onClick = {
                                app.xposed.requestDownloadProviderScope { ok, msg ->
                                    feedback = if (ok) diagContext.getString(R.string.diag_scope_done) else (msg ?: diagContext.getString(R.string.diag_scope_denied))
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.onAccent),
                        ) { Text(stringResource(R.string.btn_request_scope)) }
                    }
                    DiagStatusRow(
                        ok = xposedStatus.clipboardInScope,
                        title = stringResource(R.string.diag_clip_title),
                        subtitle = stringResource(if (xposedStatus.clipboardInScope) R.string.diag_clip_ok else R.string.diag_clip_off),
                    )
                }
            }

            feedback?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.accent) }

            SectionHeader(stringResource(R.string.diag_hook_log))
            var chromeMeta by remember { mutableStateOf(FetchBridgeProvider.getChromeMeta(app)) }
            GroupedListContainer {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        if (hookEvents.isNotEmpty() || chromeMeta.isNotBlank()) {
                            TextButton(onClick = {
                                val combined = buildString {
                                    if (chromeMeta.isNotBlank()) {
                                        appendLine("=== CHROME META ===")
                                        appendLine(chromeMeta)
                                        appendLine("=== EVENTS ===")
                                    }
                                    append(hookEvents.joinToString("\n"))
                                }
                                val cm = diagContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("phantomfetch_log", combined))
                                Toast.makeText(diagContext, diagContext.getString(R.string.toast_log_copied), Toast.LENGTH_SHORT).show()
                            }) { Text(stringResource(R.string.btn_copy), color = c.accent) }
                        }
                        TextButton(onClick = {
                            app.xposed.refreshStatus()
                            hookEvents = FetchBridgeProvider.getHookEvents(app)
                            chromeMeta = FetchBridgeProvider.getChromeMeta(app)
                        }) { Text(stringResource(R.string.btn_refresh), color = c.accent) }
                        if (hookEvents.isNotEmpty() || chromeMeta.isNotBlank()) {
                            TextButton(onClick = {
                                FetchBridgeProvider.clearHookEvents(app)
                                FetchBridgeProvider.clearChromeMeta(app)
                                hookEvents = emptyList()
                                chromeMeta = ""
                            }) { Text(stringResource(R.string.btn_clear), color = c.danger) }
                        }
                    }
                    if (chromeMeta.isNotBlank()) {
                        Text(stringResource(R.string.diag_chrome_sigs), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = c.accent)
                        Text(chromeMeta, fontSize = 10.5.sp, color = c.textPrimary, style = FetchTheme.tnumStyle)
                        GroupHairline()
                    }
                    if (hookEvents.isEmpty()) {
                        Text(
                            stringResource(R.string.diag_log_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = c.textSecondary,
                        )
                    } else {
                        hookEvents.forEach { ev ->
                            val col = when {
                                ev.contains("перехвачен") -> c.success
                                ev.contains("таймаут") || ev.contains("ошибка") || ev.contains("err:") -> c.danger
                                else -> c.textSecondary
                            }
                            Text(ev, fontSize = 11.sp, color = col, style = FetchTheme.tnumStyle)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagStatusRow(ok: Boolean, title: String, subtitle: String) {
    val c = FetchTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Icon(
            imageVector = if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
            contentDescription = null,
            tint = if (ok) c.success else c.warning,
            modifier = Modifier.size(19.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = c.textPrimary)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HotSwapUrlSheet(
    task: DownloadTaskEntity,
    app: PhantomFetchApp,
    onDismiss: () -> Unit,
) {
    val c = FetchTheme.colors
    val context = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var newUrl by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = c.surfaceElevated,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.hotswap_title), style = MaterialTheme.typography.titleLarge, color = c.textPrimary)
            Text(
                stringResource(R.string.hotswap_sub),
                style = MaterialTheme.typography.bodySmall,
                color = c.textSecondary,
            )
            OutlinedTextField(
                value = newUrl,
                onValueChange = { newUrl = it },
                placeholder = { Text("https://...") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.danger) }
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
                            error = it.message ?: context.getString(R.string.hotswap_mismatch)
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.onAccent),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(if (busy) R.string.btn_checking else R.string.btn_check_and_resume))
            }
        }
    }
}
