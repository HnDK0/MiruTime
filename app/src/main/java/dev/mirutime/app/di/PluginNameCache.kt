package dev.mirutime.app.di

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Warm-start copy of the installed plugin names.
 *
 * The scan owns the data; this cache only lets the first frame paint names
 * before that scan ends, so history and update cards never show a raw install
 * id. A broken or foreign value decodes to an empty map instead of failing
 * startup.
 */
internal object PluginNameCache {
    fun encode(names: Map<String, String>): String = names.entries
        .filter { it.key.isNotBlank() && it.value.isNotBlank() }
        .joinToString("\n") { (id, name) -> "${escape(id)}=${escape(name)}" }

    fun decode(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return raw.lineSequence()
            .mapNotNull { line ->
                val id = unescape(line.substringBefore('='))
                val name = unescape(line.substringAfter('=', missingDelimiterValue = ""))
                if (id.isNullOrBlank() || name.isNullOrBlank()) null else id to name
            }
            .toMap()
    }

    private fun escape(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())

    private fun unescape(value: String): String? =
        runCatching { URLDecoder.decode(value, Charsets.UTF_8.name()) }.getOrNull()
}
