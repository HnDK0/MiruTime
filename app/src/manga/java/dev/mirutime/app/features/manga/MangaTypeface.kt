package dev.mirutime.app.features.manga

import android.content.Context
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import dev.mirutime.app.R
import dev.mirutime.core.log.MiruLog

/**
 * Loads the bundled comic typeface (Balsamiq Sans Regular, OFL-1.1) with a sans-serif fallback
 * on resource failure. Full Cyrillic coverage is why it replaced sans-serif for RU lettering.
 */
internal fun loadMangaTypeface(context: Context): Typeface =
    runCatching { ResourcesCompat.getFont(context, R.font.manga_comic) }
        .onFailure { MiruLog.event("MangaTypeface", "font-load-failed", "err" to it::class.simpleName) }
        .getOrNull()
        ?: Typeface.create("sans-serif", Typeface.NORMAL)
