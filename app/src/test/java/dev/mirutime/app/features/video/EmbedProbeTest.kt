package dev.mirutime.app.features.video

import dev.mirutime.app.features.video.data.MediaClass
import dev.mirutime.app.features.video.data.MediaKind
import dev.mirutime.app.features.video.data.unknownMediaCandidates
import dev.mirutime.app.features.video.data.probeMediaRequests
import dev.mirutime.app.features.video.data.probeUnknownMedia
import dev.mirutime.core.host.CapturedRequest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbedProbeTest {
    @Test
    fun `probe DOM and resource timing become header-carrying requests`() {
        val json = """
            {"dom":[{"tag":"video","src":"https://cdn.example/master.m3u8"},
                    {"tag":"iframe","src":"https://hoster.example/embed/1"},
                    {"tag":"video","src":"blob:https://hoster.example/abc"}],
             "perf":[{"name":"https://cdn.example/chunk-1.m4s","initiatorType":"xmlhttprequest"}],
             "fetch":[],"xhr":[],"blob":[]}
        """.trimIndent()
        val headers = mapOf("Referer" to "https://site.example/watch/1")

        val requests = probeMediaRequests(json, headers)

        // blob: has no network request; the rest are kept in probe order.
        assertEquals(
            listOf(
                "https://cdn.example/master.m3u8",
                "https://hoster.example/embed/1",
                "https://cdn.example/chunk-1.m4s",
            ),
            requests.map { it.url },
        )
        assertTrue(requests.all { it.resourceType == "probe" })
        assertTrue(requests.all { it.headers["Referer"] == "https://site.example/watch/1" })
    }

    private fun request(
        url: String,
        type: String = "xhr",
        headers: Map<String, String> = emptyMap(),
    ) = CapturedRequest(url, "GET", type, false, headers)

    @Test
    fun `content-type candidates skip assets, documents and known media`() {
        val requests = listOf(
            request("https://cdn.example/master.m3u8"),
            request("https://cdn.example/style.css", type = "other"),
            request("https://cdn.example/app.js"),
            request("https://cdn.example/api.json", type = "other"),
            request("https://cdn.example/page", type = "document"),
            request("https://cdn.example/manifest?token=1"),
            request("https://cdn.example/master.txt"),
            request("https://cdn.example/play?t=2"),
            request("https://cdn.example/extra"),
        )

        assertEquals(
            listOf(
                "https://cdn.example/manifest?token=1",
                "https://cdn.example/master.txt",
                "https://cdn.example/play?t=2",
                "https://cdn.example/extra",
            ),
            unknownMediaCandidates(requests).map { it.url },
        )
    }

    @Test
    fun `content-type probe maps manifests and drops drm`() {
        val requests = listOf(
            request("https://a.example/manifest", headers = mapOf("Referer" to "https://site/1")),
            request("https://b.example/master.txt"),
            request("https://c.example/plain"),
        )

        val streams = runBlocking {
            probeUnknownMedia(requests) { url, _ ->
                when (url.substringAfter("https://").substringBefore('.')) {
                    "a" -> MediaClass(MediaKind.HLS, drm = false)
                    "b" -> MediaClass(MediaKind.DASH, drm = true)
                    else -> MediaClass(MediaKind.PROGRESSIVE, drm = false)
                }
            }
        }

        assertEquals(listOf("https://a.example/manifest", "https://c.example/plain"), streams.map { it.url })
        assertEquals(listOf("hls", null), streams.map { it.mime })
        assertEquals("https://site/1", streams[0].headers["Referer"])
    }

    @Test
    fun `probe urls are https only and never carry cookies`() {
        val json = """{"dom":[{"tag":"video","src":"http://cdn.example/x.mp4"},
                             {"tag":"video","src":"https://cdn.example/y"}],"perf":[]}"""
        val requests = probeMediaRequests(
            json,
            mapOf(
                "Referer" to "https://site.example/1",
                "Origin" to "https://site.example",
                "Cookie" to "session=secret",
                "Authorization" to "Bearer secret",
            ),
        )

        assertEquals(listOf("https://cdn.example/y"), requests.map { it.url })
        assertEquals(setOf("Referer", "Origin"), requests.single().headers.keys)
    }

    @Test
    fun `missing or malformed probe is empty, not a failure`() {
        assertEquals(emptyList<Any>(), probeMediaRequests(null, emptyMap()))
        assertEquals(emptyList<Any>(), probeMediaRequests("{not json", emptyMap()))
        assertEquals(emptyList<Any>(), probeMediaRequests("""{"dom":"nope"}""", emptyMap()))
    }
}
