package com.neuromaniac.phantomfetch

import com.neuromaniac.phantomfetch.engine.VideoExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoExtractorTest {

    @Test
    fun parsesRutubeVideoShortsEmbedAndPrivateUrls() {
        val id = "0123456789abcdef0123456789abcdef"

        val normal = VideoExtractor.parseRutubeTarget("https://rutube.ru/video/$id/?r=wd")
        assertNotNull(normal)
        assertEquals(id, normal!!.id)
        assertNull(normal.accessKey)

        val shorts = VideoExtractor.parseRutubeTarget("https://m.rutube.ru/shorts/${id.uppercase()}/")
        assertNotNull(shorts)
        assertEquals(id, shorts!!.id)
        assertNull(shorts.accessKey)

        val embed = VideoExtractor.parseRutubeTarget("https://rutube.ru/play/embed/$id")
        assertNotNull(embed)
        assertEquals(id, embed!!.id)

        val priv = VideoExtractor.parseRutubeTarget("https://rutube.ru/video/private/$id/?p=SecretKey_123&foo=bar")
        assertNotNull(priv)
        assertEquals(id, priv!!.id)
        assertEquals("SecretKey_123", priv.accessKey)

        assertTrue(VideoExtractor.isSupportedUrl("https://rutube.ru/shorts/$id/"))
        assertTrue(VideoExtractor.buildRutubeApiUrl(priv).contains("&p=SecretKey_123"))
        assertNull(VideoExtractor.parseRutubeTarget("https://example.com/rutube.ru/video/$id"))
    }
}
