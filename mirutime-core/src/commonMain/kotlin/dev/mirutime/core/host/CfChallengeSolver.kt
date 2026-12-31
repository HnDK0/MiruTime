package dev.mirutime.core.host

import dev.mirutime.core.network.security.isTransportAllowed

data class CfChallenge(
    val host: String,
    val url: String,
    val status: Int,
    val markers: List<String>,
    val referer: String? = null,
    // The EXACT UA the challenged request used. The WebView must present this
    // same UA: cf_clearance is fingerprint-bound, so a different browser UA
    // makes the cookie useless. Null = host has no resolved UA (WebView
    // default stays).
    val userAgent: String? = null,
    // Non-GET / XHR request (ScribbleHub admin-ajax): there is no page JS
    // context, so the solver opens the Referer page instead. A form POST is a
    // browser NAVIGATION, not XHR — see isXhrRequest.
    val isXhr: Boolean = false,
    // `cf-mitigated: challenge` was on the response: explicit CF evidence that
    // separates a browser check from a bare origin 429.
    val cfMitigated: Boolean = false,
    // The challenge is an image captcha: a hidden WebView can never pass it,
    // only the user can. The solver must skip the hidden phase instead of
    // spending CfBudget.HIDDEN_MS on it.
    val humanCaptcha: Boolean = false,
    // The response is the site's own JSON gate (`requireTurnstile: true`), not
    // a Cloudflare edge interstitial. There is no cf_clearance to probe: the
    // solver solves a Turnstile widget on the site page and the caller's
    // retried API request is the only proof that the gate is gone. A blank
    // cookie set is legitimate.
    val siteTurnstile: Boolean = false,
) {
    // NoveLA parity (CloudfareVerificationInterceptor.kt:302-306): a challenge
    // on an /api/ path has no browser JS context — the solver opens the
    // REFERER page (a normal site page) instead; the cf_clearance it yields
    // covers the whole host, API endpoints included. Same for XHR/no-JS
    // requests. A form POST keeps its own URL: CF serves it a real page.
    // No referer -> the request URL stays the solver target.
    val navigateUrl: String
        get() = if (isXhr && !referer.isNullOrBlank()) referer else url

    // The solver target is plugin-derived (caller Referer header or request
    // URL): the host MUST NOT open it in a browser/WebView blindly — an evil
    // plugin could point it at a file:/javascript: URL or a userinfo
    // host-confusion target. Returns navigateUrl only when it passes
    // TransportUrlPolicy (scheme/userinfo), else null (fail closed). Address
    // rules are NOT part of this policy: the WebView lane keeps its own
    // pre-connect address guard (AndroidWebviewFetcher).
    fun safeNavigateUrl(): String? =
        navigateUrl.takeIf { isTransportAllowed(it) }
}

data class CfSolution(
    val cookies: Map<String, String>,
    val userAgent: String?,
)

// What a solve phase actually observed. The hidden phase reports this so a
// siteTurnstile failure does not open a visible screen with nothing to tap:
// a screen is justified only when a widget/token was seen, a challenge link
// was followed, or DOM detection was unavailable (legacy WebView).
data class CfPhaseObservation(
    val widgetSeen: Boolean = false,
    val tokenSeen: Boolean = false,
    val challengeLinkSeen: Boolean = false,
    val detectionAvailable: Boolean = false,
)

// Solve-phase time budgets. The hidden phase runs inside the bridge's 90s call
// budget (NetworkBindings.DEFAULT_TIMEOUT_MS) and must never approach it; the
// visible phase is user-initiated and may outlive that budget because the user
// is watching the screen.
object CfBudget {
    const val HIDDEN_MS: Long = 15_000
    const val VISIBLE_MS: Long = 35_000
}

interface CfChallengeSolver {
    // The host MUST open request.safeNavigateUrl(), never the raw
    // navigateUrl — the target is plugin-derived (see above).
    // The host MUST validate the clearance with a live request before
    // reporting success (NoveLA probeIsClear pattern): a cf_clearance cookie
    // alone proves nothing until a request carrying it + the browser UA comes
    // back challenge-free. No WebView lives in core — this probe is host code.
    //
    // HIDDEN phase + automatic VISIBLE fallback: a host may show the challenge
    // screen itself when the hidden phase fails (NoveLA does this inside its
    // interceptor, so the original request resumes after the solve). A host
    // that cannot show a screen (background app) must fail closed and return
    // null; the caller then surfaces the typed challenge to the UI.
    suspend fun solve(request: CfChallenge): CfSolution?

    // Explicit user-initiated fallback (Solve button / notification): may open
    // a visible screen. Also reachable through solve()'s automatic fallback.
    suspend fun solveVisible(request: CfChallenge): CfSolution? = solve(request)

    // Observation of the most recent solve() call. Default = unknown/legacy,
    // so a solver that does not track page state opens the visible fallback
    // exactly as before.
    fun lastObservation(): CfPhaseObservation = CfPhaseObservation()
}
