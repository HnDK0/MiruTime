package dev.mirutime.app.features.network.cf

import dev.mirutime.core.host.CfChallenge
import dev.mirutime.core.host.CfChallengeSolver
import dev.mirutime.core.host.CfSolution
import kotlinx.coroutines.CancellationException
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
) : CfChallengeSolver {

    private val solveMutex = Mutex()

    override suspend fun solve(request: CfChallenge): CfSolution? {
        // A bare 429 is the site's own rate limit, not a browser check.
        // Explicit CF evidence (cf-mitigated, body/trigger markers) keeps the
        // hidden auto-solve available; the status alone never does.
        if (request.status == 429 && request.markers.isEmpty() && !request.cfMitigated) return null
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
}
