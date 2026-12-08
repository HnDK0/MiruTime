package dev.mirutime.app.features.video.domain

import dev.mirutime.core.api.VideoStream

/**
 * Downloads need a real HTTP media URL: an embed page would be saved as HTML,
 * and a `mega://` handle is served by the native player, not the downloader.
 */
fun VideoStream.isDownloadableStream(): Boolean =
    !mime.equals("embed", ignoreCase = true) &&
        (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true))

/** Pure download decision; the composable only opens the sheet. */
sealed interface VideoDownloadDecision {
    data class Download(val stream: VideoStream) : VideoDownloadDecision
    data object OpenSheet : VideoDownloadDecision
    data object NoStreams : VideoDownloadDecision
}

fun videoDownloadDecision(
    streams: List<VideoStream>,
    savedKey: String?,
    statuses: Map<String, VideoVariantStatus>,
): VideoDownloadDecision {
    if (streams.isEmpty()) return VideoDownloadDecision.NoStreams
    val saved = savedKey?.trim().orEmpty()
    val chosen = streams.firstOrNull { videoVariantKey(it) == saved } ?: streams.first()
    val status = statuses[chosen.url]
    return if (status == VideoVariantStatus.DEAD || status == VideoVariantStatus.DRM ||
        status == VideoVariantStatus.CODEC
    ) {
        VideoDownloadDecision.OpenSheet
    } else {
        VideoDownloadDecision.Download(chosen)
    }
}
