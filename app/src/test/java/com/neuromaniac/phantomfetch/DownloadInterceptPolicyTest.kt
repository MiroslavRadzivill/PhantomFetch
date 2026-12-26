package com.neuromaniac.phantomfetch

import com.neuromaniac.phantomfetch.xposed.DownloadInterceptPolicy
import com.neuromaniac.phantomfetch.xposed.DownloadInterceptPolicy.Decision
import com.neuromaniac.phantomfetch.xposed.DownloadInterceptPolicy.RawInsertRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadInterceptPolicyTest {

    @Test
    fun interceptsPublicDownloadFromRealApps() {
        val req = RawInsertRequest(
            uri = "https://assets.grok.com/ttl/24h/grok-workspace.zip?token=abc",
            notificationPackage = "ai.x.grok",
            callingPackage = "ai.x.grok",
            destination = DownloadInterceptPolicy.DESTINATION_FILE_URI,
            hint = "file:///storage/emulated/0/Download/grok-workspace.zip",
            mimeType = "application/zip",
            title = "grok-workspace.zip",
            description = null,
            headers = mapOf("Authorization" to "Bearer tok", "Cookie" to "sid=1"),
        )
        val decision = DownloadInterceptPolicy.evaluate(req, enabled = true, pauseUntilMs = 0L, nowMs = 1000L)
        assertTrue(decision is Decision.Intercept)
        val intercept = decision as Decision.Intercept
        assertEquals("ai.x.grok", intercept.sourcePackage)
        assertEquals("Bearer tok", intercept.headers["Authorization"])
    }

    @Test
    fun skipsHyperOsSentinelRegistrationRow() {
        val req = RawInsertRequest(
            uri = DownloadInterceptPolicy.SENTINEL_URI,
            notificationPackage = null,
            callingPackage = "com.android.providers.downloads",
            destination = DownloadInterceptPolicy.DESTINATION_NON_DOWNLOADMANAGER_DOWNLOAD,
            hint = null,
            mimeType = "application/json",
            title = "history.json",
            description = null,
        )
        val decision = DownloadInterceptPolicy.evaluate(req, enabled = true, pauseUntilMs = 0L, nowMs = 1000L)
        assertTrue(decision is Decision.PassThrough)
    }

    @Test
    fun skipsPrivateAndroidDataDestination() {
        val req = RawInsertRequest(
            uri = "https://cdn.example.com/maps/world.bin",
            notificationPackage = "com.example.navigator",
            callingPackage = "com.example.navigator",
            destination = DownloadInterceptPolicy.DESTINATION_FILE_URI,
            hint = "file:///storage/emulated/0/Android/data/com.example.navigator/files/world.bin",
            mimeType = "application/octet-stream",
            title = "world.bin",
            description = null,
        )
        val decision = DownloadInterceptPolicy.evaluate(req, enabled = true, pauseUntilMs = 0L, nowMs = 1000L)
        assertTrue(decision is Decision.PassThrough)
        assertEquals("private_destination", (decision as Decision.PassThrough).reason)
    }

    @Test
    fun skipsBlacklistedAndSelfPackages() {
        for (pkg in listOf("com.google.android.gms", "com.android.vending", "com.miui.updater", DownloadInterceptPolicy.HOST_PACKAGE)) {
            val req = RawInsertRequest(
                uri = "https://example.com/update.apk",
                notificationPackage = pkg,
                callingPackage = pkg,
                destination = DownloadInterceptPolicy.DESTINATION_FILE_URI,
                hint = "file:///storage/emulated/0/Download/update.apk",
                mimeType = "application/vnd.android.package-archive",
                title = "update.apk",
                description = null,
            )
            val decision = DownloadInterceptPolicy.evaluate(req, enabled = true, pauseUntilMs = 0L, nowMs = 1000L)
            assertTrue("Expected PassThrough for $pkg", decision is Decision.PassThrough)
        }
    }

    @Test
    fun respects10MinutePause() {
        val req = RawInsertRequest(
            uri = "https://example.com/movie.mp4",
            notificationPackage = "com.android.chrome",
            callingPackage = "com.android.chrome",
            destination = DownloadInterceptPolicy.DESTINATION_FILE_URI,
            hint = "file:///storage/emulated/0/Download/movie.mp4",
            mimeType = "video/mp4",
            title = "movie.mp4",
            description = null,
        )
        val paused = DownloadInterceptPolicy.evaluate(req, enabled = true, pauseUntilMs = 60_000L, nowMs = 10_000L)
        assertTrue(paused is Decision.PassThrough)
        val expired = DownloadInterceptPolicy.evaluate(req, enabled = true, pauseUntilMs = 5_000L, nowMs = 10_000L)
        assertTrue(expired is Decision.Intercept)
    }

    @Test
    fun parsesIndexedHttpHeadersWithoutDroppingAuth() {
        val headers = DownloadInterceptPolicy.parseHeaders(
            rawEntries = listOf(
                "http_header_0" to "Cookie: cf_clearance=abc; session=xyz",
                "http_header_1" to "Authorization: Bearer secret",
                "http_header_2" to "X-Auth-Token: 12345",
            ),
            legacyCookie = "ignored=true",
            legacyUserAgent = "LegacyUA/1.0",
            legacyReferer = "https://4pda.to/",
        )
        assertEquals("cf_clearance=abc; session=xyz", headers["Cookie"])
        assertEquals("Bearer secret", headers["Authorization"])
        assertEquals("12345", headers["X-Auth-Token"])
        assertEquals("LegacyUA/1.0", headers["User-Agent"])
        assertEquals("https://4pda.to/", headers["Referer"])
    }

    @Test
    fun blocksSpoofedNotificationPackageFromBlacklistedCaller() {
        val req = RawInsertRequest(
            uri = "https://example.com/ota.apk",
            notificationPackage = "com.android.chrome", // spoofed harmless name
            callingPackage = "com.google.android.gms", // actual caller
            destination = DownloadInterceptPolicy.DESTINATION_FILE_URI,
            hint = "file:///storage/emulated/0/Download/ota.apk",
            mimeType = "application/vnd.android.package-archive",
            title = "ota.apk",
            description = null,
            callingPackages = setOf("com.google.android.gms"),
        )
        val decision = DownloadInterceptPolicy.evaluate(req, enabled = true, pauseUntilMs = 0L, nowMs = 1000L)
        assertTrue(decision is Decision.PassThrough)
        assertEquals("blacklisted_pkg:com.google.android.gms", (decision as Decision.PassThrough).reason)
    }
}
