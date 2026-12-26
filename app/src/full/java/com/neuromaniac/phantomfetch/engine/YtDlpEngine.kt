package com.neuromaniac.phantomfetch.engine

import android.content.Context
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full-flavor yt-dlp engine backed by youtubedl-android (Python + yt-dlp + FFmpeg, arm64-v8a).
 * Lazily initialized on first use so cold startup of PhantomFetch stays fast.
 */
object YtDlpEngine {
    const val isAvailable: Boolean = true
    private val initialized = AtomicBoolean(false)

    @Synchronized
    private fun ensureInit(context: Context) {
        if (initialized.get()) return
        val appCtx = context.applicationContext
        YoutubeDL.getInstance().init(appCtx)
        runCatching { FFmpeg.getInstance().init(appCtx) }
        initialized.set(true)
    }

    fun version(context: Context): String? = runCatching {
        ensureInit(context)
        YoutubeDL.getInstance().version(context.applicationContext)
    }.getOrNull()

    fun download(
        context: Context,
        url: String,
        outputDir: File,
        preferredQuality: String,
        processId: String,
        onProgress: (percent: Float, line: String) -> Unit,
    ): Result<File> = runCatching {
        ensureInit(context)
        outputDir.mkdirs()
        val maxHeight = preferredQuality.filter { it.isDigit() }.toIntOrNull() ?: 1080
        val request = YoutubeDLRequest(url).apply {
            addOption("-f", "bestvideo[height<=$maxHeight]+bestaudio/best[height<=$maxHeight]/best")
            addOption("--merge-output-format", "mp4")
            addOption("--no-playlist")
            addOption("--no-mtime")
            addOption("-o", File(outputDir, "%(title).80s.%(ext)s").absolutePath)
        }
        val response = YoutubeDL.getInstance().execute(request, processId) { progress, _, line ->
            onProgress(progress, line)
        }
        val produced = outputDir.listFiles()
            ?.filter { it.isFile && it.length() > 0L && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
            ?.maxByOrNull { it.lastModified() }
        produced ?: error(response.err.ifBlank { "yt-dlp не создал выходной файл" }.take(200))
    }

    fun cancel(processId: String) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
    }

    fun update(context: Context, nightly: Boolean): Result<String> = runCatching {
        ensureInit(context)
        val channel = if (nightly) YoutubeDL.UpdateChannel.NIGHTLY else YoutubeDL.UpdateChannel.STABLE
        val status = YoutubeDL.getInstance().updateYoutubeDL(context.applicationContext, channel)
        val ver = YoutubeDL.getInstance().version(context.applicationContext)
        when (status) {
            YoutubeDL.UpdateStatus.DONE -> "Обновлено: ${ver ?: "ok"}"
            YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Уже актуально: ${ver ?: "ok"}"
            else -> "Статус: $status"
        }
    }
}
