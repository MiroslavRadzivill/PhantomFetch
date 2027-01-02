package com.neuromaniac.phantomfetch.xposed

/**
 * Pure-JVM decision engine enforcing the strict DownloadProvider.insert() contract:
 *  - No network calls (HEAD/size checks happen later inside DownloadService).
 *  - Skip destination=6 (DESTINATION_NON_DOWNLOADMANAGER_DOWNLOAD) and non-HTTP(S) URIs.
 *  - Skip private Android/data/ destinations so games/navigators never break.
 *  - Skip system/updater/store/self packages.
 *  - Parse http_header_N ("Header: value") strings plus legacy cookiedata/useragent/referer.
 */
object DownloadInterceptPolicy {

    const val HOST_PACKAGE = "io.github.neuromaniacai.phantomfetch"
    const val SENTINEL_URI = "non-dwnldmngr-download-dont-retry2download"

    // Android DownloadManager.Request destination constants
    const val DESTINATION_EXTERNAL = 0
    const val DESTINATION_CACHE_PARTITION = 1
    const val DESTINATION_CACHE_PARTITION_PURGEABLE = 2
    const val DESTINATION_CACHE_PARTITION_NOROAMING = 3
    const val DESTINATION_FILE_URI = 4
    const val DESTINATION_SYSTEMCACHE_PARTITION = 5
    const val DESTINATION_NON_DOWNLOADMANAGER_DOWNLOAD = 6

    val DEFAULT_BLACKLIST: Set<String> = setOf(
        HOST_PACKAGE,
        "com.android.providers.downloads",
        "com.android.providers.downloads.ui",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.google.android.configupdater",
        "com.android.vending",
        "com.android.updater",
        "com.miui.updater",
        "com.xiaomi.mipicks",
        "com.xiaomi.market",
        "com.android.systemui",
        "android",
    )

    private val SKIPPED_MIME_PREFIXES = listOf(
        "text/xml",
        "application/xml",
        "font/",
        "application/font",
        "application/x-font",
    )

    private val SKIPPED_EXTENSIONS = setOf(
        "xml", "ttf", "otf", "woff", "woff2", "ico", "css",
    )

    data class RawInsertRequest(
        val uri: String?,
        val notificationPackage: String?,
        val callingPackage: String?,
        val destination: Int?,
        val hint: String?,
        val mimeType: String?,
        val title: String?,
        val description: String?,
        val headers: Map<String, String> = emptyMap(),
        val callingPackages: Set<String> = emptySet(),
    )

    sealed class Decision {
        data class Intercept(
            val uri: String,
            val title: String?,
            val mimeType: String?,
            val sourcePackage: String?,
            val hint: String?,
            val headers: Map<String, String>,
        ) : Decision()

        data class PassThrough(val reason: String) : Decision()
    }

    fun evaluate(
        req: RawInsertRequest,
        enabled: Boolean,
        pauseUntilMs: Long,
        nowMs: Long,
        extraBlacklist: Set<String> = emptySet(),
    ): Decision {
        if (!enabled) return Decision.PassThrough("disabled")
        if (pauseUntilMs > nowMs) return Decision.PassThrough("paused_10m")

        val uri = req.uri?.trim().orEmpty()
        if (uri.isEmpty() || uri == SENTINEL_URI) {
            return Decision.PassThrough("sentinel_or_empty_uri")
        }
        val lowerUri = uri.lowercase()
        if (!lowerUri.startsWith("http://") && !lowerUri.startsWith("https://")) {
            return Decision.PassThrough("non_http_scheme")
        }

        // Security: check BOTH UID-derived caller packages and caller-supplied notificationpackage.
        val allBlacklist = DEFAULT_BLACKLIST + extraBlacklist
        val candidates = buildSet {
            req.callingPackage?.takeIf { it.isNotBlank() }?.let(::add)
            req.notificationPackage?.takeIf { it.isNotBlank() }?.let(::add)
            req.callingPackages.filterTo(this) { it.isNotBlank() }
        }
        val blockedPkg = candidates.firstOrNull { it in allBlacklist }
        if (blockedPkg != null) {
            return Decision.PassThrough("blacklisted_pkg:$blockedPkg")
        }
        val srcPkg = req.callingPackage?.takeIf { it.isNotBlank() }
            ?: req.callingPackages.firstOrNull { it.isNotBlank() }
            ?: req.notificationPackage?.takeIf { it.isNotBlank() }

        // Skip cache/system partitions and already-downloaded registrations (destination=6).
        when (req.destination) {
            DESTINATION_NON_DOWNLOADMANAGER_DOWNLOAD,
            DESTINATION_CACHE_PARTITION,
            DESTINATION_CACHE_PARTITION_PURGEABLE,
            DESTINATION_CACHE_PARTITION_NOROAMING,
            DESTINATION_SYSTEMCACHE_PARTITION,
            -> return Decision.PassThrough("destination:${req.destination}")
        }

        // Never hijack writes targeting private app storage (/Android/data/ or /data/).
        val hint = req.hint?.trim()
        if (!hint.isNullOrEmpty() && isPrivateDestination(hint)) {
            return Decision.PassThrough("private_destination")
        }

        val mime = req.mimeType?.trim()?.lowercase()
        if (mime != null && SKIPPED_MIME_PREFIXES.any { mime.startsWith(it) }) {
            return Decision.PassThrough("skipped_mime:$mime")
        }

        val extCandidate = extractExtension(req.title ?: hint ?: uri)
        if (extCandidate != null && extCandidate in SKIPPED_EXTENSIONS) {
            return Decision.PassThrough("skipped_ext:$extCandidate")
        }

        return Decision.Intercept(
            uri = uri,
            title = req.title?.takeIf { it.isNotBlank() },
            mimeType = req.mimeType?.takeIf { it.isNotBlank() },
            sourcePackage = srcPkg,
            hint = hint?.takeIf { it.isNotBlank() },
            headers = req.headers,
        )
    }

    /**
     * Parses AOSP DownloadManager `http_header_0`, `http_header_1`, ... entries ("Name: Value")
     * along with legacy `cookiedata`, `useragent`, `referer` columns without dropping auth headers.
     */
    fun parseHeaders(
        rawEntries: Iterable<Pair<String, String?>>,
        legacyCookie: String? = null,
        legacyUserAgent: String? = null,
        legacyReferer: String? = null,
    ): Map<String, String> {
        val result = linkedMapOf<String, String>()
        val indexed = rawEntries
            .filter { (key, _) -> key.startsWith("http_header_") }
            .sortedBy { (key, _) -> key.removePrefix("http_header_").toIntOrNull() ?: Int.MAX_VALUE }

        for ((_, value) in indexed) {
            if (value.isNullOrBlank()) continue
            val colon = value.indexOf(':')
            if (colon <= 0) continue
            val name = value.substring(0, colon).trim()
            val headerVal = value.substring(colon + 1).trim()
            if (name.isNotEmpty() && headerVal.isNotEmpty()) {
                putCaseInsensitive(result, name, headerVal)
            }
        }
        if (!legacyCookie.isNullOrBlank() && result.keys.none { it.equals("Cookie", true) }) {
            result["Cookie"] = legacyCookie.trim()
        }
        if (!legacyUserAgent.isNullOrBlank() && result.keys.none { it.equals("User-Agent", true) }) {
            result["User-Agent"] = legacyUserAgent.trim()
        }
        if (!legacyReferer.isNullOrBlank() && result.keys.none { it.equals("Referer", true) }) {
            result["Referer"] = legacyReferer.trim()
        }
        return result
    }

    internal fun isPrivateDestination(hintOrPath: String): Boolean {
        val normalized = hintOrPath.replace('\\', '/').lowercase()
        if (normalized.contains("/android/data/") || normalized.contains("/android/obb/")) return true
        if (normalized.contains("/data/data/") || normalized.contains("/data/user/")) return true
        if (normalized.startsWith("file://") && !normalized.contains("/download")) return true
        return false
    }

    private fun extractExtension(candidate: String): String? {
        val clean = candidate.substringBefore('?').substringBefore('#')
        val name = clean.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return null
        return name.substring(dot + 1).lowercase().takeIf { it.length in 1..6 }
    }

    private fun putCaseInsensitive(map: MutableMap<String, String>, key: String, value: String) {
        val existing = map.keys.firstOrNull { it.equals(key, ignoreCase = true) }
        if (existing != null) map.remove(existing)
        map[key] = value
    }
}
