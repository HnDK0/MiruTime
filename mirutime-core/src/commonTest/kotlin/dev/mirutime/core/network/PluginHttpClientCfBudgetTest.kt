package dev.mirutime.core.network

import dev.mirutime.core.api.ContentType
import dev.mirutime.core.api.PluginMetadata
import dev.mirutime.core.host.CfChallenge
import dev.mirutime.core.host.CfChallengeSolver
import dev.mirutime.core.host.CfSolution
import dev.mirutime.core.host.FakeCookieStore
import dev.mirutime.core.host.FakeSystemInfo
import dev.mirutime.core.host.RecordingLogger
import dev.mirutime.core.network.cf.CfGate
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.coroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

// The bridge (NetworkBindings) caps every plugin call at 30s. Q2: an explicit
// timeoutMs is a TRANSPORT budget only; the CF solver window (hidden up to
// CfBudget.HIDDEN_MS + visible up to CfBudget.VISIBLE_MS) is excluded from it
// and bounded by an outer safety cap instead.
class PluginHttpClientCfBudgetTest {

    private val metadata = PluginMetadata(
        id = "dev.mirutime.demo",
        name = "Demo",
        baseUrl = "https://example.com",
        contentType = ContentType.NOVEL,
        language = "ru",
        api = 1,
        version = "0.1.0",
        sha256 = "abc",
    )

    private fun client(
        engine: MockEngine,
        solver: CfChallengeSolver? = null,
        gate: CfGate = CfGate(),
        clock: () -> Long = monotonicClockMs(),
        defaultDeadlineMs: Long? = 90_000,
    ) = PluginHttpClient(
        metadata = metadata,
        systemInfo = FakeSystemInfo(),
        cookieStore = FakeCookieStore(),
        logger = RecordingLogger(),
        engine = engine,
        gate = gate,
        solver = solver,
        clock = clock,
        defaultDeadlineMs = defaultDeadlineMs,
    )

    // A budgeted call must make exactly one status attempt and never open a
    // solver window for the origin's own bare 429: the status ladder owns it.
    // (PluginHttpClientResilienceTest.budgetedCallMakesOneStatusAttemptOn429
    // covers the attempt count without a solver configured.)
    // runBlocking, not runTest: a pending withTimeout under runTest lets the
    // virtual scheduler expire the budget before the engine ever runs.
    @Test
    fun budgeted429MakesOneAttemptWithoutSolver() = runBlocking {
        var engineCalls = 0
        var solverCalls = 0
        val engine = MockEngine {
            engineCalls++
            respond(
                "slow down",
                HttpStatusCode.TooManyRequests,
                headersOf(HttpHeaders.RetryAfter, "2"),
            )
        }
        val solver = object : CfChallengeSolver {
            override suspend fun solve(request: CfChallenge): CfSolution? {
                solverCalls++
                return CfSolution(mapOf("cf_clearance" to "late"), null)
            }
        }
        val client = client(engine, solver)

        val response = client.get("demo", "https://example.com/page", timeoutMs = 30_000)

        assertEquals(HttpStatusCode.TooManyRequests, response.status)
        assertEquals(1, engineCalls)
        assertEquals(0, solverCalls)
    }

    // Q2: the solver's own time is EXCLUDED from the caller's transport budget.
    // A solve longer than timeoutMs must not fail the call: the retry still has
    // the remaining transport budget and succeeds.
    // runBlocking with real short delays: under runTest the virtual scheduler
    // could jump to the safety cap before the engine starts.
    @Test
    fun solverPastTransportBudgetStillRetriesAndSucceeds() = runBlocking {
        var engineCalls = 0
        val engine = MockEngine {
            engineCalls++
            if (engineCalls == 1) {
                respond(
                    "<html>Just a moment...<div id=\"challenge-running\"></div></html>",
                    HttpStatusCode.Forbidden,
                )
            } else {
                respond("ok content")
            }
        }
        var solverCalls = 0
        val solver = object : CfChallengeSolver {
            override suspend fun solve(request: CfChallenge): CfSolution? {
                solverCalls++
                // Longer than the caller's 200ms transport budget.
                delay(300)
                return CfSolution(mapOf("cf_clearance" to "token-1"), null)
            }
        }
        val client = client(engine, solver)

        val response = client.get("demo", "https://example.com/page", timeoutMs = 200)

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("ok content", response.bodyAsText())
        assertEquals(2, engineCalls)
        assertEquals(1, solverCalls)
    }

    // Q2: a hung transport fails at the explicit timeoutMs with Ktor's timeout
    // type (not a raw cancellation) and the budgeted call still makes ONE
    // attempt — no transport ladder retries.
    @Test
    fun hungTransportFailsWithTimeoutAtExplicitTimeout() = runBlocking {
        var engineCalls = 0
        val engine = MockEngine {
            engineCalls++
            awaitCancellation()
        }
        var solverCalls = 0
        val solver = object : CfChallengeSolver {
            override suspend fun solve(request: CfChallenge): CfSolution? {
                solverCalls++
                return CfSolution(mapOf("cf_clearance" to "late"), null)
            }
        }
        val client = client(engine, solver)

        assertFailsWith<HttpRequestTimeoutException> {
            client.get("demo", "https://example.com/page", timeoutMs = 200)
        }

        assertEquals(1, engineCalls)
        assertEquals(0, solverCalls)
    }

    // Q2: a solver that ignores its own bounds is cut by the outer safety cap
    // with a timeout error. runTest virtual time jumps to the cap instantly;
    // the solver suspends (not a busy loop) so the cap interrupts it.
    @Test
    fun hungSolverIsCutBySafetyCap() = runTest {
        // Keep the engine on the test dispatcher: a real engine dispatcher
        // would leave the virtual scheduler no ready work and make it jump to
        // the per-hop timeout before the transport ever completes.
        val testDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        var engineCalls = 0
        val engine = MockEngine(
            MockEngineConfig().apply {
                dispatcher = testDispatcher
                addHandler {
                    engineCalls++
                    respond(
                        "<html>Just a moment...<div id=\"challenge-running\"></div></html>",
                        HttpStatusCode.Forbidden,
                    )
                }
            },
        )
        var solverCalls = 0
        val solver = object : CfChallengeSolver {
            override suspend fun solve(request: CfChallenge): CfSolution? {
                solverCalls++
                awaitCancellation()
            }
        }
        val client = client(engine, solver)

        assertFailsWith<HttpRequestTimeoutException> {
            client.get("demo", "https://example.com/page", timeoutMs = 1_000)
        }

        assertEquals(1, engineCalls)
        assertEquals(1, solverCalls)
    }

    // The cap covers the transport budget plus every attempt's bounded solver
    // window: one attempt may wait on TwoPhaseCfSolver's solveMutex for
    // another caller's solve and then run its own (2 x HIDDEN+VISIBLE).
    @Test
    fun safetyCapCoversTransportAndBoundedMutexWaitPerAttempt() {
        val timeoutMs = 15_000L
        val expected = timeoutMs + 2 * 2 * (15_000L + 35_000L) + 5_000L
        assertEquals(expected, cfSafetyCapMs(timeoutMs))
        // Saturates instead of overflowing into an immediate negative timeout.
        assertEquals(Long.MAX_VALUE, cfSafetyCapMs(Long.MAX_VALUE))
    }

    // timeoutMs == null keeps the old behaviour: the default boundary deadline
    // still counts solver time (no pause) and no new outer timer is armed.
    @Test
    fun nullTimeoutKeepsWholeCallDeadlineIncludingSolver() = runTest {
        var now = 0L
        var engineCalls = 0
        val engine = MockEngine {
            engineCalls++
            if (engineCalls == 1) {
                respond(
                    "<html>Just a moment...<div id=\"challenge-running\"></div></html>",
                    HttpStatusCode.Forbidden,
                )
            } else {
                respond("ok content")
            }
        }
        var solverCalls = 0
        val solver = object : CfChallengeSolver {
            override suspend fun solve(request: CfChallenge): CfSolution? {
                solverCalls++
                // The solver consumes the default boundary deadline.
                now = 1_500L
                return CfSolution(mapOf("cf_clearance" to "token-1"), null)
            }
        }
        val client = client(engine, solver, clock = { now }, defaultDeadlineMs = 1_000)

        assertFailsWith<HttpRequestTimeoutException> {
            client.get("demo", "https://example.com/page")
        }

        assertEquals(1, engineCalls)
        assertEquals(1, solverCalls)
    }

    // Q2: the transport budget covers waiting for the per-host CF lock. When
    // it runs out while waiting, the call fails as a timeout, not as a false
    // CfChallengeRequired, and no cooldown is entered.
    @Test
    fun hostLockWaitUsesTransportBudgetAndTimesOut() = runBlocking {
        val gate = CfGate()
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch {
            gate.withHostLock("example.com") {
                held.complete(Unit)
                release.await()
            }
        }
        held.await()
        var engineCalls = 0
        val engine = MockEngine {
            engineCalls++
            respond(
                "<html>Just a moment...<div id=\"challenge-running\"></div></html>",
                HttpStatusCode.Forbidden,
            )
        }
        var solverCalls = 0
        val solver = object : CfChallengeSolver {
            override suspend fun solve(request: CfChallenge): CfSolution? {
                solverCalls++
                return CfSolution(mapOf("cf_clearance" to "late"), null)
            }
        }
        val client = client(engine, solver, gate = gate)

        try {
            assertFailsWith<HttpRequestTimeoutException> {
                client.get("demo", "https://example.com/page", timeoutMs = 200)
            }
        } finally {
            release.complete(Unit)
            holder.join()
        }

        assertEquals(1, engineCalls)
        assertEquals(0, solverCalls)
        assertFalse(gate.isOnCooldown("example.com"))
    }

    // Boundary: timeoutMs <= 0 is already expired before any engine work.
    @Test
    fun zeroTimeoutFailsBeforeEngine() = runBlocking {
        var engineCalls = 0
        val engine = MockEngine {
            engineCalls++
            respond("ok")
        }
        val client = client(engine, clock = { 0L })

        assertFailsWith<HttpRequestTimeoutException> {
            client.get("demo", "https://example.com/page", timeoutMs = 0)
        }

        assertEquals(0, engineCalls)
    }
}
