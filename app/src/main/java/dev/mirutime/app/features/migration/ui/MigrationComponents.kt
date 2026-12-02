package dev.mirutime.app.features.migration.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import dev.mirutime.app.R
import dev.mirutime.app.design.components.CatalogTile
import dev.mirutime.app.design.components.PluginAvatar
import dev.mirutime.app.design.components.SelectionBadge
import dev.mirutime.app.design.components.BookCover
import dev.mirutime.app.design.components.toMiruBadge
import dev.mirutime.app.features.finder.domain.CatalogBook
import dev.mirutime.app.features.finder.domain.CatalogSource
import dev.mirutime.app.features.library.domain.CardStyle
import dev.mirutime.app.features.library.domain.ContentType
import dev.mirutime.app.features.library.domain.LibraryBook
import dev.mirutime.app.features.library.ui.LibraryCard
import dev.mirutime.app.features.settings.data.AppSettings
import dev.mirutime.app.features.migration.domain.MigrationCandidateBook
import dev.mirutime.app.features.migration.domain.MigrationHistoryGroup
import dev.mirutime.app.features.migration.domain.MigrationLibraryLayout
import dev.mirutime.app.features.migration.domain.MigrationSearchHit
import dev.mirutime.app.features.migration.domain.MigrationSearchResult
import dev.mirutime.app.features.migration.domain.MigrationTargetDetails
import dev.mirutime.app.features.migration.domain.groupMigrationHits
import dev.mirutime.app.features.migration.domain.migrationLibraryLayout
import dev.mirutime.data.library.BookMigrationEntity
import dev.mirutime.data.library.migration.BookMigrationOptions
import dev.mirutime.data.library.migration.BookMigrationPlan
import dev.mirutime.data.library.migration.BookMigrationResult
import dev.mirutime.uikit.CardProgressBar
import dev.mirutime.uikit.LocalMiruExtraColors
import dev.mirutime.uikit.LocalMiruLocale
import dev.mirutime.uikit.MiruChipFlow
import dev.mirutime.uikit.MiruFilterChip
import dev.mirutime.uikit.MiruButton
import dev.mirutime.uikit.MiruButtonStyle
import dev.mirutime.uikit.MiruCard
import dev.mirutime.uikit.MiruCardType
import dev.mirutime.uikit.MiruRadius
import dev.mirutime.uikit.MiruRowDivider
import dev.mirutime.uikit.MiruRoundIconButton
import dev.mirutime.uikit.MiruSectionCard
import dev.mirutime.uikit.MiruSize
import dev.mirutime.uikit.MiruSpace
import dev.mirutime.uikit.SettingsSwitchRow

sealed interface MigrationSearchUi {
    data object Idle : MigrationSearchUi

    // Partial results: every source answer lands here as it arrives, so the
    // list grows while the rest of the sources are still searching.
    data class Searching(
        val hits: List<MigrationSearchHit> = emptyList(),
        val done: Int = 0,
        val total: Int = 0,
        val failedSources: List<String> = emptyList(),
    ) : MigrationSearchUi

    data class Ready(val result: MigrationSearchResult) : MigrationSearchUi
    data class Failed(val message: String) : MigrationSearchUi
}

sealed interface MigrationRunUi {
    data object Idle : MigrationRunUi
    data class Running(val current: Int, val total: Int, val title: String) : MigrationRunUi
    data class Success(val result: BookMigrationResult) : MigrationRunUi
    data class Failure(val message: String) : MigrationRunUi
}

@Composable
fun MigrationSectionLabel(text: String, preserveCase: Boolean = false) {
    Text(
        // Plugin names keep their own casing: uppercasing a source name reads
        // as shouting and is not a section label the app owns.
        text = if (preserveCase) text else text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = LocalMiruExtraColors.current.muted,
        modifier = Modifier.padding(top = MiruSpace.M, bottom = MiruSpace.Xs),
    )
}

// === Book cards ===
fun MigrationCandidateBook.asLibraryBook(): LibraryBook = LibraryBook(
    bookUrl = bookUrl,
    title = title,
    source = sourceName,
    author = author,
    rating = rating,
    contentType = runCatching { ContentType.valueOf(contentType) }
        .getOrDefault(ContentType.Novel),
    totalChapters = chapterCount,
    readChapters = readChapters.coerceIn(0, chapterCount),
    hasUpdate = hasUpdate,
    shelfId = shelfId,
    genres = emptyList(),
    lastReadRank = 0,
    lastUpdateRank = 0,
    addedRank = 0,
    lastReadLabel = "",
    continueLabel = "",
    coverUrl = coverUrl,
)

// Migration library surface follows the Library screen exactly: list -> C
// full-width rows; grid -> A/B/D in gridColumns (2..6); Horizontal in grid
// falls back to full-width rows too. No CatalogTile on library candidates.
@Composable
fun MigrationLibraryCards(
    books: List<MigrationCandidateBook>,
    selectedUrls: Set<String>,
    selectionMode: Boolean,
    onBook: (MigrationCandidateBook) -> Unit,
    onBookLongPress: ((MigrationCandidateBook) -> Unit)? = null,
) {
    // Reading the settings here makes both tabs re-layout the moment the
    // library filter sheet (or Settings -> Library) changes them.
    val fontScale = LocalDensity.current.fontScale
    val columns = if (fontScale >= 1.3f) 2 else AppSettings.gridColumns
    val layout: MigrationLibraryLayout = migrationLibraryLayout(
        listLayout = AppSettings.listLayout,
        gridColumns = columns,
        cardStyle = AppSettings.cardStyle,
    )
    val longPress = onBookLongPress ?: onBook
    if (layout.rows) {
        Column(verticalArrangement = Arrangement.spacedBy(MiruSpace.CardGap)) {
            books.forEach { book ->
                MigrationBookCard(
                    book = book,
                    style = CardStyle.Horizontal,
                    selected = selectionMode && book.bookUrl in selectedUrls,
                    selectionMode = selectionMode,
                    onBook = onBook,
                    onLongPress = longPress,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(MiruSpace.CardGap)) {
            books.chunked(layout.columns).forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MiruSpace.CardGap),
                ) {
                    row.forEach { book ->
                        MigrationBookCard(
                            book = book,
                            style = layout.style,
                            selected = selectionMode && book.bookUrl in selectedUrls,
                            selectionMode = selectionMode,
                            onBook = onBook,
                            onLongPress = longPress,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    repeat(layout.columns - row.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

// LibraryCard keeps its own selection overlay for the library's long-press
// mode. Migration uses the shared SelectionBadge instead so the checked state
// reads the same as source rows and result tiles.
@Composable
private fun MigrationBookCard(
    book: MigrationCandidateBook,
    style: CardStyle,
    selected: Boolean,
    selectionMode: Boolean,
    onBook: (MigrationCandidateBook) -> Unit,
    onLongPress: (MigrationCandidateBook) -> Unit = onBook,
    modifier: Modifier,
) {
    LibraryCard(
        book = book.asLibraryBook(),
        style = style,
        selected = selected,
        selectionMode = selectionMode,
        onOpen = { onBook(book) },
        onLongPress = { onLongPress(book) },
        modifier = modifier.fillMaxWidth(),
    )
}

// === Source rows ===
// One target source: accent icon tile, name, live library count, and the
// shared selection badge that decides whether the next search includes it.
@Composable
fun MigrationSourceRow(
    source: CatalogSource,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    val extra = LocalMiruExtraColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = selected,
                role = Role.Checkbox,
                onValueChange = { onToggle() },
            )
            .defaultMinSize(minHeight = MiruSize.Row)
            .padding(horizontal = MiruSpace.L, vertical = MiruSpace.S),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MiruSpace.M),
    ) {
        PluginAvatar(name = source.name, iconUrl = source.iconUrl)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = source.name,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(
                    R.string.migration_source_meta_fmt,
                    source.language,
                    source.libraryCount,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = extra.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        SelectionBadge(selected = selected)
    }
}

// === Search results (sheet) ===
// The book sheet keeps the flat source label + result grid of global search:
// no nested shadowed section card inside the sheet surface.
@Composable
fun MigrationGroupedResults(
    state: MigrationSearchUi,
    selectedBookUrl: String?,
    onSelect: (MigrationSearchHit) -> Unit,
    onRetry: () -> Unit,
) {
    when (state) {
        MigrationSearchUi.Idle -> Unit
        is MigrationSearchUi.Searching -> {
            MigrationLoadingRow(
                stringResource(
                    R.string.migration_search_progress_fmt,
                    state.done,
                    state.total,
                ),
            )
            MigrationFlatHitGroups(
                hits = state.hits,
                selectedBookUrl = selectedBookUrl,
                onSelect = onSelect,
            )
            MigrationFlatPartialNotice(state.failedSources)
        }
        is MigrationSearchUi.Failed -> MigrationErrorNotice(
            message = state.message.ifBlank {
                stringResource(R.string.migration_unknown_error)
            },
            onRetry = onRetry,
        )
        is MigrationSearchUi.Ready -> {
            val groups = groupMigrationHits(state.result.hits)
            if (groups.isEmpty()) {
                MigrationEmptyState(stringResource(R.string.migration_search_empty))
                TextButton(onClick = onRetry) {
                    Text(stringResource(R.string.migration_retry))
                }
            } else {
                MigrationFlatHitGroups(
                    hits = state.result.hits,
                    selectedBookUrl = selectedBookUrl,
                    onSelect = onSelect,
                )
            }
            MigrationFlatPartialNotice(state.result.failedSources)
        }
    }
}

@Composable
private fun MigrationFlatHitGroups(
    hits: List<MigrationSearchHit>,
    selectedBookUrl: String?,
    onSelect: (MigrationSearchHit) -> Unit,
) {
    groupMigrationHits(hits).forEach { group ->
        MigrationSectionLabel(
            text = stringResource(R.string.source_count_fmt, group.sourceName, group.hits.size),
            preserveCase = true,
        )
        group.hits.forEach { hit ->
            MigrationResultRow(
                hit = hit,
                selected = hit.book.bookUrl == selectedBookUrl,
                onClick = { onSelect(hit) },
            )
        }
    }
}

// Sheet result: a list row, not a tile. Inside a 70% sheet a cover tile shows
// one book per screen band and its on-cover title is shredded; a row keeps the
// full title readable and fits several sources at once.
@Composable
fun MigrationResultRow(
    hit: MigrationSearchHit,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = selected,
                role = Role.RadioButton,
                onValueChange = { onClick() },
            )
            .defaultMinSize(minHeight = MiruSize.Row)
            .padding(vertical = MiruSpace.Xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MiruSpace.M),
    ) {
        BookCover(
            title = hit.book.title,
            coverUrl = hit.book.coverUrl,
            corner = MiruRadius.Cover,
            modifier = Modifier
                .width(MiruSize.ControlCompactLarge)
                .aspectRatio(1f / 1.45f),
            showInitial = false,
            placeholderIcon = Icons.Filled.MenuBook,
        )
        Text(
            text = hit.book.title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        SelectionBadge(selected = selected)
    }
}

@Composable
private fun MigrationFlatPartialNotice(failedSources: List<String>) {
    if (failedSources.isEmpty()) return
    Text(
        text = stringResource(
            R.string.migration_search_partial_fmt,
            failedSources.joinToString(", "),
        ),
        style = MaterialTheme.typography.bodySmall,
        color = LocalMiruExtraColors.current.muted,
        modifier = Modifier.padding(top = MiruSpace.S),
    )
}

// === Target + options ===
// One compact row: the picked book, its verified chapter count and the match
// share on a single meta line, with the transfer options one tap away.
@Composable
fun MigrationTargetCompact(
    details: MigrationTargetDetails,
    plan: BookMigrationPlan,
    onOptions: (() -> Unit)? = null,
) {
    val extra = LocalMiruExtraColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MiruSpace.S),
    ) {
        BookCover(
            title = details.title,
            coverUrl = details.target.book.coverUrl,
            corner = MiruRadius.Cover,
            modifier = Modifier
                .width(MiruSize.ControlCompactLarge)
                .aspectRatio(1f / 1.45f),
            showInitial = false,
            placeholderIcon = Icons.Filled.MenuBook,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = details.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = migrationMatchMeta(details = details, plan = plan),
                style = MaterialTheme.typography.bodySmall,
                color = extra.muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onOptions != null) {
            MiruRoundIconButton(
                icon = Icons.Filled.Tune,
                contentDescription = stringResource(R.string.migration_options_action),
                onClick = onOptions,
            )
        }
    }
    if (plan.chaptersTotal > 0) {
        CardProgressBar(
            fraction = plan.chaptersMatched.toFloat() / plan.chaptersTotal,
            height = MiruSpace.Xs,
            trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.24f),
            modifier = Modifier.padding(top = MiruSpace.Xs),
        )
    }
}

// "FreeWebNovel · 1647/1647 · 100%": one line instead of a label and three rows.
@Composable
private fun migrationMatchMeta(
    details: MigrationTargetDetails,
    plan: BookMigrationPlan,
): String {
    if (plan.chaptersTotal <= 0) return details.sourceName
    val percent = String.format(
        LocalMiruLocale.current,
        "%.1f",
        plan.chaptersMatched.toFloat() / plan.chaptersTotal * 100f,
    )
    return stringResource(
        R.string.migration_target_meta_fmt,
        details.sourceName,
        plan.chaptersMatched,
        plan.chaptersTotal,
        percent,
    )
}

// === Target + options ===
@Composable
fun MigrationTargetCard(
    details: MigrationTargetDetails,
    plan: BookMigrationPlan,
    onOptions: (() -> Unit)? = null,
    onChangeTarget: (() -> Unit)? = null,
) {
    val extra = LocalMiruExtraColors.current
    val book = details.target.book
    MiruSectionCard(
        title = stringResource(R.string.migration_plan_title),
        description = stringResource(R.string.migration_target_desc),
        contentPadding = PaddingValues(
            start = MiruSpace.L,
            end = MiruSpace.L,
            top = MiruSpace.L,
            bottom = MiruSpace.M,
        ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MiruSpace.M),
        ) {
            BookCover(
                title = details.title,
                coverUrl = book.coverUrl,
                corner = MiruRadius.Cover,
                modifier = Modifier
                    .width(MiruSize.ButtonPrimary)
                    .aspectRatio(2f / 3f),
                showInitial = false,
                placeholderIcon = Icons.Filled.MenuBook,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = details.title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = pluralStringResource(
                        R.plurals.migration_plan_line_chapters,
                        details.chapters.size,
                        details.sourceName,
                        details.chapters.size,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = extra.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (book.author.isNotBlank() && !book.author.equals("Unknown", ignoreCase = true)) {
                    Text(
                        text = book.author,
                        style = MaterialTheme.typography.bodySmall,
                        color = extra.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        MigrationMatchProgress(
            plan = plan,
            modifier = Modifier.padding(top = MiruSpace.M),
        )
        // Same chip language as the step header; no text-link button next to
        // a chip, no action hidden in the section title.
        MiruChipFlow(
            modifier = Modifier.padding(top = MiruSpace.S),
        ) {
            if (onOptions != null) {
                MiruFilterChip(
                    selected = false,
                    onClick = onOptions,
                    label = stringResource(R.string.migration_options_action),
                    leadingIcon = Icons.Filled.Tune,
                )
            }
            if (onChangeTarget != null) {
                MiruFilterChip(
                    selected = false,
                    onClick = onChangeTarget,
                    label = stringResource(R.string.migration_change_target),
                    leadingIcon = Icons.Filled.SwapHoriz,
                )
            }
        }
    }
}

// Sheet-only flat target summary: still one source of truth for the target
// metadata, but it sits directly on the sheet surface.
@Composable
fun MigrationMatchProgress(
    plan: BookMigrationPlan,
    modifier: Modifier = Modifier,
) {
    val extra = LocalMiruExtraColors.current
    // A missing chapter list is unknown, not "0 of 0 matched": never print a
    // contradictory count when the target has no chapters to compare.
    if (plan.chaptersTotal <= 0) {
        Text(
            text = stringResource(R.string.migration_no_chapters_to_match),
            style = MaterialTheme.typography.bodySmall,
            color = extra.muted,
            modifier = modifier,
        )
        return
    }
    val fraction = plan.chaptersMatched.toFloat() / plan.chaptersTotal
    // One decimal: 3225/3227 is 99.9%, not a misleading 100%.
    val percent = String.format(LocalMiruLocale.current, "%.1f", fraction * 100f)
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(
                    R.string.migration_matched_fmt,
                    plan.chaptersMatched,
                    plan.chaptersTotal,
                ),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(R.string.migration_percent_fmt, percent),
                style = MaterialTheme.typography.labelLarge,
                color = extra.accent,
            )
        }
        CardProgressBar(
            fraction = fraction,
            height = MiruSpace.S,
            trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.24f),
            modifier = Modifier.padding(top = MiruSpace.S),
        )
        Text(
            text = stringResource(
                R.string.migration_unmatched_fmt,
                plan.unmatchedOld.size,
                plan.unmatchedNew.size,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = extra.muted,
            modifier = Modifier.padding(top = MiruSpace.Xs),
        )
    }
}

@Composable
fun MigrationOptionsEditor(
    options: BookMigrationOptions,
    onChange: (BookMigrationOptions) -> Unit,
    horizontalPadding: Dp = MiruSpace.L,
) {
    Column {
        SettingsSwitchRow(
            title = stringResource(R.string.migration_option_progress),
            subtitle = stringResource(R.string.migration_option_progress_desc),
            checked = options.transferProgress,
            onChange = { onChange(options.copy(transferProgress = it)) },
            horizontalPadding = horizontalPadding,
        )
        MiruRowDivider()
        SettingsSwitchRow(
            title = stringResource(R.string.migration_option_body),
            subtitle = stringResource(R.string.migration_option_body_desc),
            checked = options.transferBodies,
            onChange = { onChange(options.copy(transferBodies = it)) },
            horizontalPadding = horizontalPadding,
        )
        MiruRowDivider()
        SettingsSwitchRow(
            title = stringResource(R.string.migration_option_translations),
            subtitle = stringResource(R.string.migration_option_translations_desc),
            checked = options.transferTranslations,
            onChange = { onChange(options.copy(transferTranslations = it)) },
            horizontalPadding = horizontalPadding,
        )
        MiruRowDivider()
        SettingsSwitchRow(
            title = stringResource(R.string.migration_option_delete_old),
            subtitle = stringResource(
                if (options.deleteOldBook) {
                    R.string.migration_delete_old_hint
                } else {
                    R.string.migration_keep_old_hint
                },
            ),
            checked = options.deleteOldBook,
            onChange = { onChange(options.copy(deleteOldBook = it)) },
            horizontalPadding = horizontalPadding,
        )
    }
}

// === Actions and states ===
@Composable
fun MigrationActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    icon: ImageVector? = null,
    fillWidth: Boolean = true,
) {
    MiruButton(
        onClick = onClick,
        enabled = enabled && !busy,
        busy = busy,
        style = MiruButtonStyle.Primary,
        leadingIcon = icon,
        busyDescription = label,
        modifier = modifier.then(if (fillWidth) Modifier.fillMaxWidth() else Modifier),
    ) {
        Text(text = label)
    }
}

// The one floating primary action: the same 52dp action as a screen button on
// a card plate, so it lifts above the list instead of sitting inline at the
// bottom of the scroll. Callers own visibility/insets; this owns the look.
@Composable
fun MigrationFloatingAction(
    label: String,
    enabled: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    MiruCard(
        modifier = modifier,
        shape = RoundedCornerShape(MiruRadius.Plate),
        contentPadding = PaddingValues(MiruSpace.Xs),
    ) {
        MigrationActionButton(
            label = label,
            onClick = onClick,
            enabled = enabled,
            busy = busy,
            icon = icon,
            fillWidth = false,
        )
    }
}

@Composable
fun MigrationStateCard(
    title: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    icon: ImageVector? = null,
    loading: Boolean = false,
    errorTone: Boolean = false,
    actionLabel: String? = null,
    actionIcon: ImageVector? = null,
    onAction: (() -> Unit)? = null,
) {
    val extra = LocalMiruExtraColors.current
    val tint = if (errorTone) MaterialTheme.colorScheme.error else extra.accent
    MiruCard(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(MiruSize.Touch)
                    .clip(CircleShape)
                    .background(tint.copy(alpha = 0.14f)),
            ) {
                if (loading) {
                    CircularProgressIndicator(
                        strokeWidth = MiruSpace.Xxs,
                        color = tint,
                        modifier = Modifier.size(MiruSize.Touch / 3),
                    )
                } else if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(MiruSize.Touch / 2),
                    )
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = MiruSpace.M),
            )
            if (description != null) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = extra.muted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = MiruSpace.Xs),
                )
            }
            if (actionLabel != null && onAction != null) {
                MigrationActionButton(
                    label = actionLabel,
                    onClick = onAction,
                    icon = actionIcon,
                    modifier = Modifier.padding(top = MiruSpace.M),
                )
            }
        }
    }
}

@Composable
fun MigrationErrorCard(
    message: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
) {
    MigrationStateCard(
        title = stringResource(R.string.migration_error_title),
        description = message.ifBlank {
            stringResource(R.string.migration_unknown_error)
        },
        icon = Icons.Filled.Warning,
        errorTone = true,
        actionLabel = onRetry?.let { stringResource(R.string.migration_retry) },
        actionIcon = Icons.Filled.Refresh,
        onAction = onRetry,
        modifier = modifier,
    )
}

@Composable
fun MigrationErrorNotice(message: String, onRetry: (() -> Unit)? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = MiruSpace.S),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(MiruSpace.S),
    ) {
        Icon(
            imageVector = Icons.Filled.Warning,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier
                .padding(top = MiruSpace.Xxs)
                .size(MiruSize.Touch / 3),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.migration_error_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.error,
            )
            Text(
                text = message.ifBlank {
                    stringResource(R.string.migration_unknown_error)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            if (onRetry != null) {
                TextButton(onClick = onRetry) {
                    Text(stringResource(R.string.migration_retry))
                }
            }
        }
    }
}

@Composable
fun MigrationLoadingRow(label: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = MiruSpace.M),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MiruSpace.M),
    ) {
        CircularProgressIndicator(
            strokeWidth = MiruSpace.Xxs,
            modifier = Modifier.size(MiruSize.Touch / 3),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = LocalMiruExtraColors.current.muted,
        )
    }
}

@Composable
fun MigrationRunningRow(current: Int, total: Int, title: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = MiruSpace.M),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MiruSpace.M),
    ) {
        CircularProgressIndicator(
            strokeWidth = MiruSpace.Xxs,
            modifier = Modifier.size(MiruSize.Touch / 3),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.migration_running_fmt, current, total),
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall,
                color = LocalMiruExtraColors.current.muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun MigrationRunCard(current: Int, total: Int, title: String) {
    MiruCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MiruSpace.M),
        ) {
            CircularProgressIndicator(
                strokeWidth = MiruSpace.Xxs,
                modifier = Modifier.size(MiruSize.Touch / 3),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.migration_running_fmt, current, total),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalMiruExtraColors.current.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        CardProgressBar(
            fraction = if (total > 0) current.toFloat() / total else 0f,
            height = MiruSpace.S,
            trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.24f),
            modifier = Modifier.padding(top = MiruSpace.M),
        )
    }
}

@Composable
fun MigrationSuccessCard(
    result: BookMigrationResult,
    onOpenTarget: (() -> Unit)? = null,
) {
    val extra = LocalMiruExtraColors.current
    MiruCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(MiruSpace.M),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(MiruSize.Touch)
                    .clip(CircleShape)
                    .background(extra.accent.copy(alpha = 0.14f)),
            ) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = extra.accent,
                    modifier = Modifier.size(MiruSize.Touch / 2),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.migration_result_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = if (result.chaptersTotal > 0) {
                        stringResource(
                            R.string.migration_result_summary_fmt,
                            result.chaptersMatched,
                            result.chaptersTotal,
                            result.chaptersWithProgress,
                        )
                    } else {
                        stringResource(R.string.migration_no_chapter_data)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = MiruSpace.Xs),
                )
                Text(
                    text = stringResource(
                        if (result.oldDeleted) {
                            R.string.migration_result_old_deleted
                        } else {
                            R.string.migration_result_old_kept
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = extra.muted,
                )
            }
        }
        if (onOpenTarget != null) {
            MigrationActionButton(
                label = stringResource(R.string.migration_open_target),
                onClick = onOpenTarget,
                modifier = Modifier.padding(top = MiruSpace.M),
            )
        }
        Text(
            text = stringResource(R.string.migration_idempotent_hint),
            style = MaterialTheme.typography.bodySmall,
            color = extra.muted,
            modifier = Modifier.padding(top = MiruSpace.S),
        )
    }
}

@Composable
fun MigrationSuccessNotice(result: BookMigrationResult) {
    val extra = LocalMiruExtraColors.current
    MigrationSectionLabel(stringResource(R.string.migration_result_title))
    Row(
        horizontalArrangement = Arrangement.spacedBy(MiruSpace.S),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = Icons.Filled.CheckCircle,
            contentDescription = null,
            tint = extra.accent,
            modifier = Modifier
                .padding(top = MiruSpace.Xxs)
                .size(MiruSize.Touch / 3),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (result.chaptersTotal > 0) {
                    stringResource(
                        R.string.migration_result_summary_fmt,
                        result.chaptersMatched,
                        result.chaptersTotal,
                        result.chaptersWithProgress,
                    )
                } else {
                    stringResource(R.string.migration_no_chapter_data)
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = stringResource(
                    if (result.oldDeleted) {
                        R.string.migration_result_old_deleted
                    } else {
                        R.string.migration_result_old_kept
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = extra.muted,
            )
        }
    }
}

@Composable
fun MigrationHistoryCard(
    group: MigrationHistoryGroup,
    onDelete: () -> Unit,
) {
    val extra = LocalMiruExtraColors.current
    val latest = group.latest
    val fraction = if (latest.chaptersTotal > 0) {
        latest.chaptersMatched.toFloat() / latest.chaptersTotal
    } else {
        0f
    }
    MiruCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(MiruSpace.M),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MiruSpace.S),
                ) {
                    MigrationStatusPill(latest)
                    Text(
                        text = formatMigrationTime(latest.createdAt),
                        style = MaterialTheme.typography.bodySmall,
                        color = extra.muted,
                    )
                }
                if (latest.chaptersTotal > 0) {
                    Text(
                        text = stringResource(
                            R.string.migration_history_row_fmt,
                            latest.chaptersMatched,
                            latest.chaptersTotal,
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = MiruSpace.Xs),
                    )
                    CardProgressBar(
                        fraction = fraction,
                        height = MiruSpace.S,
                        trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.24f),
                        modifier = Modifier.padding(top = MiruSpace.S),
                    )
                } else {
                    Text(
                        text = stringResource(R.string.migration_no_chapter_data),
                        style = MaterialTheme.typography.bodySmall,
                        color = extra.muted,
                        modifier = Modifier.padding(top = MiruSpace.Xs),
                    )
                }
                latest.error?.takeIf { it.isNotBlank() }?.let { error ->
                    Text(
                        text = stringResource(R.string.migration_error_fmt, error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(top = MiruSpace.Xs),
                    )
                }
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(MiruSize.Touch),
            ) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = stringResource(R.string.migration_history_delete_cd),
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(MiruSize.Touch / 2),
                )
            }
        }
    }
}

@Composable
private fun MigrationStatusPill(row: BookMigrationEntity) {
    val extra = LocalMiruExtraColors.current
    val tint = when (row.status) {
        "completed" -> extra.accent
        "failed", "cancelled" -> MaterialTheme.colorScheme.error
        else -> extra.muted
    }
    Surface(
        shape = RoundedCornerShape(MiruRadius.Badge),
        color = tint.copy(alpha = 0.14f),
    ) {
        Text(
            text = migrationStatusLabel(row),
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            modifier = Modifier.padding(horizontal = MiruSpace.S, vertical = MiruSpace.Xxs),
        )
    }
}

@Composable
fun migrationStatusLabel(row: BookMigrationEntity): String = stringResource(
    // Stored status values; the core constants are internal to :mirutime-data.
    when (row.status) {
        "running" -> R.string.migration_status_running
        "completed" -> R.string.migration_status_completed
        "partial" -> R.string.migration_status_partial
        "failed" -> R.string.migration_status_failed
        "cancelled" -> R.string.migration_status_cancelled
        else -> R.string.migration_status_unknown
    },
)

@Composable
fun MigrationEmptyState(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = LocalMiruExtraColors.current.muted,
        modifier = Modifier.padding(vertical = MiruSpace.L),
    )
}

fun formatMigrationTime(at: Long): String =
    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
        .format(java.util.Date(at))
