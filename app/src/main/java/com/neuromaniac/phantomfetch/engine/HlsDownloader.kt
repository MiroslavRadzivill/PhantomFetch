package com.neuromaniac.phantomfetch.engine

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight HLS (.m3u8) downloader supporting master playlist quality selection,
 * segment-level resume, and NetworkLostException propagation.
 */
object HlsDownloader {

    data class HlsVariant(
        val label: String,
        val bandwidth: Long,
        val url: String,
    )

    fun isHlsUrl(url: String): Boolean =
        url.substringBefore('?').substringBefore('#').lowercase().endsWith(".m3u8")

    fun parseMasterVariants(playlistText: String, baseUrl: String): List<HlsVariant> {
        val lines = playlistText.lines()
        val variants = mutableListOf<HlsVariant>()
        var lastInfo: String? = null
        for (raw in lines) {
            val line = raw.trim()
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                lastInfo = line
            } else if (line.isNotEmpty() && !line.startsWith("#") && lastInfo != null) {
                val bw = Regex("""BANDWIDTH=(\d+)""").find(lastInfo)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                val res = Regex("""RESOLUTION=([0-9x]+)""").find(lastInfo)?.groupValues?.getOrNull(1)
                val label = res ?: "${bw / 1000} kbps"
                variants.add(HlsVariant(label, bw, resolveUrl(baseUrl, line)))
                lastInfo = null
            }
        }
        return variants.sortedByDescending { it.bandwidth }
    }

    fun parseSegments(playlistText: String, baseUrl: String): List<String> =
        playlistText.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { resolveUrl(baseUrl, it) }

    fun download(
        playlistUrl: String,
        headers: Map<String, String>,
        outputDir: File,
        outputFile: File,
        client: OkHttpClient,
        cancelled: AtomicBoolean,
        onProgress: (downloadedBytes: Long, doneSegments: Int, totalSegments: Int) -> Unit,
    ): File {
        outputDir.mkdirs()
        val initialText = fetchText(playlistUrl, headers, client)
        val hasExternalAudio = initialText.lines().any { line ->
            val t = line.trim()
            t.startsWith("#EXT-X-MEDIA:") && t.contains("TYPE=AUDIO") && t.contains("URI=")
        }
        val variants = parseMasterVariants(initialText, playlistUrl)
        val mediaUrl = variants.firstOrNull()?.url ?: playlistUrl
        val mediaText = if (mediaUrl == playlistUrl) initialText else fetchText(mediaUrl, headers, client)
        if (mediaText.lines().any { it.trim().startsWith("#EXT-X-KEY:") && !it.contains("METHOD=NONE") }) {
            throw IOException("HLS поток зашифрован (AES-128/DRM) — fallback не поддерживается")
        }
        if (hasExternalAudio && variants.isNotEmpty()) {
            throw IOException("HLS поток с отдельной аудиодорожкой — прямой fallback даст видео без звука")
        }
        val segments = parseSegments(mediaText, mediaUrl)
        if (segments.isEmpty()) throw IOException("HLS плейлист пуст")

        var totalBytes = 0L
        val segFiles = ArrayList<File>(segments.size)
        for ((index, segUrl) in segments.withIndex()) {
            if (cancelled.get()) break
            val segFile = File(outputDir, "seg_%05d.ts".format(index))
            segFiles.add(segFile)
            if (segFile.exists() && segFile.length() > 0L) {
                totalBytes += segFile.length()
                onProgress(totalBytes, index + 1, segments.size)
                continue
            }
            val reqBuilder = Request.Builder().url(segUrl)
            headers.forEach { (k, v) -> reqBuilder.header(k, v) }
            val resp = try {
                client.newCall(reqBuilder.build()).execute()
            } catch (io: IOException) {
                throw NetworkLostException("Обрыв при загрузке сегмента HLS", io)
            }
            resp.use { r ->
                if (!r.isSuccessful) throw IOException("HLS сегмент HTTP ${r.code}")
                val body = r.body ?: throw IOException("Пустой HLS сегмент")
                FileOutputStream(segFile).use { out ->
                    body.byteStream().copyTo(out, 32 * 1024)
                }
                totalBytes += segFile.length()
            }
            onProgress(totalBytes, index + 1, segments.size)
        }

        if (cancelled.get()) throw IOException("Cancelled")
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { out ->
            for (sf in segFiles) {
                sf.inputStream().use { inp -> inp.copyTo(out, 64 * 1024) }
            }
        }
        return outputFile
    }

    private fun fetchText(url: String, headers: Map<String, String>, client: OkHttpClient): String {
        val reqBuilder = Request.Builder().url(url)
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        return try {
            client.newCall(reqBuilder.build()).execute().use { r ->
                if (!r.isSuccessful) throw IOException("HLS HTTP ${r.code}")
                r.body?.string().orEmpty()
            }
        } catch (io: IOException) {
            throw NetworkLostException("Не удалось загрузить HLS плейлист", io)
        }
    }

    internal fun resolveUrl(baseUrl: String, ref: String): String =
        if (ref.startsWith("http://") || ref.startsWith("https://")) ref
        else runCatching { URI(baseUrl).resolve(ref).toString() }.getOrDefault(ref)
}
