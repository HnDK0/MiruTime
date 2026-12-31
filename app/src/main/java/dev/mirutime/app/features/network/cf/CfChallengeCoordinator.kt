package dev.mirutime.app.features.network.cf

import dev.mirutime.core.log.MiruLog
import dev.mirutime.core.host.CfChallenge
import dev.mirutime.core.host.CfChallengeSolver
import dev.mirutime.core.host.CfPhaseObservation
import dev.mirutime.core.host.CfSolution
import dev.mirutime.core.host.Logger
import dev.mirutime.core.host.WebviewCaptureResult
import dev.mirutime.core.network.safeHostPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

// Snapshot of the Turnstile page state. Defaults are the legacy/unknown case:
// a fake session that does not track page state never blocks the visible
// fallback.
data class CfPageState(
    val widget: Boolean = false,
    val token: Boolean = false,
    val detectionAvailable: Boolean = false,
    val widgetSeen: Boolean = false,
    val challengeLink: Boolean = false,
)

// One visible WebView challenge screen; created by a CfChallengeUi.
// awaitPageLoad() suspends until the WebView finishes a page (true) or the
// user/system closes the screen (false). cookies() is read after each load.
interface CfChallengeSession {
    val userAgent: String?

    suspend fun awaitPageLoad(): Boolean

    fun cookies(): Map<String, String>

    fun close()

    // Synchronous snapshot read on the coordinator's loop.
    fun pageState(): CfPageState = CfPageState()
}

interface CfChallengeUi {
    // Returns null when the screen cannot be shown (background activity-start
    // restriction, ActivityNotFound, missing screen, ...). Must never throw for
    // those cases — the solver turns null into "challenge unsolved".
    suspend fun open(request: CfChallenge, navigateUrl: String): CfChallengeSession?

    // Capture mode on the SAME screen: the human interacts and presses Done.
    // Default null = host without capture.
    suspend fun openCapture(spec: ManualCaptureSpec, navigateUrl: String): CfCaptureSession? = null
}

// Verifies a clearance against the real target, not just the cookie value.
fun interface CfTargetProbe {
    suspend fun isClear(targetUrl: String, cookies: Map<String, String>, userAgent: String?): Boolean
}

// Serializes CF bypasses (one WebView at a time) and bounds the whole solve.
// The caller's PluginHttpClient already has a call budget; this timeout only
// keeps a forgotten/blank challenge screen from pinning the host lock forever.
class CfChallengeCoordinator(
    private val ui: CfChallengeUi,
    private val probe: CfTargetProbe,
    private val logger: Logger,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    // "hidden" (off-screen auto) / "visible" (user-initiated): device evidence
    // reads this field to prove which phase ran.
    private val phase: String = "visible",
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) : CfChallengeSolver {
    private val mutex = Mutex()
    @Volatile
    private var observation = CfPhaseObservation()

    override fun lastObservation(): CfPhaseObservation = observation

    override suspend fun solve(request: CfChallenge): CfSolution? {
        // Never open the raw plugin-derived target: only the scheme/userinfo
        // validated navigation URL may reach the WebView.
        // Reset before validation so an early return never exposes a previous
        // solve's observation to TwoPhaseCfSolver.
        observation = CfPhaseObservation()
        val navigateUrl = request.safeNavigateUrl()
        if (navigateUrl == null) {
            logger.w(TAG, "CF solve rejected phase=$phase host=${request.host} reason=unsafe-url")
            return null
        }
        val startedAtMs = clock()
        logger.d(
            TAG,
            "event=cf phase=$phase stage=navigate navigate=${safeHostPath(navigateUrl)} " +
                "host=${request.host} siteTurnstile=${request.siteTurnstile}",
        )
        MiruLog.event(
            "cf",
            "solve",
            "phase" to phase,
            "stage" to "start",
            "host" to request.host,
            "status" to request.status,
            "siteTurnstile" to request.siteTurnstile,
        )
        return try {
            withTimeout(timeoutMs) {
                mutex.withLock { solveLocked(request, navigateUrl, startedAtMs) }
            }
        } catch (e: TimeoutCancellationException) {
            MiruLog.event(
                "cf",
                "solve",
                "phase" to phase,
                "stage" to "timeout",
                "host" to request.host,
                "elapsedMs" to (clock() - startedAtMs),
            )
            logger.w(
                TAG,
                "CF solve timeout phase=$phase host=${request.host} status=${request.status} elapsedMs=${clock() - startedAtMs}",
            )
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Host UI failures must surface as "challenge unsolved", never as
            // a crash in the download path.
            MiruLog.event(
                "cf",
                "solve",
                "phase" to phase,
                "stage" to "failed",
                "host" to request.host,
                "error" to (e::class.simpleName ?: "error"),
            )
            logger.w(
                TAG,
                "CF solve failed phase=$phase host=${request.host} status=${request.status} elapsedMs=${clock() - startedAtMs}: ${e::class.simpleName}",
            )
            null
        }
    }

    private suspend fun solveLocked(
        request: CfChallenge,
        navigateUrl: String,
        startedAtMs: Long,
    ): CfSolution? {
        var session: CfChallengeSession? = null
        try {
            val active = ui.open(request, navigateUrl)
            session = active
            if (active == null) {
                MiruLog.event("cf", "solve", "phase" to phase, "stage" to "no-screen", "host" to request.host)
                logger.w(TAG, "CF screen unavailable phase=$phase host=${request.host} status=${request.status}")
                return null
            }
            var loadedOnce = false
            var noWidgetDeadline: Long? = null
            var lastWidgetLogged: Boolean? = null
            var lastTokenLogged: Boolean? = null
            while (true) {
                val loaded: Boolean? = if (!loadedOnce) {
                    active.awaitPageLoad()
                } else {
                    val state = active.pageState()
                    val noWidgetWait = request.siteTurnstile &&
                        phase == "hidden" &&
                        state.detectionAvailable &&
                        !state.widgetSeen && !state.widget && !state.token && !state.challengeLink
                    if (noWidgetWait) {
                        val deadline = noWidgetDeadline ?: (clock() + NO_WIDGET_MS).also { noWidgetDeadline = it }
                        val remaining = deadline - clock()
                        if (remaining > 0) {
                            withTimeoutOrNull(remaining) { active.awaitPageLoad() }
                        } else {
                            null
                        }
                    } else {
                        active.awaitPageLoad()
                    }
                }
                if (loaded == null) {
                    // The no-widget observation window elapsed without a page
                    // event: re-read once and fail as no-widget (never probe-clear).
                    val latest = active.pageState()
                    recordObservation(latest)
                    if (latest.widget || latest.token || latest.widgetSeen || latest.challengeLink) {
                        // State changed without an event; process it now.
                    } else {
                        logNoWidget(
                            request,
                            reason = if (latest.detectionAvailable) "no-widget" else "no-detection",
                        )
                        return null
                    }
                } else if (!loaded) {
                    logger.w(
                        TAG,
                        "CF solve cancelled phase=$phase host=${request.host} status=${request.status} " +
                            "elapsedMs=${clock() - startedAtMs}",
                    )
                    return null
                }
                loadedOnce = true
                val state = active.pageState()
                recordObservation(state)
                if (request.siteTurnstile) {
                    if (state.token) {
                        logger.d(
                            TAG,
                            "CF siteTurnstile token phase=$phase host=${request.host} " +
                                "widgetSeen=${state.widgetSeen}",
                        )
                        settle()
                        logCleared(request, active, startedAtMs, reason = "token")
                        return CfSolution(cookies = active.cookies(), userAgent = active.userAgent)
                    }
                    if (state.widgetSeen && !state.widget) {
                        val cookies = active.cookies()
                        // The widget was observed and is gone: the page-level
                        // probe corroborates it, and the caller's API retry is
                        // the final check. A bare probe is never enough here.
                        if (probe.isClear(navigateUrl, cookies, active.userAgent)) {
                            settle()
                            logCleared(request, active, startedAtMs, reason = "widget-cleared")
                            return CfSolution(cookies = cookies, userAgent = active.userAgent)
                        }
                        MiruLog.event(
                            "cf",
                            "retry",
                            "phase" to phase,
                            "host" to request.host,
                            "reason" to "challenged",
                            "siteTurnstile" to true,
                            "cookie" to cookies.isNotEmpty(),
                        )
                        logger.w(
                            TAG,
                            "CF probe failed phase=$phase host=${request.host} reason=challenged " +
                                "siteTurnstile=true ua=${uaState(active.userAgent)}",
                        )
                        continue
                    }
                    if (state.widget != lastWidgetLogged || state.token != lastTokenLogged) {
                        lastWidgetLogged = state.widget
                        lastTokenLogged = state.token
                        logger.d(
                            TAG,
                            "CF siteTurnstile state phase=$phase host=${request.host} " +
                                "widget=${state.widget} token=${state.token} seen=${state.widgetSeen} " +
                                "detection=${state.detectionAvailable}",
                        )
                    }
                    // Widget visible, challenge link seen, or widget not seen
                    // yet: wait for the next state/page event (bounded by the
                    // no-widget window only while no widget was ever seen).
                    continue
                }
                val cookies = active.cookies()
                if (cookies.isEmpty()) {
                    MiruLog.event(
                        "cf",
                        "retry",
                        "phase" to phase,
                        "host" to request.host,
                        "reason" to "no-cookie",
                        "cookie" to false,
                    )
                    logger.d(
                        TAG,
                        "CF waiting phase=$phase host=${request.host} reason=no-cookie ua=${uaState(active.userAgent)}",
                    )
                    continue
                }
                // Probe the page the WebView actually loaded: for an XHR/no-JS
                // challenge that is the navigateUrl (Referer), while the
                // request URL answers with the challenge by definition.
                if (!probe.isClear(navigateUrl, cookies, active.userAgent)) {
                    MiruLog.event(
                        "cf",
                        "retry",
                        "phase" to phase,
                        "host" to request.host,
                        "reason" to "challenged",
                        "cookie" to true,
                    )
                    logger.w(
                        TAG,
                        "CF probe failed phase=$phase host=${request.host} reason=challenged ua=${uaState(active.userAgent)}",
                    )
                    continue
                }
                logCleared(request, active, startedAtMs, reason = "probe")
                return CfSolution(cookies = cookies, userAgent = active.userAgent)
            }
        } finally {
            session?.close()
        }
    }

    private fun recordObservation(state: CfPageState) {
        observation = CfPhaseObservation(
            widgetSeen = observation.widgetSeen || state.widgetSeen || state.widget,
            tokenSeen = observation.tokenSeen || state.token,
            challengeLinkSeen = observation.challengeLinkSeen || state.challengeLink,
            detectionAvailable = observation.detectionAvailable || state.detectionAvailable,
        )
    }

    private fun logNoWidget(request: CfChallenge, reason: String) {
        MiruLog.event(
            "cf",
            "solve",
            "phase" to phase,
            "stage" to "no-widget",
            "host" to request.host,
            "siteTurnstile" to true,
            "reason" to reason,
        )
        logger.w(
            TAG,
            "CF no-widget phase=$phase host=${request.host} siteTurnstile=true reason=$reason",
        )
    }

    private fun logCleared(
        request: CfChallenge,
        active: CfChallengeSession,
        startedAtMs: Long,
        reason: String,
    ) {
        val hasCookies = active.cookies().isNotEmpty()
        MiruLog.event(
            "cf",
            "solve",
            "phase" to "cleared",
            "mode" to phase,
            "host" to request.host,
            "elapsedMs" to (clock() - startedAtMs),
            "cookie" to hasCookies,
            "siteTurnstile" to request.siteTurnstile,
            "reason" to reason,
        )
        logger.d(
            TAG,
            "CF cleared phase=$phase host=${request.host} status=${request.status} " +
                "elapsedMs=${clock() - startedAtMs} siteTurnstile=${request.siteTurnstile} reason=$reason",
        )
    }

    // Only siteTurnstile settling: give the page a brief moment after a token
    // (callbacks/redirects) without delaying every CF/DDoS-Guard challenge.
    private suspend fun settle() {
        delay(SETTLE_MS)
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 90_000L
        const val CF_CLEARANCE = "cf_clearance"
        // siteTurnstile-only observation window: if the page never renders a
        // widget/token/challenge link with working DOM detection, fail as
        // no-widget instead of waiting out the whole phase.
        const val NO_WIDGET_MS = 8_000L
        // siteTurnstile-only settle after a success condition.
        private const val SETTLE_MS = 300L
        private const val TAG = "CfChallenge"

        // Presence only — a UA value is fingerprint data and must never be
        // written to logs.
        private fun uaState(userAgent: String?): String =
            if (userAgent.isNullOrBlank()) "missing" else "present"
    }
}
