package dev.mirutime.core.media

import dev.mirutime.core.host.CapturedRequest
import kotlin.test.Test
import kotlin.test.assertEquals

class MediaSnifferTest {

    private fun req(url: String, headers: Map<String, String> = emptyMap()) = CapturedRequest(
        url = url,
        method = "GET",
        resourceType = "media",
        isMainFrame = false,
        headers = headers,
    )

    @Test
    fun ranksManifestsBeforeProgressiveAndDropsSegments() {
        val media = MediaSniffer.sniff(
            listOf(
                req("https://cdn/x/seg-1.ts"),
                req("https://cdn/x/movie.mp4"),
                req("https://cdn/x/master.m3u8"),
            ),
        )
        assertEquals(listOf("hls", "mp4"), media.map { it.kind })
        assertEquals("https://cdn/x/master.m3u8", media[0].url)
    }

    @Test
    fun dropsSegmentMp4WhenAManifestIsPresent() {
        val media = MediaSniffer.sniff(
            listOf(
                req("https://cdn/v2/remux/avf/3e8c/segment.mp4?sid=0"),
                req("https://cdn/v2/playlist/master.mpd"),
            ),
        )
        assertEquals(listOf("dash"), media.map { it.kind })
    }

    @Test
    fun keepsProgressiveSegmentWhenNoManifestWasCaptured() {
        val media = MediaSniffer.sniff(listOf(req("https://cdn/x/segment.mp4")))
        assertEquals(listOf("mp4"), media.map { it.kind })
    }

    @Test
    fun dropsNonMediaAndDedupesFragments() {
        val media = MediaSniffer.sniff(
            listOf(
                req("https://cdn/style.css"),
                req("https://cdn/app.js"),
                req("https://cdn/poster.jpg"),
                req("data:image/png;base64,AAAA"),
                req("blob:https://cdn/123"),
                req("https://cdn/x/master.m3u8#t=10"),
                req("https://cdn/x/master.m3u8#t=20"),
            ),
        )
        assertEquals(1, media.size)
        assertEquals("https://cdn/x/master.m3u8#t=10", media[0].url)
    }

    @Test
    fun keepsOnlyTransportHeaders() {
        val media = MediaSniffer.sniff(
            listOf(
                req(
                    "https://cdn/x/master.m3u8",
                    mapOf(
                        "Referer" to "https://site/",
                        "Origin" to "https://site",
                        "Cookie" to "a=b",
                        "User-Agent" to "ua",
                        "Accept" to "*/*",
                        "Sec-Fetch-Site" to "cross-site",
                    ),
                ),
            ),
        )
        assertEquals(
            setOf("Referer", "Origin", "Cookie", "User-Agent"),
            media.single().headers.keys,
        )
    }

    @Test
    fun extensionLookupHandlesQueryAndHash() {
        assertEquals("mp4", MediaSniffer.extensionOf("https://cdn/a/b.MP4?token=1#x"))
        assertEquals(null, MediaSniffer.extensionOf("https://cdn/a/b"))
        assertEquals("m3u8", MediaSniffer.extensionOf("https://cdn/master.m3u8?x=1"))
    }
}
