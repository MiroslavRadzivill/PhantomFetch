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

    fun cachedVersion(): String? = null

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

    fun inspectTask(context: Context, taskId: String): TaskLiveDetails? = null

    fun setSelectedFiles(context: Context, taskId: String, selectedIndices: List<Int>): Boolean = false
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

data class TorrentFileEntry(
    val index: Int,
    val path: String,
    val length: Long,
    val completed: Long,
    val selected: Boolean,
)

data class TaskLiveDetails(
    val gid: String,
    val infoHash: String?,
    val peers: Int,
    val seeders: Int,
    val uploadSpeedBps: Long,
    val uploadedBytes: Long,
    val torrentState: String?,
    val bitfield: String?,
    val files: List<TorrentFileEntry>,
)
