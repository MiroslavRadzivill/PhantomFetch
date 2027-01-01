package com.neuromaniac.phantomfetch.ui.components

import androidx.compose.ui.res.stringResource
import com.neuromaniac.phantomfetch.R

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neuromaniac.phantomfetch.data.DownloadChunkEntity
import com.neuromaniac.phantomfetch.data.GlassLevel
import com.neuromaniac.phantomfetch.ui.theme.FetchTheme
import com.neuromaniac.phantomfetch.ui.theme.TonalCard
import com.neuromaniac.phantomfetch.ui.theme.floatingGlass
import com.neuromaniac.phantomfetch.ui.util.DisplayFormatters
import dev.chrisbanes.haze.HazeState

/**
 * Floating Liquid Glass bottom dock: inset capsule (3 tabs with concentric sliding pill)
 * + independent circular (+) action island in the thumb zone.
 */
@Composable
fun FloatingGlassDock(
    selectedTab: Int,
    queueCount: Int,
    historyCount: Int,
    hazeState: HazeState,
    glassLevel: GlassLevel,
    onSelectTab: (Int) -> Unit,
    onAddClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = FetchTheme.colors
    val haptic = LocalHapticFeedback.current
    val capsuleShape = RoundedCornerShape(32.dp)
    val pillShape = RoundedCornerShape(26.dp)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .height(62.dp)
                .floatingGlass(hazeState, glassLevel, capsuleShape, elevation = 12.dp)
                .padding(5.dp),
        ) {
            val itemW = maxWidth / 3f
            val indicatorOffset by animateDpAsState(
                targetValue = itemW * selectedTab,
                animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
                label = "dock_pill",
            )
            Box(
                modifier = Modifier
                    .offset(x = indicatorOffset)
                    .width(itemW)
                    .fillMaxHeight()
                    .clip(pillShape)
                    .background(if (c.isDark) Color(0x1FFFFFFF) else c.accentSoft),
            )
            Row(modifier = Modifier.fillMaxSize()) {
                DockTabItem(
                    label = stringResource(R.string.tab_downloads),
                    icon = Icons.Rounded.Download,
                    badgeCount = queueCount,
                    selected = selectedTab == 0,
                    modifier = Modifier.weight(1f),
                ) {
                    if (selectedTab != 0) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSelectTab(0)
                }
                DockTabItem(
                    label = stringResource(R.string.tab_history),
                    icon = Icons.Rounded.History,
                    badgeCount = if (historyCount > 0 && selectedTab != 1) 0 else 0,
                    selected = selectedTab == 1,
                    modifier = Modifier.weight(1f),
                ) {
                    if (selectedTab != 1) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSelectTab(1)
                }
                DockTabItem(
                    label = stringResource(R.string.tab_settings),
                    icon = Icons.Rounded.Settings,
                    badgeCount = 0,
                    selected = selectedTab == 2,
                    modifier = Modifier.weight(1f),
                ) {
                    if (selectedTab != 2) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSelectTab(2)
                }
            }
        }

        // Independent floating circular primary action button in thumb zone.
        Box(
            modifier = Modifier
                .size(62.dp)
                .floatingGlass(hazeState, glassLevel, CircleShape, elevation = 12.dp)
                .background(c.accent, CircleShape)
                .clickable {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onAddClick()
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = stringResource(R.string.btn_add),
                tint = c.onAccent,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}

@Composable
private fun DockTabItem(
    label: String,
    icon: ImageVector,
    badgeCount: Int,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val c = FetchTheme.colors
    val tint by animateColorAsState(
        targetValue = if (selected) c.accent else c.textSecondary,
        animationSpec = tween(180),
        label = "tab_tint",
    )
    Column(
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(26.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(21.dp))
            if (badgeCount > 0) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 8.dp, y = (-4).dp)
                        .clip(CircleShape)
                        .background(c.accent)
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                        color = c.onAccent,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        lineHeight = 10.sp,
                        style = FetchTheme.tnumStyle,
                    )
                }
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = label,
            color = tint,
            fontSize = 10.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Single live speed Hero card with smooth 60-second Bezier sparkline.
 */
@Composable
fun SpeedHeroCard(
    speedBps: Long,
    activeCount: Int,
    speedHistory: List<Long>,
    etaText: String?,
    modifier: Modifier = Modifier,
) {
    val c = FetchTheme.colors
    TonalCard(modifier = modifier.fillMaxWidth(), cornerRadius = 22.dp, elevated = true) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Column {
                    Text(
                        text = stringResource(R.string.speed_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = c.textTertiary,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = DisplayFormatters.formatSpeed(speedBps),
                        style = MaterialTheme.typography.displaySmall,
                        color = c.textPrimary,
                        maxLines = 1,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = stringResource(R.string.speed_active_count, activeCount),
                        style = MaterialTheme.typography.labelMedium,
                        color = c.textSecondary,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = etaText?.let { stringResource(R.string.speed_eta, it) } ?: stringResource(R.string.speed_waiting),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (etaText != null) c.accent else c.textTertiary,
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            SpeedSparkline(
                samples = speedHistory,
                lineColor = c.accent,
                modifier = Modifier.fillMaxWidth().height(38.dp),
            )
        }
    }
}

@Composable
fun SpeedSparkline(
    samples: List<Long>,
    lineColor: Color,
    modifier: Modifier = Modifier,
) {
    val c = FetchTheme.colors
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        if (samples.size < 2) {
            drawLine(
                color = c.track,
                start = Offset(0f, h - 2f),
                end = Offset(w, h - 2f),
                strokeWidth = 2f,
                cap = StrokeCap.Round,
            )
            return@Canvas
        }
        val maxV = (samples.maxOrNull() ?: 1L).coerceAtLeast(1L).toFloat()
        val stepX = w / (samples.size - 1).coerceAtLeast(1)
        val pts = samples.mapIndexed { i, v ->
            val ratio = (v.toFloat() / maxV).coerceIn(0f, 1f)
            Offset(i * stepX, h - 4f - ratio * (h - 8f))
        }
        val linePath = Path().apply {
            moveTo(pts.first().x, pts.first().y)
            for (i in 1 until pts.size) {
                val prev = pts[i - 1]
                val curr = pts[i]
                val cx = (prev.x + curr.x) / 2f
                cubicTo(cx, prev.y, cx, curr.y, curr.x, curr.y)
            }
        }
        val fillPath = Path().apply {
            addPath(linePath)
            lineTo(pts.last().x, h)
            lineTo(pts.first().x, h)
            close()
        }
        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                listOf(lineColor.copy(alpha = 0.24f), lineColor.copy(alpha = 0.0f)),
            ),
        )
        drawPath(
            path = linePath,
            color = lineColor,
            style = Stroke(width = 2.5f, cap = StrokeCap.Round),
        )
    }
}

/**
 * Spring-animated thin progress bar with subtle indeterminate shimmer while size is unknown.
 */
@Composable
fun TonalProgressBar(
    progress: Float,
    indeterminate: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val c = FetchTheme.colors
    val animatedPct by animateFloatAsState(
        targetValue = progress.coerceIn(0f, 1f),
        animationSpec = spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow),
        label = "progress_pct",
    )
    val shimmerShift = if (indeterminate) {
        val transition = rememberInfiniteTransition(label = "shimmer")
        transition.animateFloat(
            initialValue = -0.35f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing), RepeatMode.Restart),
            label = "shimmer_x",
        ).value
    } else {
        0f
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(5.dp)
            .clip(RoundedCornerShape(999.dp)),
    ) {
        val r = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(c.track, Offset.Zero, size, r)
        if (indeterminate) {
            val segW = size.width * 0.35f
            val x = shimmerShift * size.width
            drawRoundRect(
                color = color.copy(alpha = 0.78f),
                topLeft = Offset(x, 0f),
                size = Size(segW, size.height),
                cornerRadius = r,
            )
        } else {
            val fillW = size.width * animatedPct
            if (fillW > 0.5f) {
                drawRoundRect(
                    color = color,
                    topLeft = Offset.Zero,
                    size = Size(fillW.coerceAtLeast(size.height), size.height),
                    cornerRadius = r,
                )
            }
        }
    }
}

/**
 * Renders real aria2-next bitfield or HTTP chunk map inside TaskDetailSheet.
 */
@Composable
fun PieceMapBar(
    bitfieldHex: String?,
    chunks: List<DownloadChunkEntity>,
    fallbackProgress: Float,
    modifier: Modifier = Modifier,
) {
    val c = FetchTheme.colors
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(14.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(c.track),
    ) {
        when {
            !bitfieldHex.isNullOrBlank() -> {
                val bins = 64
                val bits = buildList {
                    for (ch in bitfieldHex) {
                        val v = ch.digitToIntOrNull(16) ?: continue
                        for (b in 3 downTo 0) add(((v shr b) and 1) == 1)
                    }
                }
                if (bits.isEmpty()) return@Canvas
                val cellW = size.width / bins.toFloat()
                for (i in 0 until bins) {
                    val start = (i * bits.size) / bins
                    val end = (((i + 1) * bits.size) / bins).coerceAtLeast(start + 1).coerceAtMost(bits.size)
                    val doneCount = bits.subList(start, end).count { it }
                    val frac = doneCount.toFloat() / (end - start).coerceAtLeast(1)
                    if (frac > 0.02f) {
                        drawRect(
                            color = c.accent.copy(alpha = 0.25f + frac * 0.75f),
                            topLeft = Offset(i * cellW + 0.5f, 0f),
                            size = Size((cellW - 1f).coerceAtLeast(1f), size.height),
                        )
                    }
                }
            }
            chunks.isNotEmpty() -> {
                val total = chunks.maxOf { it.endByte + 1L }.coerceAtLeast(1L).toFloat()
                for (ch in chunks) {
                    val startX = (ch.startByte.toFloat() / total) * size.width
                    val doneW = (ch.downloadedBytes.toFloat() / total) * size.width
                    if (doneW > 0.5f) {
                        drawRect(
                            color = if (ch.done) c.success else c.accent,
                            topLeft = Offset(startX, 0f),
                            size = Size((doneW - 1f).coerceAtLeast(1f), size.height),
                        )
                    }
                }
            }
            else -> {
                val w = size.width * fallbackProgress.coerceIn(0f, 1f)
                if (w > 0.5f) {
                    drawRect(color = c.accent, topLeft = Offset.Zero, size = Size(w, size.height))
                }
            }
        }
    }
}

/**
 * Calm iOS / Linear segmented control with sliding elevated pill.
 */
@Composable
fun <T> SegmentedToggle(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = FetchTheme.colors
    val haptic = LocalHapticFeedback.current
    val idx = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val shape = RoundedCornerShape(14.dp)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(shape)
            .background(c.surfaceSubtle)
            .border(0.75.dp, c.hairline, shape)
            .padding(3.dp),
    ) {
        val segW = maxWidth / options.size.coerceAtLeast(1)
        val offset by animateDpAsState(
            targetValue = segW * idx,
            animationSpec = spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium),
            label = "seg_offset",
        )
        Box(
            modifier = Modifier
                .offset(x = offset)
                .width(segW)
                .fillMaxHeight()
                .clip(RoundedCornerShape(11.dp))
                .background(if (c.isDark) c.surfaceElevated else Color.White)
                .border(0.5.dp, c.hairline, RoundedCornerShape(11.dp)),
        )
        Row(modifier = Modifier.fillMaxSize()) {
            options.forEach { (value, label) ->
                val isSel = value == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(11.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            if (!isSel) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelect(value)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSel) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isSel) c.textPrimary else c.textSecondary,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun SectionHeader(title: String, trailing: String? = null, modifier: Modifier = Modifier) {
    val c = FetchTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = c.textTertiary,
        )
        if (trailing != null) {
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelSmall,
                color = c.textTertiary,
            )
        }
    }
}

@Composable
fun GroupedListContainer(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    TonalCard(modifier = modifier.fillMaxWidth(), cornerRadius = 22.dp) {
        Column(modifier = Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
fun GroupHairline() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 16.dp),
        thickness = 0.75.dp,
        color = FetchTheme.colors.hairline,
    )
}

@Composable
fun GroupedNavRow(
    title: String,
    subtitle: String? = null,
    dotColor: Color? = null,
    trailingText: String? = null,
    onClick: () -> Unit,
) {
    val c = FetchTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dotColor != null) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = c.textPrimary)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = c.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!trailingText.isNullOrBlank()) {
            Text(trailingText, style = MaterialTheme.typography.bodySmall, color = c.textTertiary)
            Spacer(Modifier.width(4.dp))
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = c.textTertiary, modifier = Modifier.size(18.dp))
    }
}

@Composable
fun TinyBadge(label: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(
            text = label,
            color = color,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.35.sp,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * Confirmation dialog required before deleting any task.
 * The "Also delete file(s) from device" checkbox ALWAYS resets to UNCHECKED on every open.
 */
@Composable
fun DeleteConfirmDialog(
    displayTitle: String,
    isCompleted: Boolean,
    hasFiles: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (deleteFiles: Boolean) -> Unit,
) {
    val c = FetchTheme.colors
    // Deliberately never remembered across openings (fresh key per dialog composition).
    var deleteWithFile by remember(displayTitle, isCompleted) { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.surfaceElevated,
        icon = {
            Icon(
                Icons.Rounded.DeleteOutline,
                contentDescription = null,
                tint = if (deleteWithFile) c.danger else c.textSecondary,
                modifier = Modifier.size(26.dp),
            )
        },
        title = {
            Text(
                text = stringResource(if (isCompleted) R.string.dlg_delete_history_title else R.string.dlg_delete_task_title),
                color = c.textPrimary,
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = displayTitle,
                    color = c.textSecondary,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (hasFiles) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (deleteWithFile) c.danger.copy(alpha = 0.12f) else c.surfaceSubtle)
                            .border(
                                width = 0.75.dp,
                                color = if (deleteWithFile) c.danger.copy(alpha = 0.4f) else c.hairline,
                                shape = RoundedCornerShape(12.dp),
                            )
                            .clickable { deleteWithFile = !deleteWithFile }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = deleteWithFile,
                            onCheckedChange = { deleteWithFile = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = c.danger,
                                checkmarkColor = Color.White,
                                uncheckedColor = c.textSecondary,
                            ),
                        )
                        Text(
                            text = stringResource(if (isCompleted) R.string.dlg_delete_file_check else R.string.dlg_delete_parts_check),
                            color = if (deleteWithFile) c.danger else c.textPrimary,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(deleteWithFile) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (deleteWithFile) c.danger else c.accent,
                    contentColor = if (deleteWithFile) Color.White else c.onAccent,
                ),
            ) {
                Text(
                    text = stringResource(if (deleteWithFile) R.string.btn_delete_with_file else R.string.btn_delete),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.btn_cancel), color = c.textSecondary)
            }
        },
    )
}

@Composable
fun EmptyStateView(
    icon: ImageVector,
    title: String,
    subtitle: String,
    clipboardPreview: String? = null,
    onPasteClipboard: ((String) -> Unit)? = null,
    onAddLink: (() -> Unit)? = null,
    onPickTorrent: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val c = FetchTheme.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(c.accentSoft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = c.accent, modifier = Modifier.size(32.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, color = c.textPrimary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = c.textSecondary, textAlign = TextAlign.Center)

        if (!clipboardPreview.isNullOrBlank() && onPasteClipboard != null) {
            Spacer(Modifier.height(20.dp))
            TonalCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onPasteClipboard(clipboardPreview) },
                cornerRadius = 18.dp,
                elevated = true,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.ContentPaste, null, tint = c.accent, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.clip_found), style = MaterialTheme.typography.labelMedium, color = c.accent)
                        Text(
                            clipboardPreview,
                            style = MaterialTheme.typography.bodySmall,
                            color = c.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(Icons.Rounded.ChevronRight, null, tint = c.textTertiary, modifier = Modifier.size(18.dp))
                }
            }
        }

        if (onAddLink != null || onPickTorrent != null) {
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (onAddLink != null) {
                    Button(
                        onClick = onAddLink,
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 11.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.onAccent),
                    ) {
                        Icon(Icons.Rounded.Add, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.clip_link_label), maxLines = 1, softWrap = false)
                    }
                }
                if (onPickTorrent != null) {
                    OutlinedButton(
                        onClick = onPickTorrent,
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 11.dp),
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
