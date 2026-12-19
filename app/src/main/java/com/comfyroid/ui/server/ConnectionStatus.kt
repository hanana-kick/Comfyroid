package com.comfyroid.ui.server

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.comfyroid.R

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ConnectionStatus(state: ServerUiState) {
    // Polling is a working connection too. Background refreshes must not flash the loader.
    val connected = state.socketConnected || (state.lastUpdated != null && state.error == null)
    val connecting = !connected && (state.isLoading || state.isRefreshing)
    val label = stringResource(
        when {
            connected -> R.string.connection_online
            connecting -> R.string.connection_start
            else -> R.string.connection_offline
        },
    )
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = Modifier.padding(end = 10.dp).size(44.dp).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (connecting) {
            LoadingIndicator(
                modifier = Modifier.size(38.dp),
                polygons = listOf(
                    MaterialShapes.Cookie9Sided, MaterialShapes.Pill, MaterialShapes.Sunny,
                    MaterialShapes.Oval, MaterialShapes.SoftBurst,
                ),
            )
        } else {
            val lift = if (connected) {
                rememberInfiniteTransition(label = "Connection").animateFloat(
                    initialValue = -2.5f,
                    targetValue = 2.5f,
                    animationSpec = infiniteRepeatable(tween(1150), RepeatMode.Reverse),
                    label = "Float",
                )
            } else null
            val tint = if (connected) scheme.onPrimaryContainer else scheme.onErrorContainer
            val container = if (connected) scheme.primaryContainer else scheme.errorContainer
            Canvas(
                Modifier.size(34.dp)
                    .graphicsLayer { translationY = (lift?.value ?: 0f).dp.toPx() }
                    .background(container, MaterialShapes.Cookie9Sided.toShape()),
            ) {
                rotate(-42f) {
                    val stroke = Stroke(2.1.dp.toPx(), cap = StrokeCap.Round)
                    val r = 4.dp.toPx()
                    val gap = if (connected) 1.dp.toPx() else 3.dp.toPx()
                    val arcSize = Size(2 * r, 2 * r)
                    drawArc(tint, 60f, 240f, false, center - Offset(2 * r + gap, r), arcSize, style = stroke)
                    drawArc(tint, 240f, 240f, false, center + Offset(gap, -r), arcSize, style = stroke)
                    if (connected) {
                        drawLine(tint, center - Offset(r, 0f), center + Offset(r, 0f), stroke.width, StrokeCap.Round)
                    }
                }
            }
        }
    }
}
