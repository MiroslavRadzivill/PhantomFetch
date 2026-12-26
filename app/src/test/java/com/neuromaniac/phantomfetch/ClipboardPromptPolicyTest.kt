package com.neuromaniac.phantomfetch

import com.neuromaniac.phantomfetch.xposed.ClipboardPromptPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardPromptPolicyTest {

    @Test
    fun extractsVideoAndFileLinksAndSkipsPlainPages() {
        assertEquals(
            "https://vm.tiktok.com/ZMxyz123/",
            ClipboardPromptPolicy.extractPromptableUrl("Смотри https://vm.tiktok.com/ZMxyz123/", "com.zhiliaoapp.musically", false),
        )
        assertEquals(
            "https://example.com/archive.zip",
            ClipboardPromptPolicy.extractPromptableUrl("https://example.com/archive.zip", "com.android.chrome", false),
        )
        assertNull(
            ClipboardPromptPolicy.extractPromptableUrl("https://google.com/search?q=hello", "com.android.chrome", false),
        )
    }

    @Test
    fun ignoresSensitiveAndSelfClips() {
        assertNull(
            ClipboardPromptPolicy.extractPromptableUrl("https://vm.tiktok.com/ZMxyz123/", ClipboardPromptPolicy.HOST_PACKAGE, false),
        )
        assertNull(
            ClipboardPromptPolicy.extractPromptableUrl("https://vm.tiktok.com/ZMxyz123/", "com.zhiliaoapp.musically", true),
        )
    }

    @Test
    fun deduplicatesWithin60Seconds() {
        val url = "https://x.com/user/status/12345"
        assertTrue(ClipboardPromptPolicy.shouldSkipDuplicate(url, url, 10_000L, 45_000L))
        assertFalse(ClipboardPromptPolicy.shouldSkipDuplicate(url, url, 10_000L, 75_000L))
        assertFalse(ClipboardPromptPolicy.shouldSkipDuplicate(url, "https://other.example/v.mp4", 10_000L, 12_000L))
    }
}
