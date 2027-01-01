package dev.mirutime.uikit

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth

internal fun miruPairWidths(
    left: Int,
    right: Int,
    available: Int,
    gap: Int,
    protectRight: Boolean = false,
): Pair<Int, Int> {
    val l = left.coerceAtLeast(0)
    val r = right.coerceAtLeast(0)
    val slot = available - gap
    if (slot <= 0) return 0 to 0
    if (l + r <= slot) return l to r
    if (protectRight) {
        // Keep the right pill at its natural width (capped by the slot) and let
        // the left pill ellipsize: used when the right pill is the compact
        // rating and the left one is an optional text badge.
        val rightWidth = r.coerceAtMost(slot)
        return (slot - rightWidth) to rightWidth
    }
    val half = slot / 2
    return when {
        l <= half -> l to (slot - l)
        r <= half -> (slot - r) to r
        l + r == 0 -> 0 to 0
        else -> {
            val lw = (slot.toLong() * l / (l + r)).toInt()
            lw to (slot - lw)
        }
    }
}

internal fun sourceProgressWidths(
    sourceDesired: Int,
    progressFull: Int,
    progressMin: Int,
    available: Int,
    gap: Int,
): Pair<Int, Int> {
    val slot = available - gap
    if (slot <= 0) return 0 to 0
    val maxP = progressFull.coerceAtLeast(0)
    val minP = progressMin.coerceIn(0, maxP)
    if (slot <= minP) return 0 to slot.coerceAtMost(maxP)
    val source = sourceDesired.coerceIn(0, slot - minP)
    val progress = (slot - source).coerceIn(minP, maxP)
    return source to progress
}

/**
 * Progress pill may give up its edge padding for the source label, but not the
 * room its digits need: 7+ label chars (e.g. 999/1000) keep the full width.
 */
internal fun sourceProgressMinFraction(left: String, right: String): Float =
    if (left.length + right.length >= 7) 1f else 0.75f

/**
 * Two children side by side: natural widths when both fit, otherwise the
 * shorter keeps its width and the longer gets the remainder.
 *
 * Each slot must emit exactly one child whose layout supports intrinsic width
 * measurement (no [androidx.compose.ui.layout.SubcomposeLayout], lazy lists or
 * BoxWithConstraints with unbounded children): natural sizes come from
 * maxIntrinsicWidth, so each child is measured only once.
 */
@Composable
fun MiruContentPairRow(
    modifier: Modifier = Modifier,
    gap: Dp = MiruSpace.Xs,
    protectRight: Boolean = false,
    first: @Composable () -> Unit,
    second: @Composable () -> Unit,
) {
    Layout(
        modifier = modifier,
        content = {
            first()
            second()
        },
    ) { measurables, constraints ->
        require(measurables.size == 2) {
            "MiruContentPairRow needs exactly two children, got ${measurables.size}"
        }
        val gapPx = gap.roundToPx()
        // Compose forbids measuring a Measurable twice; intrinsic width gives
        // the natural size before the single final measure.
        val naturalLeft = measurables[0].maxIntrinsicWidth(constraints.maxHeight)
        val naturalRight = measurables[1].maxIntrinsicWidth(constraints.maxHeight)
        val available = if (constraints.hasBoundedWidth) {
            constraints.maxWidth
        } else {
            naturalLeft + naturalRight + gapPx
        }
        val (wL, wR) = miruPairWidths(naturalLeft, naturalRight, available, gapPx, protectRight)
        val leftPlaceable = measurables[0].measure(
            Constraints(maxWidth = wL, maxHeight = constraints.maxHeight),
        )
        val rightPlaceable = measurables[1].measure(
            Constraints(maxWidth = wR, maxHeight = constraints.maxHeight),
        )
        val contentWidth = leftPlaceable.width + gapPx + rightPlaceable.width
        val layoutWidth = constraints.constrainWidth(contentWidth)
        val layoutHeight = constraints.constrainHeight(
            maxOf(leftPlaceable.height, rightPlaceable.height),
        )
        layout(layoutWidth, layoutHeight) {
            leftPlaceable.placeRelative(0, (layoutHeight - leftPlaceable.height) / 2)
            rightPlaceable.placeRelative(
                layoutWidth - rightPlaceable.width,
                (layoutHeight - rightPlaceable.height) / 2,
            )
        }
    }
}
