package dev.mirutime.uikit

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

// One threshold for every layout that switches to a stacked/dense variant.
const val LargeTextScale = 1.3f

// Scales the content of AppBottomSheet relative to the rest of the UI;
// 1f = as is. Provided by the app shell, consumed by the sheet.
val LocalMiruSubmenuScale = compositionLocalOf { 1f }

internal fun submenuDensity(base: Density, scale: Float): Density =
    Density(density = base.density * scale, fontScale = base.fontScale)

@Composable
fun isLargeText(): Boolean = LocalDensity.current.fontScale > LargeTextScale
