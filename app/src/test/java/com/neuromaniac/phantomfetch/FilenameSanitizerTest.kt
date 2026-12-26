package com.neuromaniac.phantomfetch

import com.neuromaniac.phantomfetch.data.FilenameSanitizer
import org.junit.Assert.assertEquals
import org.junit.Test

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
}
