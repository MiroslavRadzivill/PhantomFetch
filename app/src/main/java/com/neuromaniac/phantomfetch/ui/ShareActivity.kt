package com.neuromaniac.phantomfetch.ui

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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.neuromaniac.phantomfetch.engine.ExtractedMedia
import com.neuromaniac.phantomfetch.engine.HlsDownloader
import com.neuromaniac.phantomfetch.engine.MediaStreamOption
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
 * - Direct files/HLS: immediately enqueues with zero UI clicks.
 * - Video platforms (TikTok/X/VK/Rutube/Likee): if autoDownloadBest is ON, starts the best
 *   clean video stream right away (1-tap!) instead of forcing another picker screen.
 * - High-contrast dark sheet scrim so text is always crisp over bright videos.
 * - Never saves raw HTML page junk when a platform extraction fails.
 */
class ShareActivity : ComponentActivity() {

    private val urlRegex = Regex("""https?://[^\s"'<>]+""")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val rawText = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            Intent.ACTION_VIEW -> intent.dataString.orEmpty()
            else -> ""
        }
        val url = urlRegex.find(rawText)?.value
        if (url == null) {
            Toast.makeText(this, "Ссылка не найдена", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val app = applicationContext as PhantomFetchApp
        val needsYtDlp = VideoExtractor.isYtDlpPlatformUrl(url)
        if (!VideoExtractor.isSupportedUrl(url) && !needsYtDlp) {
            enqueueDirect(app, url, null, null, emptyMap(), HlsDownloader.isHlsUrl(url))
            Toast.makeText(this, "PhantomFetch: добавлено в очередь", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        if (needsYtDlp && YtDlpEngine.isAvailable) {
            enqueueDirect(app, url, null, "video/mp4", emptyMap(), false, originalUrl = url, useYtDlp = true)
            Toast.makeText(this, "yt-dlp: добавлено в очередь", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val autoBest = app.prefs.current().autoDownloadBest
        setContent {
            PhantomFetchTheme {
                var loading by remember { mutableStateOf(true) }
                var media by remember { mutableStateOf<ExtractedMedia?>(null) }
                var error by remember { mutableStateOf<String?>(null) }

                LaunchedEffect(url) {
                    if (needsYtDlp && !YtDlpEngine.isAvailable) {
                        loading = false
                        error = "Для этой площадки нужна сборка PhantomFetch full (с yt-dlp)."
                        return@LaunchedEffect
                    }
                    val result = withContext(Dispatchers.IO) {
                        runCatching { VideoExtractor.extract(url, OkHttpClient()) }.getOrNull()
                    }
                    if (result != null) {
                        val bestVideo = result.streams.firstOrNull { !it.isAudioOnly } ?: result.streams.firstOrNull()
                        if (autoBest && bestVideo != null) {
                            enqueueDirect(app, bestVideo.url, result.title, bestVideo.mimeType, bestVideo.headers, bestVideo.isHls, originalUrl = url)
                            Toast.makeText(this@ShareActivity, "${result.platform}: скачиваю лучшее качество", Toast.LENGTH_SHORT).show()
                            finish()
                            return@LaunchedEffect
                        }
                        if (autoBest && result.slideshowImageUrls.isNotEmpty()) {
                            result.slideshowImageUrls.forEachIndexed { idx, imgUrl ->
                                enqueueDirect(app, imgUrl, "${result.title}_$idx.jpg", "image/jpeg", emptyMap(), false, originalUrl = url)
                            }
                            Toast.makeText(this@ShareActivity, "Скачиваю фото (${result.slideshowImageUrls.size})", Toast.LENGTH_SHORT).show()
                            finish()
                            return@LaunchedEffect
                        }
                        loading = false
                        media = result
                    } else if (YtDlpEngine.isAvailable) {
                        enqueueDirect(app, url, null, "video/mp4", emptyMap(), false, originalUrl = url, useYtDlp = true)
                        Toast.makeText(this@ShareActivity, "Передано в yt-dlp", Toast.LENGTH_SHORT).show()
                        finish()
                        return@LaunchedEffect
                    } else {
                        loading = false
                        error = "Сайт не отдал поток напрямую (нужна сборка full с yt-dlp или VPN/куки)."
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
                                        Text("Достаём видео...", color = FetchPalette.TextPrimary, fontSize = 15.sp)
                                    }
                                }
                                media != null -> {
                                    val m = media!!
                                    Text("${m.platform} • ${m.title}", color = FetchPalette.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 2)
                                    m.streams.forEach { opt ->
                                        StreamRow(opt) {
                                            enqueueDirect(app, opt.url, m.title, opt.mimeType, opt.headers, opt.isHls, originalUrl = url)
                                            Toast.makeText(this@ShareActivity, "Скачивание началось", Toast.LENGTH_SHORT).show()
                                            finish()
                                        }
                                    }
                                    if (m.slideshowImageUrls.isNotEmpty()) {
                                        Button(
                                            onClick = {
                                                m.slideshowImageUrls.forEachIndexed { idx, imgUrl ->
                                                    enqueueDirect(app, imgUrl, "${m.title}_$idx.jpg", "image/jpeg", emptyMap(), false, originalUrl = url)
                                                }
                                                Toast.makeText(this@ShareActivity, "Слайдшоу (${m.slideshowImageUrls.size} фото) добавлено", Toast.LENGTH_SHORT).show()
                                                finish()
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = FetchPalette.AccentCyan, contentColor = Color(0xFF06131C)),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Text("Скачать фото (${m.slideshowImageUrls.size})")
                                        }
                                    }
                                }
                                else -> {
                                    Text("Не удалось достать видео", color = FetchPalette.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                                    Text(error ?: "Ошибка", color = FetchPalette.TextSecondary, fontSize = 13.sp)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(
                                            onClick = { finish() },
                                            colors = ButtonDefaults.buttonColors(containerColor = FetchPalette.AccentCyan, contentColor = Color(0xFF06131C)),
                                        ) { Text("Закрыть") }
                                        TextButton(onClick = {
                                            val clip = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                            clip.setPrimaryClip(android.content.ClipData.newPlainText("url", url))
                                            Toast.makeText(this@ShareActivity, "Ссылка скопирована", Toast.LENGTH_SHORT).show()
                                            finish()
                                        }) { Text("Копировать ссылку", color = FetchPalette.TextSecondary) }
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
    ) {
        lifecycleScope.launch(Dispatchers.IO) {
            val fileName = FilenameSanitizer.sanitize(title, streamUrl, mimeType)
            val subDir = FetchBridgeProvider.classifySubDir(fileName, mimeType)
            val id = UUID.randomUUID().toString()
            val stagingDir = File(getExternalFilesDir("staging"), id).apply { mkdirs() }
            val task = DownloadTaskEntity(
                id = id,
                url = streamUrl,
                originalUrl = originalUrl,
                canonicalUrl = FetchBridgeProvider.canonicalizeUrl(streamUrl),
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
            DownloadService.start(app, DownloadService.ACTION_PROCESS_QUEUE)
        }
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
            if (opt.sizeBytes > 0L) DownloadService.formatBytes(opt.sizeBytes) else "Скачать",
            color = FetchPalette.AccentCyan,
            fontSize = 13.sp,
        )
    }
}
