package com.neuromaniac.phantomfetch.ui.screens

import androidx.compose.ui.res.stringResource
import com.neuromaniac.phantomfetch.R

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.neuromaniac.phantomfetch.data.DownloadTaskEntity
import com.neuromaniac.phantomfetch.ui.components.EmptyStateView
import com.neuromaniac.phantomfetch.ui.components.GroupHairline
import com.neuromaniac.phantomfetch.ui.components.GroupedListContainer
import com.neuromaniac.phantomfetch.ui.components.SectionHeader
import com.neuromaniac.phantomfetch.ui.theme.FetchTheme
import com.neuromaniac.phantomfetch.ui.util.DisplayFormatters

@Composable
fun HistoryScreen(
    items: List<DownloadTaskEntity>,
    topPadding: Dp,
    bottomPadding: Dp,
    onOpen: (String, String?) -> Unit,
    onShare: (String, String?) -> Unit,
    onRedownload: (DownloadTaskEntity) -> Unit,
    onRequestDelete: (DownloadTaskEntity) -> Unit,
    onOpenDetails: (DownloadTaskEntity) -> Unit,
    onClearAllRecords: () -> Unit,
) {
    val c = FetchTheme.colors
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("ALL") }
    var confirmClear by remember { mutableStateOf(false) }

    val categories = listOf(
        "ALL" to stringResource(R.string.cat_all),
        "APK" to "APK",
        "Video" to stringResource(R.string.cat_video),
        "Archives" to stringResource(R.string.cat_archives),
        "Torrents" to stringResource(R.string.cat_torrents),
        "Other" to stringResource(R.string.cat_other),
    )

    val filtered = remember(items, query, category) {
        val q = query.trim().lowercase()
        items.filter { task ->
            val matchCat = category == "ALL" || task.subDir.startsWith(category, ignoreCase = true)
            val matchQ = q.isEmpty() ||
                task.fileName.lowercase().contains(q) ||
                task.sourcePackage?.lowercase()?.contains(q) == true ||
                task.originalUrl.lowercase().contains(q)
            matchCat && matchQ
        }
    }
    val grouped = remember(filtered) {
        val now = System.currentTimeMillis()
        filtered.groupBy { DisplayFormatters.dateGroup(it.updatedAtMs, now) }
    }
    val totalBytes = remember(filtered) {
        filtered.sumOf { it.totalBytes.takeIf { b -> b > 0L } ?: it.downloadedBytes }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = topPadding, bottom = bottomPadding, start = 16.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (items.isNotEmpty()) {
            item(key = "search") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.surface)
                        .border(0.75.dp, c.hairline, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Search, null, tint = c.textTertiary, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text(stringResource(R.string.hist_search_hint), color = c.textTertiary, style = MaterialTheme.typography.bodyMedium)
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = c.textPrimary),
                            cursorBrush = SolidColor(c.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Rounded.Close, stringResource(R.string.btn_clear), tint = c.textSecondary, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            item(key = "chips") {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    categories.forEach { (key, label) ->
                        val sel = category == key
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (sel) c.accentSoft else c.surface)
                                .border(0.75.dp, if (sel) c.accent.copy(alpha = 0.45f) else c.hairline, RoundedCornerShape(999.dp))
                                .clickable { category = key }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (sel) c.accent else c.textSecondary,
                                fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }

            item(key = "summary") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.hist_summary_fmt, filtered.size, DisplayFormatters.formatBytes(totalBytes)),
                        style = MaterialTheme.typography.bodySmall,
                        color = c.textSecondary,
                    )
                    Text(
                        text = stringResource(R.string.btn_clear_list),
                        style = MaterialTheme.typography.labelMedium,
                        color = c.danger,
                        modifier = Modifier.clickable { confirmClear = true },
                    )
                }
            }
        }

        if (items.isEmpty()) {
            item(key = "empty") {
                EmptyStateView(
                    icon = Icons.Rounded.History,
                    title = stringResource(R.string.hist_empty_title),
                    subtitle = stringResource(R.string.hist_empty_sub),
                )
            }
        } else if (filtered.isEmpty()) {
            item(key = "empty_filter") {
                EmptyStateView(
                    icon = Icons.Rounded.Search,
                    title = stringResource(R.string.hist_no_match_title),
                    subtitle = stringResource(R.string.hist_no_match_sub),
                )
            }
        } else {
            val order = listOf(
                DisplayFormatters.DateGroup.TODAY to R.string.bucket_today,
                DisplayFormatters.DateGroup.YESTERDAY to R.string.bucket_yesterday,
                DisplayFormatters.DateGroup.WEEK to R.string.bucket_week,
                DisplayFormatters.DateGroup.EARLIER to R.string.bucket_earlier,
            )
            order.forEach { (grp, resId) ->
                val groupItems = grouped[grp] ?: return@forEach
                item(key = "grp_${grp.name}") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SectionHeader(stringResource(resId), "${groupItems.size}")
                        GroupedListContainer {
                            groupItems.forEachIndexed { idx, task ->
                                SwipeableHistoryRow(
                                    task = task,
                                    onOpen = {
                                        val uri = task.publishedUri
                                        if (uri != null) onOpen(uri, task.mimeType) else onOpenDetails(task)
                                    },
                                    onShare = { task.publishedUri?.let { onShare(it, task.mimeType) } },
                                    onRedownload = { onRedownload(task) },
                                    onRequestDelete = { onRequestDelete(task) },
                                )
                                if (idx < groupItems.lastIndex) GroupHairline()
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = c.surfaceElevated,
            title = { Text(stringResource(R.string.dlg_clear_history_title), color = c.textPrimary) },
            text = {
                Text(
                    stringResource(R.string.dlg_clear_history_body),
                    color = c.textSecondary,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmClear = false
                        onClearAllRecords()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = c.danger, contentColor = Color.White),
                ) { Text(stringResource(R.string.btn_clear)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.btn_cancel), color = c.textSecondary) }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableHistoryRow(
    task: DownloadTaskEntity,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onRedownload: () -> Unit,
    onRequestDelete: () -> Unit,
) {
    val c = FetchTheme.colors
    val haptic = LocalHapticFeedback.current
    val swipeState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value == SwipeToDismissBoxValue.EndToStart) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onRequestDelete()
            }
            false
        },
    )

    SwipeToDismissBox(
        state = swipeState,
        enableDismissFromStartToEnd = false,
        backgroundContent = {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(if (swipeState.dismissDirection == SwipeToDismissBoxValue.EndToStart) c.danger.copy(alpha = 0.18f) else Color.Transparent)
                    .padding(end = 20.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(Icons.Rounded.DeleteOutline, null, tint = c.danger, modifier = Modifier.size(22.dp))
            }
        },
        content = {
            val humanized = remember(task.fileName, task.url, task.mimeType) {
                DisplayFormatters.humanize(task.fileName, task.url, task.mimeType)
            }
            val (fIcon, fColor) = remember(task.fileName, task.mimeType, task.url, c) {
                DisplayFormatters.fileIconAndTint(task.fileName, task.mimeType, task.url, c)
            }
            val sizeStr = DisplayFormatters.formatBytes(task.totalBytes.takeIf { it > 0L } ?: task.downloadedBytes)
            val src = task.sourcePackage?.substringAfterLast('.')?.replaceFirstChar { it.uppercase() }?.let { " • $it" }.orEmpty()
            val timeStr = DisplayFormatters.formatTimestamp(task.updatedAtMs)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.surface)
                    .clickable(onClick = onOpen)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(fColor.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(fIcon, null, tint = fColor, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = humanized.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = c.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "$sizeStr • $timeStr$src",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (task.publishedUri != null) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onShare),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Share, stringResource(R.string.btn_share), tint = c.textSecondary, modifier = Modifier.size(18.dp))
                    }
                } else if (DisplayFormatters.clipSupported(task.originalUrl)) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onRedownload),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Refresh, stringResource(R.string.btn_download_again), tint = c.accent, modifier = Modifier.size(18.dp))
                    }
                }
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onRequestDelete),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.btn_delete), tint = c.textTertiary, modifier = Modifier.size(18.dp))
                }
            }
        },
    )
}
