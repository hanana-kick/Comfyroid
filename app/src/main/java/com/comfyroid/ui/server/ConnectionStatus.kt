package com.comfyroid.ui.server

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.comfyroid.R

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ConnectionStatus(connected: Boolean) {
    val visible = remember { MutableTransitionState(false) }
    visible.targetState = !connected

    // Keep the pivot fixed and leave the adjacent app bar actions in place.
    Box(
        modifier = Modifier.padding(end = 10.dp).size(44.dp),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedVisibility(
            visibleState = visible,
            enter = scaleIn(
                animationSpec = tween(240, delayMillis = 80),
                transformOrigin = TransformOrigin.Center,
            ),
            exit = scaleOut(
                animationSpec = tween(190),
                transformOrigin = TransformOrigin.Center,
            ),
        ) {
            val label = stringResource(R.string.connection_start)
            LoadingIndicator(
                modifier = Modifier.size(38.dp).semantics { contentDescription = label },
                polygons = listOf(
                    MaterialShapes.Cookie9Sided, MaterialShapes.Pill, MaterialShapes.Sunny,
                    MaterialShapes.Oval, MaterialShapes.SoftBurst,
                ),
            )
        }
    }
}
