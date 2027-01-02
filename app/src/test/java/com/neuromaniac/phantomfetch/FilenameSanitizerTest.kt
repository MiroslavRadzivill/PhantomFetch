package com.neuromaniac.phantomfetch

import com.neuromaniac.phantomfetch.data.FilenameSanitizer
import com.neuromaniac.phantomfetch.xposed.ChromeInterceptPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FilenameSanitizerTest {

    @Test
    fun prefersMimeExtensionOverScriptTail() {
        val name = FilenameSanitizer.sanitize(
            preferredName = "download.php",
            url = "https://forum.example/download.php?id=42",
            mimeType = "application/zip",
        )
        assertEquals("download.zip", name)
    }

    @Test
    fun sanitizesIllegalCharsAndResolvesCollision() {
        val name = FilenameSanitizer.sanitize(
            preferredName = "My: Video* <HD>?.mp4",
            url = "https://cdn.example/v.mp4",
            mimeType = "video/mp4",
            existingNames = setOf("My_ Video_ _HD__.mp4"),
        )
        assertEquals("My_ Video_ _HD__ (1).mp4", name)
    }

    @Test
    fun extractsGithubResponseContentDispositionOverUuid() {
        val uuidUrl =
            "https://objects.githubusercontent.com/github-production-release-asset-2e65be/123/1014fc4e-5d7f-4853-991a-b76825838b93" +
                "?X-Amz-Algorithm=AWS4-HMAC-SHA256&response-content-disposition=attachment%3B%20filename%3DStorageScopes-v1.0.0.zip" +
                "&response-content-type=application%2Foctet-stream"
        val resolved = FilenameSanitizer.resolveBestName(
            preferredName = "1014fc4e-5d7f-4853-991a-b76825838b93",
            url = uuidUrl,
            originalUrl = "https://github.com/MiroslavRadzivill/StorageScopes/releases/download/v1.0.0/StorageScopes-v1.0.0.zip",
            mimeType = "application/octet-stream",
        )
        assertEquals("StorageScopes-v1.0.0.zip", resolved)
        assertEquals(
            "StorageScopes-v1.0.0.zip",
            ChromeInterceptPolicy.displayTitle("", uuidUrl, "application/octet-stream", ""),
        )
    }

    @Test
    fun prefersOriginalRedirectUrlWhenQueryHasNoFilename() {
        val cdnUrl = "https://objects.githubusercontent.com/assets/1014fc4e-5d7f-4853-991a-b76825838b93?sig=abc"
        val origUrl = "https://github.com/user/repo/releases/download/v1.0.0/Module-v1.0.0.zip"
        assertEquals(
            "Module-v1.0.0.zip",
            FilenameSanitizer.resolveBestName(
                preferredName = "1014fc4e-5d7f-4853-991a-b76825838b93",
                url = cdnUrl,
                originalUrl = origUrl,
                mimeType = "application/octet-stream",
            ),
        )
        assertEquals(
            "Module-v1.0.0.zip",
            ChromeInterceptPolicy.displayTitle("", cdnUrl, "application/octet-stream", origUrl),
        )
    }

    @Test
    fun parsesRfc6266Utf8ContentDisposition() {
        val header = """attachment; filename="fallback.bin"; filename*=UTF-8''Storage%20Scopes%20v1.zip"""
        assertEquals(
            "Storage Scopes v1.zip",
            FilenameSanitizer.resolveBestName(
                preferredName = "42d9521e-a1e1-419e-ae4a-333333333333",
                url = "https://cdn.example/42d9521e-a1e1-419e-ae4a-333333333333",
                contentDisposition = header,
                mimeType = "application/octet-stream",
            ),
        )
    }

    @Test
    fun detectsOpaqueIdsAndSniffsZipVsApk() {
        assertTrue(FilenameSanitizer.looksLikeOpaqueId("1014fc4e-5d7f-4853-991a-b76825838b93"))
        assertTrue(FilenameSanitizer.looksLikeOpaqueId("7b09ea8a39bb53b8e201975abc123456.zip"))
        assertFalse(FilenameSanitizer.looksLikeOpaqueId("StorageScopes-v1.0.0.zip"))
        assertFalse(FilenameSanitizer.hasMeaningfulName("", "https://cdn.example/1014fc4e-5d7f-4853-991a-b76825838b93", ""))

        val zipFile = File.createTempFile("pf_test_", ".bin")
        val apkFile = File.createTempFile("pf_test_apk_", ".bin")
        try {
            ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                zos.putNextEntry(ZipEntry("module.prop"))
                zos.write("id=test\n".toByteArray())
                zos.closeEntry()
            }
            ZipOutputStream(FileOutputStream(apkFile)).use { zos ->
                zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
                zos.write(byteArrayOf(1, 2, 3, 4))
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("classes.dex"))
                zos.write(byteArrayOf(5, 6, 7, 8))
                zos.closeEntry()
            }
            assertEquals("zip", FilenameSanitizer.sniffExtensionFromMagic(zipFile))
            assertEquals("apk", FilenameSanitizer.sniffExtensionFromMagic(apkFile))
        } finally {
            zipFile.delete()
            apkFile.delete()
        }
    }
}
