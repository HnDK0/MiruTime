package dev.mirutime.core.network

import kotlin.time.TimeMark
import kotlin.time.TimeSource

// Per-plugin-session diagnostic label for the request trace: which Lua entry
// point triggered the HTTP call and which ARGUMENT NAMES it received (names
// only — values may be a search query and must never be logged). One instance
// per LuaPluginSource; the session mutex serializes calls, so plain volatile
// fields are enough.
class NetworkCallContext {
    @Volatile
    private var activeOperation: String? = null

    @Volatile
    private var activeArgs: String? = null

    // Wall-clock budget of the enclosing Lua entry point (LuaPluginSource
    // locked()). PluginHttpClient caps its own CF safety window below this so
    // a long solve returns a typed timeout instead of letting the Lua host
    // kill the whole source.
    @Volatile
    private var hostCallStartedAt: TimeMark? = null

    @Volatile
    private var hostCallBudgetMs: Long = 0L

    fun begin(operation: String, argNames: Collection<String> = emptyList()) {
        activeOperation = operation
        activeArgs = argNames.joinToString(",").ifEmpty { "-" }
    }

    fun end() {
        activeOperation = null
        activeArgs = null
    }

    fun operation(): String? = activeOperation

    fun argNames(): String? = activeArgs

    fun beginHostCall(budgetMs: Long) {
        if (budgetMs <= 0L) {
            endHostCall()
            return
        }
        hostCallBudgetMs = budgetMs
        hostCallStartedAt = TimeSource.Monotonic.markNow()
    }

    fun endHostCall() {
        hostCallStartedAt = null
        hostCallBudgetMs = 0L
    }

    // Remaining host wall clock in ms, or null when no host budget is active.
    fun hostRemainingMs(): Long? {
        val started = hostCallStartedAt ?: return null
        val budget = hostCallBudgetMs
        if (budget <= 0L) return null
        return (budget - started.elapsedNow().inWholeMilliseconds).coerceAtLeast(0L)
    }
}
