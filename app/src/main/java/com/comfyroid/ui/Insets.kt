package com.comfyroid.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Content padding that adds the navigation bar insets, so scrollable content can
 * draw edge-to-edge behind the bar while its last items remain reachable.
 */
@Composable
fun navigationBarsContentPadding(
    start: Dp = 16.dp,
    top: Dp = 16.dp,
    end: Dp = 16.dp,
    bottom: Dp = 16.dp,
): PaddingValues {
    val layoutDirection = LocalLayoutDirection.current
    val insets = WindowInsets.navigationBars.asPaddingValues()
    return PaddingValues(
        start = start + insets.calculateStartPadding(layoutDirection),
        top = top,
        end = end + insets.calculateEndPadding(layoutDirection),
        bottom = bottom + insets.calculateBottomPadding(),
    )
}
