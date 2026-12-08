package dev.mirutime.app.features.video.data.mega

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import dev.mirutime.app.features.video.data.MediaHttp
import dev.mirutime.core.network.PluginUserAgentRegistry

/**
 * Routes `mega://` streams to the decrypting data source. Everything else keeps
 * the normal cache/HTTP path.
 */
@OptIn(UnstableApi::class)
internal object MegaPlayback {

    /**
     * Decrypting factory for a MEGA stream, or null when [url] is not MEGA.
     *
     * [headers] is the media header map the player already applies to every
     * other hoster (engine-resolved User-Agent plus per-stream headers); MEGA
     * storage and API use the same User-Agent instead of a literal.
     */
    fun dataSourceFactory(
        url: String,
        headers: Map<String, String>,
    ): DataSource.Factory? {
        val link = MegaLink.parse(url) ?: return null
        // Header names are case-insensitive: a plugin may send "user-agent".
        val uaKey = headers.keys.firstOrNull { it.equals("User-Agent", ignoreCase = true) }
        val userAgent = uaKey?.let { headers[it] }?.takeIf { it.isNotBlank() }
            ?: PluginUserAgentRegistry.resolve(sourceId = null, host = MEGA_HOST)
        // Storage must present the same UA as the API and every other hoster.
        val mediaHeaders = if (uaKey != null) headers else headers + ("User-Agent" to userAgent)
        val upstream = OkHttpDataSource.Factory(MediaHttp.client)
            .setDefaultRequestProperties(mediaHeaders)
        return MegaDataSource.Factory(
            upstream = upstream,
            client = MegaClient(MediaHttp.client, userAgent),
            link = link,
        )
    }

    /** `mega://handle#key` for a raw `mega.nz` URL captured from a page/request. */
    fun streamUrlFor(rawUrl: String): String? {
        val match = RAW_MEGA.find(rawUrl) ?: return null
        return "mega://${match.groupValues[1]}#${match.groupValues[2]}"
    }

    private const val MEGA_HOST = "mega.co.nz"
    private val RAW_MEGA =
        Regex("""mega(?:\.co)?\.nz/(?:file|embed)/([A-Za-z0-9_-]{8})#([A-Za-z0-9_-]{43,})""")
}
