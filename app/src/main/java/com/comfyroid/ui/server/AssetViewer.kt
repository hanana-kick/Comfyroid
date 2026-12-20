package com.comfyroid.ui.server

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.comfyroid.R
import com.comfyroid.data.comfy.*
import kotlinx.coroutines.*
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.gestures.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
import kotlin.math.sqrt
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.conflate

@Composable
internal fun AssetContent(file: ComfyImage, url: String, stamp: Long?, active: Boolean, zoom: ImageZoom,
    controls: Boolean, toggle: () -> Unit, info: () -> Unit,
) {
    Box(Modifier.fillMaxSize().pointerInput(file) { detectTapGestures { toggle() } }, contentAlignment = Alignment.Center) {
        when (file.kind) {
            AssetKind.Video, AssetKind.Audio -> Player(file, url, stamp, active, zoom, controls, toggle, info)
            else -> PreviewContent(file, url, stamp, full = true) { result ->
                result.mesh?.let { MeshView(it, controls, toggle) }
                result.text?.let { text ->
                    val blocks = remember(text) { text.chunked(8192) }
                    SelectionContainer {
                        androidx.compose.foundation.lazy.LazyColumn(
                            Modifier.fillMaxSize().safeDrawingPadding(),
                            contentPadding = PaddingValues(start = 22.dp, end = 22.dp, top = 80.dp, bottom = 124.dp),
                        ) {
                            items(blocks.size) { index ->
                                Text(blocks[index], fontFamily = FontFamily.Monospace, color = Color.White,
                                    style = MaterialTheme.typography.bodyLarge)
                            }
                            if (result.truncated) item { Text(stringResource(R.string.asset_truncated)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MeshView(mesh: Mesh, controls: Boolean, toggle: () -> Unit) {
    var camera by remember(mesh) { mutableStateOf(MeshCamera()) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(mesh, viewport) {
        if (viewport == IntSize.Zero) return@LaunchedEffect
        // Cap software rasterization work, preserving the entire screen's aspect ratio.
        val ratio = sqrt(900_000f / viewport.width / viewport.height).coerceAtMost(1f)
        val width = (viewport.width * ratio).roundToInt().coerceAtLeast(1)
        val height = (viewport.height * ratio).roundToInt().coerceAtLeast(1)
        snapshotFlow { camera }.conflate().collect { pose ->
            try {
                frame = withContext(Dispatchers.Default) { mesh.render(width, height, pose).asImageBitmap() }
                failed = false
            } catch (_: IllegalArgumentException) {
                failed = true
            }
        }
    }
    Box(Modifier.fillMaxSize().onSizeChanged { viewport = it }.pointerInput(mesh) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var tap = true
            var multiTouch = false
            do {
                val event = awaitPointerEvent()
                val first = event.changes.first()
                if (event.changes.size > 1 || (first.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                    first.uptimeMillis - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis) tap = false
                val pan = event.calculatePan()
                if (event.changes.count { it.pressed } > 1) {
                    multiTouch = true
                    val edge = minOf(size.width, size.height).toFloat()
                    val zoom = (camera.zoom * event.calculateZoom()).coerceIn(0.4f, 5f)
                    val centroid = event.calculateCentroid(useCurrent = false)
                    val focus = if (centroid.isSpecified) centroid - Offset(size.width / 2f, size.height / 2f) else Offset.Zero
                    val factor = zoom / camera.zoom
                    camera = camera.copy(
                        zoom = zoom,
                        panX = (camera.panX * factor + (pan.x + focus.x * (1f - factor)) / edge)
                            .coerceIn(-size.width / (2f * edge), size.width / (2f * edge)),
                        panY = (camera.panY * factor + (pan.y + focus.y * (1f - factor)) / edge)
                            .coerceIn(-size.height / (2f * edge), size.height / (2f * edge)),
                    )
                } else if (!tap && !multiTouch) {
                    camera = camera.copy(yaw = camera.yaw + pan.x * 5f / size.width,
                        pitch = camera.pitch + pan.y * 5f / size.width)
                }
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
            if (tap) toggle()
        }
    }, contentAlignment = Alignment.Center) {
        if (failed) Text(stringResource(R.string.asset_failed)) else frame?.let {
            Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        } ?: CircularProgressIndicator()
        AnimatedVisibility(controls, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 112.dp),
            enter = fadeIn(), exit = fadeOut()) {
            Text(stringResource(R.string.asset_mesh_hint), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Player(file: ComfyImage, url: String, stamp: Long?, active: Boolean, zoom: ImageZoom,
    controls: Boolean, toggle: () -> Unit, info: () -> Unit,
) {
    val video = file.kind == AssetKind.Video
    val song = file.extension == "song"
    var showLyrics by remember(url, stamp) { mutableStateOf(song) }
    val lyrics by produceState<String?>(null, url, stamp, active) {
        if (song && active) {
            value = try {
                AssetPreview.lyrics(url)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ""
            }
        }
    }
    val player = remember(url) { MediaPlayer() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var ready by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var duration by remember { mutableIntStateOf(0) }
    var position by remember { mutableIntStateOf(0) }
    var seeking by remember { mutableStateOf(false) }
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    var started by remember { mutableStateOf(false) }
    LaunchedEffect(active) {
        if (!active && playing) {
            player.pause()
            playing = false
        }
    }
    DisposableEffect(player, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE && playing) {
                player.pause()
                playing = false
            }
        }
        lifecycle.addObserver(observer)
        player.setOnPreparedListener {
            duration = it.duration.coerceAtLeast(1)
            ready = true
        }
        player.setOnVideoSizeChangedListener { _, w, h -> if (w > 0 && h > 0) aspect = w.toFloat() / h }
        player.setOnCompletionListener { playing = false; position = duration }
        player.setOnErrorListener { _, _, _ -> playing = false; failed = true; true }
        try {
            player.setDataSource(url)
            player.prepareAsync()
        } catch (_: Exception) {
            failed = true
        }
        onDispose {
            lifecycle.removeObserver(observer)
            player.release()
        }
    }
    LaunchedEffect(playing) {
        while (playing) {
            if (!seeking) position = player.currentPosition
            delay(200)
        }
    }
    if (failed) {
        Text(stringResource(R.string.asset_failed))
        return
    }
    val button = @Composable {
        if (!ready) CircularProgressIndicator(color = Color.White)
        else FilledIconButton({
            if (playing) player.pause() else {
                if (position >= duration) player.seekTo(0)
                player.start()
                started = true
            }
            playing = !playing
        }, Modifier.size(64.dp), enabled = active,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = if (video) Color.Black.copy(alpha = 0.6f) else Color.White,
                contentColor = if (video) Color.White else Color.Black,
            )) {
            if (playing) Icon(painterResource(R.drawable.ic_asset_pause), stringResource(R.string.asset_pause))
            else Icon(Icons.Default.PlayArrow, stringResource(R.string.asset_play), Modifier.size(36.dp))
        }
    }
    Box(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
        if (video) {
            Box(Modifier.fillMaxSize().imageGestures(zoom, toggle, info)
                .graphicsLayer {
                    scaleX = zoom.scale
                    scaleY = zoom.scale
                    translationX = zoom.offset.x
                    translationY = zoom.offset.y
                    transformOrigin = TransformOrigin(0f, 0f)
                }, contentAlignment = Alignment.Center) {
                AndroidView(factory = { context ->
                    TextureView(context).apply {
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) {
                                val surface = Surface(t)
                                try { player.setSurface(surface) } finally { surface.release() }
                            }
                            override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) = Unit
                            override fun onSurfaceTextureUpdated(t: SurfaceTexture) = Unit
                            override fun onSurfaceTextureDestroyed(t: SurfaceTexture) = true
                        }
                    }
                }, modifier = Modifier.aspectRatio(aspect))
                if (!started) PreviewContent(file, url, stamp) { preview ->
                    preview.bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                }
            }
            AnimatedVisibility(controls, enter = fadeIn(), exit = fadeOut()) { button() }
        } else {
            val reveal by animateFloatAsState(
                targetValue = if (controls) 1f else 0f,
                animationSpec = tween(280),
                label = "Audio artwork position",
            )
            val insets = WindowInsets.safeDrawing.asPaddingValues()
            val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
            Box(
                Modifier.fillMaxSize().padding(
                    start = (24.dp + insets.calculateStartPadding(direction)) * reveal,
                    end = (24.dp + insets.calculateEndPadding(direction)) * reveal,
                    top = (80.dp + insets.calculateTopPadding()) * reveal,
                    bottom = (260.dp + insets.calculateBottomPadding()) * reveal,
                ),
                contentAlignment = Alignment.Center,
            ) {
                if (showLyrics && !lyrics.isNullOrBlank()) {
                    SelectionContainer {
                        Text(lyrics.orEmpty(), Modifier.verticalScroll(rememberScrollState()),
                            color = Color.White, style = MaterialTheme.typography.bodyLarge)
                    }
                } else PreviewContent(file, url, stamp, full = true) { preview ->
                    preview.bitmap?.let {
                        Image(it.asImageBitmap(), file.filename, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    }
                    preview.peaks?.let { Waveform(it, Modifier.fillMaxWidth().height(160.dp)) }
                }
            }
        }
        AnimatedVisibility(controls, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
            Column(
                Modifier.navigationBarsPadding().padding(start = 26.dp, end = 26.dp, bottom = 104.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Slider(value = position.toFloat().coerceIn(0f, duration.toFloat()), enabled = ready && active,
                    colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.White,
                        inactiveTrackColor = Color.DarkGray),
                    onValueChange = { seeking = true; position = it.toInt() },
                    onValueChangeFinished = { player.seekTo(position); seeking = false; started = true },
                    valueRange = 0f..duration.coerceAtLeast(1).toFloat())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(timeLabel(position))
                    Text(timeLabel(duration))
                }
                if (!video) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    button()
                    if (!lyrics.isNullOrBlank()) TextButton(
                        onClick = { showLyrics = !showLyrics }, modifier = Modifier.align(Alignment.CenterEnd)
                    ) {
                        Text(stringResource(if (showLyrics) R.string.song_cover else R.string.song_lyrics),
                            color = Color.White)
                    }
                }
            }
        }
    }
}

private fun timeLabel(ms: Int) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)
