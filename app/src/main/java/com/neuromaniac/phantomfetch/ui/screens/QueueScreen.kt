package com.neuromaniac.phantomfetch.ui.screens

import androidx.compose.ui.res.stringResource
import com.neuromaniac.phantomfetch.R

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neuromaniac.phantomfetch.data.DownloadStatus
import com.neuromaniac.phantomfetch.data.DownloadTaskEntity
import com.neuromaniac.phantomfetch.engine.Aria2Engine
import com.neuromaniac.phantomfetch.ui.components.EmptyStateView
import com.neuromaniac.phantomfetch.ui.components.SectionHeader
import com.neuromaniac.phantomfetch.ui.components.SpeedHeroCard
import com.neuromaniac.phantomfetch.ui.components.TinyBadge
import com.neuromaniac.phantomfetch.ui.components.TonalProgressBar
import com.neuromaniac.phantomfetch.ui.theme.FetchTheme
import com.neuromaniac.phantomfetch.ui.theme.TonalCard
import com.neuromaniac.phantomfetch.ui.util.DisplayFormatters

@Composable
fun QueueScreen(
    tasks: List<DownloadTaskEntity>,
    speedHistory: List<Long>,
    totalSpeedBps: Long,
    activeCount: Int,
    clipboardPreview: String?,
    topPadding: Dp,
    bottomPadding: Dp,
    onPasteClipboard: (String) -> Unit,
    onAddLink: () -> Unit,
    onPickTorrent: () -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onForceStart: (String) -> Unit,
    onRequestDelete: (DownloadTaskEntity) -> Unit,
    onOpenDetails: (DownloadTaskEntity) -> Unit,
) {
    val active = remember(tasks) { tasks.filter { it.status == DownloadStatus.RUNNING } }
    val queued = remember(tasks) { tasks.filter { it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.WAITING_NETWORK } }
    val paused = remember(tasks) { tasks.filter { it.status == DownloadStatus.PAUSED } }
    val failed = remember(tasks) { tasks.filter { it.status == DownloadStatus.FAILED } }

    val remainingBytes = remember(active) {
        active.sumOf { t -> if (t.totalBytes > t.downloadedBytes) t.totalBytes - t.downloadedBytes else 0L }
    }
    val overallEta = if (totalSpeedBps > 0L && remainingBytes > 0L) {
        DisplayFormatters.formatEta(0L, remainingBytes, totalSpeedBps)
    } else {
        null
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = topPadding, bottom = bottomPadding, start = 16.dp, end = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "hero") {
            AnimatedVisibility(
                visible = activeCount > 0 || totalSpeedBps > 0L,
                enter = fadeIn(tween(220)) + expandVertically(),
                exit = fadeOut(tween(180)) + shrinkVertically(),
            ) {
                SpeedHeroCard(
                    speedBps = totalSpeedBps,
                    activeCount = activeCount,
                    speedHistory = speedHistory,
                    etaText = overallEta,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
        }

        if (tasks.isEmpty()) {
            item(key = "empty") {
                EmptyStateView(
                    icon = Icons.Rounded.Download,
                    title = stringResource(R.string.queue_empty_title),
                    subtitle = stringResource(R.string.queue_empty_sub),
                    clipboardPreview = clipboardPreview,
                    onPasteClipboard = onPasteClipboard,
                    onAddLink = onAddLink,
                    onPickTorrent = if (Aria2Engine.isAvailable) onPickTorrent else null,
                )
            }
        }

        if (active.isNotEmpty()) {
            if (queued.isNotEmpty() || paused.isNotEmpty() || failed.isNotEmpty()) {
                item(key = "hdr_active") { SectionHeader(stringResource(R.string.sec_active), "${active.size}") }
            }
            items(active, key = { it.id }) { task ->
                SwipeableQueueCard(
                    task = task,
                    modifier = Modifier.animateItem(),
                    onPause = { onPause(task.id) },
                    onResume = { onResume(task.id) },
                    onForceStart = { onForceStart(task.id) },
                    onRequestDelete = { onRequestDelete(task) },
                    onClick = { onOpenDetails(task) },
                )
            }
        }

        if (queued.isNotEmpty()) {
            item(key = "hdr_queued") { SectionHeader(stringResource(R.string.sec_queued), "${queued.size}") }
            items(queued, key = { it.id }) { task ->
                SwipeableQueueCard(
                    task = task,
                    modifier = Modifier.animateItem(),
                    onPause = { onPause(task.id) },
                    onResume = { onResume(task.id) },
                    onForceStart = { onForceStart(task.id) },
                    onRequestDelete = { onRequestDelete(task) },
                    onClick = { onOpenDetails(task) },
                )
            }
        }

        if (paused.isNotEmpty()) {
            item(key = "hdr_paused") { SectionHeader(stringResource(R.string.sec_paused), "${paused.size}") }
            items(paused, key = { it.id }) { task ->
                SwipeableQueueCard(
                    task = task,
                    modifier = Modifier.animateItem(),
                    onPause = { onPause(task.id) },
                    onResume = { onResume(task.id) },
                    onForceStart = { onForceStart(task.id) },
                    onRequestDelete = { onRequestDelete(task) },
                    onClick = { onOpenDetails(task) },
                )
            }
        }

        if (failed.isNotEmpty()) {
            item(key = "hdr_failed") { SectionHeader(stringResource(R.string.sec_errors), "${failed.size}") }
            items(failed, key = { it.id }) { task ->
                SwipeableQueueCard(
                    task = task,
                    modifier = Modifier.animateItem(),
                    onPause = { onPause(task.id) },
                    onResume = { onResume(task.id) },
                    onForceStart = { onForceStart(task.id) },
                    onRequestDelete = { onRequestDelete(task) },
                    onClick = { onOpenDetails(task) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableQueueCard(
    task: DownloadTaskEntity,
    modifier: Modifier = Modifier,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onForceStart: () -> Unit,
    onRequestDelete: () -> Unit,
    onClick: () -> Unit,
) {
    val c = FetchTheme.colors
    val haptic = LocalHapticFeedback.current
    val swipeState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    if (task.status == DownloadStatus.RUNNING || task.status == DownloadStatus.QUEUED) {
                        onPause()
                    } else if (task.status == DownloadStatus.WAITING_NETWORK) {
                        onForceStart()
                    } else {
                        onResume()
                    }
                    false
                }
                SwipeToDismissBoxValue.EndToStart -> {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onRequestDelete()
                    false
                }
                SwipeToDismissBoxValue.Settled -> false
            }
        },
    )

    SwipeToDismissBox(
        state = swipeState,
        modifier = modifier,
        backgroundContent = {
            val dir = swipeState.dismissDirection
            val isStart = dir == SwipeToDismissBoxValue.StartToEnd
            val isEnd = dir == SwipeToDismissBoxValue.EndToStart
            val bg = when {
                isStart -> c.accent.copy(alpha = 0.16f)
                isEnd -> c.danger.copy(alpha = 0.18f)
                else -> Color.Transparent
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(22.dp))
                    .background(bg)
                    .padding(horizontal = 20.dp),
            ) {
                if (isStart) {
                    val isRunning = task.status == DownloadStatus.RUNNING || task.status == DownloadStatus.QUEUED
                    Icon(
                        imageVector = if (isRunning) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = c.accent,
                        modifier = Modifier.align(Alignment.CenterStart).size(24.dp),
                    )
                }
                if (isEnd) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = null,
                        tint = c.danger,
                        modifier = Modifier.align(Alignment.CenterEnd).size(24.dp),
                    )
                }
            }
        },
        content = {
            QueueTaskCard(
                task = task,
                onPause = onPause,
                onResume = onResume,
                onForceStart = onForceStart,
                onClick = onClick,
            )
        },
    )
}

@Composable
private fun QueueTaskCard(
    task: DownloadTaskEntity,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onForceStart: () -> Unit,
    onClick: () -> Unit,
) {
    val c = FetchTheme.colors
    val haptic = LocalHapticFeedback.current
    val humanized = remember(task.fileName, task.url, task.mimeType) {
        DisplayFormatters.humanize(task.fileName, task.url, task.mimeType)
    }
    val proto = remember(task.url) { DisplayFormatters.protocolLabel(task.url) }
    val (fIcon, fColor) = remember(task.fileName, task.mimeType, task.url, c) {
        DisplayFormatters.fileIconAndTint(task.fileName, task.mimeType, task.url, c)
    }
    val pct = if (task.totalBytes > 0L) (task.downloadedBytes.toFloat() / task.totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
    val stateColor = when (task.status) {
        DownloadStatus.RUNNING -> c.accent
        DownloadStatus.WAITING_NETWORK -> c.warning
        DownloadStatus.FAILED -> c.danger
        else -> c.textSecondary
    }
    val eta = if (task.status == DownloadStatus.RUNNING) {
        DisplayFormatters.formatEta(task.downloadedBytes, task.totalBytes, task.speedBps)
    } else {
        null
    }
    val errFallback = stringResource(R.string.task_download_error)
    val waitNetFmt = stringResource(R.string.task_waiting_network, DisplayFormatters.formatBytes(task.downloadedBytes))
    val telemetry = remember(task.status, task.downloadedBytes, task.totalBytes, task.speedBps, eta, task.errorMessage, errFallback, waitNetFmt) {
        when (task.status) {
            DownloadStatus.FAILED -> task.errorMessage?.lineSequence()?.firstOrNull()?.take(90) ?: errFallback
            DownloadStatus.WAITING_NETWORK -> waitNetFmt
            else -> buildString {
                append(DisplayFormatters.formatBytes(task.downloadedBytes))
                if (task.totalBytes > 0L) append(" / ${DisplayFormatters.formatBytes(task.totalBytes)}")
                if (task.status == DownloadStatus.RUNNING && task.speedBps > 0L) {
                    append(" • ${DisplayFormatters.formatSpeed(task.speedBps)}")
                }
                if (eta != null) append(" • ~$eta")
            }
        }
    }

    TonalCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        cornerRadius = 22.dp,
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(fColor.copy(alpha = 0.13f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(fIcon, contentDescription = null, tint = fColor, modifier = Modifier.size(22.dp))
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
                    Spacer(Modifier.height(3.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        TinyBadge(label = proto, color = if (task.status == DownloadStatus.RUNNING) c.accent else c.textSecondary)
                        val subMeta = listOfNotNull(
                            humanized.detail,
                            task.sourcePackage?.substringAfterLast('.'),
                        ).joinToString(" • ")
                        if (subMeta.isNotEmpty()) {
                            Text(
                                text = subMeta,
                                style = MaterialTheme.typography.bodySmall,
                                color = c.textTertiary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                // Single safe circular action button (destructive delete lives in Swipe / DetailSheet!)
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(if (task.status == DownloadStatus.RUNNING) c.surfaceElevated else c.accentSoft)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            when (task.status) {
                                DownloadStatus.RUNNING, DownloadStatus.QUEUED -> onPause()
                                DownloadStatus.WAITING_NETWORK -> onForceStart()
                                else -> onResume()
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedContent(
                        targetState = task.status,
                        transitionSpec = { (fadeIn(tween(140)) + scaleIn(tween(140))) togetherWith (fadeOut(tween(120)) + scaleOut(tween(120))) },
                        label = "action_icon",
                    ) { st ->
                        val icon = when (st) {
                            DownloadStatus.RUNNING, DownloadStatus.QUEUED -> Icons.Rounded.Pause
                            DownloadStatus.FAILED -> Icons.Rounded.Refresh
                            else -> Icons.Rounded.PlayArrow
                        }
                        Icon(
                            imageVector = icon,
                            contentDescription = stringResource(if (st == DownloadStatus.RUNNING) R.string.btn_pause else R.string.btn_resume),
                            tint = if (st == DownloadStatus.RUNNING || st == DownloadStatus.QUEUED) c.textPrimary else c.accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            TonalProgressBar(
                progress = pct,
                indeterminate = task.status == DownloadStatus.RUNNING && task.totalBytes <= 0L,
                color = stateColor,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = telemetry,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (task.status == DownloadStatus.FAILED) c.danger else c.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                Text(
                    text = if (task.totalBytes > 0L) "${(pct * 100).toInt()}%" else "—",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = stateColor,
                    style = FetchTheme.tnumStyle,
                    maxLines = 1,
                )
            }
        }
    }
}
