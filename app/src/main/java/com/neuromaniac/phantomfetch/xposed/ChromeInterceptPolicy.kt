package com.neuromaniac.phantomfetch.xposed

import java.net.URI
import java.util.Locale

/**
 * Pure-JVM decision engine and formatting helpers for Chrome Phase 2 interception.
 * Kept free of Android framework dependencies so logic stays concise and deterministic.
 */
object ChromeInterceptPolicy {

    const val IMAGE_MIN_SIZE_BYTES = 512L * 1024L

    val ALLOWED_BROWSER_PKGS: Set<String> = setOf(
        "com.android.chrome",
        "com.brave.browser",
        "com.brave.browser_beta",
        "com.brave.browser_nightly",
        "org.cromite.cromite",
        "com.vivaldi.browser",
        "com.kiwibrowser.browser",
        "org.chromium.thorium",
        "com.microsoft.emmx",
        "com.duckduckgo.mobile.android",
        "mark.via.gp",
        "de.baumann.browser",
    )

    data class ChromeConfig(
        val interceptEnabled: Boolean = false,
        val chromeEnabled: Boolean = false,
        val chromeAdoptEnabled: Boolean = false,
        val pauseUntilMs: Long = 0L,
        val minSizeBytes: Long = 128L * 1024L,
    )

    data class DownloadCandidate(
        val guid: String,
        val url: String,
        val originalUrl: String,
        val referrer: String,
        val fileName: String,
        val mimeType: String,
        val bytesReceived: Long,
        val bytesTotal: Long,
        val state: Int,
        val isIncognito: Boolean,
        val isTransient: Boolean,
        val isPost: Boolean = false,
    )

    /**
     * Returns null when the download should be intercepted, or a short skip reason string.
     */
    fun skipReason(
        c: DownloadCandidate,
        cfg: ChromeConfig,
        nowMs: Long,
    ): String? {
        if (!cfg.interceptEnabled) return "intercept_off"
        if (!cfg.chromeEnabled) return "chrome_off"
        if (cfg.pauseUntilMs > nowMs) return "paused_10m"
        if (c.guid.isBlank()) return "empty_guid"
        if (c.state != 0) return "state_${c.state}"
        if (c.bytesReceived != 0L) return "already_started"
        if (c.isTransient) return "transient"
        if (c.isIncognito) return "incognito"
        if (c.isPost) return "form_post"
        val lowerUrl = c.url.lowercase(Locale.ROOT)
        if (!lowerUrl.startsWith("http://") && !lowerUrl.startsWith("https://")) {
            return "non_http"
        }
        // Note: createDownloadInfo only fires on user-initiated downloads (never page browsing assets),
        // so we intentionally do not skip small images or small files here.
        return null
    }

    fun isAuthOrTokenError(errorMessage: String?): Boolean {
        val m = errorMessage?.lowercase(Locale.ROOT)?.trim().orEmpty()
        if (m.isEmpty()) return false
        return m.contains("401") ||
            m.contains("403") ||
            m.contains("unauthorized") ||
            m.contains("forbidden") ||
            m.contains("authorization failed") ||
            m.contains("error code 22") ||
            m.contains("error code 24")
    }

    fun hostOf(url: String): String =
        runCatching { URI(url).host?.removePrefix("www.").orEmpty() }.getOrDefault("")

    fun displayTitle(
        fileName: String,
        url: String,
        mimeType: String,
        originalUrl: String = "",
    ): String {
        val clean = fileName.trim()
        val hasGoodPref = clean.isNotEmpty() && !com.neuromaniac.phantomfetch.data.FilenameSanitizer.looksLikeOpaqueId(clean)
        if (hasGoodPref) return clean

        val fromQuery = com.neuromaniac.phantomfetch.data.FilenameSanitizer.extractFilenameFromQuery(url)
            ?: originalUrl.takeIf { it.isNotBlank() }?.let(com.neuromaniac.phantomfetch.data.FilenameSanitizer::extractFilenameFromQuery)
        if (!fromQuery.isNullOrBlank()) return fromQuery

        val lowerMime = mimeType.lowercase(Locale.ROOT)
        if (originalUrl.isNotBlank()) {
            val origSeg = runCatching {
                URI(originalUrl).path.orEmpty().substringAfterLast('/').trim()
            }.getOrDefault("")
            if (origSeg.isNotEmpty() && !com.neuromaniac.phantomfetch.data.FilenameSanitizer.looksLikeOpaqueId(origSeg)) {
                val hasExt = origSeg.contains('.') && origSeg.substringAfterLast('.').length in 1..6
                if (hasExt) return origSeg
                val ext = extensionForMime(lowerMime)
                return if (ext != null) "$origSeg.$ext" else origSeg
            }
        }

        if (clean.isNotEmpty()) {
            val hasExt = clean.contains('.') && clean.substringAfterLast('.').length in 1..6
            if (hasExt) return clean
            val ext = extensionForMime(lowerMime)
            return if (ext != null) "$clean.$ext" else clean
        }

        val pathSeg = runCatching {
            URI(url).path.orEmpty().substringAfterLast('/').trim()
        }.getOrDefault("")
        if (pathSeg.isNotEmpty()) {
            val hasExt = pathSeg.contains('.') && pathSeg.substringAfterLast('.').length in 1..6
            if (hasExt) return pathSeg
            val ext = extensionForMime(lowerMime)
            return if (ext != null) "$pathSeg.$ext" else pathSeg
        }
        val host = hostOf(url).ifBlank { "файл" }
        val ext = extensionForMime(lowerMime)
        return if (ext != null) "Загрузка ($host).$ext" else "Загрузка ($host)"
    }

    fun mimeBadge(fileName: String, mimeType: String): String {
        val m = mimeType.lowercase(Locale.ROOT)
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            m.contains("package-archive") || ext == "apk" -> "APK"
            m.contains("bittorrent") || ext == "torrent" -> "TORRENT"
            m.startsWith("video/") || ext in setOf("mp4", "mkv", "webm", "mov") -> "ВИДЕО"
            m.startsWith("audio/") || ext in setOf("mp3", "m4a", "flac", "ogg", "wav") -> "АУДИО"
            m.contains("zip") || m.contains("rar") || m.contains("7z") || ext in setOf("zip", "rar", "7z", "tar", "gz") -> "АРХИВ"
            m.contains("pdf") || ext == "pdf" -> "PDF"
            ext.length in 2..5 -> ext.uppercase(Locale.ROOT)
            else -> "ФАЙЛ"
        }
    }

    fun formatBytesRu(bytes: Long): String {
        if (bytes <= 0L) return "Размер уточняется"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(Locale("ru"), "%.2f ГБ", bytes / gb)
            bytes >= mb -> String.format(Locale("ru"), "%.1f МБ", bytes / mb)
            bytes >= kb -> String.format(Locale("ru"), "%.0f КБ", bytes / kb)
            else -> "$bytes Б"
        }
    }

    private fun extensionForMime(lowerMime: String): String? = when {
        lowerMime.contains("package-archive") -> "apk"
        lowerMime.contains("bittorrent") -> "torrent"
        lowerMime.contains("mpeg") && lowerMime.startsWith("audio/") -> "mp3"
        lowerMime.contains("mp4") && lowerMime.startsWith("video/") -> "mp4"
        lowerMime.contains("pdf") -> "pdf"
        lowerMime.contains("zip") -> "zip"
        else -> null
    }
}
