package dev.mirutime.app.features.network.cf

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import dev.mirutime.app.di.host.MiruCoreLogger
import dev.mirutime.app.di.host.parseCookieHeader
import dev.mirutime.core.host.CfChallenge
import dev.mirutime.core.log.MiruLog
import dev.mirutime.core.network.safeHostPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Off-screen WebView for the hidden auto-solve phase. No Activity, no visible
 * UI; [CfChallengeCoordinator] bounds the phase with `CfBudget.HIDDEN_MS`.
 * The caller's PluginHttpClient `timeout` bounds transport only: solver time
 * (hidden + visible) is excluded from that budget and capped separately.
 *
 * For a siteTurnstile gate the page's Turnstile widget is clicked natively
 * (native touch sequence at the checkbox coordinates reported by
 * [CfTurnstileWeb.SCRIPT]) and the state is published through [pageState].
 *
 * Lifecycle: created and destroyed on the Main thread, destroyed in the
 * coordinator's `finally` via [CfChallengeSession.close].
 */
class HiddenCfChallengeUi(
    private val context: Context,
) : CfChallengeUi {

    override suspend fun open(request: CfChallenge, navigateUrl: String): CfChallengeSession? {
        // The WebView reads the shared WebView-backed store directly: a
        // clearance from an earlier solve is already presented.
        return withContext(Dispatchers.Main.immediate) {
            try {
                HiddenCfSession(
                    appContext = context.applicationContext,
                    challenge = request,
                    navigateUrl = navigateUrl,
                )
            } catch (e: Exception) {
                MiruCoreLogger.w(
                    TAG,
                    "hidden CF webview failed host=${request.host} reason=${e::class.simpleName}",
                )
                null
            }
        }
    }

    private class HiddenCfSession(
        private val appContext: Context,
        private val challenge: CfChallenge,
        private val navigateUrl: String,
    ) : CfChallengeSession {

        private val handler = Handler(Looper.getMainLooper())
        private val events = Channel<CfPageEvent>(Channel.CONFLATED)
        private val closed = AtomicBoolean(false)
        private val web = WebView(appContext)
        private var documentStart = CfTurnstileWeb.supportsDocumentStart()
        private val turnstile = CfTurnstile(
            dispatcher = WebViewCfClickDispatcher(web, handler),
            clock = { System.currentTimeMillis() },
        )
        private var lastClearance: String? = null
        @Volatile
        private var rendererGone = false

        @Volatile
        private var snapshot: Map<String, String> = emptyMap()

        @Volatile
        private var detectionAvailable = documentStart

        @Volatile
        private var pageState = CfPageState(detectionAvailable = documentStart)

        private var readingState = false
        private var stateEpoch = 0
        private var stateReadStartedAtMs = 0L
        private var lastWidget = false
        private var lastToken = false
        private var widgetSeen = false
        private var challengeLinkSeen = false
        private var challengeLinkFollowed = false
        private var clickAttempts = 0
        private var lastClickAtMs = 0L
        private var widgetLogged = false

        // Actual UA read back from the live WebView (requestedUserAgent is the
        // value it was configured with). Fingerprint data: never logged.
        @Volatile
        override var userAgent: String? = challenge.userAgent

        // Turnstile can set cf_clearance long after onPageFinished with no new
        // page load: poll the jar and wake the coordinator on a NEW clearance.
        private val poll = object : Runnable {
            override fun run() {
                if (closed.get()) return
                publish()
                if (hasNewClearance(lastClearance, snapshot)) {
                    lastClearance = snapshot[CfChallengeCoordinator.CF_CLEARANCE]
                    // Persist the clearance once, for the post-solve retry; the
                    // read above is in-memory, so polling must not flush.
                    CookieManager.getInstance().flush()
                    events.trySend(CfPageEvent.Loaded)
                }
                handler.postDelayed(this, COOKIE_POLL_MS)
            }
        }

        private val statePoll = object : Runnable {
            override fun run() {
                if (closed.get()) return
                readState()
                handler.postDelayed(this, STATE_POLL_MS)
            }
        }

        init {
            try {
                start()
            } catch (e: Exception) {
                // Creation failure must not leak the WebView; we are on Main,
                // so destroy synchronously before open() reports "unsolved".
                web.destroy()
                throw e
            }
        }

        private fun start() {
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(web, true)
            web.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                // Turnstile renders its widget iframe under about:blank/about:srcdoc.
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                // A cached challenge page can carry a stale token: always fetch
                // the live interstitial.
                cacheMode = WebSettings.LOAD_NO_CACHE
                allowFileAccess = false
                allowContentAccess = false
            }

            web.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    // Only web schemes and Turnstile's about:blank/about:srcdoc
                    // widget frames; the hidden page never opens file/content.
                    val url = request?.url ?: return false
                    val scheme = url.scheme?.lowercase()
                    if (scheme == "http" || scheme == "https") return false
                    return scheme != "about" ||
                        !(url.toString().startsWith("about:blank", ignoreCase = true) ||
                            url.toString().startsWith("about:srcdoc", ignoreCase = true))
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    stateEpoch++
                    readingState = false
                    if (!documentStart) view?.let { CfTurnstileWeb.injectFallback(it) }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (!documentStart) view?.let { CfTurnstileWeb.injectFallback(it) }
                    publish()
                    readState()
                    events.trySend(CfPageEvent.Loaded)
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?,
                ): Boolean {
                    MiruCoreLogger.w(
                        TAG,
                        "event=render-process-gone role=hidden host=${challenge.host} " +
                            "crashed=${detail?.didCrash()}",
                    )
                    rendererGone = true
                    close()
                    return true
                }
            }
            if (documentStart && !CfTurnstileWeb.installDocumentStart(web)) {
                // A failed document-start install must still allow the
                // onPageStarted/onPageFinished fallback injection below.
                documentStart = false
                detectionAvailable = false
            }
            // Detached WebView still needs a measured viewport: without layout
            // the page reports a 0x0 viewport and Turnstile never renders.
            val dm = appContext.resources.displayMetrics
            val width = dm.widthPixels.coerceAtLeast(1)
            val height = dm.heightPixels.coerceAtLeast(1)
            web.measure(
                MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
            )
            web.layout(0, 0, width, height)
            pageState = pageState.copy(detectionAvailable = detectionAvailable)
            web.loadUrl(navigateUrl, mapOf("Cache-Control" to "no-store"))
            handler.postDelayed(poll, COOKIE_POLL_MS)
            handler.postDelayed(statePoll, STATE_POLL_MS)
            MiruCoreLogger.d(
                TAG,
                "hidden CF load host=${challenge.host} " +
                    "ua=${if (challenge.userAgent.isNullOrBlank()) "default" else "bound"} " +
                    "siteTurnstile=${challenge.siteTurnstile} viewport=${width}x$height documentStart=$documentStart",
            )
        }

        private fun readState() {
            if (readingState) return
            readingState = true
            val epoch = stateEpoch
            val startedAtMs = SystemClock.uptimeMillis()
            stateReadStartedAtMs = startedAtMs
            // A jammed evaluateJavascript callback must not freeze state reads:
            // drop the stuck read and let the next poll retry; the epoch bump
            // makes the existing guard discard the late callback.
            handler.postDelayed({
                if (closed.get()) return@postDelayed
                if (readingState && epoch == stateEpoch && stateReadStartedAtMs == startedAtMs) {
                    readingState = false
                    stateReadStartedAtMs = 0L
                    stateEpoch++
                    MiruCoreLogger.d(
                        TAG,
                        "event=cf phase=hidden host=${challenge.host} stage=state-stuck",
                    )
                }
            }, STATE_STUCK_MS)
            web.evaluateJavascript(CfTurnstileWeb.READ_STATE_JS) { raw ->
                if (epoch != stateEpoch) return@evaluateJavascript
                readingState = false
                stateReadStartedAtMs = 0L
                if (closed.get()) return@evaluateJavascript
                val state = turnstile.parseState(raw)
                if (state != null) handleState(state)
            }
        }

        private fun handleState(state: CfTurnstileState) {
            val now = System.currentTimeMillis()
            if (!challengeLinkFollowed && state.challengeLink != null) {
                val link = CfTurnstile.followableChallengeLink(
                    siteTurnstile = challenge.siteTurnstile,
                    alreadyFollowed = challengeLinkFollowed,
                    link = state.challengeLink,
                    currentUrl = web.url ?: navigateUrl,
                )
                if (link != null) {
                    challengeLinkFollowed = true
                    challengeLinkSeen = true
                    clickAttempts = 0
                    widgetLogged = false
                    lastWidget = false
                    lastToken = false
                    MiruCoreLogger.d(
                        TAG,
                        "event=cf phase=hidden host=${challenge.host} stage=challenge-link " +
                            "nav=${safeHostPath(link)}",
                    )
                    MiruLog.event(
                        "cf",
                        "solve",
                        "phase" to "hidden",
                        "stage" to "challenge-link",
                        "host" to challenge.host,
                    )
                    publishPageState()
                    events.trySend(CfPageEvent.Loaded)
                    web.loadUrl(link)
                    return
                }
            }
            val widgetNow = state.widget
            val tokenNow = state.token
            if (state.seen || widgetNow || tokenNow) widgetSeen = true
            if (lastWidget && !widgetNow) {
                widgetLogged = false
                MiruCoreLogger.d(
                    TAG,
                    "event=cf phase=hidden host=${challenge.host} stage=widget-cleared " +
                        "token=$tokenNow attempts=$clickAttempts",
                )
                MiruLog.event(
                    "cf",
                    "solve",
                    "phase" to "hidden",
                    "stage" to "widget-cleared",
                    "host" to challenge.host,
                    "token" to tokenNow,
                    "attempt" to clickAttempts,
                )
            }
            if (widgetNow && !widgetLogged) {
                widgetLogged = true
                MiruCoreLogger.d(
                    TAG,
                    "event=cf phase=hidden host=${challenge.host} stage=turnstile-widget " +
                        "attempt=${clickAttempts + 1}",
                )
                MiruLog.event(
                    "cf",
                    "solve",
                    "phase" to "hidden",
                    "stage" to "turnstile-widget",
                    "host" to challenge.host,
                    "attempt" to (clickAttempts + 1),
                )
            }
            if (widgetNow && !tokenNow &&
                clickAttempts < MAX_CLICKS &&
                (lastClickAtMs == 0L || now - lastClickAtMs >= CLICK_INTERVAL_MS)
            ) {
                if (turnstile.tap(state, web.width, web.height, web.scale)) {
                    clickAttempts++
                    lastClickAtMs = now
                    MiruCoreLogger.d(
                        TAG,
                        "event=cf phase=hidden host=${challenge.host} stage=turnstile-click " +
                            "attempt=$clickAttempts",
                    )
                    MiruLog.event(
                        "cf",
                        "solve",
                        "phase" to "hidden",
                        "stage" to "turnstile-click",
                        "host" to challenge.host,
                        "attempt" to clickAttempts,
                    )
                }
            }
            val changed = widgetNow != lastWidget || tokenNow != lastToken
            lastWidget = widgetNow
            lastToken = tokenNow
            publishPageState()
            if (changed) events.trySend(CfPageEvent.Loaded)
        }

        private fun publishPageState() {
            pageState = CfPageState(
                widget = lastWidget,
                token = lastToken,
                detectionAvailable = detectionAvailable,
                widgetSeen = widgetSeen,
                challengeLink = challengeLinkSeen,
            )
        }

        private fun publish() {
            // getCookie reads the in-memory jar: no Main-thread flush per poll.
            snapshot = parseCookieHeader(CookieManager.getInstance().getCookie(challenge.url))
            web.settings.userAgentString?.let { userAgent = it }
        }

        override suspend fun awaitPageLoad(): Boolean =
            when (events.receiveCatching().getOrNull()) {
                CfPageEvent.Loaded -> true
                CfPageEvent.Closed, null -> false
            }

        override fun cookies(): Map<String, String> = snapshot

        override fun pageState(): CfPageState = pageState

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            events.trySend(CfPageEvent.Closed)
            events.close()
            handler.removeCallbacksAndMessages(null)
            // destroy() is Main-only; the coordinator calls close() from IO.
            Handler(Looper.getMainLooper()).post {
                if (!rendererGone) {
                    web.stopLoading()
                    web.loadUrl("about:blank")
                    web.clearHistory()
                }
                (web.parent as? ViewGroup)?.removeView(web)
                web.destroy()
                CookieManager.getInstance().flush()
            }
        }
    }

    private companion object {
        const val TAG = "CfChallenge"
        const val COOKIE_POLL_MS = 500L
        const val STATE_POLL_MS = 450L
        const val STATE_STUCK_MS = STATE_POLL_MS * 3
        const val MAX_CLICKS = 3
        const val CLICK_INTERVAL_MS = 1_700L
    }
}
