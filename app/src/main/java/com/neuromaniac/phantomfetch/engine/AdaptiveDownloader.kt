package com.neuromaniac.phantomfetch.engine

import android.os.StatFs
import com.neuromaniac.phantomfetch.data.DownloadChunkEntity
import com.neuromaniac.phantomfetch.data.DownloadDao
import com.neuromaniac.phantomfetch.data.ChunkDao
import com.neuromaniac.phantomfetch.data.DownloadTaskEntity
import com.neuromaniac.phantomfetch.data.FetchPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class NetworkLostException(message: String, cause: Throwable? = null) : IOException(message, cause)
class LinkExpiredException(val code: Int, message: String) : IOException(message)
class InsufficientSpaceException(message: String) : IOException(message)

/**
 * Multi-part downloader with:
 *  - statvfs free-space check + 512 MB system reserve.
 *  - Adaptive ramp-up (4 -> 8 -> 16) measured every 2s.
 *  - Per-domain concurrency backoff on HTTP 429 / 503.
 *  - Work-stealing midpoint split when a worker finishes early.
 *  - Room-persisted chunk offsets for crash/reboot resume.
 *  - Hot-swap URL compatibility verification (Content-Length + ETag or first 64 KB SHA-256).
 */
class AdaptiveDownloader(
    private val client: OkHttpClient,
    private val downloadDao: DownloadDao,
    private val chunkDao: ChunkDao,
    private val prefs: FetchPrefs,
) {
    private val reserveBytes = 512L * 1024L * 1024L

    data class ProbeInfo(
        val finalUrl: String,
        val totalBytes: Long,
        val acceptRanges: Boolean,
        val etag: String?,
        val mimeType: String?,
        val contentDisposition: String? = null,
    )

    fun parseHeaders(json: String): Map<String, String> = runCatching {
        val obj = JSONObject(json.ifBlank { "{}" })
        buildMap {
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                put(k, obj.optString(k))
            }
        }
    }.getOrDefault(emptyMap())

    suspend fun download(
        task: DownloadTaskEntity,
        cancelled: AtomicBoolean,
        onProgress: suspend (downloaded: Long, total: Long, speedBps: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val headers = parseHeaders(task.headersJson)
        val partFile = File(task.partPath)
        partFile.parentFile?.mkdirs()

        val probe = probeServer(task.url, headers)
        val host = runCatching { URI(probe.finalUrl).host.orEmpty() }.getOrDefault("")
        val domainCap = if (host.isNotBlank()) prefs.getDomainThreadCap(host) else null
        val configuredMax = prefs.current().maxThreadsPerFile

        // Verify disk space before allocating/downloading.
        if (probe.totalBytes > 0L) {
            val stat = StatFs(partFile.parentFile!!.absolutePath)
            val needed = (probe.totalBytes - partFile.length()).coerceAtLeast(0L) + reserveBytes
            if (stat.availableBytes < needed) {
                throw InsufficientSpaceException("Недостаточно места: нужно ${needed / (1024 * 1024)} МБ с резервом 512 МБ")
            }
        }

        // Honest reset if the remote file changed (ETag or Content-Length mismatch).
        val existingChunks = chunkDao.getChunks(task.id)
        val fileChanged = existingChunks.isNotEmpty() && (
            (task.totalBytes > 0L && probe.totalBytes > 0L && task.totalBytes != probe.totalBytes) ||
                (!task.etag.isNullOrBlank() && !probe.etag.isNullOrBlank() && task.etag != probe.etag)
            )
        if (fileChanged) {
            chunkDao.deleteForTask(task.id)
            partFile.delete()
        }

        val initialThreads = ChunkPlanner.initialThreadCount(probe.totalBytes, probe.acceptRanges, configuredMax, domainCap)
        val effectiveMime = probe.mimeType ?: task.mimeType
        val effectiveFileName = com.neuromaniac.phantomfetch.data.FilenameSanitizer.resolveBestName(
            preferredName = task.fileName,
            url = probe.finalUrl,
            originalUrl = task.originalUrl,
            contentDisposition = probe.contentDisposition,
            mimeType = effectiveMime,
        )
        val effectiveTask = task.copy(
            url = probe.finalUrl,
            fileName = effectiveFileName,
            subDir = com.neuromaniac.phantomfetch.service.FetchBridgeProvider.classifySubDir(effectiveFileName, effectiveMime),
            totalBytes = probe.totalBytes,
            etag = probe.etag ?: task.etag,
            acceptRanges = probe.acceptRanges,
            mimeType = effectiveMime,
        )
        downloadDao.upsert(effectiveTask)

        if (!probe.acceptRanges || probe.totalBytes < ChunkPlanner.MIN_MULTI_BYTES || initialThreads <= 1) {
            downloadSingle(effectiveTask, probe, headers, partFile, cancelled, onProgress)
            return@withContext partFile
        }

        val chunkMutex = Mutex()
        val stateChunks = ArrayList<ChunkPlanner.ChunkSlice>()
        val dbChunks = if (!fileChanged && existingChunks.isNotEmpty()) existingChunks else emptyList()
        if (dbChunks.isNotEmpty()) {
            dbChunks.forEach {
                stateChunks.add(ChunkPlanner.ChunkSlice(it.chunkIndex, it.startByte, it.endByte, it.downloadedBytes))
            }
        } else {
            val init = ChunkPlanner.buildInitialChunks(probe.totalBytes, initialThreads)
            stateChunks.addAll(init)
            chunkDao.upsertAll(init.map { it.toEntity(task.id) })
            RandomAccessFile(partFile, "rw").use { it.setLength(probe.totalBytes) }
        }

        val totalDownloaded = AtomicLong(stateChunks.sumOf { it.downloadedBytes })
        val nextChunkIdx = AtomicInteger((stateChunks.maxOfOrNull { it.index } ?: -1) + 1)
        val allowedWorkers = AtomicInteger(initialThreads)
        val maxAllowed = minOf(configuredMax.coerceIn(1, 16), domainCap?.coerceIn(1, 16) ?: 16)
        val rateLimited = AtomicBoolean(false)
        val failureRef = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        val claimed = mutableSetOf<Int>()

        // Seed already-complete chunks as claimed.
        stateChunks.filter { it.isComplete }.forEach { claimed.add(it.index) }

        val reporterJob = launch {
            var lastBytes = totalDownloaded.get()
            var lastTs = System.currentTimeMillis()
            var prevSpeed = 0L
            var sampleAcc = 0L
            var sampleStart = lastTs
            while (isActive && !cancelled.get()) {
                kotlinx.coroutines.delay(500L)
                val now = System.currentTimeMillis()
                val cur = totalDownloaded.get()
                val dt = (now - lastTs).coerceAtLeast(1L)
                val speed = ((cur - lastBytes) * 1000L) / dt
                sampleAcc += (cur - lastBytes).coerceAtLeast(0L)
                lastBytes = cur
                lastTs = now
                onProgress(cur, probe.totalBytes, speed)

                // Every ~2 seconds evaluate adaptive ramp-up (4 -> 8 -> 16) while not rate-limited.
                if (now - sampleStart >= 2000L) {
                    val sampleSpeed = (sampleAcc * 1000L) / (now - sampleStart).coerceAtLeast(1L)
                    if (!rateLimited.get()) {
                        val next = ChunkPlanner.nextRampUp(allowedWorkers.get(), prevSpeed, sampleSpeed, maxAllowed)
                        if (next > allowedWorkers.get()) allowedWorkers.set(next)
                    }
                    prevSpeed = sampleSpeed
                    sampleAcc = 0L
                    sampleStart = now
                }
            }
        }

        try {
            val workerJobs = (0 until maxAllowed).map { workerId ->
                launch {
                    while (isActive && !cancelled.get() && failureRef.get() == null) {
                        if (workerId >= allowedWorkers.get()) {
                            kotlinx.coroutines.delay(300L)
                            val allDone = chunkMutex.withLock { stateChunks.all { it.isComplete } }
                            if (allDone) break
                            continue
                        }

                        val slice = chunkMutex.withLock {
                            val pending = stateChunks.firstOrNull { !it.isComplete && it.index !in claimed }
                            if (pending != null) {
                                claimed.add(pending.index)
                                pending
                            } else {
                                // Work-stealing: split largest remaining active chunk in half.
                                val stolenPair = ChunkPlanner.splitForSteal(stateChunks, nextChunkIdx.get())
                                if (stolenPair != null) {
                                    nextChunkIdx.incrementAndGet()
                                    val (updatedVictim, stolen) = stolenPair
                                    val vi = stateChunks.indexOfFirst { it.index == updatedVictim.index }
                                    if (vi >= 0) stateChunks[vi] = updatedVictim
                                    stateChunks.add(stolen)
                                    claimed.add(stolen.index)
                                    chunkDao.upsert(updatedVictim.toEntity(task.id))
                                    chunkDao.upsert(stolen.toEntity(task.id))
                                    stolen
                                } else {
                                    null
                                }
                            }
                        }

                        if (slice == null) {
                            val allDone = chunkMutex.withLock { stateChunks.all { it.isComplete } }
                            if (allDone) break
                            kotlinx.coroutines.delay(150L)
                            continue
                        }

                        try {
                            downloadChunk(
                                taskId = task.id,
                                url = probe.finalUrl,
                                headers = headers,
                                partFile = partFile,
                                chunkIndex = slice.index,
                                chunkMutex = chunkMutex,
                                stateChunks = stateChunks,
                                totalDownloaded = totalDownloaded,
                                cancelled = cancelled,
                            )
                        } catch (e: RateLimitException) {
                            rateLimited.set(true)
                            val nextCap = ChunkPlanner.backoffOnRateLimit(allowedWorkers.get())
                            allowedWorkers.set(nextCap)
                            if (host.isNotBlank()) prefs.setDomainThreadCap(host, nextCap)
                            chunkMutex.withLock { claimed.remove(slice.index) }
                            kotlinx.coroutines.delay(1000L)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (t: Throwable) {
                            chunkMutex.withLock { claimed.remove(slice.index) }
                            failureRef.compareAndSet(null, t)
                            break
                        }
                    }
                }
            }
            workerJobs.joinAll()
        } finally {
            reporterJob.cancel()
        }

        failureRef.get()?.let { err ->
            if (err is RangeIgnoredException) {
                chunkDao.deleteForTask(task.id)
                partFile.delete()
                downloadSingle(effectiveTask.copy(acceptRanges = false), probe.copy(acceptRanges = false), headers, partFile, cancelled, onProgress)
                return@withContext partFile
            }
            throw err
        }
        if (cancelled.get() || !currentCoroutineContext().isActive) {
            throw CancellationException("Cancelled")
        }

        // Compute SHA-256 of first 64 KB for future Hot-swap URL verification if needed.
        val hash64k = sha256First64k(partFile)
        downloadDao.upsert(
            effectiveTask.copy(
                downloadedBytes = probe.totalBytes,
                first64kSha256 = hash64k,
            ),
        )
        chunkDao.deleteForTask(task.id)
        partFile
    }

    private suspend fun downloadChunk(
        taskId: String,
        url: String,
        headers: Map<String, String>,
        partFile: File,
        chunkIndex: Int,
        chunkMutex: Mutex,
        stateChunks: MutableList<ChunkPlanner.ChunkSlice>,
        totalDownloaded: AtomicLong,
        cancelled: AtomicBoolean,
    ) {
        val current = chunkMutex.withLock { stateChunks.firstOrNull { it.index == chunkIndex } } ?: return
        if (current.isComplete) return

        val start = current.startByte + current.downloadedBytes
        val end = current.endByte
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Range", "bytes=$start-$end")
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }

        val resp = try {
            client.newCall(reqBuilder.build()).execute()
        } catch (io: IOException) {
            throw NetworkLostException("Сеть потеряна", io)
        }

        resp.use { r ->
            if (r.code == 429 || r.code == 503) throw RateLimitException(r.code)
            if (r.code == 401 || r.code == 403 || r.code == 410) {
                throw LinkExpiredException(r.code, "Ссылка устарела (HTTP ${r.code})")
            }
            if (r.code == 200) throw RangeIgnoredException()
            if (r.code != 206) {
                throw IOException("HTTP ${r.code}")
            }
            val body = r.body ?: throw IOException("Пустой ответ")
            val input = body.byteStream()
            val buf = ByteArray(32 * 1024)
            var lastFlushMs = System.currentTimeMillis()
            var written = current.downloadedBytes
            RandomAccessFile(partFile, "rw").use { raf ->
                raf.seek(start)
                while (!cancelled.get()) {
                    // Check if another worker stole the tail of this chunk.
                    val latestEnd = chunkMutex.withLock {
                        stateChunks.firstOrNull { it.index == chunkIndex }?.endByte ?: end
                    }
                    val allowedToWrite = (latestEnd - current.startByte + 1L) - written
                    if (allowedToWrite <= 0L) break

                    val toRead = minOf(buf.size.toLong(), allowedToWrite).toInt()
                    val n = try {
                        input.read(buf, 0, toRead)
                    } catch (io: IOException) {
                        throw NetworkLostException("Обрыв соединения", io)
                    }
                    if (n <= 0) break
                    raf.write(buf, 0, n)
                    written += n
                    totalDownloaded.addAndGet(n.toLong())

                    val now = System.currentTimeMillis()
                    if (now - lastFlushMs >= 400L) {
                        lastFlushMs = now
                        chunkMutex.withLock {
                            val idx = stateChunks.indexOfFirst { it.index == chunkIndex }
                            if (idx >= 0) {
                                val updated = stateChunks[idx].copy(downloadedBytes = written)
                                stateChunks[idx] = updated
                                chunkDao.upsert(updated.toEntity(taskId))
                            }
                        }
                    }
                }
            }
            chunkMutex.withLock {
                val idx = stateChunks.indexOfFirst { it.index == chunkIndex }
                if (idx >= 0) {
                    val updated = stateChunks[idx].copy(downloadedBytes = written)
                    stateChunks[idx] = updated
                    chunkDao.upsert(updated.toEntity(taskId))
                }
            }
        }
    }

    private suspend fun downloadSingle(
        task: DownloadTaskEntity,
        probe: ProbeInfo,
        headers: Map<String, String>,
        partFile: File,
        cancelled: AtomicBoolean,
        onProgress: suspend (downloaded: Long, total: Long, speedBps: Long) -> Unit,
    ) {
        val existing = if (probe.acceptRanges && partFile.exists()) partFile.length() else 0L
        val reqBuilder = Request.Builder().url(probe.finalUrl)
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        if (existing > 0L) reqBuilder.header("Range", "bytes=$existing-")

        val resp = try {
            client.newCall(reqBuilder.build()).execute()
        } catch (io: IOException) {
            throw NetworkLostException("Сеть потеряна", io)
        }
        resp.use { r ->
            if (r.code == 401 || r.code == 403 || r.code == 410) {
                throw LinkExpiredException(r.code, "Ссылка устарела (HTTP ${r.code})")
            }
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val append = r.code == 206 && existing > 0L
            val input = r.body?.byteStream() ?: throw IOException("Пустой ответ")
            val buf = ByteArray(32 * 1024)
            var downloaded = if (append) existing else 0L
            var lastTs = System.currentTimeMillis()
            var lastBytes = downloaded
            RandomAccessFile(partFile, "rw").use { raf ->
                if (append) raf.seek(existing) else raf.setLength(0L)
                while (!cancelled.get()) {
                    val n = try {
                        input.read(buf)
                    } catch (io: IOException) {
                        throw NetworkLostException("Обрыв соединения", io)
                    }
                    if (n <= 0) break
                    raf.write(buf, 0, n)
                    downloaded += n
                    val now = System.currentTimeMillis()
                    if (now - lastTs >= 350L) {
                        val speed = ((downloaded - lastBytes) * 1000L) / (now - lastTs).coerceAtLeast(1L)
                        lastTs = now
                        lastBytes = downloaded
                        onProgress(downloaded, probe.totalBytes, speed)
                    }
                }
            }
            onProgress(downloaded, if (probe.totalBytes > 0L) probe.totalBytes else downloaded, 0L)
            downloadDao.upsert(task.copy(downloadedBytes = downloaded, totalBytes = probe.totalBytes, first64kSha256 = sha256First64k(partFile)))
        }
    }

    private fun probeServer(url: String, headers: Map<String, String>): ProbeInfo {
        val reqBuilder = Request.Builder().url(url).header("Range", "bytes=0-0")
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        val resp = try {
            client.newCall(reqBuilder.build()).execute()
        } catch (io: IOException) {
            throw NetworkLostException("Не удалось подключиться", io)
        }
        return resp.use { r ->
            if (r.code == 401 || r.code == 403 || r.code == 410) {
                throw LinkExpiredException(r.code, "Ссылка устарела (HTTP ${r.code})")
            }
            if (!r.isSuccessful && r.code != 206) {
                throw IOException("HTTP ${r.code}")
            }
            val contentRange = r.header("Content-Range")
            val totalFromRange = contentRange?.substringAfterLast('/')?.toLongOrNull() ?: -1L
            val total = if (totalFromRange > 0L) totalFromRange else r.header("Content-Length")?.toLongOrNull() ?: -1L
            val acceptRanges = r.code == 206 || r.header("Accept-Ranges").equals("bytes", ignoreCase = true)
            ProbeInfo(
                finalUrl = r.request.url.toString(),
                totalBytes = total,
                acceptRanges = acceptRanges,
                etag = r.header("ETag"),
                mimeType = r.header("Content-Type")?.substringBefore(';')?.trim(),
                contentDisposition = r.header("Content-Disposition"),
            )
        }
    }

    /**
     * Hot-swap URL check: verifies a fresh URL points to the exact same file before resuming
     * an existing partial download (matching Content-Length + ETag or first 64 KB SHA-256).
     */
    suspend fun verifyReplacementUrl(
        task: DownloadTaskEntity,
        newUrl: String,
    ): Result<ProbeInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val headers = parseHeaders(task.headersJson)
            val probe = probeServer(newUrl, headers)
            if (task.totalBytes > 0L && probe.totalBytes > 0L && task.totalBytes != probe.totalBytes) {
                error("Размер файла не совпадает: было ${task.totalBytes}, стало ${probe.totalBytes}")
            }
            if (!task.etag.isNullOrBlank() && !probe.etag.isNullOrBlank() && task.etag == probe.etag) {
                return@runCatching probe
            }
            val partFile = File(task.partPath)
            if (partFile.exists() && partFile.length() >= 64 * 1024) {
                val localHash = sha256First64k(partFile)
                val reqBuilder = Request.Builder().url(probe.finalUrl).header("Range", "bytes=0-65535")
                headers.forEach { (k, v) -> reqBuilder.header(k, v) }
                client.newCall(reqBuilder.build()).execute().use { r ->
                    val bytes = r.body?.bytes() ?: ByteArray(0)
                    if (bytes.size >= 64 * 1024) {
                        val remoteHash = sha256Hex(bytes.copyOf(64 * 1024))
                        if (remoteHash != localHash) {
                            error("Первые 64 КБ файла не совпадают — это другой файл")
                        }
                    }
                }
            }
            probe
        }
    }

    private fun sha256First64k(file: File): String? = runCatching {
        if (!file.exists()) return null
        val buf = ByteArray(64 * 1024)
        val read = RandomAccessFile(file, "r").use { it.read(buf) }
        if (read <= 0) return null
        sha256Hex(buf.copyOf(read))
    }.getOrNull()

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun ChunkPlanner.ChunkSlice.toEntity(taskId: String): DownloadChunkEntity =
        DownloadChunkEntity(
            taskId = taskId,
            chunkIndex = index,
            startByte = startByte,
            endByte = endByte,
            downloadedBytes = downloadedBytes,
            done = isComplete,
        )

    private class RateLimitException(val code: Int) : IOException("Rate limited: HTTP $code")
    private class RangeIgnoredException : IOException("Server ignored Range header and returned HTTP 200")
}
