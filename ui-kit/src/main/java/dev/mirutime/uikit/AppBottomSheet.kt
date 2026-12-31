package dev.mirutime.uikit

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

// Bottom-sheet standard: content-driven height capped at 70%
// of the bounded modal window (including IME resizing), title plus a
// line saying what the menu is for, collapsible sections that all scroll,
// one or two bottom buttons (Close and Done) raised above gesture nav.
// Tablet: the sheet surface itself is capped at 600dp wide and centred, so
// callers never add their own width rules.
// The native handle remains outside caller content. Margins and handle count
// toward the cap; navigation insets are owned by the footer INSIDE this budget.
internal fun sheetContentMaxHeight(
    availableHeight: Dp,
    dragHandleHeight: Dp,
    maxHeightFraction: Float,
): Dp {
    val overhead = dragHandleHeight + MiruSpace.M
    return ((availableHeight + overhead) * maxHeightFraction.coerceAtMost(MiruSize.SheetMaxFraction) - overhead)
        .coerceAtLeast(0.dp)
}

// How often the sheet re-checks that it is still expanded; only a broken
// material3 anchor drop can hide it without a dismiss request.
private const val SheetExpandGuardIntervalMs = 100L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppBottomSheet(
    title: String,
    description: String,
    onClose: () -> Unit,
    // A hide attempt (Back, scrim, swipe): return true when the caller closed
    // an inner mode and the sheet must stay open.
    onDismissAttempt: (() -> Boolean)? = null,
    modifier: Modifier = Modifier,
    doneLabel: String? = null,
    onDone: (() -> Unit)? = null,
    doneEnabled: Boolean = true,
    // The caller's write is still running: Done shows a spinner next to its
    // label instead of looking like an unresponsive disabled button.
    doneBusy: Boolean = false,
    // A running write also owns the footer Close: it must not cancel the work
    // the spinner is showing. Back/scrim/swipe are covered by onDismissAttempt.
    closeEnabled: Boolean = true,
    // Dismiss wording: "Close" for browsing sheets, "Cancel" where the sheet
    // is a decision (destructive confirms) so declining reads as declining.
    closeLabel: String? = null,
    // Danger confirms (delete flows) paint the filled button error-red.
    // Restrained destructive actions: one red button per sheet max.
    doneDanger: Boolean = false,
    // Content-driven sheets cap at 70%; a caller can ask for less, never more.
    maxHeightFraction: Float = MiruSize.SheetMaxFraction,
    // Content that must not scroll away: a running operation, the picked item
    // or its error stays under the title while the list below scrolls.
    stickyHeader: (@Composable ColumnScope.() -> Unit)? = null,
    // Optional top-right action in the title row (e.g. Reset). Sits on the
    // same baseline as the title with one spacing step from the edge.
    headerAction: (@Composable () -> Unit)? = null,
    // A list container (LazyColumn) owns its scrolling: the default
    // verticalScroll wrapper would measure it with infinite height.
    contentScrollable: Boolean = true,
    // Compact action panels (source/login, download) drop the drag handle and
    // tighten the header. Forms keep the handle and their opaque fields.
    compact: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val submenuScale = LocalMiruSubmenuScale.current
    val sheetDensity = remember(density, submenuScale) { submenuDensity(density, submenuScale) }
    var dragHandleHeightPx by remember(density, compact) {
        mutableIntStateOf(if (compact) 0 else with(density) { MiruSize.SheetHandleBox.roundToPx() })
    }
    // Floating-sheet standard: 8dp margins on the sides and bottom so every
    // corner shows the sheet radius (top AND bottom) and the footer always
    // clears gesture nav. Width is capped inside the component: phones keep
    // the full width, tablets get a 600dp sheet centred on the screen.
    val currentDismissAttempt by rememberUpdatedState(onDismissAttempt)
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true) { value ->
        value != SheetValue.Hidden || currentDismissAttempt?.invoke() != true
    }
    var dismissRequested by remember { mutableStateOf(false) }
    // M3 forces a shown sheet back to Hidden when a transient zero-height
    // measure drops the Expanded anchor, and never re-shows. The dialog stays
    // alive, invisible, full-screen and swallows every tap (verified on an
    // emulator: show() -> target Expanded -> Hidden with no user action).
    // Keep the sheet expanded while the caller still wants it; a real dismiss
    // goes through onDismissRequest, which sets the flag first.
    LaunchedEffect(sheetState) {
        repeat(4) { withFrameNanos { } }
        while (!dismissRequested) {
            if (sheetState.currentValue == SheetValue.Hidden && !sheetState.isAnimationRunning) {
                try {
                    sheetState.show()
                } catch (cancelled: CancellationException) {
                    // Only the effect's own cancellation ends the guard; losing the
                    // show animation to a gesture is retried on the next tick.
                    currentCoroutineContext().ensureActive()
                }
            }
            delay(SheetExpandGuardIntervalMs)
        }
    }
    ModalBottomSheet(
        onDismissRequest = {
            // Back still reaches this callback after a vetoed hide (the caller
            // closed an inner mode instead): the sheet is visible, keep it.
            if (sheetState.currentValue == SheetValue.Hidden) {
                dismissRequested = true
                onClose()
            }
        },
        modifier = modifier
            .widthIn(max = MiruSize.ContentMaxWidth)
            .padding(start = MiruSpace.S, end = MiruSpace.S, bottom = MiruSpace.S),
        sheetState = sheetState,
        sheetMaxWidth = MiruSize.ContentMaxWidth,
        shape = RoundedCornerShape(MiruRadius.Sheet),
        containerColor = miruCardSurface(),
        // miruCardSurface() is not a scheme role on the photo theme (alpha
        // < 1), so contentColorFor() would return Unspecified and every
        // colourless Text in the sheet would fall back to black. Pin the
        // plate ink explicitly: one owner for every sheet.
        contentColor = MaterialTheme.colorScheme.onSurface,
        // Compact handle: the sheet still drags natively, but the header spends
        // 24dp instead of the 48dp native handle. Its measured height feeds the
        // seventy-percent budget like before. Compact panels have no handle.
        dragHandle = if (compact) {
            null
        } else {
            {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(MiruSize.SheetHandleBox)
                        .onSizeChanged { dragHandleHeightPx = it.height },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(MiruSize.SheetHandleWidth)
                            .height(MiruSize.SheetHandleHeight)
                            .clip(RoundedCornerShape(MiruSize.SheetHandleHeight / 2f))
                            .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)),
                    )
                }
            }
        },
        // IME inset is applied inside the dialog content below; navigation
        // padding moves inside our footer so it cannot sit outside the cap.
        contentWindowInsets = { WindowInsets(0) },
        // User rule: scrims stay semi-transparent (content shows through),
        // pinned explicitly instead of relying on the M3 default.
        scrimColor = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.32f),
    ) {
        CompositionLocalProvider(
            LocalDensity provides sheetDensity,
            // Nested sheets inherit the already scaled density; resetting the
            // scale keeps it from multiplying twice.
            LocalMiruSubmenuScale provides 1f,
        ) {
            BoxWithConstraints(
                Modifier
                    .fillMaxWidth()
                    // Insets must be applied inside the dialog content; on the
                    // ModalBottomSheet window the IME inset is not delivered.
                    .imePadding(),
            ) {
                val contentMaxHeight = sheetContentMaxHeight(
                    availableHeight = maxHeight,
                    dragHandleHeight = with(LocalDensity.current) { dragHandleHeightPx.toDp() },
                    maxHeightFraction = maxHeightFraction,
                )
                val hPad = MiruPad.PanelEdge
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = contentMaxHeight),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = if (compact) MiruSpace.M else 0.dp)
                            .padding(horizontal = hPad),
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        headerAction?.let {
                            Spacer(modifier = Modifier.width(MiruSpace.S))
                            it()
                        }
                    }
                    if (description.isNotBlank()) {
                        Spacer(modifier = Modifier.height(MiruSpace.Xxs))
                        Text(
                            text = description,
                            style = MaterialTheme.typography.bodySmall,
                            color = LocalMiruExtraColors.current.muted,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = hPad),
                        )
                    }
                    Spacer(modifier = Modifier.height(MiruSpace.S))
                    if (stickyHeader != null) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = hPad),
                        ) {
                            stickyHeader()
                        }
                    }
                    if (contentScrollable) {
                        val scroll = rememberScrollState()
                        val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                        // The thumb lives in the sheet's side gutter, outside the
                        // content padding, so it never paints over rows or text and
                        // never competes with the fade at the content edges.
                        Box(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = hPad)
                                    .fadeScrollEdges(scroll, miruCardSurface())
                                    .verticalScroll(scroll),
                            ) {
                                content()
                            }
                            Box(
                                modifier = Modifier
                                    .matchParentSize()
                                    .sheetScrollIndicator(
                                        scroll = scroll,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.28f),
                                        isRtl = isRtl,
                                    ),
                            )
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(horizontal = hPad),
                        ) {
                            content()
                        }
                    }
                    // Paired actions share the tallest height: MiruButton paints
                    // Secondary at 40dp and Primary at 48dp, and at large text a
                    // label that wraps would otherwise leave two different heights
                    // side by side (tops align, bottoms diverge). A lone Close
                    // keeps its own size. IntrinsicSize.Min sizes the row to the
                    // taller button, fillMaxHeight stretches the other to match.
                    val paired = doneLabel != null && onDone != null
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (paired) Modifier.height(IntrinsicSize.Min) else Modifier)
                            .padding(horizontal = hPad)
                            .padding(top = MiruPad.FooterV)
                            .windowInsetsPadding(WindowInsets.navigationBars)
                            .padding(bottom = MiruPad.FooterV),
                        horizontalArrangement = Arrangement.spacedBy(MiruSpace.S),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val actionModifier = Modifier
                            .weight(1f)
                            .then(
                                if (paired) {
                                    Modifier
                                        .defaultMinSize(minHeight = MiruSize.ButtonPrimary)
                                        .fillMaxHeight()
                                } else {
                                    Modifier
                                },
                            )
                        // Visible secondary Close/Cancel; operation busy and enabled stay independent.
                        MiruButton(
                            onClick = onClose,
                            enabled = closeEnabled,
                            modifier = actionModifier,
                            style = MiruButtonStyle.Secondary,
                        ) {
                            Text(text = closeLabel ?: stringResource(R.string.lib_close))
                        }
                        if (doneLabel != null && onDone != null) {
                            MiruButton(
                                onClick = onDone,
                                enabled = doneEnabled,
                                busy = doneBusy,
                                modifier = actionModifier,
                                style = if (doneDanger) MiruButtonStyle.Destructive else MiruButtonStyle.Primary,
                            ) {
                                Text(text = doneLabel)
                            }
                        }
                    }
                }
            }
        }
    }
}

// One collapsible section inside a sheet. Collapsed by default: a sheet opens
// as a short index of sections, and only the section the user picks grows.
// Opening also scrolls that section to the top of the sheet, so the user never
// has to hunt for it after tapping.
// A sheet whose only section would just hide its own content passes
// collapsible = false: the content shows at once, with no header or chevron
// (the sheet title already names it).
@Composable
fun SheetSection(
    title: String,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = false,
    // Short current value shown while collapsed (e.g. "1.25×"), so a closed
    // section still answers "what is it set to?".
    summary: String? = null,
    // Plugin-declared labels already carry their own casing; uppercasing a
    // sentence-length label turns it into a shouting wall, so those sections
    // keep the text as authored while app-owned headers stay small caps.
    preserveCase: Boolean = false,
    expanded: Boolean? = null,
    onExpandedChange: ((Boolean) -> Unit)? = null,
    collapsible: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!collapsible) {
        Column(modifier = modifier.fillMaxWidth()) { content() }
        return
    }
    CollapsibleSheetSection(
        title = title,
        modifier = modifier,
        initiallyExpanded = initiallyExpanded,
        summary = summary,
        preserveCase = preserveCase,
        expanded = expanded,
        onExpandedChange = onExpandedChange,
        content = content,
    )
}

@Composable
private fun CollapsibleSheetSection(
    title: String,
    modifier: Modifier,
    initiallyExpanded: Boolean,
    summary: String?,
    preserveCase: Boolean,
    expanded: Boolean?,
    onExpandedChange: ((Boolean) -> Unit)?,
    content: @Composable ColumnScope.() -> Unit,
) {
    var internalExpanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    val isExpanded = expanded ?: internalExpanded
    val requester = remember { BringIntoViewRequester() }
    val chevron by animateFloatAsState(
        targetValue = if (isExpanded) 180f else 0f,
        animationSpec = tween(180),
        label = "sheet-section-chevron",
    )
    // Let the expanding body be laid out before scrolling to the section.
    LaunchedEffect(isExpanded) {
        if (!isExpanded) return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        try {
            requester.bringIntoView()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalStateException) {
            // The section left composition mid-animation; nothing to scroll.
        }
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .bringIntoViewRequester(requester),
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    val next = !isExpanded
                    if (onExpandedChange != null) {
                        onExpandedChange(next)
                    } else {
                        internalExpanded = next
                    }
                }
                .heightIn(min = MiruSize.Touch)
                .padding(vertical = MiruSpace.S),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MiruPickerHeader(
                text = title,
                preserveCase = preserveCase,
                modifier = Modifier.weight(1f),
            )
            if (!summary.isNullOrBlank()) {
                // Weighted slot, end-aligned: a long value (a preset's text
                // filter runs to hundreds of characters) is measured in the
                // weighted pass with its share, so it can never starve the
                // title to a zero-width column, and it still sits next to the
                // chevron instead of drifting to the middle.
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = MiruSpace.S),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalMiruExtraColors.current.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                imageVector = Icons.Filled.ExpandMore,
                contentDescription = null,
                tint = LocalMiruExtraColors.current.muted,
                modifier = Modifier
                    .padding(start = MiruSpace.Xs)
                    .size(MiruSize.Icon)
                    .rotate(chevron),
            )
        }
        AnimatedVisibility(
            visible = isExpanded,
            enter = fadeIn(tween(160)) + expandVertically(tween(180)),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(160)),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) { content() }
        }
    }
}

// A thin thumb in the sheet's side gutter tells the user there is more below:
// a sheet whose content ends mid-row looks finished, so the affordance must be
// visible without scrolling first. It tracks [scroll] directly in the draw
// phase, so it never recomposes the sheet content; nothing is drawn when the
// content fits.
private fun Modifier.sheetScrollIndicator(
    scroll: ScrollState,
    color: Color,
    isRtl: Boolean,
): Modifier =
    drawWithContent {
        drawContent()
        if (scroll.maxValue <= 0) return@drawWithContent
        val width = MiruSpace.Xs.toPx()
        val track = size.height
        val content = track + scroll.maxValue
        val thumb = (track * (track / content))
            .coerceIn(MiruSpace.Xl.toPx(), track)
        val travel = track - thumb
        val top = travel * (scroll.value.toFloat() / scroll.maxValue)
        drawRoundRect(
            color = color,
            topLeft = Offset(
                if (isRtl) MiruSpace.Xxs.toPx() else size.width - width - MiruSpace.Xxs.toPx(),
                top,
            ),
            size = Size(width, thumb),
            cornerRadius = CornerRadius(width / 2f),
        )
    }

// Content scrolls under the sheet title and into the footer; short fades on
// both edges hide the hard cut of a row crossing the viewport (a sliced line
// of glyphs reads as broken layout, not as "more content"). Each fade only
// grows while there is content left in that direction, so scrolled to an edge
// nothing stays dimmed. The fade paints the sheet surface colour over the
// content (vertical alpha) instead of erasing the layer, so a sheet stacked
// above another one never shows what is underneath it through the gradient.
private fun Modifier.fadeScrollEdges(scroll: ScrollState, surface: Color): Modifier = drawWithContent {
    drawContent()
    val fadeHeight = MiruSpace.Xl.toPx()
    if (scroll.value > 0) {
        val visibleFade = (fadeHeight * (scroll.value / fadeHeight)).coerceAtMost(fadeHeight)
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(surface, surface.copy(alpha = 0f)),
                startY = 0f,
                endY = visibleFade,
            ),
            size = Size(size.width, visibleFade),
        )
    }
    val remaining = scroll.maxValue - scroll.value
    if (remaining > 0) {
        val visibleFade = (fadeHeight * (remaining / fadeHeight)).coerceAtMost(fadeHeight)
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(surface.copy(alpha = 0f), surface),
                startY = size.height - visibleFade,
                endY = size.height,
            ),
            topLeft = Offset(0f, size.height - visibleFade),
            size = Size(size.width, visibleFade),
        )
    }
}
