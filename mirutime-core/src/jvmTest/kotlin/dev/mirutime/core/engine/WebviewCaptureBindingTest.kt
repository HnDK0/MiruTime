package dev.mirutime.core.engine

import dev.mirutime.core.api.ContentType
import dev.mirutime.core.api.PluginMetadata
import dev.mirutime.core.engine.binding.NetworkBindings
import dev.mirutime.core.host.CaptureStep
import dev.mirutime.core.host.CapturedMedia
import dev.mirutime.core.host.CapturedRequest
import dev.mirutime.core.host.FakeCookieStore
import dev.mirutime.core.host.FakeSystemInfo
import dev.mirutime.core.host.RecordingLogger
import dev.mirutime.core.host.WebviewCaptureOptions
import dev.mirutime.core.host.WebviewCaptureResult
import dev.mirutime.core.host.WebviewFetcher
import dev.mirutime.core.network.PluginHttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicInteger

class WebviewCaptureBindingTest {

    private val metadata = PluginMetadata(
        id = "dev.mirutime.demo",
        name = "Demo",
        baseUrl = "https://example.com",
        contentType = ContentType.VIDEO,
        language = "ru",
        api = 1,
        version = "0.1.0",
        sha256 = "abc",
    )

    private fun client(): PluginHttpClient = PluginHttpClient(
        metadata = metadata,
        systemInfo = FakeSystemInfo(),
        cookieStore = FakeCookieStore(),
        logger = RecordingLogger(),
        engine = MockEngine { respond("unused") },
    )

    private fun session(
        script: String,
        fetcher: WebviewFetcher?,
        defaultTimeoutMs: Long = NetworkBindings.DEFAULT_TIMEOUT_MS,
    ): LuaSession {
        val s = createLuaSession("dev.mirutime.demo", script)
        NetworkBindings(
            client(),
            "dev.mirutime.demo",
            defaultTimeoutMs = defaultTimeoutMs,
            webviewFetcher = fetcher,
        ).install(s)
        return s
    }

    private fun result() = WebviewCaptureResult(
        html = "<html>player</html>",
        finalUrl = "https://cdn.example.com/watch/1",
        requests = listOf(
            CapturedRequest(
                url = "https://cdn.example.com/master.m3u8",
                method = "GET",
                resourceType = "media",
                isMainFrame = false,
                headers = mapOf("Referer" to "https://cdn.example.com/"),
            ),
        ),
        media = listOf(
            CapturedMedia(
                url = "https://cdn.example.com/master.m3u8",
                kind = "hls",
                headers = mapOf("Referer" to "https://cdn.example.com/"),
            ),
        ),
        cookies = "a=b",
        localStorage = mapOf("token" to "xyz"),
        probeJson = "{\"fetch\":[]}",
        steps = listOf(
            CaptureStep(
                requests = listOf(
                    CapturedRequest(
                        url = "https://cdn.example.com/one.m3u8",
                        method = "GET",
                        resourceType = "media",
                        isMainFrame = false,
                        headers = emptyMap(),
                    ),
                ),
                media = listOf(
                    CapturedMedia(
                        url = "https://cdn.example.com/one.m3u8",
                        kind = "hls",
                        headers = emptyMap(),
                    ),
                ),
            ),
            CaptureStep(requests = emptyList(), media = emptyList()),
        ),
    )

    @Test
    fun absentWithoutFetcher() {
        val s = session("function check() return type(webview_capture) end", fetcher = null)
        val result = s.call("check", emptyList())
        s.dispose()
        assertEquals(LuaData.LuaStr("nil"), result.data)
    }

    @Test
    fun mapsOptionsAndBuildsTheResultTable() {
        val calls = AtomicInteger()
        var seen: WebviewCaptureOptions? = null
        var seenUrl: String? = null
        val fetcher = object : WebviewFetcher {
            override suspend fun fetch(
                url: String,
                click: String?,
                expect: String?,
                timeoutMs: Long,
            ): String? = null

            override suspend fun capture(
                url: String,
                options: WebviewCaptureOptions,
                timeoutMs: Long,
            ): WebviewCaptureResult {
                calls.incrementAndGet()
                seenUrl = url
                seen = options
                return result()
            }
        }
        val s = session(
            """
            function get()
                local r = webview_capture("https://example.com/e/1", {
                    click = "$('#play').click()",
                    waitFor = "video",
                    settle = 999999,
                    probe = true,
                    expect = "m3u8",
                    timeout = 5000,
                    headers = { Referer = "https://site.example/watch/1" },
                })
                if not r then return "nil" end
                return r.html .. "|" .. r.finalUrl .. "|" .. r.cookies .. "|" ..
                    #r.requests .. "|" .. r.requests[1].url .. "|" .. r.requests[1].method .. "|" ..
                    #r.media .. "|" .. r.media[1].url .. "|" .. r.media[1].kind .. "|" ..
                    r.media[1].headers.Referer .. "|" .. r.localStorage.token .. "|" .. r.probe
            end
            """.trimIndent(),
            fetcher,
        )

        val data = s.call("get", emptyList()).data
        s.dispose()

        assertEquals(1, calls.get())
        assertEquals("https://example.com/e/1", seenUrl)
        assertEquals("#play", seen?.clickSelector, "jQuery click form is unwrapped")
        assertEquals("video", seen?.waitForSelector)
        assertEquals(15_000L, seen?.settleMs, "settle is clamped")
        assertEquals(true, seen?.probe)
        assertEquals("m3u8", seen?.expect)
        assertEquals(
            "https://site.example/watch/1",
            seen?.headers?.get("Referer"),
            "plugin headers reach the initial document request",
        )
        assertEquals(
            "<html>player</html>|https://cdn.example.com/watch/1|a=b|" +
                "1|https://cdn.example.com/master.m3u8|GET|" +
                "1|https://cdn.example.com/master.m3u8|hls|" +
                "https://cdn.example.com/|xyz|{\"fetch\":[]}",
            (data as LuaData.LuaStr).value,
        )
    }

    @Test
    fun `clicks array maps to clickSelectors and steps come back as a table`() {
        var seen: WebviewCaptureOptions? = null
        val fetcher = object : WebviewFetcher {
            override suspend fun fetch(
                url: String,
                click: String?,
                expect: String?,
                timeoutMs: Long,
            ): String? = null

            override suspend fun capture(
                url: String,
                options: WebviewCaptureOptions,
                timeoutMs: Long,
            ): WebviewCaptureResult {
                seen = options
                return result()
            }
        }
        val s = session(
            """
            function get()
                local r = webview_capture("https://example.com/e/1", {
                    clicks = { "a.server-link[data-server-index=1]", "#s2" },
                    settle = 500,
                })
                if not r then return "nil" end
                return #r.steps .. "|" .. r.steps[1].media[1].url .. "|" ..
                    #r.steps[2].media
            end
            """.trimIndent(),
            fetcher,
        )
        val data = s.call("get", emptyList()).data
        s.dispose()

        assertEquals(listOf("a.server-link[data-server-index=1]", "#s2"), seen?.clickSelectors)
        assertNull(seen?.clickSelector, "legacy single click must be disabled when clicks are given")
        assertEquals("2|https://cdn.example.com/one.m3u8|0", (data as LuaData.LuaStr).value)
    }

    @Test
    fun `an invalid entry in clicks aborts without a page`() {
        val calls = AtomicInteger()
        val fetcher = object : WebviewFetcher {
            override suspend fun fetch(
                url: String,
                click: String?,
                expect: String?,
                timeoutMs: Long,
            ): String? = null

            override suspend fun capture(
                url: String,
                options: WebviewCaptureOptions,
                timeoutMs: Long,
            ): WebviewCaptureResult {
                calls.incrementAndGet()
                return result()
            }
        }
        val s = session(
            """
            function get()
                return webview_capture("https://example.com/e/1", { clicks = { "#ok", "alert(1)" } })
            end
            """.trimIndent(),
            fetcher,
        )
        val data = s.call("get", emptyList()).data
        s.dispose()
        assertEquals(LuaData.LuaNil, data)
        assertEquals(0, calls.get())
    }

    @Test
    fun invalidClickReturnsNilWithoutCapture() {
        val calls = AtomicInteger()
        val fetcher = object : WebviewFetcher {
            override suspend fun fetch(
                url: String,
                click: String?,
                expect: String?,
                timeoutMs: Long,
            ): String? = null

            override suspend fun capture(
                url: String,
                options: WebviewCaptureOptions,
                timeoutMs: Long,
            ): WebviewCaptureResult {
                calls.incrementAndGet()
                return result()
            }
        }
        val s = session(
            """
            function get()
                return webview_capture("https://example.com/e/1", { click = "alert(1)" })
            end
            """.trimIndent(),
            fetcher,
        )
        val data = s.call("get", emptyList()).data
        s.dispose()
        assertEquals(LuaData.LuaNil, data)
        assertEquals(0, calls.get(), "an invalid selector must not open a WebView")
    }

    @Test
    fun failureReturnsNil() {
        val fetcher = object : WebviewFetcher {
            override suspend fun fetch(
                url: String,
                click: String?,
                expect: String?,
                timeoutMs: Long,
            ): String? = null

            override suspend fun capture(
                url: String,
                options: WebviewCaptureOptions,
                timeoutMs: Long,
            ): WebviewCaptureResult? = throw IllegalStateException("capture exploded")
        }
        val s = session("function get() return webview_capture('https://example.com/e/1') end", fetcher)
        val data = s.call("get", emptyList()).data
        s.dispose()
        assertEquals(LuaData.LuaNil, data)
    }

    @Test
    fun timeoutReturnsNilAndReleasesTheWorker() {
        val fetcher = object : WebviewFetcher {
            override suspend fun fetch(
                url: String,
                click: String?,
                expect: String?,
                timeoutMs: Long,
            ): String? = null

            override suspend fun capture(
                url: String,
                options: WebviewCaptureOptions,
                timeoutMs: Long,
            ): WebviewCaptureResult {
                delay(5_000)
                return result()
            }
        }
        val s = session(
            """
            function slow() return webview_capture("https://example.com/e/slow") end
            function fast() return type(webview_capture) end
            """.trimIndent(),
            fetcher,
            defaultTimeoutMs = 100,
        )
        var data: LuaData? = null
        val elapsed = kotlin.system.measureTimeMillis { data = s.call("slow", emptyList()).data }
        val next = s.call("fast", emptyList()).data
        s.dispose()
        assertEquals(LuaData.LuaNil, data)
        assertTrue(elapsed < 2_000)
        assertEquals(LuaData.LuaStr("function"), next)
    }
}
