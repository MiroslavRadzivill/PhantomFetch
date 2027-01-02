package com.neuromaniac.phantomfetch.engine

import android.content.Context
import android.util.Base64
import com.neuromaniac.phantomfetch.data.DownloadTaskEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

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

/**
 * Full aria2-next 3.1.3 engine for HTTP(S), BitTorrent, magnet, HLS, DASH, SFTP, eD2k, Metalink 4.
 * Supports dynamic splitting, resume, retry, integrity checking, and persistent session recovery.
 */
object Aria2Engine {
    const val isAvailable: Boolean = true
    private const val PREFS_GIDS = "aria2_gid_map"
    private const val POLL_MS = 1_000L

    fun cachedVersion(): String? = Aria2Native.cachedVersionOrNull()

    fun version(context: Context): String? = Aria2Native.version(context)

    fun isTorrentOrSpecial(url: String): Boolean {
        val lower = url.trim().lowercase()
        return lower.startsWith("magnet:") ||
            lower.startsWith("ed2k://") ||
            lower.startsWith("sftp://") ||
            lower.endsWith(".torrent") ||
            lower.contains(".torrent?") ||
            lower.endsWith(".metalink") ||
            lower.endsWith(".meta4") ||
            lower.contains(".mpd") ||
            lower.contains(".m3u8")
    }

    fun supportsUrl(url: String): Boolean {
        val lower = url.trim().lowercase()
        return lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("file://") ||
            lower.startsWith("/") ||
            isTorrentOrSpecial(url)
    }

    fun ensureReady(context: Context, maxThreads: Int = 16): Boolean {
        val ok = Aria2Native.ensureReady(context, maxThreads)
        if (ok) Aria2Native.updateGlobalThreads(maxThreads)
        return ok
    }

    private fun gidPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_GIDS, Context.MODE_PRIVATE)

    private fun getGid(context: Context, taskId: String): String? =
        gidPrefs(context).getString(taskId, null)

    private fun setGid(context: Context, taskId: String, gid: String) {
        gidPrefs(context).edit().putString(taskId, gid).apply()
    }

    private fun clearGid(context: Context, taskId: String) {
        gidPrefs(context).edit().remove(taskId).apply()
    }

    suspend fun download(
        context: Context,
        task: DownloadTaskEntity,
        headers: Map<String, String>,
        outputDir: File,
        maxThreads: Int,
        cancelled: AtomicBoolean,
        onProgress: suspend (downloaded: Long, total: Long, speedBps: Long, statusHint: String?) -> Unit,
    ): List<File> {
        check(ensureReady(context, maxThreads)) {
            "Не удалось инициализировать aria2-next: ${Aria2Native.lastError ?: "неизвестная ошибка"}"
        }
        outputDir.mkdirs()

        var gid = getGid(context, task.id)
        var unpauseGraceTicks = 0
        if (gid != null) {
            val existing = runCatching { tellStatus(gid) }.getOrNull()
            if (existing == null) {
                gid = null
            } else {
                when (existing.optString("status")) {
                    "paused" -> {
                        runCatching { Aria2Native.call("aria2.unpause", JSONArray().put(gid)) }
                        unpauseGraceTicks = 12
                    }
                    "error" -> {
                        runCatching { Aria2Native.call("phantom.retryDownload", JSONArray().put(gid)) }
                        unpauseGraceTicks = 8
                    }
                    "complete" -> {
                        val files = extractCompletedFiles(existing, outputDir)
                        if (files.isNotEmpty()) {
                            clearGid(context, task.id)
                            return files
                        }
                        gid = null
                    }
                }
            }
        }

        if (gid == null) {
            gid = enqueueNew(task, headers, outputDir, maxThreads)
            setGid(context, task.id, gid)
            saveSession(context)
        }

        var currentGid: String = gid
        var prevCompleted = task.downloadedBytes.coerceAtLeast(0L)
        var lastEmitCompleted = -1L
        var lastEmitTotal = -1L
        var lastEmitSpeed = -1L
        var lastEmitHint: String? = null
        while (true) {
            if (cancelled.get()) {
                runCatching { Aria2Native.call("aria2.pause", JSONArray().put(currentGid)) }
                saveSession(context)
                throw CancellationException("Paused by user")
            }

            val st = tellStatus(currentGid)
            val status = st.optString("status")

            // Follow magnet metadata -> torrent task or metalink manifest -> child task.
            val followed = st.optJSONArray("followedBy")
            if (followed != null && followed.length() > 0 && status == "complete") {
                val nextGid = followed.getString(0)
                if (nextGid.isNotBlank() && nextGid != currentGid) {
                    currentGid = nextGid
                    setGid(context, task.id, currentGid)
                    saveSession(context)
                    delay(200L)
                    continue
                }
            }

            val total = st.optString("totalLength", "0").toLongOrNull() ?: 0L
            val rawCompleted = st.optString("completedLength", "0").toLongOrNull() ?: 0L
            val btState = st.optJSONObject("bittorrent")?.optString("state").orEmpty()
            val isChecking = btState.contains("check", ignoreCase = true) ||
                (status == "waiting" && rawCompleted == 0L && prevCompleted > 0L)
            val completed = if (isChecking && rawCompleted < prevCompleted) {
                prevCompleted
            } else {
                if (rawCompleted > 0L) prevCompleted = rawCompleted
                rawCompleted
            }
            val speed = st.optString("downloadSpeed", "0").toLongOrNull() ?: 0L
            val connections = st.optString("connections", "0").toIntOrNull() ?: 0
            val seeders = st.optString("numSeeders", "0").toIntOrNull() ?: 0
            val hint = when {
                isChecking -> "Проверка файлов"
                else -> buildString {
                    if (connections > 0) append("${connections}п")
                    if (seeders > 0) {
                        if (isNotEmpty()) append(" • ")
                        append("сиды: $seeders")
                    }
                }.ifBlank { null }
            }

            if (cancelled.get()) {
                throw CancellationException("Cancelled")
            }
            val effectiveTotal = if (total > 0L) total else task.totalBytes
            val changed = completed != lastEmitCompleted ||
                effectiveTotal != lastEmitTotal ||
                speed != lastEmitSpeed ||
                hint != lastEmitHint
            if (changed && (total > 0L || completed > 0L || speed > 0L || isChecking)) {
                lastEmitCompleted = completed
                lastEmitTotal = effectiveTotal
                lastEmitSpeed = speed
                lastEmitHint = hint
                onProgress(completed, effectiveTotal, speed, hint)
            }

            when (status) {
                "complete" -> {
                    saveSession(context)
                    clearGid(context, task.id)
                    val files = extractCompletedFiles(st, outputDir)
                    if (files.isEmpty()) {
                        throw IllegalStateException("aria2-next завершил задачу, но готовый файл не найден")
                    }
                    return files
                }
                "error" -> {
                    val msg = st.optString("errorMessage").ifBlank {
                        "aria2-next error code ${st.optString("errorCode", "?")}"
                    }
                    saveSession(context)
                    throw IllegalStateException(msg)
                }
                "removed" -> {
                    clearGid(context, task.id)
                    saveSession(context)
                    throw CancellationException("Removed")
                }
                "paused" -> {
                    if (unpauseGraceTicks > 0) {
                        unpauseGraceTicks--
                        delay(300L)
                        continue
                    }
                    saveSession(context)
                    throw CancellationException("Paused")
                }
                else -> {
                    unpauseGraceTicks = 0
                }
            }
            delay(POLL_MS)
        }
    }

    private fun enqueueNew(
        task: DownloadTaskEntity,
        headers: Map<String, String>,
        outputDir: File,
        maxThreads: Int,
    ): String {
        val url = task.url.trim()
        val isTorrent = isTorrentOrSpecial(url) || resolveLocalTorrent(url) != null
        val t = maxThreads.coerceIn(1, 32).toString()
        val opts = JSONObject()
            .put("dir", outputDir.absolutePath)
            .put("continue", "true")
            .put("dynamic-split", "true")
            .put("max-connection-per-server", t)
            .put("split", t)
            .put("min-split-size", "512K")
            // Never rename torrent payloads on resume/re-add so aria2-next reuses existing pieces!
            .put("auto-file-renaming", if (isTorrent) "false" else "true")
            .put("content-disposition-default-utf8", "true")
            .put("seed-time", "0")

        val localTorrent = resolveLocalTorrent(url)
        if (localTorrent != null && localTorrent.isFile) {
            val b64 = Base64.encodeToString(localTorrent.readBytes(), Base64.NO_WRAP)
            return try {
                Aria2Native.call(
                    "aria2.addTorrent",
                    JSONArray().put(b64).put(JSONArray()).put(opts),
                ) as String
            } catch (t: Throwable) {
                findAndResumeByDuplicateError(t.message) ?: throw t
            }
        }

        if (!isTorrentOrSpecial(url) &&
            task.fileName.isNotBlank() &&
            !com.neuromaniac.phantomfetch.data.FilenameSanitizer.looksLikeOpaqueId(task.fileName)
        ) {
            opts.put("out", task.fileName)
        }
        if (headers.isNotEmpty()) {
            val hdrArr = JSONArray()
            headers.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) {
                    hdrArr.put("$k: $v")
                }
            }
            if (hdrArr.length() > 0) opts.put("header", hdrArr)
        }
        return try {
            Aria2Native.call(
                "aria2.addUri",
                JSONArray().put(JSONArray().put(url)).put(opts),
            ) as String
        } catch (t: Throwable) {
            findAndResumeByDuplicateError(t.message) ?: throw t
        }
    }

    private val dupInfoHashRegex = Regex("""Info hash\s+([0-9a-fA-F]{40,64})\s+is already""", RegexOption.IGNORE_CASE)

    private fun findAndResumeByDuplicateError(message: String?): String? {
        val hash = dupInfoHashRegex.find(message.orEmpty())?.groupValues?.getOrNull(1)?.lowercase()
            ?: return null
        val gid = findGidByInfoHash(hash) ?: return null
        runCatching {
            val st = tellStatus(gid)
            when (st.optString("status")) {
                "paused" -> Aria2Native.call("aria2.unpause", JSONArray().put(gid))
                "error" -> Aria2Native.call("phantom.retryDownload", JSONArray().put(gid))
            }
        }
        return gid
    }

    private fun findGidByInfoHash(hash: String): String? {
        val lists = listOfNotNull(
            runCatching { Aria2Native.call("aria2.tellActive") as? JSONArray }.getOrNull(),
            runCatching {
                Aria2Native.call("aria2.tellWaiting", JSONArray().put(0).put(100)) as? JSONArray
            }.getOrNull(),
        )
        for (arr in lists) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val bt = obj.optJSONObject("bittorrent")
                val h = obj.optString("infoHash").lowercase()
                val h1 = bt?.optString("infoHashV1")?.lowercase().orEmpty()
                val h2 = bt?.optString("infoHashV2")?.lowercase().orEmpty()
                if (h == hash || h1 == hash || h2 == hash) {
                    val gid = obj.optString("gid")
                    if (gid.isNotBlank()) return gid
                }
            }
        }
        return null
    }

    private fun resolveLocalTorrent(url: String): File? = when {
        url.startsWith("file://") -> File(url.removePrefix("file://"))
        url.startsWith("/") -> File(url)
        else -> null
    }

    private fun tellStatus(gid: String): JSONObject =
        Aria2Native.call("aria2.tellStatus", JSONArray().put(gid)) as JSONObject

    private fun extractCompletedFiles(status: JSONObject, fallbackDir: File): List<File> {
        val out = mutableListOf<File>()
        val filesArr = status.optJSONArray("files")
        if (filesArr != null) {
            for (i in 0 until filesArr.length()) {
                val f = filesArr.optJSONObject(i) ?: continue
                val selected = f.optString("selected", "true") != "false"
                val p = f.optString("path")
                if (selected && p.isNotBlank()) {
                    val file = File(p)
                    if (file.isFile && file.length() > 0L) out += file
                }
            }
        }
        if (out.isEmpty() && fallbackDir.isDirectory) {
            fallbackDir.walkTopDown()
                .filter { it.isFile && !it.name.endsWith(".aria2") && !it.name.endsWith(".torrent") && it.length() > 0L }
                .forEach { out += it }
        }
        return out
    }

    fun pause(context: Context, taskId: String) {
        val gid = getGid(context, taskId) ?: return
        runCatching {
            Aria2Native.call("aria2.pause", JSONArray().put(gid))
            saveSession(context)
        }
    }

    fun remove(context: Context, taskId: String) {
        val gid = getGid(context, taskId)
        clearGid(context, taskId)
        if (gid != null) {
            runCatching { Aria2Native.call("aria2.forceRemove", JSONArray().put(gid)) }
            runCatching { Aria2Native.call("aria2.removeDownloadResult", JSONArray().put(gid)) }
            saveSession(context)
        }
    }

    fun saveSession(context: Context) {
        runCatching { Aria2Native.call("aria2.saveSession") }
    }

    fun restorePendingTasks(context: Context): List<RestoredAria2Task> {
        if (!ensureReady(context)) return emptyList()
        val result = mutableListOf<RestoredAria2Task>()
        val methods = listOf(
            "aria2.tellActive" to JSONArray(),
            "aria2.tellWaiting" to JSONArray().put(0).put(100),
            "aria2.tellStopped" to JSONArray().put(0).put(100),
        )
        for ((m, p) in methods) {
            val arr = runCatching { Aria2Native.call(m, p) as JSONArray }.getOrNull() ?: continue
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val gid = obj.optString("gid")
                if (gid.isBlank()) continue
                val btName = obj.optJSONObject("bittorrent")?.optJSONObject("info")?.optString("name").orEmpty()
                val firstPath = obj.optJSONArray("files")?.optJSONObject(0)?.optString("path").orEmpty()
                val name = btName.ifBlank { File(firstPath).name }.ifBlank { "task-$gid" }
                result += RestoredAria2Task(
                    gid = gid,
                    name = name,
                    status = obj.optString("status"),
                    totalBytes = obj.optString("totalLength", "0").toLongOrNull() ?: 0L,
                    completedBytes = obj.optString("completedLength", "0").toLongOrNull() ?: 0L,
                    speedBps = obj.optString("downloadSpeed", "0").toLongOrNull() ?: 0L,
                    dir = obj.optString("dir"),
                    errorMessage = obj.optString("errorMessage").ifBlank { null },
                )
            }
        }
        return result
    }

    fun inspectTask(context: Context, taskId: String): TaskLiveDetails? {
        if (!ensureReady(context)) return null
        val gid = getGid(context, taskId) ?: return null
        val st = runCatching { tellStatus(gid) }.getOrNull() ?: return null
        val bt = st.optJSONObject("bittorrent")
        val filesArr = st.optJSONArray("files")
        val files = buildList {
            if (filesArr != null) {
                for (i in 0 until filesArr.length()) {
                    val f = filesArr.optJSONObject(i) ?: continue
                    val idx = f.optString("index").toIntOrNull() ?: (i + 1)
                    val path = f.optString("path").ifBlank { continue }
                    val len = f.optString("length", "0").toLongOrNull() ?: 0L
                    val done = f.optString("completedLength", "0").toLongOrNull() ?: 0L
                    val sel = f.optString("selected", "true") != "false"
                    add(TorrentFileEntry(index = idx, path = path, length = len, completed = done, selected = sel))
                }
            }
        }
        return TaskLiveDetails(
            gid = gid,
            infoHash = st.optString("infoHash").ifBlank { null },
            peers = st.optString("connections", "0").toIntOrNull() ?: 0,
            seeders = st.optString("numSeeders", "0").toIntOrNull() ?: 0,
            uploadSpeedBps = st.optString("uploadSpeed", "0").toLongOrNull() ?: 0L,
            uploadedBytes = st.optString("uploadLength", "0").toLongOrNull() ?: 0L,
            torrentState = bt?.optString("state")?.ifBlank { null },
            bitfield = st.optString("bitfield").ifBlank { null },
            files = files,
        )
    }

    fun setSelectedFiles(context: Context, taskId: String, selectedIndices: List<Int>): Boolean {
        if (!ensureReady(context) || selectedIndices.isEmpty()) return false
        val gid = getGid(context, taskId) ?: return false
        val spec = selectedIndices.distinct().sorted().joinToString(",")
        return runCatching {
            Aria2Native.call(
                "aria2.changeOption",
                JSONArray().put(gid).put(JSONObject().put("select-file", spec)),
            )
            saveSession(context)
            true
        }.getOrDefault(false)
    }
}
