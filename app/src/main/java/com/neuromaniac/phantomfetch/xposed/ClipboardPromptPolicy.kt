package com.neuromaniac.phantomfetch.xposed

/**
 * Pure-JVM policy for quiet 10-second clipboard download prompts triggered by the
 * system_server ClipboardService hook. Never auto-downloads blindly.
 */
object ClipboardPromptPolicy {

    const val HOST_PACKAGE = "io.github.neuromaniacai.phantomfetch"
    const val DEDUP_WINDOW_MS = 60_000L

    private val URL_REGEX = Regex("""https?://[^\s"'<>)\]]+""", RegexOption.IGNORE_CASE)

    private val SUPPORTED_HOSTS = listOf(
        "tiktok.com",
        "vm.tiktok.com",
        "vt.tiktok.com",
        "x.com/",
        "twitter.com/",
        "rutube.ru/",
        "vk.com/video",
        "vk.com/clip",
        "vkvideo.ru/",
        "likee.video/",
        "likee.com/",
        "instagram.com/",
        "youtube.com/watch",
        "youtube.com/shorts/",
        "youtu.be/",
        "drive.google.com/file/",
        "disk.yandex.",
        "yadi.sk/",
        "mediafire.com/",
        "pixeldrain.com/u/",
    )

    private val DOWNLOAD_EXTENSIONS = setOf(
        "mp4", "mkv", "webm", "mov", "avi",
        "mp3", "m4a", "aac", "flac", "ogg", "opus",
        "apk", "xapk", "apks",
        "zip", "7z", "rar", "tar", "gz",
        "pdf", "m3u8", "mpd",
    )

    fun extractPromptableUrl(
        text: CharSequence?,
        callingPackage: String?,
        isSensitive: Boolean,
    ): String? {
        if (isSensitive) return null
        if (callingPackage == HOST_PACKAGE) return null
        val raw = text?.toString()?.trim().orEmpty()
        if (raw.isEmpty() || raw.length > 2048) return null
        val url = URL_REGEX.find(raw)?.value?.trimEnd('.', ',', ';') ?: return null
        return if (isPromptableUrl(url)) url else null
    }

    fun isPromptableUrl(url: String): Boolean {
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        if (SUPPORTED_HOSTS.any { lower.contains(it) }) return true
        val path = lower.substringBefore('?').substringBefore('#')
        val ext = path.substringAfterLast('/', "").substringAfterLast('.', "")
        return ext in DOWNLOAD_EXTENSIONS && path.contains('.')
    }

    fun friendlyLabel(url: String): String {
        val l = url.lowercase()
        return when {
            l.contains("tiktok.com") -> "TikTok"
            l.contains("youtube.com") || l.contains("youtu.be") -> "YouTube (нужен yt-dlp)"
            l.contains("instagram.com") -> "Instagram (нужен yt-dlp)"
            l.contains("x.com/") || l.contains("twitter.com/") -> "X / Twitter"
            l.contains("vk.com") || l.contains("vkvideo.ru") -> "VK Видео"
            l.contains("rutube.ru") -> "Rutube"
            l.contains("likee.") -> "Likee"
            l.contains("drive.google.com") -> "Google Drive"
            l.contains("disk.yandex.") || l.contains("yadi.sk") -> "Яндекс.Диск"
            l.contains("mediafire.com") -> "MediaFire"
            l.contains("pixeldrain.com") -> "Pixeldrain"
            else -> url.substringBefore('?').substringAfterLast('/').ifBlank { "файл" }.take(36)
        }
    }

    fun shouldSkipDuplicate(
        url: String,
        lastUrl: String?,
        lastPromptMs: Long,
        nowMs: Long,
    ): Boolean = url == lastUrl && (nowMs - lastPromptMs) in 0L until DEDUP_WINDOW_MS
}
