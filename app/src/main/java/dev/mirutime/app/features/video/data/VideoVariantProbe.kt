package dev.mirutime.app.features.video.data

import dev.mirutime.app.features.video.domain.VideoVariantStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * One-shot liveness check before playback. An expired CDN URL otherwise shows
 * up only as endless buffering. The result feeds the variant chooser badge;
 * there is no cache inside — the screen owns the per-URL status map.
 *
 * The probe is a plain GET with the same per-stream headers the player uses.
 * It never opens a WebView: a Cloudflare challenge is a reason to leave the
 * status UNKNOWN, not to take over the player with a CF flow.
 */
object VideoVariantProbe {

    private const val ALIVE_TIMEOUT_MS = 8_000L

    private val defaultClient: OkHttpClient = MediaHttp.client

    suspend fun probe(
        url: String,
        headers: Map<String, String> = emptyMap(),
        client: OkHttpClient = defaultClient,
        mime: String? = null,
    ): VideoVariantStatus = withContext(Dispatchers.IO) {
        // Non-HTTP schemes (mega://) are not probeable with an HTTP GET; a
        // status of UNKNOWN lets playback proceed without the 9 s wait.
        if (!url.startsWith("http://", ignoreCase = true) &&
            !url.startsWith("https://", ignoreCase = true)
        ) {
            VideoVariantStatus.UNKNOWN
        } else {
            when (val result = okHttpCall(url, headers, client, ALIVE_TIMEOUT_MS, isManifest(url, mime))) {
                is CallResult.Ok ->
                    if (result.value?.drm == true) VideoVariantStatus.DRM else VideoVariantStatus.OK
                CallResult.Dead -> VideoVariantStatus.DEAD
                CallResult.Unreliable -> VideoVariantStatus.UNKNOWN
            }
        }
    }

    /**
     * Read the head for a hinted/known manifest, and for every extensionless
     * URL (`…/manifest?token=`): that is the only way to see its
     * `#EXTM3U`/`<MPD>` markers. A progressive URL with an extension is
     * skipped — its body would be megabytes of video for one flag.
     */
    internal fun isManifest(url: String, mime: String?): Boolean {
        val hint = mime?.trim()?.lowercase().orEmpty()
        if (hint == "hls" || hint == "m3u8" || hint == "mpd" || hint == "dash" ||
            hint.contains("mpegurl") || hint.contains("dash+xml")
        ) {
            return true
        }
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        if (path.endsWith(".m3u8") || path.endsWith(".mpd")) return true
        val name = path.substringAfterLast('/')
        return !name.contains('.')
    }

    private sealed interface CallResult<out T> {
        data class Ok<T>(val value: T) : CallResult<T>

        data object Dead : CallResult<Nothing>

        data object Unreliable : CallResult<Nothing>
    }

    /**
     * 2xx proves the URL is alive; 4xx (except 408/429) proves it is dead.
     * A cf-mitigated challenge is not evidence of death. Every other failure
     * is UNKNOWN: no proof either way.
     */
    private fun okHttpCall(
        url: String,
        headers: Map<String, String>,
        client: OkHttpClient,
        timeoutMs: Long,
        manifest: Boolean,
    ): CallResult<MediaClass?> = try {
        val request = Request.Builder()
            .url(url)
            .apply { headers.forEach { (name, value) -> addHeader(name, value) } }
            .build()
        client.newBuilder()
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
            .newCall(request)
            .execute()
            .use { response ->
                when {
                    response.header("cf-mitigated")?.equals("challenge", ignoreCase = true) == true ->
                        CallResult.Unreliable

                    response.isSuccessful -> CallResult.Ok(readHead(response, manifest))
                    isDeadHttpCode(response.code) -> CallResult.Dead
                    else -> CallResult.Unreliable
                }
            }
    } catch (e: Exception) {
        if (isDeadFailure(e)) CallResult.Dead else CallResult.Unreliable
    }

    /**
     * A manifest's first KB declares DRM. Bodies are read for manifests only:
     * a progressive stream is proven alive by the 2xx alone, and draining it
     * would pull megabytes to answer one question.
     */
    private fun readHead(response: okhttp3.Response, manifest: Boolean): MediaClass? {
        if (!manifest) return null
        val body = response.body?.byteStream() ?: return null
        val buffer = ByteArray(4_096)
        var filled = 0
        while (filled < buffer.size) {
            val read = body.read(buffer, filled, buffer.size - filled)
            if (read <= 0) break
            filled += read
        }
        return MediaHeaderProbe.classify(
            response.header("Content-Type"),
            String(buffer, 0, filled, Charsets.UTF_8),
        )
    }

    /** 4xx proves the URL is dead; 408 (server timeout) and 429 (rate limit) do not. */
    internal fun isDeadHttpCode(code: Int): Boolean =
        code in 400..499 && code != 408 && code != 429

    /** Only DNS failure proves death; a timeout or reset is a temporary failure. */
    internal fun isDeadFailure(e: Exception): Boolean {
        var current: Throwable? = e
        var steps = 0
        while (current != null && steps < 4) {
            if (current is UnknownHostException) return true
            current = current.cause
            steps++
        }
        return false
    }
}
