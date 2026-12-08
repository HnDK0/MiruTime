package dev.mirutime.app.features.video

import dev.mirutime.app.features.video.data.MediaHeaderProbe
import dev.mirutime.app.features.video.data.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaHeaderProbeTest {

    private fun classify(contentType: String?, prefix: String = "") =
        MediaHeaderProbe.classify(contentType, prefix)

    @Test
    fun `hls by BOM-less prefix and by content type`() {
        assertEquals(MediaKind.HLS, classify(null, "#EXTM3U\n#EXT-X-VERSION:3").kind)
        assertEquals(MediaKind.HLS, classify("application/vnd.apple.mpegurl").kind)
        assertEquals(MediaKind.HLS, classify("text/plain", "\uFEFF#EXTM3U").kind)
    }

    @Test
    fun `aes-128 is playable, sample-aes is drm`() {
        val aes128 = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin",IV=0x1
        """.trimIndent()
        val sampleAes = """
            #EXTM3U
            #EXT-X-KEY:METHOD=SAMPLE-AES,URI="skd://key",KEYFORMAT="com.apple.streamingkeydelivery"
        """.trimIndent()
        val sampleAesCtr = "#EXTM3U\n#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES-CTR,URI=\"x\"\n"

        assertFalse(classify(null, aes128).drm)
        assertTrue(classify(null, sampleAes).drm)
        assertTrue(classify(null, sampleAesCtr).drm)
    }

    @Test
    fun `dash content protection is drm`() {
        val plain = """<?xml version="1.0"?><MPD mediaPresentationDuration="PT1M"></MPD>"""
        val widevine = """
            <MPD><Period><AdaptationSet>
              <ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"/>
            </AdaptationSet></Period></MPD>
        """.trimIndent()

        assertEquals(MediaKind.DASH, classify("application/dash+xml").kind)
        assertEquals(MediaKind.DASH, classify(null, plain).kind)
        assertFalse(classify(null, plain).drm)
        assertTrue(classify(null, widevine).drm)
    }

    @Test
    fun `progressive and unknown`() {
        assertEquals(MediaKind.PROGRESSIVE, classify("video/mp4").kind)
        assertFalse(classify("video/mp4").drm)
        assertNull(classify("text/html", "<html></html>").kind)
        assertNull(classify("application/json", "{\"a\":1}").kind)
    }
}
