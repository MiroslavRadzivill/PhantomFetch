package com.neuromaniac.phantomfetch.data

import java.net.URLDecoder
import java.util.Locale

/**
 * Produces filesystem-safe filenames, preferring MIME-derived extensions over noisy URL tails.
 */
object FilenameSanitizer {

    private const val MAX_STEM_LEN = 120
    private val ILLEGAL_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
    private val MULTI_SPACE = Regex("""\s+""")

    private val MIME_TO_EXT = mapOf(
        "video/mp4" to "mp4",
        "video/webm" to "webm",
        "video/x-matroska" to "mkv",
        "video/quicktime" to "mov",
        "audio/mpeg" to "mp3",
        "audio/mp4" to "m4a",
        "audio/aac" to "aac",
        "audio/ogg" to "ogg",
        "audio/opus" to "opus",
        "application/vnd.android.package-archive" to "apk",
        "application/zip" to "zip",
        "application/x-7z-compressed" to "7z",
        "application/x-rar-compressed" to "rar",
        "application/pdf" to "pdf",
        "application/gzip" to "gz",
        "application/json" to "json",
        "application/octet-stream" to "",
        "image/jpeg" to "jpg",
        "image/png" to "png",
        "image/webp" to "webp",
        "text/plain" to "txt",
        "text/html" to "html",
    )

    fun sanitize(
        preferredName: String?,
        url: String,
        mimeType: String? = null,
        existingNames: Set<String> = emptySet(),
    ): String {
        val rawName = preferredName?.takeIf { it.isNotBlank() }
            ?: extractNameFromUrl(url)
            ?: "download_${System.currentTimeMillis()}"

        val decoded = runCatching { URLDecoder.decode(rawName, "UTF-8") }.getOrDefault(rawName)
        val cleaned = decoded
            .replace(ILLEGAL_CHARS, "_")
            .replace(MULTI_SPACE, " ")
            .trim()
            .trim('.', ' ')
            .ifEmpty { "download_${System.currentTimeMillis()}" }

        val normalizedMime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US)
        val mimeExt = normalizedMime?.let { MIME_TO_EXT[it] }?.takeIf { it.isNotEmpty() }

        val dot = cleaned.lastIndexOf('.')
        val hasReasonableExt = dot > 0 && dot < cleaned.length - 1 && (cleaned.length - dot - 1) in 1..6
        val currentExt = if (hasReasonableExt) cleaned.substring(dot + 1).lowercase(Locale.US) else ""
        val stemBase = (if (hasReasonableExt) cleaned.substring(0, dot) else cleaned)
            .take(MAX_STEM_LEN)
            .trim('.', ' ')
            .ifEmpty { "download" }

        val finalExt = when {
            mimeExt != null && (currentExt.isEmpty() || currentExt == "bin" || currentExt == "php" || currentExt == "aspx") -> mimeExt
            currentExt.isNotEmpty() -> currentExt
            mimeExt != null -> mimeExt
            else -> ""
        }

        val candidate = if (finalExt.isNotEmpty()) "$stemBase.$finalExt" else stemBase
        if (candidate !in existingNames) return candidate

        var i = 1
        while (true) {
            val numbered = if (finalExt.isNotEmpty()) "$stemBase ($i).$finalExt" else "$stemBase ($i)"
            if (numbered !in existingNames) return numbered
            i++
        }
    }

    private fun extractNameFromUrl(url: String): String? {
        val noQuery = url.substringBefore('?').substringBefore('#')
        val last = noQuery.substringAfterLast('/')
        return last.takeIf { it.isNotBlank() && !it.contains("://") }
    }
}
