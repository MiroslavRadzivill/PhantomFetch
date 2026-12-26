package com.neuromaniac.phantomfetch

import com.neuromaniac.phantomfetch.engine.FileHostResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FileHostResolverTest {

    @Test
    fun extractsGoogleDriveAndPixeldrainIds() {
        val gd = "https://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQrStUvWxYz/view?usp=sharing"
        assertEquals("1AbCdEfGhIjKlMnOpQrStUvWxYz", FileHostResolver.extractGoogleDriveId(gd))
        assertTrue(FileHostResolver.canResolve(gd))

        val pd = "https://pixeldrain.com/u/abcd1234"
        assertEquals("abcd1234", FileHostResolver.extractPixeldrainId(pd))
        assertEquals("https://pixeldrain.com/api/file/abcd1234?download", FileHostResolver.buildPixeldrainApiUrl("abcd1234"))
    }
}
