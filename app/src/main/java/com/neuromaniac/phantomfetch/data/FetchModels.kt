package com.neuromaniac.phantomfetch.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class DownloadStatus {
    QUEUED,
    RUNNING,
    PAUSED,
    WAITING_NETWORK,
    COMPLETED,
    FAILED,
}

enum class NetworkPolicy {
    ANY,
    WIFI_ONLY,
    UNMETERED,
}

enum class GlassLevel {
    FULL,
    LIGHT,
    OFF,
}

enum class ThemeMode {
    OBSIDIAN,
    OLED,
    LIGHT,
}

enum class AccentStyle {
    ICE,
    INDIGO,
    EMERALD,
    DYNAMIC,
}

enum class DownloadFolderMode {
    DEFAULT,
    DOWNLOADS,
    CUSTOM,
}

@Entity(
    tableName = "downloads",
    indices = [
        Index(value = ["canonicalUrl"]),
        Index(value = ["status"]),
    ],
)
data class DownloadTaskEntity(
    @PrimaryKey val id: String,
    val url: String,
    val originalUrl: String,
    val canonicalUrl: String,
    val fileName: String,
    val mimeType: String? = null,
    val sourcePackage: String? = null,
    val subDir: String = "Other",
    val partPath: String,
    val publishedUri: String? = null,
    val totalBytes: Long = -1L,
    val downloadedBytes: Long = 0L,
    val speedBps: Long = 0L,
    val etag: String? = null,
    val acceptRanges: Boolean = false,
    val headersJson: String = "{}",
    val first64kSha256: String? = null,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val errorMessage: String? = null,
    val isHls: Boolean = false,
    val useYtDlp: Boolean = false,
    val isFromIntercept: Boolean = false,
    val forceOverridePolicy: Boolean = false,
    val priority: Int = 0,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "chunks",
    primaryKeys = ["taskId", "chunkIndex"],
    foreignKeys = [
        ForeignKey(
            entity = DownloadTaskEntity::class,
            parentColumns = ["id"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class DownloadChunkEntity(
    val taskId: String,
    val chunkIndex: Int,
    val startByte: Long,
    val endByte: Long,
    val downloadedBytes: Long = 0L,
    val done: Boolean = false,
)
