package dev.mirutime.uikit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

// Slider scale: lane, track thickness and thumb radius live in the enum so
// the compact sheet control and the plate strip are measured, not guessed.
// Standard is the settings control (48dp lane, 8dp track, 26dp knob);
// Compact is the same white knob in dense reader sheets (32dp lane, 4dp track,
// 16dp knob); Plate is the accent dot for the floating TTS strip (24dp lane,
// 2dp track, 4dp knob) — no white knob or shadow there, at 24dp they read as
// dirt, not as depth.
enum class MiruSliderScale(val lane: Dp, val track: Dp, val thumbRadius: Dp) {
    Standard(MiruSize.Touch, 8.dp, 13.dp),
    Compact(MiruSize.RowCompact, MiruSize.SliderTrackCompact, MiruSize.SliderThumbCompact / 2),
    Plate(MiruSize.Chip, MiruSpace.Xxs, MiruSpace.Xs),
}

// Compact groove and knob ring: onSurface at 0.55 composites to >=3.25:1 on
// every theme surface (worst Sepia) and >=4.1:1 on the photo sheet plate.
internal const val CompactSliderContrastAlpha = 0.55f

// MiruTime's slider: an 8dp pill track and a 26dp iOS/Telegram-style white
// knob with a soft shadow, inside the 48dp touch lane. The value label lives
// in the settings row (right side), never above the thumb.
@Composable
fun MiruSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    enabled: Boolean = true,
    contentDescription: String? = null,
    onValueChangeFinished: (() -> Unit)? = null,
    scale: MiruSliderScale = MiruSliderScale.Standard,
) {
    val extra = LocalMiruExtraColors.current
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnValueChangeFinished by rememberUpdatedState(onValueChangeFinished)
    // Mirrored in RTL: the value grows towards the start edge, so both the
    // gesture mapping and the filled part follow the reading direction.
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val density = LocalDensity.current
    val thumbRadius = with(density) { scale.thumbRadius.toPx() }
    val trackHeight = with(density) { scale.track.toPx() }
    val laneHeight = scale.lane
    val activeColor = if (enabled) extra.accent else extra.muted
    val compact = scale == MiruSliderScale.Compact
    val edgeColor = MaterialTheme.colorScheme.onSurface
    val trackColor =
        if (compact && enabled) edgeColor.copy(alpha = CompactSliderContrastAlpha)
        else extra.muted.copy(alpha = 0.20f)
    var dragValue by remember { mutableStateOf<Float?>(null) }

    fun valueAt(x: Float, width: Float): Float {
        val fraction = sliderFractionAt(x, width, thumbRadius, rtl)
        return snapToStep(
            value = valueRange.start + fraction * (valueRange.endInclusive - valueRange.start),
            range = valueRange,
            steps = steps,
        )
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(laneHeight)
            .semantics {
                if (!enabled) disabled()
                if (contentDescription != null) this.contentDescription = contentDescription
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = value.coerceIn(valueRange.start, valueRange.endInclusive),
                    range = valueRange,
                )
                setProgress { target ->
                    currentOnValueChange(
                        snapToStep(
                            value = target.coerceIn(valueRange.start, valueRange.endInclusive),
                            range = valueRange,
                            steps = steps,
                        ),
                    )
                    currentOnValueChangeFinished?.invoke()
                    true
                }
            }
            .pointerInput(valueRange, steps, enabled, rtl) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    // Never commit on touch-down. A tap must not move the
                    // thumb, and a scroll that starts on the 48dp lane must
                    // reach the parent untouched. The gesture turns into a
                    // slider drag only when horizontal movement crosses touch
                    // slop and is larger than the vertical movement; from that
                    // change on we consume, so the scroll never starts.
                    val slop = viewConfiguration.touchSlop
                    var start: PointerInputChange? = null
                    while (start == null) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                            ?: break
                        if (change.isConsumed) break
                        when (
                            sliderGesture(
                                dx = change.position.x - down.position.x,
                                dy = change.position.y - down.position.y,
                                slop = slop,
                            )
                        ) {
                            SliderGesture.Drag -> start = change
                            SliderGesture.Parent -> break
                            SliderGesture.Pending -> if (!change.pressed) {
                                // A tap (no slop crossed) sets the value
                                // under the finger; a scroll still goes to
                                // the parent untouched.
                                val dx = change.position.x - down.position.x
                                val dy = change.position.y - down.position.y
                                if (abs(dx) <= slop && abs(dy) <= slop) {
                                    val tapped = valueAt(
                                        down.position.x,
                                        size.width.toFloat(),
                                    )
                                    currentOnValueChange(tapped)
                                    currentOnValueChangeFinished?.invoke()
                                }
                                break
                            }
                        }
                    }
                    val first = start ?: return@awaitEachGesture
                    first.consume()
                    var active = valueAt(first.position.x, size.width.toFloat())
                    dragValue = active
                    currentOnValueChange(active)
                    try {
                        drag(down.id) { change ->
                            change.consume()
                            val next = valueAt(change.position.x, size.width.toFloat())
                            if (next != active) {
                                active = next
                                dragValue = next
                                currentOnValueChange(next)
                            }
                        }
                    } finally {
                        dragValue = null
                        currentOnValueChangeFinished?.invoke()
                    }
                }
            },
    ) {
        val trackLeft = thumbRadius
        val trackWidth = (size.width - thumbRadius * 2f).coerceAtLeast(0f)
        val centerY = size.height / 2f
        val trackTop = centerY - trackHeight / 2f
        val span = valueRange.endInclusive - valueRange.start
        val fraction = if (span == 0f) 0f else ((dragValue ?: value) - valueRange.start) / span
        val activeWidth = trackWidth * fraction.coerceIn(0f, 1f)

        drawRoundRect(
            color = trackColor,
            topLeft = Offset(trackLeft, trackTop),
            size = Size(trackWidth, trackHeight),
            cornerRadius = CornerRadius(trackHeight / 2f),
        )
        if (activeWidth > 0f) {
            drawRoundRect(
                color = activeColor,
                topLeft = Offset(if (rtl) trackLeft + trackWidth - activeWidth else trackLeft, trackTop),
                size = Size(activeWidth, trackHeight),
                cornerRadius = CornerRadius(trackHeight / 2f),
            )
        }
        val pressed = dragValue != null
        val radius = thumbRadius * if (pressed) 1.08f else 1f
        val thumbCenter = Offset(
            if (rtl) trackLeft + trackWidth - activeWidth else trackLeft + activeWidth,
            centerY,
        )
        if (scale == MiruSliderScale.Plate) {
            // A filled accent dot: at 24dp a white knob, a ring and a shadow
            // have no room to read as depth and just look dirty.
            drawCircle(color = activeColor, radius = radius, center = thumbCenter)
        } else {
            // iOS/Telegram knob: white circle, hairline ring and a soft drop
            // shadow, so it reads on both light and dark sheets.
            drawCircle(
                color = Color.Black.copy(alpha = 0.18f),
                radius = radius,
                center = Offset(thumbCenter.x, thumbCenter.y + 1.5.dp.toPx()),
            )
            drawCircle(
                color = if (enabled) Color.White else extra.muted.copy(alpha = 0.55f),
                radius = radius,
                center = thumbCenter,
            )
            drawCircle(
                color = if (compact && enabled) {
                    edgeColor.copy(alpha = CompactSliderContrastAlpha)
                } else {
                    extra.muted.copy(alpha = 0.28f)
                },
                radius = radius,
                center = thumbCenter,
                style = Stroke(width = 1.dp.toPx()),
            )
        }
    }
}

/**
 * What a touch that started on the slider lane should do, decided once per
 * movement: [Pending] until an axis crosses touch slop, [Drag] when the
 * movement is horizontal and dominates, [Parent] when it is vertical (or
 * diagonal with a vertical lead) and must be left to the scroll.
 */
internal enum class SliderGesture { Pending, Drag, Parent }

internal fun sliderGesture(dx: Float, dy: Float, slop: Float): SliderGesture = when {
    abs(dx) > slop && abs(dx) > abs(dy) -> SliderGesture.Drag
    abs(dx) > slop || abs(dy) > slop -> SliderGesture.Parent
    else -> SliderGesture.Pending
}

private fun snapToStep(
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
): Float {
    if (steps <= 0) return value.coerceIn(range.start, range.endInclusive)
    val intervals = steps + 1
    val stepSize = (range.endInclusive - range.start) / intervals
    if (stepSize <= 0f) return range.start
    val snapped = range.start + ((value - range.start) / stepSize).roundToInt() * stepSize
    return snapped.coerceIn(range.start, range.endInclusive)
}

/** Where a touch sits on the track, 0 at the start edge. Mirrored in RTL. */
internal fun sliderFractionAt(x: Float, width: Float, thumbRadius: Float, rtl: Boolean): Float {
    val position = if (rtl) width - x else x
    val usableWidth = (width - thumbRadius * 2f).coerceAtLeast(1f)
    return ((position - thumbRadius) / usableWidth).coerceIn(0f, 1f)
}
