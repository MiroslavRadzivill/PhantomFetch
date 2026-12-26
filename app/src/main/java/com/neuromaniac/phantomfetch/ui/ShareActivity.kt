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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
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
 * Translucent glass share/view handler: extracts streams for supported video platforms
 * (TikTok/X/VK/Rutube/Likee) or immediately enqueues direct files/HLS without forcing
 * a full jump into MainActivity.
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
        if (!VideoExtractor.isSupportedUrl(url)) {
            enqueueDirect(app, url, null, null, emptyMap(), HlsDownloader.isHlsUrl(url))
            Toast.makeText(this, "PhantomFetch: добавлено в очередь", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        setContent {
            PhantomFetchTheme {
                var loading by remember { mutableStateOf(true) }
                var media by remember { mutableStateOf<ExtractedMedia?>(null) }
                var error by remember { mutableStateOf<String?>(null) }

                LaunchedEffect(url) {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { VideoExtractor.extract(url, OkHttpClient()) }.getOrNull()
                    }
                    loading = false
                    if (result != null) media = result else error = "Не удалось извлечь поток"
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable { finish() }
                        .padding(20.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    GlassCard(
                        glassLevel = app.prefs.current().glassLevel,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xD9101218), RoundedCornerShape(24.dp))
                            .clickable(enabled = false) { },
                        cornerRadius = 24.dp,
                    ) {
                        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            when {
                                loading -> {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        CircularProgressIndicator(color = FetchPalette.AccentCyan)
                                        Text("Разбираем ссылку...", color = FetchPalette.TextPrimary)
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
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Text("Скачать фото (${m.slideshowImageUrls.size})")
                                        }
                                    }
                                }
                                else -> {
                                    Text(error ?: "Ошибка", color = FetchPalette.AccentRose)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = {
                                            enqueueDirect(app, url, null, null, emptyMap(), HlsDownloader.isHlsUrl(url))
                                            finish()
                                        }) { Text("Качать как файл") }
                                        TextButton(onClick = { finish() }) { Text("Закрыть") }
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
            .background(Color(0x18FFFFFF))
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
