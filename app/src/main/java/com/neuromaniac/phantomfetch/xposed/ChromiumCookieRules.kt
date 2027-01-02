package com.neuromaniac.phantomfetch.xposed

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-JVM RFC 6265 cookie matcher and Chromium Android `v10` AES-128-CBC decryptor.
 *
 * Adapted from Najip/DownRoute (CookieRules.java & Urls.java, GPL-3.0):
 * https://github.com/Najip/DownRoute
 */
object ChromiumCookieRules {

    /** Microseconds between 1601-01-01 (Chromium epoch) and 1970-01-01 (Unix epoch). */
    const val EPOCH_DELTA_MICROS = 11_644_473_600_000_000L

    /**
     * Public Chromium Android key (os_crypt_async PosixKeyProvider, tag "v10", AES-128-CBC,
     * IV = 16 ASCII spaces).
     */
    private val V10_KEY = byteArrayOf(
        0xfd.toByte(), 0x62, 0x1f, 0xe5.toByte(), 0xa2.toByte(), 0xb4.toByte(), 0x02, 0x53,
        0x9d.toByte(), 0xfa.toByte(), 0x14, 0x7c, 0xa9.toByte(), 0x27, 0x27, 0x78,
    )
    private val V10_TAG = byteArrayOf('v'.code.toByte(), '1'.code.toByte(), '0'.code.toByte())
    private const val HASH_LENGTH = 32

    data class CookieRow(
        val hostKey: String = "",
        val name: String = "",
        val value: String = "",
        val encryptedValue: ByteArray? = null,
        val path: String = "/",
        val expiresUtc: Long = 0L,
        /** -1 when column is missing: then expiresUtc == 0 means session cookie. */
        val hasExpires: Int = -1,
        val secure: Boolean = false,
        /** Non-empty for partitioned (CHIPS) cookies, excluded from top-level downloads. */
        val topFrameSiteKey: String = "",
        val creationUtc: Long = 0L,
    )

    fun nowMicros(): Long = System.currentTimeMillis() * 1000L + EPOCH_DELTA_MICROS

    fun isHttpUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val lower = url.trim().lowercase(Locale.ROOT)
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    /** Lower-case host without user info or port, tolerant of unescaped query chars. */
    fun hostOf(url: String?): String? {
        if (url == null) return null
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return null
        val start = schemeEnd + 3
        var end = url.length
        for (i in start until url.length) {
            val c = url[i]
            if (c == '/' || c == '?' || c == '#') {
                end = i
                break
            }
        }
        var authority = url.substring(start, end)
        val at = authority.lastIndexOf('@')
        if (at >= 0) authority = authority.substring(at + 1)
        authority = if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            if (close > 0) authority.substring(0, close + 1) else authority
        } else {
            val colon = authority.lastIndexOf(':')
            if (colon >= 0) authority.substring(0, colon) else authority
        }
        val clean = authority.lowercase(Locale.ROOT)
        return clean.ifEmpty { null }
    }

    /** Path portion without query/fragment ("https://a.com/x/y?q" -> "/x/y"); "/" if absent. */
    fun pathOf(url: String?): String {
        if (url == null) return "/"
        val schemeEnd = url.indexOf("://")
        val start = if (schemeEnd < 0) 0 else schemeEnd + 3
        var slash = -1
        for (i in start until url.length) {
            val c = url[i]
            if (c == '?' || c == '#') break
            if (c == '/') {
                slash = i
                break
            }
        }
        if (slash < 0) return "/"
        var end = url.length
        for (i in slash until url.length) {
            val c = url[i]
            if (c == '?' || c == '#') {
                end = i
                break
            }
        }
        return url.substring(slash, end)
    }

    /** Candidate `host_key` entries: exact host plus `.suffix` parent domains (IPv4/IPv6 safe). */
    fun hostKeys(host: String?): List<String> {
        if (host.isNullOrEmpty()) return emptyList()
        val lower = host.lowercase(Locale.ROOT)
        val out = ArrayList<String>()
        out.add(lower)
        if (isIpAddress(lower)) return out
        var rest = lower
        while (true) {
            out.add(".$rest")
            val dot = rest.indexOf('.')
            if (dot < 0) break
            rest = rest.substring(dot + 1)
        }
        return out
    }

    /**
     * Builds the RFC 6265 §5.4 `Cookie` header for [url], or null if no cookie applies.
     */
    fun buildCookieHeader(rows: List<CookieRow>, url: String, nowMicros: Long): String? {
        val host = hostOf(url) ?: return null
        val isHttps = url.startsWith("https:", ignoreCase = true)
        val path = pathOf(url)

        val picked = ArrayList<Pair<CookieRow, String>>()
        val seen = HashSet<String>()
        for (r in rows) {
            if (r.topFrameSiteKey.isNotEmpty()) continue
            if (!domainMatches(host, r.hostKey)) continue
            if (!pathMatches(path, r.path)) continue
            if (r.secure && !isHttps) continue
            val expires = if (r.hasExpires >= 0) r.hasExpires == 1 else r.expiresUtc != 0L
            if (expires && r.expiresUtc <= nowMicros) continue
            val value = valueOf(r) ?: continue
            val dedupKey = "${r.name}\u0000${r.hostKey}\u0000${r.path}"
            if (!seen.add(dedupKey)) continue
            picked.add(r to value)
        }
        if (picked.isEmpty()) return null
        picked.sortWith(
            compareByDescending<Pair<CookieRow, String>> { it.first.path.length }
                .thenBy { it.first.creationUtc },
        )
        return picked.joinToString("; ") { (row, valStr) ->
            if (row.name.isEmpty()) valStr else "${row.name}=$valStr"
        }
    }

    fun valueOf(row: CookieRow): String? {
        val enc = row.encryptedValue
        if (enc == null || enc.isEmpty()) return row.value
        return decryptV10(enc, row.hostKey)
    }

    /**
     * Decrypts a `v10`-tagged Chromium Android cookie blob; strips the leading 32-byte
     * SHA-256(hostKey) digest present in cookie DB schema v24+.
     */
    fun decryptV10(encrypted: ByteArray?, hostKey: String): String? {
        if (encrypted == null || encrypted.size <= V10_TAG.size) return null
        if (!encrypted.copyOfRange(0, V10_TAG.size).contentEquals(V10_TAG)) return null
        return runCatching {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            val iv = ByteArray(16) { ' '.code.toByte() }
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(V10_KEY, "AES"), IvParameterSpec(iv))
            val plain = cipher.doFinal(encrypted, V10_TAG.size, encrypted.size - V10_TAG.size)
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(hostKey.toByteArray(StandardCharsets.UTF_8))
            val start = if (plain.size >= HASH_LENGTH &&
                plain.copyOfRange(0, HASH_LENGTH).contentEquals(digest)
            ) {
                HASH_LENGTH
            } else {
                0
            }
            String(plain, start, plain.size - start, StandardCharsets.UTF_8)
        }.getOrNull()
    }

    internal fun domainMatches(host: String, hostKey: String): Boolean {
        if (hostKey.isEmpty()) return false
        val key = hostKey.lowercase(Locale.ROOT)
        if (!key.startsWith(".")) return host == key
        val domain = key.substring(1)
        return host == domain || host.endsWith(key)
    }

    internal fun pathMatches(requestPath: String, cookiePath: String): Boolean {
        if (cookiePath.isEmpty() || cookiePath == "/") return true
        if (requestPath == cookiePath) return true
        if (!requestPath.startsWith(cookiePath)) return false
        return cookiePath.endsWith("/") || requestPath[cookiePath.length] == '/'
    }

    private fun isIpAddress(host: String): Boolean {
        if (host.startsWith("[")) return true
        for (ch in host) {
            if (ch != '.' && (ch < '0' || ch > '9')) return false
        }
        return true
    }

    fun reducedUserAgent(chromiumMajor: Int): String? {
        if (chromiumMajor <= 0) return null
        return "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chromiumMajor.0.0.0 Mobile Safari/537.36"
    }

    fun postFlagIndex(simpleTypeNames: List<String>): Int {
        for (i in 0 until simpleTypeNames.size - 2) {
            if (simpleTypeNames[i] == "Origin" &&
                simpleTypeNames[i + 1] == "int" &&
                simpleTypeNames[i + 2] == "boolean"
            ) {
                return i + 2
            }
        }
        return -1
    }
}
