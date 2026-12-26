package com.neuromaniac.phantomfetch.engine

import android.content.Context
import java.io.File

/**
 * Stub implementation for the `lite` flavor (~13 MB APK, zero Python/ffmpeg).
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
    ): Result<File> = Result.failure(UnsupportedOperationException("Установлена версия lite без yt-dlp"))

    fun cancel(processId: String) {}

    fun update(context: Context, nightly: Boolean): Result<String> =
        Result.failure(UnsupportedOperationException("Установлена версия lite без yt-dlp"))
}
