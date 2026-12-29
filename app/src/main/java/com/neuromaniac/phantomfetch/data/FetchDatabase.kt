package com.neuromaniac.phantomfetch.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import kotlinx.coroutines.flow.Flow

class FetchConverters {
    @TypeConverter
    fun statusToString(value: DownloadStatus): String = value.name

    @TypeConverter
    fun stringToStatus(value: String): DownloadStatus =
        runCatching { DownloadStatus.valueOf(value) }.getOrDefault(DownloadStatus.FAILED)
}

@Dao
interface DownloadDao {
    @Query("SELECT * FROM downloads ORDER BY createdAtMs DESC")
    fun observeAll(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM downloads WHERE status IN ('QUEUED', 'RUNNING', 'PAUSED', 'WAITING_NETWORK', 'FAILED') ORDER BY priority DESC, createdAtMs DESC")
    fun observeQueue(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM downloads WHERE status = 'COMPLETED' ORDER BY updatedAtMs DESC")
    fun observeHistory(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM downloads WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DownloadTaskEntity?

    @Query("SELECT * FROM downloads WHERE canonicalUrl = :canonicalUrl AND status IN ('QUEUED', 'RUNNING', 'PAUSED', 'WAITING_NETWORK') LIMIT 1")
    suspend fun findActiveByCanonicalUrl(canonicalUrl: String): DownloadTaskEntity?

    @Query("SELECT * FROM downloads WHERE publishedUri = :publishedUri LIMIT 1")
    suspend fun findByPublishedUri(publishedUri: String): DownloadTaskEntity?

    @Query("SELECT * FROM downloads WHERE status = :status ORDER BY priority DESC, createdAtMs ASC")
    suspend fun getByStatus(status: DownloadStatus): List<DownloadTaskEntity>

    @Query("SELECT COUNT(*) FROM downloads WHERE status = 'RUNNING'")
    suspend fun countRunning(): Int

    @Query("SELECT COUNT(*) FROM downloads WHERE status = 'WAITING_NETWORK'")
    suspend fun countWaitingNetwork(): Int

    @Query("SELECT COUNT(*) FROM downloads WHERE status IN ('RUNNING', 'QUEUED')")
    suspend fun countRunningOrQueued(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(task: DownloadTaskEntity)

    @Query("UPDATE downloads SET status = :status, speedBps = 0, updatedAtMs = :now WHERE id = :id")
    suspend fun updateStatus(id: String, status: DownloadStatus, now: Long = System.currentTimeMillis())

    @Query("UPDATE downloads SET downloadedBytes = :downloaded, totalBytes = :total, speedBps = :speed, updatedAtMs = :now WHERE id = :id")
    suspend fun updateProgress(id: String, downloaded: Long, total: Long, speed: Long, now: Long = System.currentTimeMillis())

    @Query("DELETE FROM downloads WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface ChunkDao {
    @Query("SELECT * FROM chunks WHERE taskId = :taskId ORDER BY chunkIndex ASC")
    fun observeChunks(taskId: String): Flow<List<DownloadChunkEntity>>

    @Query("SELECT * FROM chunks ORDER BY taskId ASC, chunkIndex ASC")
    fun observeAllChunks(): Flow<List<DownloadChunkEntity>>

    @Query("SELECT * FROM chunks WHERE taskId = :taskId ORDER BY chunkIndex ASC")
    suspend fun getChunks(taskId: String): List<DownloadChunkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(chunks: List<DownloadChunkEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(chunk: DownloadChunkEntity)

    @Query("DELETE FROM chunks WHERE taskId = :taskId")
    suspend fun deleteForTask(taskId: String)
}

@Database(
    entities = [DownloadTaskEntity::class, DownloadChunkEntity::class],
    version = 2,
    exportSchema = true,
)
@TypeConverters(FetchConverters::class)
abstract class FetchDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao
    abstract fun chunkDao(): ChunkDao

    companion object {
        @Volatile
        private var instance: FetchDatabase? = null

        fun get(context: Context): FetchDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    FetchDatabase::class.java,
                    "phantomfetch.db",
                ).fallbackToDestructiveMigration(true).build().also { instance = it }
            }
    }
}
