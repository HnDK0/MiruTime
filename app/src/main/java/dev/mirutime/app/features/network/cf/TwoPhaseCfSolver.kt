package dev.mirutime.app.features.network.cf

import dev.mirutime.core.host.CfChallenge
import dev.mirutime.core.host.CfChallengeSolver
import dev.mirutime.core.host.CfSolution
import dev.mirutime.core.host.WebviewCaptureResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Two-phase CF solver:
 * - [solve] is the automatic phase: hidden (no screen, [CfBudget.HIDDEN_MS]) and,
 *   when that fails, the visible screen ([CfBudget.VISIBLE_MS]) so the original
 *   request resumes after the user solves. The visible UI fails closed when the
 *   app is backgrounded, so background work never starts an Activity.
 * - [solveVisible] is the explicit user action (Solve button / notification).
 *
 * A bare 429 is the site's own rate limit, not a browser check: the hidden
 * phase is skipped so a rate-limited source never spends 15s on a WebView.
 * A 429 with explicit CF evidence (`cf-mitigated` or a marker) may still run
 * the hidden phase.
 *
 * One [solveMutex] covers both phases: a hidden solve in flight must finish
 * before the user opens a screen (one WebView at a time, one browser owner).
 */
class TwoPhaseCfSolver(
    private val hidden: CfChallengeSolver,
    private val visible: CfChallengeSolver,
    // Same visible screen, capture mode; null = host without capture.
    private val captureUi: CfChallengeUi? = null,
) : CfChallengeSolver {

    private val solveMutex = Mutex()

    private companion object {
        // Human captcha + server click + Done; the CF visible 35 s cap is too
        // short for a capture screen.
        const val CAPTURE_TIMEOUT_MS = 90_000L
    }

    override suspend fun solve(request: CfChallenge): CfSolution? {
        // A bare 429 is the site's own rate limit, not a browser check.
        // Explicit CF evidence (cf-mitigated, body/trigger markers) keeps the
        // hidden auto-solve available; the status alone never does.
        if (request.status == 429 && request.markers.isEmpty() && !request.cfMitigated &&
            !request.siteTurnstile
        ) {
            return null
        }
        // An image captcha cannot be passed off-screen: the hidden phase would
        // spend HIDDEN_MS and extra requests on an already-challenged host
        // before the same screen opens anyway.
        if (request.humanCaptcha) {
            return solveMutex.withLock { visible.solve(request) }
        }
        return solveMutex.withLock {
            val hiddenSolution = try {
                hidden.solve(request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A host UI failure is "challenge unsolved", never a crash in
                // the request path.
                null
            }
            if (hiddenSolution != null) return@withLock hiddenSolution
            // A siteTurnstile gate whose hidden phase never saw a widget/token
            // or a challenge link (with working DOM detection) would open a
            // screen with nothing to tap: fail closed instead of a useless
            // visible screen. The caller's retry still succeeds if the gate
            // was already cleared.
            if (request.siteTurnstile) {
                val seen = hidden.lastObservation()
                if (seen.detectionAvailable &&
                    !seen.widgetSeen &&
                    !seen.tokenSeen &&
                    !seen.challengeLinkSeen
                ) {
                    return@withLock null
                }
            }
            // The hidden phase failed: show the challenge to the user. NoveLA
            // does this inside the interceptor so the original request resumes
            // after the solve. The UI fails closed while the app is backgrounded
            // (no illegal background Activity start); a foreground process runs
            // it even when the work itself is a background check.
            try {
                visible.solve(request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
    }

    override suspend fun solveVisible(request: CfChallenge): CfSolution? =
        solveMutex.withLock { visible.solve(request) }

    /**
     * Visible capture under the SAME mutex as CF solves: two WebViews (one
     * solving a challenge, one capturing) must never run at once. No clearance
     * probe and no auto-clicks — the human presses Done.
     */
    suspend fun capture(spec: ManualCaptureSpec, navigateUrl: String): WebviewCaptureResult? =
        solveMutex.withLock {
            val ui = captureUi ?: return@withLock null
            val session = try {
                ui.openCapture(spec, navigateUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } ?: return@withLock null
            try {
                // Timeout must return null, not cancel the caller's job:
                // TimeoutCancellationException is a CancellationException.
                withTimeoutOrNull(CAPTURE_TIMEOUT_MS) { session.result() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } finally {
                session.close()
            }
        }
}
