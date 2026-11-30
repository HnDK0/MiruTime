package dev.mirutime.app.features.settings.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.mirutime.app.R
import dev.mirutime.app.features.manga.MangaFeature
import dev.mirutime.app.features.settings.data.AppSettings
import dev.mirutime.uikit.AppBottomSheet
import dev.mirutime.uikit.MiruRowDivider
import dev.mirutime.uikit.SettingsRadioRow
import dev.mirutime.uikit.SettingsSliderRow
import dev.mirutime.uikit.SettingsValueRow
import kotlinx.coroutines.launch

/**
 * Rows for the manga lettering controls. The host supplies the section wrapper
 * (`SheetSection` in every sheet, `MiruSectionCard` on the settings screen), so
 * this block folds and looks exactly like the sections beside it instead of
 * inventing its own header.
 *
 * Models are never fetched automatically: the row asks, then downloads on confirm.
 * Renders nothing in the plain build (no engine, no models).
 */
@Composable
fun MangaTranslationSection(showClear: Boolean = true) {
    val context = LocalContext.current
    if (!MangaFeature.available(context)) return
    val s = AppSettings
    val scope = rememberCoroutineScope()
    var ui by remember { mutableStateOf(MangaFeature.UiState(false, 0L, MangaFeature.knownSources())) }
    var downloading by remember { mutableStateOf(false) }
    var percent by remember { mutableStateOf(0) }
    var confirmDownload by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    suspend fun refresh() { ui = withContext(Dispatchers.IO) { MangaFeature.uiState(context) } }
    LaunchedEffect(Unit) { refresh() }

    SettingsRadioRow(
        title = stringResource(R.string.st_manga_mode_page),
        subtitle = stringResource(R.string.st_manga_mode_page_desc),
        selected = s.mangaTranslationMode == "page",
        onClick = { s.mangaTranslationMode = "page" },
    )
    MiruRowDivider()
    SettingsRadioRow(
        title = stringResource(R.string.st_manga_mode_chapter),
        subtitle = stringResource(R.string.st_manga_mode_chapter_desc),
        selected = s.mangaTranslationMode == "chapter",
        onClick = { s.mangaTranslationMode = "chapter" },
    )
    MiruRowDivider()
    SettingsSliderRow(
        title = stringResource(R.string.st_manga_ahead),
        valueText = s.mangaTranslationAhead.toString(),
        value = s.mangaTranslationAhead.toFloat(),
        range = 0f..10f,
        steps = 9,
        onChange = { s.mangaTranslationAhead = it.toInt() },
        subtitle = stringResource(R.string.st_manga_ahead_desc),
    )
    MiruRowDivider()
    SettingsValueRow(
        title = stringResource(R.string.st_manga_ocr_models),
        subtitle = stringResource(R.string.st_manga_ocr_models_desc),
        value = MangaFeature.knownSources()
            .joinToString(" · ") { tag -> if (tag in ui.sources) "$tag ✓" else "$tag —" },
        onClick = {},
    )
    MiruRowDivider()
    SettingsValueRow(
        title = stringResource(R.string.st_manga_models_title),
        subtitle = if (ui.modelsPresent) null else stringResource(R.string.st_manga_models_missing),
        value = when {
            downloading -> stringResource(R.string.st_manga_models_progress, percent)
            ui.modelsPresent -> stringResource(R.string.st_manga_models_ready)
            else -> stringResource(R.string.st_manga_models_download)
        },
        enabled = !downloading,
        onClick = { if (!ui.modelsPresent) confirmDownload = true },
    )
    if (showClear) {
        MiruRowDivider()
        SettingsValueRow(
            title = stringResource(R.string.st_manga_clear),
            value = stringResource(R.string.st_manga_clear_value, ui.artifactsBytes / (1024 * 1024)),
            onClick = { confirmClear = true },
        )
    }

    if (confirmDownload) {
        AppBottomSheet(
            title = stringResource(R.string.st_manga_models_title),
            description = stringResource(R.string.st_manga_models_confirm),
            onClose = { confirmDownload = false },
            closeLabel = stringResource(R.string.st_cancel),
            doneLabel = stringResource(R.string.st_manga_models_download),
            onDone = {
                confirmDownload = false
                downloading = true
                percent = 0
                scope.launch {
                    MangaFeature.downloadModels(
                        context,
                        onProgress = { percent = it },
                        onDone = { ok ->
                            downloading = false
                            scope.launch { refresh() }
                            if (!ok) percent = 0
                        },
                    )
                }
            },
        ) {
            // The description carries the size and the network requirement.
        }
    }

    if (showClear && confirmClear) {
        AppBottomSheet(
            title = stringResource(R.string.st_manga_clear),
            description = stringResource(R.string.st_manga_clear_confirm),
            onClose = { confirmClear = false },
            closeLabel = stringResource(R.string.st_cancel),
            doneLabel = stringResource(R.string.st_manga_clear),
            doneDanger = true,
            onDone = {
                confirmClear = false
                scope.launch {
                    withContext(Dispatchers.IO) { MangaFeature.clearArtifacts(context) }
                    refresh()
                }
            },
        ) {
            // Nothing else: the description states what is lost.
        }
    }
}
