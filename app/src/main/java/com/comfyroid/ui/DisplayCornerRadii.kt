package com.comfyroid.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.RoundedCornerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

data class DisplayCornerRadii(
    val topStart: Dp,
    val topEnd: Dp,
    val bottomEnd: Dp,
    val bottomStart: Dp,
) {
    fun shape(additionalRadius: Dp = 0.dp): RoundedCornerShape = RoundedCornerShape(
        topStart = topStart + additionalRadius,
        topEnd = topEnd + additionalRadius,
        bottomEnd = bottomEnd + additionalRadius,
        bottomStart = bottomStart + additionalRadius,
    )

    companion object {
        val Fallback = DisplayCornerRadii(
            topStart = 32.dp,
            topEnd = 32.dp,
            bottomEnd = 32.dp,
            bottomStart = 32.dp,
        )
    }
}

@Composable
fun rememberDisplayCornerRadii(): DisplayCornerRadii {
    val view = LocalView.current
    val density = LocalDensity.current
    var radii by remember { mutableStateOf(DisplayCornerRadii.Fallback) }

    LaunchedEffect(view) {
        withFrameNanos { }
        val insets = ViewCompat.getRootWindowInsets(view)
        if (insets != null) {
            radii = with(density) {
                DisplayCornerRadii(
                    topStart = insets.roundedCornerRadius(RoundedCornerCompat.POSITION_TOP_LEFT).toDp(),
                    topEnd = insets.roundedCornerRadius(RoundedCornerCompat.POSITION_TOP_RIGHT).toDp(),
                    bottomEnd = insets.roundedCornerRadius(RoundedCornerCompat.POSITION_BOTTOM_RIGHT).toDp(),
                    bottomStart = insets.roundedCornerRadius(RoundedCornerCompat.POSITION_BOTTOM_LEFT).toDp(),
                )
            }
        }
    }

    return radii
}

private fun WindowInsetsCompat.roundedCornerRadius(position: Int): Float =
    getRoundedCorner(position)?.radius?.toFloat() ?: 0f
