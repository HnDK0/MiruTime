package dev.mirutime.core.host

/**
 * Options for `webview_capture` — the hidden-page lane that clicks the player,
 * waits for the DOM to settle and reports every request the page made.
 *
 * Selectors are validated CSS selectors (never plugin JS); the host builds and
 * runs the click/probe scripts itself.
 */
data class WebviewCaptureOptions(
    val clickSelector: String? = null,
    /**
     * Ordered clicks in ONE page session (up to [MAX_CLICKS]): the host clicks,
     * settles and snapshots the request delta for each step. Mutually exclusive
     * with the legacy single [clickSelector]; when set, [WebviewCaptureResult.steps]
     * is populated. Feature-detect on the plugin side: an older host returns no
     * steps (nil), so the plugin must fall back to one click.
     */
    val clickSelectors: List<String> = emptyList(),
    val waitForSelector: String? = null,
    /** Milliseconds to wait after the last document/click before reading. */
    val settleMs: Long = 0L,
    /** Record every subresource request (url/method/headers/type). */
    val capture: Boolean = true,
    /** Inject the fetch/XHR/DOM probe and return its JSON. */
    val probe: Boolean = false,
    /** Early-exit marker: stop polling when the HTML/final URL contains it. */
    val expect: String? = null,
    /**
     * Extra headers for the INITIAL document request only (Android WebView
     * limitation): hoster pages that check Referer/Origin before they render
     * the player. Sub-resources use the page's own referer and the shared
     * cookie jar.
     */
    val headers: Map<String, String> = emptyMap(),
    /**
     * Request the EXISTING visible CF screen in capture mode (a human can solve
     * a captcha and press Done). It is not a new screen: `TwoPhaseCfSolver`
     * serializes it with CF solves on one mutex. A plugin that cannot extract
     * from the hidden lane asks for this explicitly; a null/empty result means
     * "not extractable here", never "the page is dead".
     */
    val manual: Boolean = false,
) {
    companion object {
        const val MAX_CLICKS = 3
    }
}

/** One request the page made, as seen by `shouldInterceptRequest`. */
data class CapturedRequest(
    val url: String,
    val method: String,
    val resourceType: String,
    val isMainFrame: Boolean,
    val headers: Map<String, String>,
)

/** A URL the media sniffer classified as playable, with the request headers. */
data class CapturedMedia(
    val url: String,
    /** `hls`, `dash`, `mp4`, `mkv`, `webm`, `segment`; null when unknown. */
    val kind: String?,
    val headers: Map<String, String>,
)

/** One click step: the requests that appeared after it. */
data class CaptureStep(
    val requests: List<CapturedRequest>,
    val media: List<CapturedMedia>,
)

/** Everything `webview_capture` reports back to a plugin. */
data class WebviewCaptureResult(
    val html: String?,
    val finalUrl: String?,
    val requests: List<CapturedRequest>,
    val media: List<CapturedMedia>,
    val cookies: String?,
    val localStorage: Map<String, String>,
    /** Raw JSON from the injected probe; null when not requested/failed. */
    val probeJson: String?,
    /**
     * Present only when the plugin passed `clicks`: one entry per click, each
     * holding the DELTA of requests/media since the previous step. Empty for a
     * legacy single click, so older hosts and plugins stay compatible.
     */
    val steps: List<CaptureStep> = emptyList(),
)
