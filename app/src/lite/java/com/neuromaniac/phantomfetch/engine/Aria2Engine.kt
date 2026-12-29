package com.neuromaniac.phantomfetch.engine

import android.content.Context
import com.neuromaniac.phantomfetch.data.DownloadTaskEntity
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Stub for flavors compiled without embedded aria2-next JNI.
 */
object Aria2Engine {
    const val isAvailable: Boolean = false

    fun version(context: Context): String? = null

    fun supportsUrl(url: String): Boolean = false

    fun isTorrentOrSpecial(url: String): Boolean = false

    fun ensureReady(context: Context, maxThreads: Int = 16): Boolean = false

    suspend fun download(
        context: Context,
        task: DownloadTaskEntity,
        headers: Map<String, String>,
        outputDir: File,
        maxThreads: Int,
        cancelled: AtomicBoolean,
        onProgress: suspend (downloaded: Long, total: Long, speedBps: Long, statusHint: String?) -> Unit,
    ): List<File> = throw UnsupportedOperationException("aria2-next не включён в эту сборку")

    fun pause(context: Context, taskId: String) {}

    fun remove(context: Context, taskId: String) {}

    fun saveSession(context: Context) {}

    fun restorePendingTasks(context: Context): List<RestoredAria2Task> = emptyList()
}

data class RestoredAria2Task(
    val gid: String,
    val name: String,
    val status: String,
    val totalBytes: Long,
    val completedBytes: Long,
    val speedBps: Long,
    val dir: String,
    val errorMessage: String?,
)
