package dev.mirutime.core.media

import dev.mirutime.core.host.CapturedMedia
import dev.mirutime.core.host.CapturedRequest

/**
 * Turns raw `webview_capture` requests into ranked, deduped media candidates.
 *
 * Priority (playability): HLS/DASH manifest, then progressive MP4/MKV/WebM,
 * then segments. Only playlists/progressive files are returned: a segment is a
 * last-resort hint the plugin cannot play on its own, so it is dropped. The
 * request headers (Referer/Origin/Cookie/UA) travel with the candidate — many
 * CDNs reject a bare re-fetch.
 */
object MediaSniffer {

    private val MANIFEST = setOf("m3u8", "mpd")
    private val PROGRESSIVE = setOf("mp4", "mkv", "webm", "m4v", "mov")
    private val SEGMENT = setOf("ts", "m4s", "aac", "m4a")

    private val HEADER_ALLOWLIST = setOf("referer", "origin", "cookie", "user-agent", "authorization")

    fun sniff(requests: List<CapturedRequest>, limit: Int = 60): List<CapturedMedia> {
        val seen = HashSet<String>()
        val ranked = ArrayList<Pair<Int, CapturedMedia>>()
        for (request in requests) {
            val url = request.url.trim()
            if (url.isEmpty()) continue
            val lower = url.lowercase()
            if (lower.startsWith("data:") || lower.startsWith("blob:") ||
                lower.startsWith("javascript:")
            ) {
                continue
            }
            val extension = extensionOf(url) ?: continue
            val rank = when (extension) {
                in MANIFEST -> 0
                in PROGRESSIVE -> 1
                in SEGMENT -> 2
                else -> continue
            }
            // A segment alone is not playable; keep manifests/progressive only.
            if (rank == 2) continue
            if (!seen.add(url.substringBefore('#'))) continue
            ranked += rank to CapturedMedia(
                url = url,
                kind = kindOf(extension),
                headers = mediaHeaders(request.headers),
            )
        }
        // DASH players fetch `…/segment.mp4` chunks: with a manifest present
        // they are fragments, not progressive files (Vimeo does exactly this).
        val hasManifest = ranked.any { it.first == 0 }
        return ranked
            .sortedBy { it.first }
            .filterNot { (rank, media) -> hasManifest && rank == 1 && isSegmentLike(media.url) }
            .map { it.second }
            .take(limit)
    }

    private fun isSegmentLike(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#')
        return path.substringAfterLast('/').lowercase().startsWith("segment")
    }

    /** Lowercased extension of the path before `?`/`#`, or null. */
    internal fun extensionOf(url: String): String? {
        val path = url.substringBefore('?').substringBefore('#')
        val name = path.substringAfterLast('/')
        if (!name.contains('.')) return null
        return name.substringAfterLast('.').lowercase().takeIf { it.isNotEmpty() }
    }

    private fun kindOf(extension: String): String = when (extension) {
        "m3u8" -> "hls"
        "mpd" -> "dash"
        "ts", "m4s" -> "segment"
        else -> extension
    }

    private fun mediaHeaders(headers: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap<String, String>(4)
        for ((name, value) in headers) {
            if (value.isBlank()) continue
            if (name.lowercase() in HEADER_ALLOWLIST) out[name] = value
        }
        return out
    }
}
