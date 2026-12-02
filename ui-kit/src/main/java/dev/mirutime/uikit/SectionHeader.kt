package dev.mirutime.uikit

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

// Section header with optional description subtitle: a PLATE on classic
// full-size sections and over custom photos (so headers keep WCAG contrast on
// artwork). With `compact = true` on classic themes, renders directly on the
// canvas without an enclosing box to avoid "boxes in boxes" above card rails.
@Composable
fun SectionHeader(
    title: String,
    description: String? = null,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    compact: Boolean = false,
    // Optional free slot at the row end (e.g. a sort toggle); sits after the
    // text action and brings its own 48dp hit box.
    trailing: (@Composable () -> Unit)? = null,
) {
    val onImage = LocalMiruOnImage.current
    if (onImage || !compact) {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = RoundedCornerShape(if (compact) MiruRadius.Control else MiruRadius.Card),
            color = miruCardSurface(),
            shadowElevation = miruCardElevation(),
            border = miruPlateBorder(),
            tonalElevation = 0.dp,
        ) {
            HeaderRow(
                title = title,
                description = description,
                actionLabel = actionLabel,
                onAction = onAction,
                trailing = trailing,
                modifier = if (compact) {
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = MiruSize.Control)
                        .padding(
                            start = MiruSpace.M,
                            end = if (actionLabel != null || trailing != null) MiruSpace.Xs else MiruSpace.M,
                            top = MiruSpace.Xxs,
                            bottom = MiruSpace.Xxs,
                        )
                } else {
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = MiruSize.Touch)
                        .padding(
                            start = MiruSpace.L,
                            end = MiruSpace.Xs,
                            top = MiruSpace.S,
                            bottom = MiruSpace.S,
                        )
                },
            )
        }
    } else {
        HeaderRow(
            title = title,
            description = description,
            actionLabel = actionLabel,
            onAction = onAction,
            trailing = trailing,
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = MiruSize.Control)
                .padding(start = MiruSpace.Xxs, end = 0.dp),
        )
    }
}

// === Section card ===
// THE standard block for a titled section: header (title + optional
// description + optional action / trailing slot), a hairline, then the
// content — all on ONE plate, the same way the book header holds its genre
// tags under a divider. A section is one object on screen instead of a
// title plate floating above a separate content plate.
//
// The header keeps the 48dp hit box for its action; the divider is the same
// hairline as every other in-card divider (outline). Content gets the shared
// card padding unless the caller needs edge-to-edge rows (lists pass
// PaddingValues(0.dp) and pad their own rows).
@Composable
fun MiruSectionCard(
    title: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = MiruPad.CardH, vertical = MiruPad.CardV),
    // Compact result sections keep the dense 32dp strip and only switch the
    // title to labelSmall; the strip itself is the same for every card.
    compact: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(MiruRadius.Card),
        color = miruCardSurface(),
        shadowElevation = miruCardElevation(),
        border = miruCardBorder(),
        tonalElevation = 0.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HeaderRow(
                title = title,
                description = description,
                actionLabel = actionLabel,
                onAction = onAction,
                trailing = trailing,
                compact = compact,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = MiruSize.RowCompact)
                    .padding(
                        start = MiruPad.HeaderH,
                        end = if (actionLabel != null || trailing != null) MiruSpace.Xs else MiruPad.HeaderH,
                        top = MiruPad.HeaderV,
                        bottom = MiruPad.HeaderV,
                    ),
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Column(modifier = Modifier.padding(contentPadding), content = content)
        }
    }
}

@Composable
private fun HeaderRow(
    title: String,
    description: String?,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    trailing: (@Composable () -> Unit)?,
    modifier: Modifier,
    compact: Boolean = false,
) {
    BoxWithConstraints(modifier) {
        val maxActionWidth = maxWidth / 2
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = if (compact) {
                        MaterialTheme.typography.labelSmall
                    } else {
                        MaterialTheme.typography.titleMedium
                    },
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (description != null) {
                    Spacer(Modifier.height(MiruSpace.Xxs))
                    Text(description, style = MaterialTheme.typography.bodySmall, color = LocalMiruExtraColors.current.muted)
                }
            }
            if (actionLabel != null && onAction != null) {
                // A full Text button carries a 40dp plate and inflates the whole
                // header; the strip keeps the compact 32dp hitbox instead.
                Box(
                    modifier = Modifier
                        .widthIn(max = maxActionWidth)
                        .heightIn(min = MiruSize.RowCompact)
                        .clip(RoundedCornerShape(MiruRadius.Badge))
                        .clickable(role = Role.Button, onClick = onAction)
                        .padding(horizontal = MiruSpace.S),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = LocalMiruExtraColors.current.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            // Trailing actions share the same half-width budget as the label:
            // unbounded, a text button at 200 % font left the title a few
            // characters wide and it stacked one character per line.
            trailing?.let { content ->
                Box(
                    modifier = Modifier.widthIn(max = maxActionWidth),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    content()
                }
            }
        }
    }
}
