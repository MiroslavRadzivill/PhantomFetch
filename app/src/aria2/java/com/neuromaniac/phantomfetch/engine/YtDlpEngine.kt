package com.neuromaniac.phantomfetch.engine

import android.content.Context
import java.io.File

/**
 * Stub implementation for the `aria2` flavor (no TikTok/yt-dlp/ffmpeg bloat).
 */
object YtDlpEngine {
    const val isAvailable: Boolean = false

    fun version(context: Context): String? = null

    fun download(
        context: Context,
        url: String,
        outputDir: File,
        preferredQuality: String,
        processId: String,
        ignoreSslErrors: Boolean = false,
        onProgress: (percent: Float, line: String) -> Unit,
    ): Result<File> = Result.failure(UnsupportedOperationException("Сборка aria2 не содержит yt-dlp"))

    fun cancel(processId: String) {}

    fun update(context: Context, nightly: Boolean): Result<String> =
        Result.failure(UnsupportedOperationException("Сборка aria2 не содержит yt-dlp"))
}
