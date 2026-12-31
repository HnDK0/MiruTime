package dev.mirutime.uikit

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// === Shape scale ===
// Crisp geometry: cards are 8dp, controls 6dp, chips 8dp, covers 6dp.
// Nested radius = outer radius − padding where practical; a card (8) with a
// 3dp cover inset holds a cover (6), keeping corners crisp with minimal gutters.
object MiruRadius {
    val Badge = 6.dp      // tiny tags on covers
    val Split = 4.dp      // split-progress and small plates
    val Cover = 6.dp      // book covers, inner thumbnails
    val Chip = 8.dp       // filter chips
    val Control = 6.dp    // buttons, outlined fields and compact controls
    val Inner = 8.dp      // tiles nested inside a card
    val Card = 8.dp       // cards, plates, panels
    val Large = 8.dp      // medium containers and overlay surfaces
    val Plate = 8.dp      // floating chrome (header, tab bar)
    val Sheet = 8.dp      // bottom sheets / compact panels
}

// === Spacing scale ===
// One 4dp-based ladder for every gap in the app. Screens never invent a
// 10 / 14 / 20 — they pick the step that matches the relationship:
//   Xs  4   icon <-> text, title <-> subtitle inside one block
//   S   8   screen edge, gap between stacked cards, siblings inside a block
//   M  12   inner block padding of compact items, gap between page sections
//   L  16   roomy container / sheet padding
//   Xl 24   empty/hero breathing room
object MiruSpace {
    val Xxs = 2.dp
    val Xs = 4.dp
    val S = 8.dp
    val M = 12.dp
    val L = 16.dp
    val Xl = 24.dp
    // Card grid gutter: 3 dp on both axes.
    val CardGap = 3.dp
}

/**
 * Component spacing roles. Values come from the [MiruSpace] ladder only: a
 * component asks for a role, never for a raw step, so the same role cannot be
 * 8 in one card and 16 in the next. Tune a role here and every surface follows.
 */
object MiruPad {
    // Inner edge of a floating panel (bottom sheet).
    val PanelEdge = MiruSpace.S
    // Card content: wider horizontally, tighter vertically so rows stay dense.
    val CardH = MiruSpace.M
    val CardV = MiruSpace.S
    // Section header strip: no vertical air, the 32dp strip is the rhythm.
    val HeaderH = MiruSpace.M
    val HeaderV = 0.dp
    // List row rhythm.
    val RowV = MiruSpace.Xs
    // Sheet footer band.
    val FooterV = MiruSpace.Xs
}

// Cover gutter: 3dp inside the card and 3dp on the other side of the grid
// gap, so neighbouring covers sit compactly apart. No border.
val CoverInset = 3.dp

// === Size grid ===
// Rule: visual size and touch size are separate. Comfortable actions keep a
// 48dp hit area; dense surfaces use the compact ladder below. The visible
// shape may be smaller. Text: body 12sp, labels 11sp, meta 10sp.
object MiruSize {
    val Touch = 48.dp
    val Control = 40.dp      // round icon buttons and field rows (visual), 6dp radius
    val Chip = 24.dp         // tag faces and track lanes (filter chips use RowCompact)
    val SplitProgress = 56.dp // split-progress pill (chapters read / total)
    val SplitProgressHeight = 16.dp
    val Button = 40.dp       // secondary buttons / plate pills
    val ButtonCompact = 32.dp // compact plates (chapter toolbar, selection strip)
    val ButtonPrimary = 48.dp // the one loud action of a screen
    val Row = 48.dp          // single-line list rows (tools, settings)
    val RowDense = 40.dp     // dense list rows (chapters) with compact meta
    val RowCompact = 32.dp   // compact list rows (dense chapters, metadata)
    val ControlCompact = 28.dp // smallest compact control face
    val ControlCompactLarge = 32.dp // compact control face with a text label
    val ChipCompact = Chip   // compact chip face in a dense rail
    val IconSlot = 20.dp     // non-interactive glyph slot next to a row title
    val NarrowContent = 340.dp // stack paired actions below this content width
    val StatStripHeight = 56.dp // compact stat row; heightIn lets it grow at large text
    val ScreenPad = MiruSpace.S
    val Gap = MiruSpace.S    // between stacked cards
    val SectionGap = MiruSpace.M
    val CardPad = MiruSpace.M
    // Book detail cover (2:3). Bigger than a library thumb, the page's hero.
    val DetailCoverWidth = 104.dp
    val DetailCoverHeight = 152.dp
    // Continue/resume cover: 1:1.45 portrait, sized so the cover drives the
    // card height instead of a plate frame around a small thumb.
    val ContinueCover = 76.dp
    // Catalogue tile width (CatalogTile in a LazyRow).
    val Tile = 140.dp
    // Result rows in the search and migration flows: a cover plus its title on
    // the cover, so one screen holds several source rows.
    val TileCompact = 96.dp
    val IconSmall = 14.dp
    val IconPlate = 16.dp
    val IconCompact = 18.dp
    val Icon = 22.dp
    val Indicator = 16.dp
    val Stroke = 1.dp
    val StrokeFocus = 2.dp
    val ContentMaxWidth = 600.dp
    const val SheetMaxFraction = 0.7f
    // Compact sheet handle: the visual bar sits in a short box so the header
    // keeps its height for content instead of a 48dp native handle.
    val SheetHandleBox = 24.dp
    val SheetHandleWidth = 32.dp
    val SheetHandleHeight = 4.dp
    // Slider value column: keeps the value on the same axis across rows.
    val SliderValueWidth = 56.dp
    // Compact slider in dense sheets: 32dp lane, 4dp track, 16dp thumb.
    val SliderTrackCompact = 4.dp
    val SliderThumbCompact = 16.dp
}

// Touch target for compact controls: the interactive surface plus 8dp, clamped
// to [32dp, 48dp]. Surfaces larger than 48dp keep their own size.
// Full-row targets use the row height directly; sliders use the thumb.
fun compactTouchTarget(surface: Dp): Dp =
    maxOf(surface, (surface + 8.dp).coerceIn(32.dp, 48.dp))

// Reserves the compact touch slot around a smaller visual surface without
// stretching it: the child is measured with loose minimums and centered in a
// slot of at least compactTouchTarget(surface). Place clickable/semantics
// before it (so the pointer hit-box covers the full slot), and visual size
// modifiers after it.
fun Modifier.compactTouchTarget(surface: Dp): Modifier = layout { measurable, constraints ->
    val target = dev.mirutime.uikit.compactTouchTarget(surface).roundToPx()
    // Only minimums below the slot are loosened: a caller fill (fillMaxWidth)
    // larger than the slot still reaches the child.
    val placeable = measurable.measure(
        constraints.copy(
            minWidth = if (constraints.minWidth > target) constraints.minWidth else 0,
            minHeight = if (constraints.minHeight > target) constraints.minHeight else 0,
        ),
    )
    val width = maxOf(placeable.width, target, constraints.minWidth)
        .coerceAtMost(constraints.maxWidth)
    val height = maxOf(placeable.height, target, constraints.minHeight)
        .coerceAtMost(constraints.maxHeight)
    layout(width, height) {
        placeable.place((width - placeable.width) / 2, (height - placeable.height) / 2)
    }
}

val MiruShapes = Shapes(
    extraSmall = RoundedCornerShape(MiruRadius.Cover),
    small = RoundedCornerShape(MiruRadius.Control),
    medium = RoundedCornerShape(MiruRadius.Card),
    large = RoundedCornerShape(MiruRadius.Plate),
    extraLarge = RoundedCornerShape(topStart = MiruRadius.Sheet, topEnd = MiruRadius.Sheet),
)
