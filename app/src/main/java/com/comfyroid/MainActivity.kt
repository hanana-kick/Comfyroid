package com.comfyroid

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.comfyroid.data.Server
import com.comfyroid.ui.home.HomeScreen
import com.comfyroid.ui.home.HomeViewModel
import com.comfyroid.ui.rememberDisplayCornerRadii
import com.comfyroid.ui.server.ServerScreen
import com.comfyroid.ui.theme.ComfyroidTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ComfyroidTheme {
                ComfyroidRoot()
            }
        }
    }
}

private const val BackGestureTravelFraction = 0.5f
private const val ForegroundScaleReduction = 0.08f
private const val BackgroundStartScale = 0.96f

@Composable
private fun ComfyroidRoot() {
    val viewModel: HomeViewModel = viewModel()
    val servers by viewModel.servers.collectAsStateWithLifecycle()
    var selectedServerId by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedServer = servers.find { it.id == selectedServerId }

    // 0f = detail fully visible, 1f = back to the list.
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var widthPx by remember { mutableFloatStateOf(1f) }
    val displayCornerRadii = rememberDisplayCornerRadii()
    val backGestureCornerExpansion = 24.dp

    val navigationMotion = remember {
        spring<Float>(dampingRatio = 0.66f, stiffness = 300f, visibilityThreshold = 0.0005f)
    }
    val cancelledBackMotion = remember {
        spring<Float>(dampingRatio = 0.85f, stiffness = 220f, visibilityThreshold = 0.001f)
    }

    LaunchedEffect(servers, selectedServerId) {
        if (selectedServerId != null && selectedServer == null) {
            selectedServerId = null
        }
    }

    fun openServer(server: Server) {
        scope.launch {
            progress.snapTo(1f)
            selectedServerId = server.id
            progress.animateTo(0f, navigationMotion)
        }
    }

    fun closeServer() {
        scope.launch {
            progress.animateTo(1f, navigationMotion)
            selectedServerId = null
            progress.snapTo(0f)
        }
    }

    PredictiveBackHandler(enabled = selectedServer != null) { events ->
        try {
            events.collect { event ->
                progress.snapTo(event.progress * BackGestureTravelFraction)
            }
            progress.animateTo(1f, navigationMotion)
            selectedServerId = null
            progress.snapTo(0f)
        } catch (cancellation: CancellationException) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                progress.animateTo(0f, cancelledBackMotion)
            }
            throw cancellation
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { widthPx = it.width.toFloat() },
    ) {
        HomeScreen(
            servers = servers,
            onOpenServer = ::openServer,
            onSaveServer = viewModel::save,
            onDeleteServer = viewModel::delete,
            modifier = Modifier.graphicsLayer {
                if (selectedServer != null) {
                    translationX = -widthPx * (1f - progress.value)
                    val scale = BackgroundStartScale + (1f - BackgroundStartScale) * progress.value
                    scaleX = scale
                    scaleY = scale
                }
            },
        )

        selectedServer?.let { server ->
            ServerScreen(
                server = server,
                onBack = ::closeServer,
                modifier = Modifier.graphicsLayer {
                    translationX = widthPx * progress.value
                    val scale = 1f - ForegroundScaleReduction * progress.value
                    scaleX = scale
                    scaleY = scale
                    val cornerProgress = (progress.value / BackGestureTravelFraction).coerceIn(0f, 1f)
                    shape = displayCornerRadii.shape(
                        additionalRadius = backGestureCornerExpansion * cornerProgress,
                    )
                    clip = true
                },
            )
        }
    }
}
