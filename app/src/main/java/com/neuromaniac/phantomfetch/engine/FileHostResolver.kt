package com.neuromaniac.phantomfetch.engine

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder

data class ResolvedFile(
    val directUrl: String,
    val fileName: String? = null,
    val headers: Map<String, String> = emptyMap(),
)

/**
 * Resolves share links for common file hosts into direct CDN URLs without third-party servers.
 */
object FileHostResolver {

    private val GDRIVE_FILE_REGEX = Regex("""(?:drive\.google\.com/file/d/|id=)([a-zA-Z0-9_-]{15,})""")
    private val PIXELDRAIN_REGEX = Regex("""pixeldrain\.com/u/([a-zA-Z0-9]+)""")
    private val MEDIAFIRE_REGEX = Regex("""mediafire\.com/(?:file|file_premium|download)/([a-zA-Z0-9]+)""")
    private val MEDIAFIRE_DIRECT_REGEX = Regex("""href="(https://download\d+\.mediafire\.com/[^"]+)"""")

    fun extractGoogleDriveId(url: String): String? =
        if (url.contains("drive.google.com")) GDRIVE_FILE_REGEX.find(url)?.groupValues?.getOrNull(1) else null

    fun extractPixeldrainId(url: String): String? =
        PIXELDRAIN_REGEX.find(url)?.groupValues?.getOrNull(1)

    fun isYandexDiskUrl(url: String): Boolean =
        url.contains("disk.yandex.") || url.contains("yadi.sk/")

    fun isMediaFireUrl(url: String): Boolean =
        MEDIAFIRE_REGEX.containsMatchIn(url)

    fun buildGoogleDriveDirectUrl(fileId: String): String =
        "https://drive.usercontent.google.com/download?id=$fileId&export=download&confirm=t"

    fun buildPixeldrainApiUrl(fileId: String): String =
        "https://pixeldrain.com/api/file/$fileId?download"

    fun canResolve(url: String): Boolean =
        extractGoogleDriveId(url) != null ||
            extractPixeldrainId(url) != null ||
            isYandexDiskUrl(url) ||
            isMediaFireUrl(url)

    fun resolve(url: String, client: OkHttpClient): ResolvedFile? {
        extractGoogleDriveId(url)?.let { id ->
            return ResolvedFile(directUrl = buildGoogleDriveDirectUrl(id))
        }
        extractPixeldrainId(url)?.let { id ->
            return ResolvedFile(directUrl = buildPixeldrainApiUrl(id))
        }
        if (isYandexDiskUrl(url)) {
            return resolveYandexDisk(url, client)
        }
        if (isMediaFireUrl(url)) {
            return resolveMediaFire(url, client)
        }
        return null
    }

    private fun resolveYandexDisk(publicUrl: String, client: OkHttpClient): ResolvedFile? {
        val encoded = URLEncoder.encode(publicUrl, "UTF-8")
        val apiUrl = "https://cloud-api.yandex.net/v1/disk/public/resources/download?public_key=$encoded"
        val req = Request.Builder().url(apiUrl).header("Accept", "application/json").build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body?.string().orEmpty()
            val href = runCatching { JSONObject(body).optString("href") }.getOrNull()
            href?.takeIf { it.startsWith("http") }?.let { ResolvedFile(directUrl = it) }
        }
    }

    private fun resolveMediaFire(pageUrl: String, client: OkHttpClient): ResolvedFile? {
        val req = Request.Builder()
            .url(pageUrl)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 16) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
            .build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val html = resp.body?.string().orEmpty()
            val direct = MEDIAFIRE_DIRECT_REGEX.find(html)?.groupValues?.getOrNull(1)
            direct?.let { ResolvedFile(directUrl = it, headers = mapOf("Referer" to pageUrl)) }
        }
    }
}
