package dev.mirutime.uikit

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp

// 6 grid presets + the 96 dp list. The preset changes
// placement/surface, never the data ownership. Catalog callers pass source,
// kind, read/total as null; the card then ends at the title.
enum class MiruCardPreset { Mat, Above, Share, ShareOnCover, OnCover, OnCoverAbove, ProgressAbove, List }

internal data class CardLayoutSpec(
    val titleOnCover: Boolean,
    val statusAbove: Boolean,
    val progressFullWidth: Boolean,
    val surface: Boolean,
)

internal fun layoutSpec(preset: MiruCardPreset): CardLayoutSpec = when (preset) {
    MiruCardPreset.Mat -> CardLayoutSpec(false, false, false, true)
    MiruCardPreset.Above -> CardLayoutSpec(false, true, false, true)
    // Internal flat preset for a tile inside a section card; not selectable.
    MiruCardPreset.Share -> CardLayoutSpec(false, false, false, false)
    // Internal flat preset with the title on the cover: compact result rows.
    MiruCardPreset.ShareOnCover -> CardLayoutSpec(true, false, false, false)
    MiruCardPreset.OnCover -> CardLayoutSpec(true, false, false, true)
    MiruCardPreset.OnCoverAbove -> CardLayoutSpec(true, true, false, true)
    MiruCardPreset.ProgressAbove -> CardLayoutSpec(false, false, true, true)
    MiruCardPreset.List -> CardLayoutSpec(false, false, false, true)
}

private const val CoverAspect = 1f / 1.45f
private val CardShape = RoundedCornerShape(MiruRadius.Card)
private val CoverShape = RoundedCornerShape(MiruRadius.Cover)
// Top-start corner (bookmark 18dp + 8dp inset + 4dp gap) kept clear for the
// top-end badge/rating so a long label ellipsizes instead of covering it.
private val TopEndBadgeCornerReserve = MiruSize.IconCompact + MiruSpace.S + MiruSpace.Xs

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MiruBookCard(
    preset: MiruCardPreset,
    title: String,
    modifier: Modifier = Modifier,
    source: String? = null,
    rating: String? = null,
    readChapters: Int? = null,
    totalChapters: Int? = null,
    newChapters: Int = 0,
    progressDescription: String = "",
    kind: MiruContentKind? = null,
    membership: MiruMembershipBadge? = null,
    selected: Boolean = false,
    selectionMode: Boolean = false,
    hasUpdate: Boolean = false,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    membershipDescription: String = "",
    contentTypeDescription: String = "",
    updateDescription: String = "",
    selectionDescription: String = "",
    footer: (@Composable () -> Unit)? = null,
    topRightBadge: String? = null,
    bottomRightBadge: String? = null,
    bottomLeftBadge: String? = null,
    cover: @Composable BoxScope.() -> Unit,
) {
    val spec = layoutSpec(preset)
    val density = LocalDensity.current
    val fontScale = density.fontScale.coerceIn(1f, 2f)
    val splitWidth = SplitProgressWidth * fontScale
    val titleSlot = with(density) { (MiruCardTypeRaw.Title.lineHeight * 2).toDp() } + 4.dp
    if (preset == MiruCardPreset.List) {
        ListCard(
            title = title,
            source = source,
            rating = rating,
            readChapters = readChapters,
            totalChapters = totalChapters,
            newChapters = newChapters,
            progressDescription = progressDescription,
            kind = kind,
            membership = membership,
            selected = selected,
            selectionMode = selectionMode,
            hasUpdate = hasUpdate,
            onClick = onClick,
            onLongClick = onLongClick,
            membershipDescription = membershipDescription,
            contentTypeDescription = contentTypeDescription,
            updateDescription = updateDescription,
            selectionDescription = selectionDescription,
            splitWidth = splitWidth,
            titleSlot = titleSlot,
            cover = cover,
            modifier = modifier,
        )
        return
    }

    val selectedModifier = if (selected) {
        Modifier.border(2.dp, LocalMiruExtraColors.current.accent, CardShape)
    } else {
        Modifier
    }
    val stateSemantics = if (selected || selectionMode) {
        Modifier.semantics(mergeDescendants = true) { this.selected = selected }
    } else {
        Modifier.semantics(mergeDescendants = true) {}
    }
    val cardBorder = miruCardBorder()
    val surfaceModifier = if (spec.surface) {
        Modifier
            .miruCardShadow(CardShape)
            .clip(CardShape)
            .background(miruCardSurface())
            .then(if (!selected) Modifier.border(cardBorder, CardShape) else Modifier)
    } else {
        Modifier.clip(CardShape)
    }
    Column(
        modifier = modifier
            .then(surfaceModifier)
            .then(selectedModifier)
            .then(stateSemantics)
            .combinedClickable(
                role = Role.Button,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        if (spec.progressFullWidth && (readChapters != null || totalChapters != null)) {
            MiruSplitProgress(
                read = readChapters,
                total = totalChapters,
                contentDescription = progressDescription,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = CoverInset, end = CoverInset, top = CoverInset),
            )
        }
        if (spec.statusAbove && !source.isNullOrBlank()) {
            StatusRow(
                source = source,
                read = readChapters,
                total = totalChapters,
                newChapters = newChapters,
                progressDescription = progressDescription,
                splitWidth = splitWidth,
                modifier = Modifier.padding(start = CoverInset, end = CoverInset, top = CoverInset),
            )
        }
        CoverBox(
            title = title,
            rating = rating,
            kind = kind,
            membership = membership,
            selected = selected,
            selectionMode = selectionMode,
            hasUpdate = hasUpdate,
            titleOnCover = spec.titleOnCover,
            topRightBadge = topRightBadge,
            bottomRightBadge = bottomRightBadge,
            bottomLeftBadge = bottomLeftBadge,
            membershipDescription = membershipDescription,
            contentTypeDescription = contentTypeDescription,
            updateDescription = updateDescription,
            selectionDescription = selectionDescription,
            // Progress-above cards carry the source on the cover's bottom-left
            // instead of a line under the title.
            bottomSource = if (spec.progressFullWidth) source else null,
            bottomNewChapters = if (spec.progressFullWidth) newChapters else 0,
            cover = cover,
        )
        val hasBottomStatus = !spec.progressFullWidth && !spec.statusAbove && !source.isNullOrBlank()
        if (spec.titleOnCover) {
            // The cover carries the only title; nothing below it.
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(titleSlot)
                    .padding(
                        start = 6.dp,
                        end = 6.dp,
                        bottom = if (!hasBottomStatus && footer == null) CoverInset else 0.dp,
                    ),
                contentAlignment = Alignment.CenterStart,
            ) {
                MiruCardTitleText(
                    title = title,
                    maxLines = 2,
                    style = MiruCardType.Title,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (hasBottomStatus) {
            val statusHorizontal = if (spec.titleOnCover) CoverInset else 6.dp
            StatusRow(
                source = source,
                read = readChapters,
                total = totalChapters,
                newChapters = newChapters,
                progressDescription = progressDescription,
                splitWidth = splitWidth,
                modifier = Modifier.padding(
                    start = statusHorizontal,
                    end = statusHorizontal,
                    bottom = 4.dp,
                ),
            )
        }
        footer?.invoke()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ListCard(
    title: String,
    source: String?,
    rating: String?,
    readChapters: Int?,
    totalChapters: Int?,
    newChapters: Int,
    progressDescription: String,
    kind: MiruContentKind?,
    membership: MiruMembershipBadge?,
    selected: Boolean,
    selectionMode: Boolean,
    hasUpdate: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    membershipDescription: String,
    contentTypeDescription: String,
    updateDescription: String,
    selectionDescription: String,
    splitWidth: Dp,
    titleSlot: Dp,
    cover: @Composable BoxScope.() -> Unit,
    modifier: Modifier,
) {
    val selectedModifier = if (selected) {
        Modifier.border(2.dp, LocalMiruExtraColors.current.accent, CardShape)
    } else {
        Modifier
    }
    val stateSemantics = if (selected || selectionMode) {
        Modifier.semantics(mergeDescendants = true) { this.selected = selected }
    } else {
        Modifier.semantics(mergeDescendants = true) {}
    }
    val cardBorder = miruCardBorder()
    Row(
        modifier = modifier
            .miruCardShadow(CardShape)
            .clip(CardShape)
            .background(miruCardSurface())
            .then(if (!selected) Modifier.border(cardBorder, CardShape) else Modifier)
            .then(selectedModifier)
            .then(stateSemantics)
            .combinedClickable(
                role = Role.Button,
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .width(56.dp)
                .aspectRatio(CoverAspect)
                .clip(CoverShape),
        ) {
            cover()
            rating?.let {
                MiruRatingLabel(
                    text = it,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp),
                )
            }
            membership?.let {
                MiruMembershipBookmark(
                    badge = it,
                    contentDescription = membershipDescription,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .offset(y = (-2).dp),
                )
            }
            if (selected) {
                MiruSelectionCheck(
                    contentDescription = selectionDescription,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(4.dp),
                )
            } else if (selectionMode) {
                MiruSelectionEmpty(
                    contentDescription = selectionDescription,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(4.dp),
                )
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 8.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(titleSlot),
                contentAlignment = Alignment.CenterStart,
            ) {
                MiruCardTitleText(
                    title = title,
                    maxLines = 2,
                    style = MiruCardType.Title,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (!source.isNullOrBlank()) {
                SourceProgressRow(
                    source = source,
                    newChapters = newChapters,
                    read = readChapters,
                    total = totalChapters,
                    progressDescription = progressDescription,
                    splitWidth = splitWidth,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    leading = if (kind != null) {
                        {
                            MiruContentTypeIcon(
                                kind = kind,
                                contentDescription = contentTypeDescription,
                                modifier = Modifier.padding(end = 6.dp),
                            )
                        }
                    } else {
                        null
                    },
                )
            }
            if (hasUpdate) {
                MiruUpdateDot(
                    contentDescription = updateDescription,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

internal data class CoverBadges(
    val topRight: String?,
    val topRightRating: String?,
    val bottomRight: String?,
    val bottomLeft: String?,
)

internal fun resolveCoverBadges(
    topRightBadge: String?,
    bottomRightBadge: String?,
    bottomLeftBadge: String?,
    rating: String?,
    selected: Boolean,
    selectionMode: Boolean,
    titleOnCover: Boolean,
    bottomLeftOccupied: Boolean,
): CoverBadges {
    val badgeBlocked = selected || selectionMode
    val topRight = topRightBadge?.takeIf { !badgeBlocked && it.isNotBlank() }
    val topRightRating = rating?.takeIf { !badgeBlocked && it.isNotBlank() }
    return CoverBadges(
        topRight = topRight,
        topRightRating = topRightRating,
        bottomRight = bottomRightBadge?.takeIf { !titleOnCover && it.isNotBlank() },
        bottomLeft = bottomLeftBadge?.takeIf {
            !titleOnCover && !bottomLeftOccupied && it.isNotBlank()
        },
    )
}

@Composable
private fun CoverBox(
    title: String,
    rating: String?,
    kind: MiruContentKind?,
    membership: MiruMembershipBadge?,
    selected: Boolean,
    selectionMode: Boolean,
    hasUpdate: Boolean,
    titleOnCover: Boolean,
    topRightBadge: String?,
    bottomRightBadge: String?,
    bottomLeftBadge: String?,
    membershipDescription: String,
    contentTypeDescription: String,
    updateDescription: String,
    selectionDescription: String,
    bottomSource: String? = null,
    bottomNewChapters: Int = 0,
    cover: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(CoverInset),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(CoverAspect)
                .clip(CoverShape),
        ) {
            cover()
            if (titleOnCover) {
                OnCoverTitle(title = title)
            }
        }
        if (kind != null && membership == null) {
            MiruContentTypeIcon(
                kind = kind,
                contentDescription = contentTypeDescription,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp),
            )
        }
        membership?.let {
            MiruMembershipBookmark(
                badge = it,
                contentDescription = membershipDescription,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset(y = (-2).dp)
                    .padding(start = 8.dp),
            )
        }
        val badges = resolveCoverBadges(
            topRightBadge = topRightBadge,
            bottomRightBadge = bottomRightBadge,
            bottomLeftBadge = bottomLeftBadge,
            rating = rating,
            selected = selected,
            selectionMode = selectionMode,
            titleOnCover = titleOnCover,
            bottomLeftOccupied = hasUpdate || !bottomSource.isNullOrBlank(),
        )
        val topStartOccupied = kind != null || membership != null
        val topEndBadgeModifier = Modifier
            .align(Alignment.TopEnd)
            .padding(
                start = if (topStartOccupied) TopEndBadgeCornerReserve else MiruSpace.Xs,
                end = MiruSpace.Xs,
                top = MiruSpace.Xs,
            )
        if (badges.topRightRating != null && badges.topRight != null) {
            // One row with the rating anchored at the corner: the badge keeps
            // its natural width when there is room and ellipsizes when the
            // short rating pill needs its share (200% font scale, small tiles).
            MiruContentPairRow(
                modifier = topEndBadgeModifier,
                protectRight = true,
                first = { MiruBadgeLabel(text = badges.topRight) },
                second = { MiruRatingLabel(text = badges.topRightRating) },
            )
        } else if (badges.topRightRating != null) {
            MiruRatingLabel(
                text = badges.topRightRating,
                modifier = topEndBadgeModifier,
            )
        } else if (badges.topRight != null) {
            MiruBadgeLabel(
                text = badges.topRight,
                modifier = topEndBadgeModifier,
            )
        }
        if (badges.bottomLeft != null && badges.bottomRight != null) {
            MiruContentPairRow(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(MiruSpace.Xs),
                first = { MiruBadgeLabel(text = badges.bottomLeft) },
                second = { MiruBadgeLabel(text = badges.bottomRight) },
            )
        } else if (badges.bottomLeft != null) {
            MiruBadgeLabel(
                text = badges.bottomLeft,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(MiruSpace.Xs),
            )
        } else if (badges.bottomRight != null) {
            MiruBadgeLabel(
                text = badges.bottomRight,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(MiruSpace.Xs),
            )
        }
        if (hasUpdate || !bottomSource.isNullOrBlank()) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(
                        start = MiruSpace.S,
                        end = MiruSpace.S,
                        bottom = MiruSpace.Xs,
                    ),
                verticalArrangement = Arrangement.spacedBy(MiruSpace.Xxs),
            ) {
                if (hasUpdate) {
                    MiruUpdateDot(contentDescription = updateDescription)
                }
                if (!bottomSource.isNullOrBlank()) {
                    MiruSourceLabel(
                        text = bottomSource,
                        newChapters = bottomNewChapters,
                        textStyle = MiruCardType.CoverMeta,
                    )
                }
            }
        }
        if (selected) {
            MiruSelectionCheck(
                contentDescription = selectionDescription,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp),
            )
        } else if (selectionMode) {
            MiruSelectionEmpty(
                contentDescription = selectionDescription,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp),
            )
        }
    }
}

@Composable
private fun SourceProgressRow(
    source: String,
    newChapters: Int,
    read: Int?,
    total: Int?,
    progressDescription: String,
    splitWidth: Dp,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
) {
    Layout(
        modifier = modifier,
        content = {
            leading?.invoke()
            MiruSourceLabel(text = source, newChapters = newChapters)
            if (read != null || total != null) {
                MiruSplitProgress(
                    read = read,
                    total = total,
                    contentDescription = progressDescription,
                )
            }
        },
    ) { measurables, constraints ->
        // Callers fill the width; a finite fallback keeps weighted labels
        // measurable if a caller ever passes unbounded constraints.
        val available = if (constraints.hasBoundedWidth) {
            constraints.maxWidth
        } else {
            Int.MAX_VALUE / 2
        }
        val leadingPlaceable = leading?.let {
            measurables[0].measure(
                Constraints(maxWidth = available, maxHeight = constraints.maxHeight),
            )
        }
        val leadingWidth = leadingPlaceable?.width ?: 0
        val sourceIndex = if (leadingPlaceable != null) 1 else 0
        val availableForSource = (available - leadingWidth).coerceAtLeast(0)
        val hasProgress = measurables.size > sourceIndex + 1
        val gapPx = 6.dp.roundToPx()
        // Compose forbids measuring a Measurable twice; intrinsic width gives
        // the natural size before the single final measure.
        val sourceWidths = if (hasProgress) {
            val state = splitProgressState(read, total)
            sourceProgressWidths(
                sourceDesired = measurables[sourceIndex].maxIntrinsicWidth(constraints.maxHeight),
                progressFull = splitWidth.roundToPx(),
                progressMin = (splitWidth * sourceProgressMinFraction(state.left, state.right))
                    .roundToPx(),
                available = availableForSource,
                gap = gapPx,
            )
        } else {
            null
        }
        val sourcePlaceable = measurables[sourceIndex].measure(
            Constraints(
                maxWidth = sourceWidths?.first ?: availableForSource,
                maxHeight = constraints.maxHeight,
            ),
        )
        val progressPlaceable = sourceWidths?.let { (_, progressW) ->
            measurables[sourceIndex + 1].measure(
                Constraints(
                    minWidth = progressW,
                    maxWidth = progressW,
                    maxHeight = constraints.maxHeight,
                ),
            )
        }
        val contentWidth = leadingWidth + sourcePlaceable.width +
            (if (progressPlaceable != null) gapPx + progressPlaceable.width else 0)
        val layoutWidth = constraints.constrainWidth(contentWidth)
        val layoutHeight = constraints.constrainHeight(
            maxOf(
                leadingPlaceable?.height ?: 0,
                sourcePlaceable.height,
                progressPlaceable?.height ?: 0,
            ),
        )
        layout(layoutWidth, layoutHeight) {
            var x = 0
            if (leadingPlaceable != null) {
                leadingPlaceable.placeRelative(0, (layoutHeight - leadingPlaceable.height) / 2)
                x += leadingPlaceable.width
            }
            sourcePlaceable.placeRelative(x, (layoutHeight - sourcePlaceable.height) / 2)
            if (progressPlaceable != null) {
                progressPlaceable.placeRelative(
                    x + sourcePlaceable.width + gapPx,
                    (layoutHeight - progressPlaceable.height) / 2,
                )
            }
        }
    }
}

@Composable
private fun StatusRow(
    source: String,
    read: Int?,
    total: Int?,
    newChapters: Int,
    progressDescription: String,
    splitWidth: Dp,
    modifier: Modifier = Modifier,
) {
    SourceProgressRow(
        source = source,
        newChapters = newChapters,
        read = read,
        total = total,
        progressDescription = progressDescription,
        splitWidth = splitWidth,
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
private fun BoxScope.OnCoverTitle(title: String) {
    val extra = LocalMiruExtraColors.current
    val density = LocalDensity.current
    // Narrow tiles break "Blacksmith's" into "Blacksmith" / "'s" because the
    // platform breaker may split at an apostrophe. Word joiners keep the
    // possessive on one line; they render as nothing.
    val wrappedTitle = remember(title) {
        title.replace("'", "\u2060'\u2060").replace("\u2019", "\u2060\u2019\u2060")
    }
    Box(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    0f to extra.scrim.copy(alpha = 0f),
                    0.55f to extra.scrim.copy(alpha = 0.72f),
                    1f to extra.scrim,
                ),
            )
            .padding(top = 20.dp, bottom = 8.dp)
            .padding(start = 8.dp, end = 8.dp),
    ) {
        MiruCardTitleText(
            title = wrappedTitle,
            maxLines = 3,
            preformat = false,
            textAlign = TextAlign.Center,
            style = MiruCardType.Title.copy(fontWeight = FontWeight.Bold),
            color = extra.onScrim,
            stroke = Stroke(
                width = with(density) { 3.dp.toPx() },
                join = StrokeJoin.Round,
            ),
            strokeColor = MaterialTheme.colorScheme.scrim,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
