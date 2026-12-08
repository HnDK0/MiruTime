package dev.mirutime.app.features.video.data

import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.TimeUnit

/** What the first bytes of a media URL say about the stream. */
internal enum class MediaKind { HLS, DASH, PROGRESSIVE }

internal data class MediaClass(val kind: MediaKind?, val drm: Boolean)

/**
 * Reads the first bytes of a media URL once and classifies it.
 *
 * Two callers used to guess separately: embed capture (extension only, so an
 * extensionless `…/manifest?token=` was invisible) and the liveness probe (no
 * body, so a DRM manifest looked playable and failed with a codec error).
 * One cheap request serves both.
 */
internal object MediaHeaderProbe {

    private const val MAX_BYTES = 4_096
    private const val TIMEOUT_MS = 4_000L

    // callTimeout is per probe; the shared client already sets connect/read.
    private val client: OkHttpClient by lazy {
        MediaHttp.client.newBuilder()
            .callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    suspend fun fetch(
        url: String,
        headers: Map<String, String> = emptyMap(),
        client: OkHttpClient = this.client,
    ): MediaClass? {
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return null
        val request = Request.Builder()
            .url(url)
            .header("Range", "bytes=0-${MAX_BYTES - 1}")
            // A gzip wrapper would hide the manifest text from the prefix.
            .header("Accept-Encoding", "identity")
            .apply {
                headers.forEach { (name, value) ->
                    // Duplicate Range/Accept-Encoding would break the request;
                    // a plugin-supplied illegal pair would throw in OkHttp.
                    if (HEADER_NAME.matches(name) && value.isNotBlank() &&
                        !name.equals("Range", ignoreCase = true) &&
                        !name.equals("Accept-Encoding", ignoreCase = true)
                    ) {
                        addHeader(name, value.replace('\r', ' ').replace('\n', ' '))
                    }
                }
            }
            .build()
        // Cancellation must cancel the call: with several probes in parallel a
        // screen exit would otherwise leave up to four requests running.
        return suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) cont.resume(null)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        val result = runCatching { classifyResponse(response) }.getOrNull()
                        if (cont.isActive) cont.resume(result)
                    }
                },
            )
        }
    }

    private fun classifyResponse(response: Response): MediaClass? = response.use {
        if (!response.isSuccessful) return null
        val body = response.body?.byteStream() ?: return null
        val buffer = ByteArray(MAX_BYTES)
        var filled = 0
        while (filled < buffer.size) {
            val read = body.read(buffer, filled, buffer.size - filled)
            if (read <= 0) break
            filled += read
        }
        classify(response.header("Content-Type"), String(buffer, 0, filled, Charsets.UTF_8))
    }

    /**
     * Content-Type first, then the document prefix: hosters serve manifests as
     * `text/plain`/`application/octet-stream` and TLDs do not always imply the
     * extension. DRM is only meaningful inside a manifest.
     */
    internal fun classify(contentType: String?, prefix: String): MediaClass {
        val ct = contentType.orEmpty().lowercase()
        val text = prefix.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        val hls = ct.contains("mpegurl") || ct.contains("vnd.apple.mpegurl") ||
            text.startsWith("#EXTM3U")
        val dash = !hls && (ct.contains("dash+xml") || MPD_TAG.containsMatchIn(text))
        return when {
            hls -> MediaClass(MediaKind.HLS, hlsDrm(text))
            dash -> MediaClass(MediaKind.DASH, text.contains("<ContentProtection"))
            ct.startsWith("video/") -> MediaClass(MediaKind.PROGRESSIVE, false)
            else -> MediaClass(kind = null, drm = false)
        }
    }

    /**
     * AES-128 is not DRM (Media3 decrypts it). SAMPLE-AES is: ExoPlayer
     * explicitly does not support it, and Apple/Widevine key formats need a
     * license server the app does not have.
     */
    private fun hlsDrm(manifest: String): Boolean =
        SAMPLE_AES.containsMatchIn(manifest) ||
            APPLE_KEY_FORMAT.containsMatchIn(manifest) ||
            WIDEVINE_UUID.containsMatchIn(manifest)

    private val HEADER_NAME = Regex("[A-Za-z0-9-]{1,64}")
    private val MPD_TAG = Regex("""<MPD[\s>]""")
    private val SAMPLE_AES = Regex("""METHOD\s*=\s*"?SAMPLE-AES""", RegexOption.IGNORE_CASE)
    private val APPLE_KEY_FORMAT =
        Regex("""com\.apple\.streamingkeydelivery""", RegexOption.IGNORE_CASE)
    private val WIDEVINE_UUID =
        Regex("""urn:uuid:edef8ba9""", RegexOption.IGNORE_CASE)
}
