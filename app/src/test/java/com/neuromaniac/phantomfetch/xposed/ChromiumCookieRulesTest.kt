package com.neuromaniac.phantomfetch.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class ChromiumCookieRulesTest {

    private val testV10Key = byteArrayOf(
        0xfd.toByte(), 0x62, 0x1f, 0xe5.toByte(), 0xa2.toByte(), 0xb4.toByte(), 0x02, 0x53,
        0x9d.toByte(), 0xfa.toByte(), 0x14, 0x7c, 0xa9.toByte(), 0x27, 0x27, 0x78,
    )

    private fun encryptV10(value: String, hostKey: String, withHashPrefix: Boolean): ByteArray {
        val valBytes = value.toByteArray(StandardCharsets.UTF_8)
        val payload = if (withHashPrefix) {
            MessageDigest.getInstance("SHA-256").digest(hostKey.toByteArray(StandardCharsets.UTF_8)) + valBytes
        } else {
            valBytes
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(testV10Key, "AES"),
            IvParameterSpec(ByteArray(16) { ' '.code.toByte() }),
        )
        return byteArrayOf('v'.code.toByte(), '1'.code.toByte(), '0'.code.toByte()) + cipher.doFinal(payload)
    }

    @Test
    fun decryptsV10WithAndWithoutSchema24HashPrefix() {
        val oldBlob = encryptV10("abc=123", ".example.com", withHashPrefix = false)
        val v24Blob = encryptV10("token_xyz", ".example.com", withHashPrefix = true)
        assertEquals("abc=123", ChromiumCookieRules.decryptV10(oldBlob, ".example.com"))
        assertEquals("token_xyz", ChromiumCookieRules.decryptV10(v24Blob, ".example.com"))
        assertNull(ChromiumCookieRules.decryptV10(byteArrayOf('v'.code.toByte(), '1'.code.toByte(), '1'.code.toByte(), 1, 2), ".example.com"))
    }

    @Test
    fun filtersByDomainPathSecureExpiryChipsAndSortsRfc6265() {
        val now = 2_000_000L
        val rows = listOf(
            ChromiumCookieRules.CookieRow(
                hostKey = ".example.com",
                name = "root",
                encryptedValue = encryptV10("r", ".example.com", true),
                path = "/",
                hasExpires = 0,
                creationUtc = 10L,
            ),
            ChromiumCookieRules.CookieRow(
                hostKey = "files.example.com",
                name = "dl",
                encryptedValue = encryptV10("d", "files.example.com", true),
                path = "/dl",
                hasExpires = 1,
                expiresUtc = now + 1000L,
                secure = true,
                creationUtc = 20L,
            ),
            ChromiumCookieRules.CookieRow(
                hostKey = ".example.com",
                name = "expired",
                value = "x",
                hasExpires = 1,
                expiresUtc = now - 1L,
            ),
            ChromiumCookieRules.CookieRow(
                hostKey = ".example.com",
                name = "chips",
                value = "c",
                topFrameSiteKey = "https://other.site",
            ),
        )
        assertEquals(
            "dl=d; root=r",
            ChromiumCookieRules.buildCookieHeader(rows, "https://files.example.com/dl/file.zip?x=1", now),
        )
        assertEquals(
            "root=r",
            ChromiumCookieRules.buildCookieHeader(rows, "http://files.example.com/dl/file.zip", now),
        )
    }

    @Test
    fun hostKeysHandleDomainsAndIps() {
        assertEquals(
            listOf("dl.sub.example.com", ".dl.sub.example.com", ".sub.example.com", ".example.com", ".com"),
            ChromiumCookieRules.hostKeys("dl.sub.example.com"),
        )
        assertEquals(listOf("192.168.1.10"), ChromiumCookieRules.hostKeys("192.168.1.10"))
        assertEquals(listOf("[::1]"), ChromiumCookieRules.hostKeys("[::1]"))
    }

    @Test
    fun hostAndPathParsingHandlesRawUrls() {
        assertEquals("cdn.example.com", ChromiumCookieRules.hostOf("https://user:pass@CDN.Example.com:8443/a/b c|d?x=1"))
        assertEquals("/a/b c|d", ChromiumCookieRules.pathOf("https://cdn.example.com/a/b c|d?x=1"))
        assertEquals("/", ChromiumCookieRules.pathOf("https://cdn.example.com"))
    }

    @Test
    fun findsPostFlagIndexAndSkipsPostCandidates() {
        val sig = listOf("GURL", "Origin", "int", "boolean", "boolean", "int")
        assertEquals(3, ChromiumCookieRules.postFlagIndex(sig))
        assertEquals(-1, ChromiumCookieRules.postFlagIndex(listOf("GURL", "boolean")))

        val cfg = ChromeInterceptPolicy.ChromeConfig(interceptEnabled = true, chromeEnabled = true)
        val c = ChromeInterceptPolicy.DownloadCandidate(
            guid = "g1",
            url = "https://example.com/export",
            originalUrl = "https://example.com/export",
            referrer = "https://example.com/form",
            fileName = "export.csv",
            mimeType = "text/csv",
            bytesReceived = 0L,
            bytesTotal = 1024L,
            state = 0,
            isIncognito = false,
            isTransient = false,
            isPost = true,
        )
        assertEquals("form_post", ChromeInterceptPolicy.skipReason(c, cfg, 0L))
        assertFalse(ChromeInterceptPolicy.ALLOWED_BROWSER_PKGS.isEmpty())
        assertTrue("com.brave.browser" in ChromeInterceptPolicy.ALLOWED_BROWSER_PKGS)
    }

    @Test
    fun buildsReducedChromiumUserAgent() {
        assertEquals(
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/139.0.0.0 Mobile Safari/537.36",
            ChromiumCookieRules.reducedUserAgent(139),
        )
        assertNull(ChromiumCookieRules.reducedUserAgent(0))
    }
}
