package com.neuromaniac.phantomfetch.engine

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

data class MediaStreamOption(
    val label: String,
    val url: String,
    val mimeType: String,
    val codec: String? = null,
    val sizeBytes: Long = -1L,
    val isAudioOnly: Boolean = false,
    val isHls: Boolean = false,
    val headers: Map<String, String> = emptyMap(),
)

data class ExtractedMedia(
    val platform: String,
    val title: String,
    val streams: List<MediaStreamOption>,
    val slideshowImageUrls: List<String> = emptyList(),
)

/**
 * Lightweight direct extractors for core video platforms (no Python / no external API servers).
 * Telegram is intentionally excluded (MTProto; Share only).
 * TikTok slideshow returns photos + audio as separate files (no fake MediaCodec encoding).
 */
object VideoExtractor {

    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"

    private val TIKTOK_REHYDRATION = Regex(
        """<script[^>]*id="__UNIVERSAL_DATA_FOR_REHYDRATION__"[^>]*>(.*?)</script>""",
        setOf(RegexOption.DOT_MATCHES_ALL),
    )
    private val TIKTOK_SIGI = Regex(
        """<script[^>]*id="SIGI_STATE"[^>]*>(.*?)</script>""",
        setOf(RegexOption.DOT_MATCHES_ALL),
    )
    private val X_STATUS_ID = Regex("""(?:twitter\.com|x\.com)/[^/]+/status/(\d+)""")
    private val RUTUBE_TARGET = Regex(
        """(?:^|//|\.)rutube\.ru/(?:video/private|video|shorts|play/embed)/([a-f0-9]{20,})""",
        RegexOption.IGNORE_CASE,
    )
    private val RUTUBE_ACCESS_KEY = Regex("""[?&]p=([^&#]+)""")
    private val LIKEE_MP4 = Regex("""https?://[^"'\s<>]+\.mp4[^"'\s<>]*""")
    private val VK_MP4 = Regex("""\"url(\d{3,4})\"\s*:\s*\"(https:[^"]+)\"""")
    private val VK_HLS = Regex("""\"hls\"\s*:\s*\"(https:[^"]+\.m3u8[^"]*)\"""")

    fun isSupportedUrl(url: String): Boolean {
        val l = url.lowercase()
        return l.contains("tiktok.com") ||
            l.contains("x.com/") || l.contains("twitter.com/") ||
            l.contains("rutube.ru/") ||
            l.contains("vk.com/") || l.contains("vkvideo.ru/") ||
            l.contains("likee.video/") || l.contains("likee.com/")
    }

    fun isYtDlpPlatformUrl(url: String): Boolean {
        val l = url.lowercase()
        return l.contains("youtube.com/") || l.contains("youtu.be/") ||
            l.contains("instagram.com/") || l.contains("facebook.com/") ||
            l.contains("twitch.tv/") || l.contains("reddit.com/") ||
            l.contains("v.redd.it/") || l.contains("pinterest.") ||
            l.contains("dzen.ru/") || l.contains("ok.ru/") ||
            l.contains("bilibili.com/") || l.contains("vimeo.com/") ||
            l.contains("dailymotion.com/") || l.contains("soundcloud.com/")
    }

    fun extract(url: String, client: OkHttpClient): ExtractedMedia? {
        val l = url.lowercase()
        return when {
            l.contains("tiktok.com") -> extractTikTok(url, client)
            l.contains("x.com/") || l.contains("twitter.com/") -> extractX(url, client)
            l.contains("rutube.ru/") -> extractRutube(url, client)
            l.contains("vk.com/") || l.contains("vkvideo.ru/") -> extractVk(url, client)
            l.contains("likee.video/") || l.contains("likee.com/") -> extractLikee(url, client)
            else -> null
        }
    }

    private fun extractTikTok(url: String, client: OkHttpClient): ExtractedMedia? {
        val browserClient = client.newBuilder()
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", MOBILE_UA)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
            .header("Accept-Language", "ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7")
            .header("Sec-Fetch-Dest", "document")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Site", "none")
            .header("Sec-Fetch-User", "?1")
            .header("Upgrade-Insecure-Requests", "1")
            .build()
        return browserClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val cookies = resp.headers("Set-Cookie").joinToString("; ") { it.substringBefore(';') }
            val html = resp.body?.string().orEmpty()
            val itemStruct = parseTikTokRehydration(html) ?: parseTikTokSigi(html) ?: return null

            val title = itemStruct.optString("desc").ifBlank { "tiktok_${itemStruct.optString("id")}" }
            val headers = buildMap {
                put("User-Agent", MOBILE_UA)
                put("Referer", "https://www.tiktok.com/")
                if (cookies.isNotBlank()) put("Cookie", cookies)
            }

            val streams = mutableListOf<MediaStreamOption>()
            val video = itemStruct.optJSONObject("video")
            if (video != null) {
                val bitrates = video.optJSONArray("bitrateInfo") ?: JSONArray()
                for (i in 0 until bitrates.length()) {
                    val info = bitrates.optJSONObject(i) ?: continue
                    val playAddr = info.optJSONObject("PlayAddr") ?: continue
                    val urlList = playAddr.optJSONArray("UrlList") ?: continue
                    val streamUrl = urlList.optString(0).takeIf { it.startsWith("http") } ?: continue
                    val codecType = info.optString("CodecType").ifBlank { "h264" }
                    val gear = info.optString("GearName").ifBlank { "${video.optInt("height", 0)}p" }
                    streams.add(
                        MediaStreamOption(
                            label = "$gear ($codecType)",
                            url = streamUrl,
                            mimeType = "video/mp4",
                            codec = codecType,
                            sizeBytes = playAddr.optLong("DataSize", -1L),
                            headers = headers,
                        ),
                    )
                }
                val fallbackPlay = video.optString("playAddr")
                if (streams.isEmpty() && fallbackPlay.startsWith("http")) {
                    streams.add(
                        MediaStreamOption(
                            label = "Лучшее качество",
                            url = fallbackPlay,
                            mimeType = "video/mp4",
                            headers = headers,
                        ),
                    )
                }
            }

            val musicUrl = itemStruct.optJSONObject("music")?.optString("playUrl")
            if (!musicUrl.isNullOrBlank() && musicUrl.startsWith("http")) {
                val isMp3 = musicUrl.contains(".mp3", ignoreCase = true)
                streams.add(
                    MediaStreamOption(
                        label = if (isMp3) "Аудио (MP3)" else "Аудио (M4A)",
                        url = musicUrl,
                        mimeType = if (isMp3) "audio/mpeg" else "audio/mp4",
                        isAudioOnly = true,
                        headers = headers,
                    ),
                )
            }

            val imageUrls = mutableListOf<String>()
            val images = itemStruct.optJSONObject("imagePost")?.optJSONArray("images")
            if (images != null) {
                for (i in 0 until images.length()) {
                    val u = images.optJSONObject(i)
                        ?.optJSONObject("imageURL")
                        ?.optJSONArray("urlList")
                        ?.optString(0)
                    if (!u.isNullOrBlank() && u.startsWith("http")) imageUrls.add(u)
                }
            }

            if (streams.isEmpty() && imageUrls.isEmpty()) return null
            ExtractedMedia(platform = "TikTok", title = title, streams = streams, slideshowImageUrls = imageUrls)
        }
    }

    private fun parseTikTokRehydration(html: String): JSONObject? {
        val jsonText = TIKTOK_REHYDRATION.find(html)?.groupValues?.getOrNull(1) ?: return null
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        return root.optJSONObject("__DEFAULT_SCOPE__")
            ?.optJSONObject("webapp.video-detail")
            ?.optJSONObject("itemInfo")
            ?.optJSONObject("itemStruct")
    }

    private fun parseTikTokSigi(html: String): JSONObject? {
        val jsonText = TIKTOK_SIGI.find(html)?.groupValues?.getOrNull(1) ?: return null
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        val itemModule = root.optJSONObject("ItemModule") ?: return null
        val firstKey = itemModule.keys().takeIf { it.hasNext() }?.next() ?: return null
        return itemModule.optJSONObject(firstKey)
    }

    private fun extractX(url: String, client: OkHttpClient): ExtractedMedia? {
        val statusId = X_STATUS_ID.find(url)?.groupValues?.getOrNull(1) ?: return null
        val token = computeSyndicationToken(statusId)
        val apiUrl = "https://cdn.syndication.twimg.com/tweet-result?id=$statusId&token=$token"
        val req = Request.Builder().url(apiUrl).header("User-Agent", MOBILE_UA).build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val root = runCatching { JSONObject(resp.body?.string().orEmpty()) }.getOrNull() ?: return null
            val title = root.optString("text").take(80).ifBlank { "x_$statusId" }
            val streams = mutableListOf<MediaStreamOption>()
            val mediaDetails = root.optJSONArray("mediaDetails") ?: JSONArray()
            for (i in 0 until mediaDetails.length()) {
                val media = mediaDetails.optJSONObject(i) ?: continue
                val variants = media.optJSONObject("video_info")?.optJSONArray("variants") ?: continue
                val best = (0 until variants.length())
                    .mapNotNull { variants.optJSONObject(it) }
                    .filter { it.optString("content_type") == "video/mp4" }
                    .maxByOrNull { it.optLong("bitrate", 0L) }
                    ?: continue
                val mp4Url = best.optString("url").takeIf { it.startsWith("http") } ?: continue
                streams.add(
                    MediaStreamOption(
                        label = if (mediaDetails.length() > 1) "Видео #${i + 1} (MP4)" else "Лучшее (MP4)",
                        url = mp4Url,
                        mimeType = "video/mp4",
                    ),
                )
            }
            if (streams.isEmpty()) null else ExtractedMedia("X", title, streams)
        }
    }

    internal data class RutubeTarget(val id: String, val accessKey: String?)

    internal fun parseRutubeTarget(url: String): RutubeTarget? {
        val id = RUTUBE_TARGET.find(url)?.groupValues?.getOrNull(1)?.lowercase() ?: return null
        val accessKey = RUTUBE_ACCESS_KEY.find(url)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
        return RutubeTarget(id = id, accessKey = accessKey)
    }

    internal fun buildRutubeApiUrl(target: RutubeTarget): String = buildString {
        append("https://rutube.ru/api/play/options/")
        append(target.id)
        append("/?no_404=true&referer=https://rutube.ru")
        if (!target.accessKey.isNullOrBlank()) {
            append("&p=")
            append(target.accessKey)
        }
    }

    private fun extractRutube(url: String, client: OkHttpClient): ExtractedMedia? {
        val browserClient = client.newBuilder()
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
        val target = parseRutubeTarget(url) ?: run {
            val probeReq = Request.Builder()
                .url(url)
                .header("User-Agent", MOBILE_UA)
                .header("Referer", "https://rutube.ru/")
                .build()
            val resolvedUrl = runCatching {
                browserClient.newCall(probeReq).execute().use { it.request.url.toString() }
            }.getOrNull() ?: return null
            parseRutubeTarget(resolvedUrl) ?: return null
        }

        val apiUrl = buildRutubeApiUrl(target)
        val req = Request.Builder()
            .url(apiUrl)
            .header("User-Agent", MOBILE_UA)
            .header("Referer", "https://rutube.ru/")
            .build()
        return browserClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val root = runCatching { JSONObject(resp.body?.string().orEmpty()) }.getOrNull() ?: return null
            val title = root.optString("title").ifBlank { "rutube_${target.id}" }
            val m3u8 = root.optJSONObject("video_balancer")?.optString("m3u8")
                ?.takeIf { it.startsWith("http") }
                ?: root.optJSONObject("live_streams")
                    ?.optJSONArray("hls")
                    ?.optJSONObject(0)
                    ?.optString("url")
                    ?.takeIf { it.startsWith("http") }
                ?: return null
            val streamHeaders = mapOf(
                "User-Agent" to MOBILE_UA,
                "Referer" to "https://rutube.ru/",
            )
            ExtractedMedia(
                platform = "Rutube",
                title = title,
                streams = listOf(
                    MediaStreamOption(
                        label = "HLS (выбор качества)",
                        url = m3u8,
                        mimeType = "application/x-mpegURL",
                        isHls = true,
                        headers = streamHeaders,
                    ),
                ),
            )
        }
    }

    private fun extractVk(url: String, client: OkHttpClient): ExtractedMedia? {
        val req = Request.Builder().url(url).header("User-Agent", MOBILE_UA).build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val html = resp.body?.string().orEmpty()
            val streams = mutableListOf<MediaStreamOption>()
            val matches = VK_MP4.findAll(html).toList().sortedByDescending { it.groupValues[1].toIntOrNull() ?: 0 }
            val seen = mutableSetOf<String>()
            for (m in matches) {
                val res = m.groupValues[1]
                val u = m.groupValues[2].replace("\\/", "/")
                if (u.startsWith("http") && seen.add(u)) {
                    streams.add(MediaStreamOption("${res}p (MP4)", u, "video/mp4"))
                }
            }
            VK_HLS.find(html)?.groupValues?.getOrNull(1)?.replace("\\/", "/")?.let { hls ->
                if (hls.startsWith("http")) {
                    streams.add(MediaStreamOption("HLS", hls, "application/x-mpegURL", isHls = true))
                }
            }
            if (streams.isEmpty()) null else ExtractedMedia("VK", "vk_video", streams)
        }
    }

    private fun extractLikee(url: String, client: OkHttpClient): ExtractedMedia? {
        val req = Request.Builder().url(url).header("User-Agent", MOBILE_UA).build()
        return client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val html = resp.body?.string().orEmpty()
            val mp4 = LIKEE_MP4.find(html)?.value ?: return null
            ExtractedMedia("Likee", "likee_video", listOf(MediaStreamOption("Исходный MP4", mp4, "video/mp4")))
        }
    }

    /**
     * Computes X/Twitter syndication token matching:
     * `((Number(id) / 1e15) * Math.PI).toString(36).replace(/(0+|\.)/g, '')`
     */
    internal fun computeSyndicationToken(statusId: String): String {
        val idDouble = statusId.toDoubleOrNull() ?: return "0"
        val value = (idDouble / 1e15) * Math.PI
        if (!value.isFinite() || value <= 0.0) return "0"
        val intPart = value.toLong()
        var frac = value - intPart
        val digits = "0123456789abcdefghijklmnopqrstuvwxyz"
        val sb = StringBuilder()
        sb.append(intPart.toString(36))
        repeat(10) {
            frac *= 36.0
            val d = frac.toInt().coerceIn(0, 35)
            sb.append(digits[d])
            frac -= d
        }
        return sb.toString().replace(Regex("0+"), "").ifBlank { "0" }
    }
}
