package com.neuromaniac.phantomfetch.ui

import androidx.compose.ui.res.stringResource
import com.neuromaniac.phantomfetch.R

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.neuromaniac.phantomfetch.PhantomFetchApp
import com.neuromaniac.phantomfetch.data.DownloadStatus
import com.neuromaniac.phantomfetch.data.DownloadTaskEntity
import com.neuromaniac.phantomfetch.data.FilenameSanitizer
import com.neuromaniac.phantomfetch.engine.Aria2Engine
import com.neuromaniac.phantomfetch.engine.ExtractedMedia
import com.neuromaniac.phantomfetch.engine.HlsDownloader
import com.neuromaniac.phantomfetch.engine.MediaStreamOption
import com.neuromaniac.phantomfetch.engine.VariantUpdater
import com.neuromaniac.phantomfetch.engine.VideoExtractor
import com.neuromaniac.phantomfetch.engine.YtDlpEngine
import com.neuromaniac.phantomfetch.service.DownloadService
import com.neuromaniac.phantomfetch.service.FetchBridgeProvider
import com.neuromaniac.phantomfetch.ui.theme.FetchPalette
import com.neuromaniac.phantomfetch.ui.theme.GlassCard
import com.neuromaniac.phantomfetch.ui.theme.PhantomFetchTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Translucent share/view handler:
 * - Direct files/HLS/magnet/.torrent/sftp/ed2k: immediately enqueues with zero UI clicks.
 * - Video platforms (TikTok/X/VK/Rutube/Likee): only used when available.
 */
class ShareActivity : ComponentActivity() {

    private val urlRegex = Regex("""(?:https?|sftp)://[^\s"'<>]+|magnet:\?[^\s"'<>]+|ed2k://[^\s"'<>]+""", RegexOption.IGNORE_CASE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = applicationContext as PhantomFetchApp

        // Handle local/content .torrent files.
        val dataUri = intent?.data
        if (intent?.action == Intent.ACTION_VIEW && dataUri != null &&
            (dataUri.scheme == "content" || dataUri.scheme == "file")
        ) {
            if (!Aria2Engine.isAvailable) {
                Toast.makeText(this, getString(R.string.toast_need_aria2_torrent), Toast.LENGTH_LONG).show()
                finish()
                return
            }
            val torrentDir = File(filesDir, "torrents").apply { mkdirs() }
            val tmpFile = File(torrentDir, "${UUID.randomUUID()}.torrent.tmp")
            val copied = runCatching {
                contentResolver.openInputStream(dataUri)?.use { inp ->
                    tmpFile.outputStream().use { out -> inp.copyTo(out) }
                } != null && tmpFile.length() > 0L
            }.getOrDefault(false)
            if (copied) {
                val sha256 = sha256Hex(tmpFile)
                val localFile = File(torrentDir, "$sha256.torrent")
                if (!localFile.exists()) {
                    if (!tmpFile.renameTo(localFile)) {
                        tmpFile.copyTo(localFile, overwrite = true)
                        tmpFile.delete()
                    }
                } else {
                    tmpFile.delete()
                }
                val displayName = resolveDisplayName(dataUri)
                enqueueDirect(
                    app = app,
                    streamUrl = "file://${localFile.absolutePath}",
                    title = displayName,
                    mimeType = "application/x-bittorrent",
                    headers = emptyMap(),
                    isHls = false,
                    originalUrl = displayName,
                    canonicalOverride = "torrent:$sha256",
                    toastOnDone = getString(R.string.toast_torrent_added),
                    finishAfter = true,
                )
            } else {
                tmpFile.delete()
                Toast.makeText(this, getString(R.string.toast_torrent_read_err), Toast.LENGTH_SHORT).show()
                finish()
            }
            return
        }

        val rawText = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            Intent.ACTION_VIEW -> intent.dataString.orEmpty()
            else -> ""
        }
        val url = urlRegex.find(rawText)?.value
        if (url == null) {
            Toast.makeText(this, getString(R.string.toast_no_link), Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        if (Aria2Engine.isTorrentOrSpecial(url)) {
            if (!Aria2Engine.isAvailable && !url.lowercase().startsWith("http")) {
                Toast.makeText(this, getString(R.string.toast_need_aria2_special), Toast.LENGTH_LONG).show()
                finish()
                return
            }
            enqueueDirect(
                app = app,
                streamUrl = url,
                title = null,
                mimeType = null,
                headers = emptyMap(),
                isHls = HlsDownloader.isHlsUrl(url),
                toastOnDone = getString(R.string.toast_added_queue_app),
                finishAfter = true,
            )
            return
        }

        val needsYtDlp = VideoExtractor.isYtDlpPlatformUrl(url)
        if (!VideoExtractor.isSupportedUrl(url) && !needsYtDlp) {
            enqueueDirect(
                app = app,
                streamUrl = url,
                title = null,
                mimeType = null,
                headers = emptyMap(),
                isHls = HlsDownloader.isHlsUrl(url),
                toastOnDone = getString(R.string.toast_added_queue_app),
                finishAfter = true,
            )
            return
        }
        if (needsYtDlp && YtDlpEngine.isAvailable) {
            enqueueDirect(app, url, null, "video/mp4", emptyMap(), false, originalUrl = url, useYtDlp = true)
            Toast.makeText(this, getString(R.string.toast_ytdlp_added), Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val autoBest = app.prefs.current().autoDownloadBest
        setContent {
            PhantomFetchTheme {
                var loading by remember { mutableStateOf(true) }
                var media by remember { mutableStateOf<ExtractedMedia?>(null) }
                var error by remember { mutableStateOf<String?>(null) }
                val uiScope = rememberCoroutineScope()
                val recommendedTarget = remember { VariantUpdater.recommendedYtDlpTarget() }
                var downloadingUpgrade by remember { mutableStateOf(false) }
                var upgradeProgress by remember { mutableFloatStateOf(-1f) }
                var upgradeStatus by remember { mutableStateOf<String?>(null) }
                var downloadedApk by remember { mutableStateOf<File?>(null) }

                LaunchedEffect(url) {
                    if (needsYtDlp && !YtDlpEngine.isAvailable) {
                        loading = false
                        error = getString(R.string.share_need_ytdlp_fmt, recommendedTarget.label)
                        return@LaunchedEffect
                    }
                    val result = withContext(Dispatchers.IO) {
                        runCatching { VideoExtractor.extract(url, OkHttpClient()) }.getOrNull()
                    }
                    if (result != null) {
                        val bestVideo = result.streams.firstOrNull { !it.isAudioOnly } ?: result.streams.firstOrNull()
                        if (autoBest && bestVideo != null) {
                            enqueueDirect(app, bestVideo.url, result.title, bestVideo.mimeType, bestVideo.headers, bestVideo.isHls, originalUrl = url)
                            Toast.makeText(this@ShareActivity, getString(R.string.toast_best_quality, result.platform), Toast.LENGTH_SHORT).show()
                            finish()
                            return@LaunchedEffect
                        }
                        if (autoBest && result.slideshowImageUrls.isNotEmpty()) {
                            result.slideshowImageUrls.forEachIndexed { idx, imgUrl ->
                                enqueueDirect(app, imgUrl, "${result.title}_$idx.jpg", "image/jpeg", emptyMap(), false, originalUrl = url)
                            }
                            Toast.makeText(this@ShareActivity, getString(R.string.toast_downloading_photos, result.slideshowImageUrls.size), Toast.LENGTH_SHORT).show()
                            finish()
                            return@LaunchedEffect
                        }
                        loading = false
                        media = result
                    } else if (YtDlpEngine.isAvailable) {
                        enqueueDirect(app, url, null, "video/mp4", emptyMap(), false, originalUrl = url, useYtDlp = true)
                        Toast.makeText(this@ShareActivity, getString(R.string.toast_sent_ytdlp), Toast.LENGTH_SHORT).show()
                        finish()
                        return@LaunchedEffect
                    } else {
                        loading = false
                        error = getString(R.string.share_direct_failed_fmt, recommendedTarget.label)
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x66000000))
                        .clickable { finish() }
                        .padding(16.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    GlassCard(
                        glassLevel = app.prefs.current().glassLevel,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xF2101218), RoundedCornerShape(24.dp))
                            .clickable(enabled = false) { },
                        cornerRadius = 24.dp,
                    ) {
                        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            when {
                                loading -> {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        CircularProgressIndicator(color = FetchPalette.AccentCyan)
                                        Text(stringResource(R.string.share_extracting), color = FetchPalette.TextPrimary, fontSize = 15.sp)
                                    }
                                }
                                media != null -> {
                                    val m = media!!
                                    Text("${m.platform} • ${m.title}", color = FetchPalette.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 2)
                                    m.streams.forEach { opt ->
                                        StreamRow(opt) {
                                            enqueueDirect(app, opt.url, m.title, opt.mimeType, opt.headers, opt.isHls, originalUrl = url)
                                            Toast.makeText(this@ShareActivity, getString(R.string.toast_download_started), Toast.LENGTH_SHORT).show()
                                            finish()
                                        }
                                    }
                                    if (m.slideshowImageUrls.isNotEmpty()) {
                                        Button(
                                            onClick = {
                                                m.slideshowImageUrls.forEachIndexed { idx, imgUrl ->
                                                    enqueueDirect(app, imgUrl, "${m.title}_$idx.jpg", "image/jpeg", emptyMap(), false, originalUrl = url)
                                                }
                                                Toast.makeText(this@ShareActivity, getString(R.string.toast_slideshow_added, m.slideshowImageUrls.size), Toast.LENGTH_SHORT).show()
                                                finish()
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = FetchPalette.AccentCyan, contentColor = Color(0xFF06131C)),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Text(stringResource(R.string.btn_download_photos, m.slideshowImageUrls.size))
                                        }
                                    }
                                }
                                else -> {
                                    Text(stringResource(R.string.share_extract_failed), color = FetchPalette.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                                    Text(error ?: stringResource(R.string.share_error_default), color = FetchPalette.TextSecondary, fontSize = 13.sp)
                                    if (downloadingUpgrade) {
                                        if (upgradeProgress >= 0f) {
                                            LinearProgressIndicator(
                                                progress = { upgradeProgress.coerceIn(0f, 1f) },
                                                modifier = Modifier.fillMaxWidth(),
                                                color = FetchPalette.AccentCyan,
                                            )
                                        } else {
                                            LinearProgressIndicator(
                                                modifier = Modifier.fillMaxWidth(),
                                                color = FetchPalette.AccentCyan,
                                            )
                                        }
                                    }
                                    upgradeStatus?.let { msg ->
                                        Text(msg, color = FetchPalette.AccentCyan, fontSize = 12.sp)
                                    }
                                    if (!YtDlpEngine.isAvailable) {
                                        Button(
                                            enabled = !downloadingUpgrade,
                                            modifier = Modifier.fillMaxWidth(),
                                            onClick = {
                                                val readyApk = downloadedApk
                                                if (readyApk != null && readyApk.exists()) {
                                                    VariantUpdater.launchInstall(this@ShareActivity, readyApk)
                                                        .onSuccess { hint ->
                                                            if (hint != null) upgradeStatus = hint
                                                        }
                                                        .onFailure { e ->
                                                            upgradeStatus = e.message ?: getString(R.string.upgrade_install_err)
                                                        }
                                                    return@Button
                                                }
                                                downloadingUpgrade = true
                                                upgradeProgress = -1f
                                                upgradeStatus = getString(R.string.upgrade_searching_fmt, recommendedTarget.label)
                                                uiScope.launch {
                                                    val assetRes = VariantUpdater.fetchLatestVariantAsset(recommendedTarget)
                                                    val asset = assetRes.getOrElse { err ->
                                                        downloadingUpgrade = false
                                                        upgradeStatus = err.message ?: getString(R.string.upgrade_release_err)
                                                        return@launch
                                                    }
                                                    upgradeStatus = getString(R.string.upgrade_downloading_fmt, asset.variant.label, asset.tag)
                                                    val dlRes = VariantUpdater.downloadAndVerify(this@ShareActivity, asset) { done, total ->
                                                        uiScope.launch(Dispatchers.Main) {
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
                                                        upgradeStatus = getString(R.string.upgrade_sha_ok)
                                                        VariantUpdater.launchInstall(this@ShareActivity, apk)
                                                            .onSuccess { hint ->
                                                                if (hint != null) upgradeStatus = hint
                                                            }
                                                            .onFailure { e ->
                                                                upgradeStatus = e.message ?: getString(R.string.upgrade_install_err)
                                                            }
                                                    }.onFailure { err ->
                                                        upgradeStatus = err.message ?: getString(R.string.upgrade_dl_err)
                                                    }
                                                }
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = FetchPalette.AccentCyan, contentColor = Color(0xFF06131C)),
                                        ) {
                                            Text(
                                                when {
                                                    downloadedApk != null -> stringResource(R.string.upgrade_btn_install_fmt, downloadedApk!!.name.substringBeforeLast('.'))
                                                    downloadingUpgrade -> stringResource(R.string.upgrade_btn_downloading)
                                                    else -> stringResource(R.string.upgrade_btn_download_fmt, recommendedTarget.label, recommendedTarget.approxSize)
                                                },
                                            )
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(onClick = { finish() }) { Text(stringResource(R.string.btn_close), color = FetchPalette.TextSecondary) }
                                        TextButton(onClick = {
                                            val clip = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                            clip.setPrimaryClip(android.content.ClipData.newPlainText("url", url))
                                            Toast.makeText(this@ShareActivity, getString(R.string.toast_link_copied), Toast.LENGTH_SHORT).show()
                                            finish()
                                        }) { Text(stringResource(R.string.btn_copy_link), color = FetchPalette.AccentCyan) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun enqueueDirect(
        app: PhantomFetchApp,
        streamUrl: String,
        title: String?,
        mimeType: String?,
        headers: Map<String, String>,
        isHls: Boolean,
        originalUrl: String = streamUrl,
        useYtDlp: Boolean = false,
        canonicalOverride: String? = null,
        toastOnDone: String? = null,
        finishAfter: Boolean = false,
    ) {
        lifecycleScope.launch(Dispatchers.IO) {
            val canonical = canonicalOverride ?: FetchBridgeProvider.canonicalizeUrl(streamUrl)
            val existing = app.db.downloadDao().findActiveByCanonicalUrl(canonical)
            if (existing == null) {
                val fileName = FilenameSanitizer.sanitize(title, streamUrl, mimeType)
                val subDir = FetchBridgeProvider.classifySubDir(fileName, mimeType)
                val id = UUID.randomUUID().toString()
                val stagingDir = File(getExternalFilesDir("staging"), id).apply { mkdirs() }
                val task = DownloadTaskEntity(
                    id = id,
                    url = streamUrl,
                    originalUrl = originalUrl,
                    canonicalUrl = canonical,
                    fileName = fileName,
                    mimeType = mimeType,
                    subDir = subDir,
                    partPath = File(stagingDir, "$fileName.part").absolutePath,
                    headersJson = JSONObject(headers).toString(),
                    isHls = isHls,
                    useYtDlp = useYtDlp,
                    status = DownloadStatus.QUEUED,
                )
                app.db.downloadDao().upsert(task)
            }
            withContext(Dispatchers.Main) {
                DownloadService.start(app, DownloadService.ACTION_PROCESS_QUEUE)
                if (toastOnDone != null) {
                    val msg = if (existing != null) getString(R.string.toast_already_queued, existing.fileName) else toastOnDone
                    Toast.makeText(this@ShareActivity, msg, Toast.LENGTH_SHORT).show()
                }
                if (finishAfter) {
                    finish()
                }
            }
        }
    }

    private fun resolveDisplayName(uri: android.net.Uri): String {
        runCatching {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val name = c.getString(0)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "torrent.torrent" } ?: "torrent.torrent"
    }

    private fun sha256Hex(file: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { inp ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = inp.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}

@androidx.compose.runtime.Composable
private fun StreamRow(opt: MediaStreamOption, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0x1CFFFFFF))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(opt.label, color = FetchPalette.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Text(
            if (opt.sizeBytes > 0L) DownloadService.formatBytes(opt.sizeBytes) else stringResource(R.string.btn_download),
            color = FetchPalette.AccentCyan,
            fontSize = 13.sp,
        )
    }
}
