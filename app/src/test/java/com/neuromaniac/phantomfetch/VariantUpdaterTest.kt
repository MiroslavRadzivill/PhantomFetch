package com.neuromaniac.phantomfetch

import com.neuromaniac.phantomfetch.engine.VariantUpdater
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VariantUpdaterTest {

    @Test
    fun parsesSha256SumsForMatchingApk() {
        val fullHash = "a".repeat(64)
        val maxHash = "b".repeat(64)
        val sums = """
            $fullHash  PhantomFetch-full-v3.3.0.apk
            $maxHash *out/PhantomFetch-max-v3.3.0.apk
            invalidhash PhantomFetch-lite-v3.3.0.apk
        """.trimIndent()

        assertEquals(fullHash, VariantUpdater.parseSha256ForFile(sums, "PhantomFetch-full-v3.3.0.apk"))
        assertEquals(maxHash, VariantUpdater.parseSha256ForFile(sums, "PhantomFetch-max-v3.3.0.apk"))
        assertNull(VariantUpdater.parseSha256ForFile(sums, "PhantomFetch-lite-v3.3.0.apk"))
        assertNull(VariantUpdater.parseSha256ForFile(sums, "PhantomFetch-aria2-v3.3.0.apk"))
    }
}
