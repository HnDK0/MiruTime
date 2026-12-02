package dev.mirutime.app.features.migration.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.mirutime.app.R
import dev.mirutime.app.di.MigrationGraph
import dev.mirutime.app.features.migration.domain.MigrationCandidateBook
import dev.mirutime.app.features.migration.domain.availableMigrationTargets
import dev.mirutime.app.features.migration.domain.migrationContentType
import dev.mirutime.app.features.migration.domain.migrationTargetSources
import dev.mirutime.uikit.AppBottomSheet
import dev.mirutime.uikit.LocalMiruExtraColors
import dev.mirutime.uikit.MiruSpace
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/**
 * Book-page entry. It is a personal flow: the sheet already knows the library
 * book, so it searches that title across every installed source once and never
 * routes to the full-screen Migration screen.
 */
@Composable
fun MigrationBookSheet(
    bookUrl: String,
    bookSource: String,
    graph: MigrationGraph,
    onClose: () -> Unit,
    onLibraryChanged: () -> Unit,
    onOpenBook: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var candidate by remember(bookUrl) { mutableStateOf<MigrationCandidateBook?>(null) }
    var loadError by remember(bookUrl) { mutableStateOf<String?>(null) }
    var candidateTick by remember(bookUrl) { mutableIntStateOf(0) }
    var sourcesLoading by remember { mutableStateOf(true) }
    var sourcesError by remember { mutableStateOf<String?>(null) }
    var noSourcesInstalled by remember { mutableStateOf(false) }
    var sourcesTick by remember { mutableIntStateOf(0) }
    // Keyed by the candidate too: a retry rebuilds the flow state, and a flag
    // that outlived it would leave the sheet with no search at all.
    var autoSearchStarted by remember(bookUrl, candidate) { mutableStateOf(false) }
    var optionsOpen by remember(bookUrl) { mutableStateOf(false) }

    LaunchedEffect(bookUrl, bookSource, graph, candidateTick) {
        loadError = null
        candidate = try {
            graph.targets.candidate(bookUrl, bookSource)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            loadError = e.message.orEmpty()
            null
        }
        if (candidate == null && loadError == null) {
            loadError = ""
        }
    }

    val loadedCandidate = candidate
    val state = remember(loadedCandidate, graph) {
        loadedCandidate?.let { MigrationSingleState(it, graph, scope) }
    }
    LaunchedEffect(state, graph, sourcesTick) {
        val current = state ?: return@LaunchedEffect
        sourcesLoading = true
        sourcesError = null
        try {
            val available = graph.search.sources()
            noSourcesInstalled = available.isEmpty()
            // The book's own source cannot be its target, and a source of a
            // different content type would offer a manga for a novel. A removed
            // plugin has no declaration left, so the library row decides.
            val oldType = available.firstOrNull { it.id == loadedCandidate?.sourceId }?.type
                ?: migrationContentType(loadedCandidate?.contentType)
            current.syncSources(
                migrationTargetSources(
                    availableMigrationTargets(available),
                    loadedCandidate?.sourceId,
                    oldType,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            sourcesError = e.message.orEmpty()
        } finally {
            sourcesLoading = false
        }
        // One automatic search per open, only after the source list is known.
        // Search Retry calls state.search() instead of re-entering this path.
        if (!autoSearchStarted && sourcesError == null && current.sources.isNotEmpty()) {
            autoSearchStarted = true
            current.autoSearch()
        }
    }

    val success = state?.runUi is MigrationRunUi.Success
    AppBottomSheet(
        title = stringResource(R.string.migration_sheet_title),
        // The old book line lives in the description slot: the pinned target
        // row already carries the target title, so the sheet has one big title.
        description = loadedCandidate?.let {
            stringResource(R.string.migration_old_book_fmt, it.title)
        } ?: stringResource(R.string.migration_sheet_desc),
        onClose = onClose,
        // The options editor is a mode of this sheet: Back closes it before it
        // closes the sheet.
        onDismissAttempt = {
            when {
                optionsOpen -> {
                    optionsOpen = false
                    true
                }
                // A run owns the sheet: Back must not cancel the write behind
                // the user's back.
                state?.runUi is MigrationRunUi.Running -> true
                else -> false
            }
        },
        doneLabel = stringResource(
            when {
                optionsOpen -> R.string.lib_done
                success -> R.string.lib_done
                else -> R.string.migration_action
            },
        ),
        onDone = {
            when {
                optionsOpen -> optionsOpen = false
                success -> onClose()
                else -> state?.migrate {
                    onLibraryChanged()
                }
            }
        },
        doneEnabled = optionsOpen || state?.canMigrate == true || success,
        doneBusy = state?.runUi is MigrationRunUi.Running,
        // The spinner is the only honest state: Close would cancel the write.
        closeEnabled = state?.runUi !is MigrationRunUi.Running,
        stickyHeader = {
            val current = state
            if (current != null) {
                // Only the outcome is pinned; the book context sits in the
                // sheet description above.
                if (sourcesError == null &&
                    !sourcesLoading &&
                    current.sources.isNotEmpty()
                ) {
                    MigrationBookSheetStatus(
                        state = current,
                        onEditOptions = { optionsOpen = !optionsOpen },
                        onOpenTarget = current.target?.let { target ->
                            { onOpenBook(target.bookUrl) }
                        },
                    )
                }
            }
        },
    ) {
        when {
            loadError != null -> MigrationErrorNotice(
                message = loadError!!.ifBlank {
                    stringResource(R.string.migration_not_in_library)
                },
                onRetry = { candidateTick++ },
            )
            loadedCandidate == null -> Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(
                    strokeWidth = MiruSpace.Xxs,
                    modifier = Modifier.padding(vertical = MiruSpace.L),
                )
                Text(
                    text = stringResource(R.string.migration_loading),
                    style = MaterialTheme.typography.bodySmall,
                    color = LocalMiruExtraColors.current.muted,
                )
            }
            state != null -> {
                // Options replace the result list at the TOP of the scroller:
                // appended after the list they opened below the fold.
                if (optionsOpen) {
                    Text(
                        text = stringResource(R.string.migration_options_title),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = MiruSpace.S),
                    )
                    MigrationOptionsEditor(
                        options = state.options,
                        onChange = { state.options = it },
                        // Flush with the sheet's own padding; the rows must not double-indent.
                        horizontalPadding = 0.dp,
                    )
                } else {
                    MigrationBookSheetBody(
                        state = state,
                        sourcesLoading = sourcesLoading,
                        sourcesError = sourcesError,
                        noSourcesInstalled = noSourcesInstalled,
                        onRetrySources = { sourcesTick++ },
                        onRetrySearch = state::search,
                    )
                }
            }
        }
    }

}
