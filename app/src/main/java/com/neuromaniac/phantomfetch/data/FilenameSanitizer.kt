package com.neuromaniac.phantomfetch.data

import java.io.File
import java.io.FileInputStream
import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Produces filesystem-safe filenames, preferring authoritative server/query metadata
 * (Content-Disposition, response-content-disposition, original redirect URL, MIME, magic bytes)
 * over opaque CDN UUID/hash tails.
 */
object FilenameSanitizer {

    private const val MAX_STEM_LEN = 120
    private val ILLEGAL_CHARS = Regex("""[\\/:*?"<>|\u0000-\u001F]""")
    private val MULTI_SPACE = Regex("""\s+""")
    private val UUID_STEM = Regex("""^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$""", RegexOption.IGNORE_CASE)
    private val HEX_HASH_STEM = Regex("""^[0-9a-f]{24,}$""", RegexOption.IGNORE_CASE)
    private val GENERIC_STEMS = setOf("download", "file", "index", "asset", "get", "blob", "attachment", "content")
    private val CD_FILENAME_STAR = Regex("""filename\*\s*=\s*([^;]+)""", RegexOption.IGNORE_CASE)
    private val CD_FILENAME = Regex("""filename\s*=\s*(?:"([^"]+)"|'([^']+)'|([^;\s]+))""", RegexOption.IGNORE_CASE)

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
        "audio/flac" to "flac",
        "application/vnd.android.package-archive" to "apk",
        "application/x-bittorrent" to "torrent",
        "application/zip" to "zip",
        "application/x-zip-compressed" to "zip",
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

    private val EXT_TO_MIME = mapOf(
        "apk" to "application/vnd.android.package-archive",
        "zip" to "application/zip",
        "7z" to "application/x-7z-compressed",
        "rar" to "application/x-rar-compressed",
        "gz" to "application/gzip",
        "pdf" to "application/pdf",
        "torrent" to "application/x-bittorrent",
        "mp4" to "video/mp4",
        "mkv" to "video/x-matroska",
        "webm" to "video/webm",
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "flac" to "audio/flac",
        "ogg" to "audio/ogg",
        "png" to "image/png",
        "jpg" to "image/jpeg",
        "webp" to "image/webp",
    )

    private val QUERY_NAME_KEYS = setOf(
        "response-content-disposition",
        "content-disposition",
        "filename",
        "file",
        "name",
        "download",
        "title",
    )

    fun mimeForExtension(ext: String?): String? =
        ext?.trim()?.lowercase(Locale.US)?.trimStart('.')?.let { EXT_TO_MIME[it] }

    /**
     * Returns true for opaque CDN identifiers (bare UUIDs, long hex hashes, generic endpoint names)
     * that should never override Content-Disposition or an original release URL.
     */
    fun looksLikeOpaqueId(name: String): Boolean {
        val leaf = stripPath(name).trim()
        if (leaf.isEmpty()) return true
        val dot = leaf.lastIndexOf('.')
        val stem = if (dot > 0 && dot < leaf.length - 1 && (leaf.length - dot - 1) in 1..6) {
            leaf.substring(0, dot)
        } else {
            leaf
        }.trim()
        if (stem.isEmpty()) return true
        return UUID_STEM.matches(stem) ||
            HEX_HASH_STEM.matches(stem) ||
            stem.lowercase(Locale.US) in GENERIC_STEMS
    }

    /**
     * True when we already have a meaningful non-opaque filename (before hitting the server).
     */
    fun hasMeaningfulName(preferredName: String?, url: String, originalUrl: String = ""): Boolean {
        val pref = preferredName?.let(::stripPath)?.trim().orEmpty()
        if (pref.isNotEmpty() && !looksLikeOpaqueId(pref)) return true
        if (extractFilenameFromQuery(url) != null) return true
        if (originalUrl.isNotBlank()) {
            if (extractFilenameFromQuery(originalUrl) != null) return true
            val origLeaf = extractNameFromUrl(originalUrl)?.let(::decodeSafe).orEmpty()
            if (origLeaf.isNotBlank() && !looksLikeOpaqueId(origLeaf) && hasReasonableExtension(origLeaf)) return true
        }
        return false
    }

    /**
     * Parses RFC 6266 / RFC 5987 Content-Disposition headers (`filename*=` takes precedence).
     */
    fun extractContentDispositionFilename(header: String?): String? {
        val raw = header?.trim().orEmpty()
        if (raw.isEmpty()) return null

        CD_FILENAME_STAR.find(raw)?.let { m ->
            val value = m.groupValues[1].trim().trim('"', '\'')
            val encoded = if (value.contains("''")) value.substringAfter("''") else value
            val decoded = runCatching {
                URLDecoder.decode(encoded.replace("+", "%2B"), "UTF-8")
            }.getOrDefault(encoded)
            val leaf = stripPath(decoded).trim()
            if (leaf.isNotEmpty()) return leaf
        }

        CD_FILENAME.find(raw)?.let { m ->
            val value = m.groupValues[1].ifEmpty { m.groupValues[2].ifEmpty { m.groupValues[3] } }
            val decoded = decodeSafe(value)
            val leaf = stripPath(decoded).trim()
            if (leaf.isNotEmpty()) return leaf
        }
        return null
    }

    /**
     * Extracts filenames from signed CDN URLs such as GitHub Releases / S3
     * (`response-content-disposition=attachment%3B%20filename%3DStorageScopes-v1.0.0.zip`).
     */
    fun extractFilenameFromQuery(url: String): String? {
        val query = url.substringAfter('?', "").substringBefore('#')
        if (query.isEmpty()) return null
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val key = decodeSafe(pair.substring(0, eq)).trim().lowercase(Locale.US)
            if (key !in QUERY_NAME_KEYS) continue
            val rawVal = pair.substring(eq + 1)
            val decodedVal = decodeSafe(rawVal).trim()
            if (decodedVal.isEmpty()) continue
            val candidate = if (key.contains("disposition")) {
                extractContentDispositionFilename(decodedVal)
            } else {
                stripPath(decodedVal).trim().takeIf { it.isNotEmpty() && !looksLikeOpaqueId(it) }
            }
            if (!candidate.isNullOrBlank()) return candidate
        }
        return null
    }

    /**
     * Picks the best filename candidate across server header, explicit preferred name,
     * signed CDN query parameters, redirect source URL, and final URL tail.
     */
    fun resolveBestName(
        preferredName: String?,
        url: String,
        originalUrl: String = "",
        contentDisposition: String? = null,
        mimeType: String? = null,
    ): String {
        val fromHeader = extractContentDispositionFilename(contentDisposition)
        val fromPref = preferredName?.let(::stripPath)?.trim()?.takeIf { it.isNotEmpty() }
        val fromQuery = extractFilenameFromQuery(url)
            ?: originalUrl.takeIf { it.isNotBlank() }?.let(::extractFilenameFromQuery)
        val fromOrigPath = originalUrl.takeIf { it.isNotBlank() }?.let(::extractNameFromUrl)?.let(::decodeSafe)?.trim()
        val fromUrlPath = extractNameFromUrl(url)?.let(::decodeSafe)?.trim()

        val chosen = when {
            !fromHeader.isNullOrBlank() && !looksLikeOpaqueId(fromHeader) -> fromHeader
            !fromPref.isNullOrBlank() && !looksLikeOpaqueId(fromPref) && hasReasonableExtension(fromPref) -> fromPref
            !fromQuery.isNullOrBlank() && !looksLikeOpaqueId(fromQuery) -> fromQuery
            !fromOrigPath.isNullOrBlank() && !looksLikeOpaqueId(fromOrigPath) && hasReasonableExtension(fromOrigPath) -> fromOrigPath
            !fromPref.isNullOrBlank() && !looksLikeOpaqueId(fromPref) -> fromPref
            !fromHeader.isNullOrBlank() -> fromHeader
            !fromOrigPath.isNullOrBlank() && !looksLikeOpaqueId(fromOrigPath) -> fromOrigPath
            !fromUrlPath.isNullOrBlank() && !looksLikeOpaqueId(fromUrlPath) -> fromUrlPath
            !fromPref.isNullOrBlank() -> fromPref
            !fromOrigPath.isNullOrBlank() -> fromOrigPath
            else -> fromUrlPath
        }
        return sanitize(chosen, url, mimeType)
    }

    /**
     * Lightweight magic-byte sniffer for extensionless `application/octet-stream` downloads.
     */
    fun sniffExtensionFromMagic(file: File): String? {
        if (!file.isFile || file.length() < 4L) return null
        val header = ByteArray(16)
        val n = runCatching {
            FileInputStream(file).use { it.read(header) }
        }.getOrDefault(0)
        if (n < 4) return null

        fun b(i: Int): Int = header[i].toInt() and 0xFF
        return when {
            b(0) == 0x50 && b(1) == 0x4B && b(2) in setOf(0x03, 0x05, 0x07) -> {
                if (looksLikeApk(file)) "apk" else "zip"
            }
            n >= 5 && b(0) == 0x25 && b(1) == 0x50 && b(2) == 0x44 && b(3) == 0x46 && b(4) == 0x2D -> "pdf"
            b(0) == 0x1F && b(1) == 0x8B && b(2) == 0x08 -> "gz"
            n >= 6 && b(0) == 0x37 && b(1) == 0x7A && b(2) == 0xBC && b(3) == 0xAF && b(4) == 0x27 && b(5) == 0x1C -> "7z"
            n >= 6 && b(0) == 0x52 && b(1) == 0x61 && b(2) == 0x72 && b(3) == 0x21 && b(4) == 0x1A && b(5) == 0x07 -> "rar"
            n >= 8 && b(0) == 0x89 && b(1) == 0x50 && b(2) == 0x4E && b(3) == 0x47 -> "png"
            b(0) == 0xFF && b(1) == 0xD8 && b(2) == 0xFF -> "jpg"
            n >= 12 && header.sliceArray(0..3).contentEquals("RIFF".toByteArray()) &&
                header.sliceArray(8..11).contentEquals("WEBP".toByteArray()) -> "webp"
            n >= 8 && header.sliceArray(4..7).contentEquals("ftyp".toByteArray()) -> "mp4"
            b(0) == 0x1A && b(1) == 0x45 && b(2) == 0xDF && b(3) == 0xA3 -> "mkv"
            header.sliceArray(0..3).contentEquals("OggS".toByteArray()) -> "ogg"
            header.sliceArray(0..3).contentEquals("fLaC".toByteArray()) -> "flac"
            b(0) == 0x49 && b(1) == 0x44 && b(2) == 0x33 -> "mp3"
            n >= 11 && String(header, 0, n, Charsets.ISO_8859_1).let { it.startsWith("d8:announce") || it.startsWith("d4:info") } -> "torrent"
            else -> null
        }
    }

    fun hasReasonableExtension(name: String): Boolean {
        val cleaned = stripPath(name).trim().trim('.', ' ')
        val dot = cleaned.lastIndexOf('.')
        return dot > 0 && dot < cleaned.length - 1 && (cleaned.length - dot - 1) in 1..6
    }

    fun sanitize(
        preferredName: String?,
        url: String,
        mimeType: String? = null,
        existingNames: Set<String> = emptySet(),
    ): String {
        val rawName = preferredName?.takeIf { it.isNotBlank() }
            ?: extractNameFromUrl(url)
            ?: "download_${System.currentTimeMillis()}"

        val decoded = decodeSafe(rawName)
        val cleaned = stripPath(decoded)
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

    private fun looksLikeApk(file: File): Boolean = runCatching {
        ZipFile(file).use { zip ->
            zip.getEntry("AndroidManifest.xml") != null &&
                (zip.getEntry("classes.dex") != null || zip.getEntry("resources.arsc") != null)
        }
    }.getOrDefault(false)

    private fun stripPath(name: String): String =
        name.substringAfterLast('/').substringAfterLast('\\')

    private fun decodeSafe(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    private fun extractNameFromUrl(url: String): String? {
        val noQuery = url.substringBefore('?').substringBefore('#')
        val last = runCatching { URI(noQuery).path.orEmpty().substringAfterLast('/') }
            .getOrElse { noQuery.substringAfterLast('/') }
        return last.takeIf { it.isNotBlank() && !it.contains("://") }
    }
}
