package dev.mirutime.app.features.settings.data

import android.content.Context
import android.content.SharedPreferences
import dev.mirutime.app.design.THEME_BACKUP_KEYS
import dev.mirutime.app.design.THEME_PREFS
import dev.mirutime.app.design.notifyThemePrefsChanged
import dev.mirutime.app.features.reader.data.PrefsReaderConfigStore
import dev.mirutime.feature.tts.PrefsTtsSessionStore

// Older TTS builds stored rate and floating positions as Float/Boolean, while
// ReaderBackupPrefs carries strings. getString() on those throws (and would
// fail the whole backup); the TTS store already reads the string form back.
internal fun backupPrefText(value: Any?): String? = when (value) {
    null -> null
    is String -> value
    is Boolean, is Float, is Int, is Long -> value.toString()
    else -> null
}

internal fun backupPrefsValues(
    all: Map<String, *>,
    keys: Set<String>,
): Map<String, String> = all.mapNotNull { (key, value) ->
    if (key !in keys) return@mapNotNull null
    backupPrefText(value)?.let { text -> key to text }
}.toMap()

internal fun restorablePrefs(
    values: Map<String, String>,
    keys: Set<String>,
): Map<String, String> = values.filterKeys { it in keys }

/**
 * Android snapshot/apply for reader preferences. Only the user-owned keys are
 * copied: downloaded preset-background caches stay out of the archive.
 */
class PrefsReaderBackupStore(
    context: Context,
    private val readerConfig: PrefsReaderConfigStore,
    private val onThemeRestored: () -> Unit = ::notifyThemePrefsChanged,
    private val onRestored: () -> Unit = {},
) : ReaderBackupStore {
    private val appContext = context.applicationContext

    override fun snapshot(): ReaderBackupPrefs = ReaderBackupPrefs(
        theme = dump(prefs(THEME_PREFS), THEME_BACKUP_KEYS),
        readerConfig = dump(
            prefs(PrefsReaderConfigStore.PREFS_NAME),
            PrefsReaderConfigStore.BackupKeys,
        ),
        tts = dump(
            prefs(PrefsTtsSessionStore.PREFS_NAME),
            PrefsTtsSessionStore.BackupKeys,
        ),
    )

    override fun restore(prefs: ReaderBackupPrefs) {
        val config = write(
            prefs(PrefsReaderConfigStore.PREFS_NAME),
            prefs.readerConfig,
            PrefsReaderConfigStore.BackupKeys,
        )
        val tts = write(
            prefs(PrefsTtsSessionStore.PREFS_NAME),
            prefs.tts,
            PrefsTtsSessionStore.BackupKeys,
        )
        val theme = write(prefs(THEME_PREFS), prefs.theme, THEME_BACKUP_KEYS)
        if (!config || !tts || !theme) error("Could not save reader preferences")
        readerConfig.reload()
        onThemeRestored()
        onRestored()
    }

    private fun prefs(name: String): SharedPreferences =
        appContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    private fun dump(prefs: SharedPreferences, keys: Set<String>): Map<String, String> =
        backupPrefsValues(prefs.all, keys)

    // commit() keeps the restored values durable before the DB tail finishes.
    private fun write(
        prefs: SharedPreferences,
        values: Map<String, String>,
        keys: Set<String>,
    ): Boolean {
        val editor = prefs.edit()
        keys.forEach { editor.remove(it) }
        // The archive is user-supplied: never let it write a key this store
        // does not own.
        restorablePrefs(values, keys).forEach { (key, value) -> editor.putString(key, value) }
        return editor.commit()
    }
}
