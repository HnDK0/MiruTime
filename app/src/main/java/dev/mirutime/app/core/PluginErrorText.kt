package dev.mirutime.app.core

// Human-facing part of a plugin failure. The plugin's own show_error text is
// kept verbatim (after redaction); transport failures have no title/message and
// the UI supplies its localized fallback. authUrl stays raw for the Open-login
// action and is only ever DISPLAYED as host+path.
data class PluginErrorText(
    val title: String? = null,
    val message: String? = null,
    val authUrl: String? = null,
    val cfHost: String? = null,
    // Raw challenge target for the Solve action only; never rendered/copied.
    val cfUrl: String? = null,
    // Site-side JSON requireTurnstile gate: Solve must not conclude on probe
    // alone; action metadata only, never rendered/copied.
    val cfSiteTurnstile: Boolean = false,
) {
    val authHostPath: String? get() = authUrl?.let(::hostPathOnly)?.takeIf { it.isNotBlank() }
}
