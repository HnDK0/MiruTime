package dev.mirutime.app.features.video.data

import dev.mirutime.core.api.VideoStream
import dev.mirutime.core.host.CapturedRequest
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The capture probe already knows URLs that never reach
 * `shouldInterceptRequest`: `<video>/<source>` `src` (including blob: and
 * extensionless CDN links) and Resource Timing entries. The host discarded
 * them, so an embed page whose player only sets `video.src` yielded no media.
 * They carry no headers, so the page's own request headers are lent to them
 * (cookies/referer are what CDNs check).
 */
internal fun probeMediaRequests(
    probeJson: String?,
    headers: Map<String, String>,
): List<CapturedRequest> {
    if (probeJson.isNullOrBlank()) return emptyList()
    val root = runCatching {
        Json.parseToJsonElement(probeJson) as? JsonObject
    }.getOrNull() ?: return emptyList()
    val urls = LinkedHashSet<String>()
    root.optArray("dom")?.forEach { element ->
        (element as? JsonObject)?.optString("src")?.let(urls::add)
    }
    root.optArray("perf")?.forEach { element ->
        (element as? JsonObject)?.optString("name")?.let(urls::add)
    }
    // The page controls this list: keep only https (the WebView itself refuses
    // anything else) and never lend cookies/authorization to another origin —
    // only the navigation headers a CDN actually checks.
    val safeHeaders = headers.filterKeys {
        it.equals("Referer", ignoreCase = true) || it.equals("Origin", ignoreCase = true)
    }
    return urls
        .filter { it.startsWith("https://", true) }
        .map { CapturedRequest(it, "GET", "probe", false, safeHeaders) }
}

private fun JsonObject.optArray(key: String): JsonArray? =
    (this[key] as? JsonArray)

private fun JsonObject.optString(key: String): String? =
    runCatching { this[key]?.jsonPrimitive?.content }.getOrNull()?.takeIf { it.isNotBlank() }

/** At most this many content-type probes per embed page, in parallel. */
internal const val MAX_CONTENT_TYPE_PROBES = 4

private const val CONTENT_TYPE_PROBE_BUDGET_MS = 6_000L

private val MEDIA_EXTENSIONS = setOf(
    "m3u8", "mpd", "mp4", "mkv", "webm", "m4v", "mov", "ts", "m4s", "aac", "m4a",
    "flv", "mp3", "ogg", "wav",
)

private val ASSET_EXTENSIONS = setOf(
    "css", "js", "mjs", "png", "jpg", "jpeg", "webp", "avif", "svg", "gif", "ico",
    "woff", "woff2", "ttf", "otf", "json", "html", "htm",
)

/**
 * Captured requests that MediaSniffer cannot judge by extension: XHR/fetch
 * responses with no (or an unknown) media suffix. These are the extensionless
 * manifests (`…/manifest?token=`, `master.txt`) that otherwise vanish.
 * Excludes assets and documents to keep the probe budget for real candidates.
 */
internal fun unknownMediaCandidates(requests: List<CapturedRequest>): List<CapturedRequest> =
    requests
        .asSequence()
        .filter { it.resourceType == "xhr" || it.resourceType == "probe" || it.resourceType == "other" }
        .filter { it.url.startsWith("http://", true) || it.url.startsWith("https://", true) }
        .filter { extensionOf(it.url) !in MEDIA_EXTENSIONS }
        .filter { extensionOf(it.url) !in ASSET_EXTENSIONS }
        .distinctBy { it.url.substringBefore('#') }
        .take(MAX_CONTENT_TYPE_PROBES)
        .toList()

/**
 * One HEAD-like range request per unknown URL (in parallel, one shared
 * budget) so a manifest without a media extension still reaches the player.
 * DRM manifests are dropped here: offering them guarantees a playback error.
 */
internal suspend fun probeUnknownMedia(
    requests: List<CapturedRequest>,
    budgetMs: Long = CONTENT_TYPE_PROBE_BUDGET_MS,
    fetch: suspend (String, Map<String, String>) -> MediaClass? = { url, headers ->
        MediaHeaderProbe.fetch(url, headers)
    },
): List<VideoStream> = coroutineScope {
    val candidates = unknownMediaCandidates(requests)
    if (candidates.isEmpty()) return@coroutineScope emptyList()
    val deadline = System.currentTimeMillis() + budgetMs
    val results = candidates.map { request ->
        async {
            val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(1)
            val head = withTimeoutOrNull(remaining) {
                runCatching { fetch(request.url, request.headers) }.getOrNull()
            }
            head?.let { request to it }
        }
    }.awaitAll()
    results.filterNotNull()
        .filterNot { (_, head) -> head.drm }
        .mapNotNull { (request, head) ->
            val kind = head.kind ?: return@mapNotNull null
            VideoStream(
                url = request.url,
                mime = when (kind) {
                    MediaKind.HLS -> "hls"
                    MediaKind.DASH -> "mpd"
                    MediaKind.PROGRESSIVE -> null
                },
                quality = "WebView · " + when (kind) {
                    MediaKind.HLS -> "hls"
                    MediaKind.DASH -> "dash"
                    MediaKind.PROGRESSIVE -> "media"
                },
                headers = request.headers,
            )
        }
        .distinctBy { it.url }
}

private fun extensionOf(url: String): String? {
    val path = url.substringBefore('?').substringBefore('#')
    val name = path.substringAfterLast('/')
    if (!name.contains('.')) return null
    return name.substringAfterLast('.').lowercase().takeIf { it.isNotEmpty() }
}
