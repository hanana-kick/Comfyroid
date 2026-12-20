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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.conflate

@Composable
internal fun AssetContent(file: ComfyImage, url: String, stamp: Long?, active: Boolean, zoom: ImageZoom) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when (file.kind) {
            AssetKind.Video, AssetKind.Audio -> Player(file, url, stamp, active, zoom)
            else -> PreviewContent(file, url, stamp, full = true) { result ->
                result.mesh?.let { MeshView(it) }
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
private fun MeshView(mesh: Mesh) {
    var translation by remember { mutableStateOf(Offset.Zero) }
    var angles by remember { mutableStateOf(Offset(0.48f, -0.25f)) }
    var scale by remember { mutableFloatStateOf(1f) }
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(mesh) {
        snapshotFlow { angles }.conflate().collect { a ->
            try {
                frame = withContext(Dispatchers.Default) { mesh.render(640, a.x, a.y).asImageBitmap() }
                failed = false
            } catch (_: IllegalArgumentException) {
                failed = true
            }
        }
    }
    Box(Modifier.fillMaxSize().clipToBounds().pointerInput(mesh) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            do {
                val event = awaitPointerEvent()
                val pan = event.calculatePan()
                if (event.changes.count { it.pressed } > 1) {
                    scale = (scale * event.calculateZoom()).coerceIn(0.4f, 5f)
                    translation = Offset(
                        (translation.x + pan.x).coerceIn(-size.width * 0.5f, size.width * 0.5f),
                        (translation.y + pan.y).coerceIn(-size.height * 0.5f, size.height * 0.5f),
                    )
                } else angles += pan * (5f / size.width)
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }, contentAlignment = Alignment.Center) {
        if (failed) Text(stringResource(R.string.asset_failed)) else frame?.let {
            Image(it, null, Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = translation.x; translationY = translation.y })
        } ?: CircularProgressIndicator()
        Text(stringResource(R.string.asset_mesh_hint), Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 112.dp),
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Player(file: ComfyImage, url: String, stamp: Long?, active: Boolean, zoom: ImageZoom) {
    val video = file.kind == AssetKind.Video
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
    var controls by remember { mutableStateOf(true) }
    LaunchedEffect(active) {
        if (!active && playing) {
            player.pause()
            playing = false
        }
    }
    LaunchedEffect(playing, seeking, controls) {
        if (!playing) controls = true
        else if (video && !seeking && controls) {
            delay(2600)
            controls = false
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
            Box(Modifier.fillMaxSize().imageGestures(zoom, onTap = { controls = !controls }) { controls = true }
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
            if (controls) button()
        } else {
            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(start = 24.dp, end = 24.dp, top = 80.dp, bottom = 260.dp),
                contentAlignment = Alignment.Center) {
                PreviewContent(file, url, stamp, full = true) { preview ->
                    preview.bitmap?.let {
                        Image(it.asImageBitmap(), file.filename, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    }
                    preview.peaks?.let { Waveform(it, Modifier.fillMaxWidth().height(160.dp)) }
                }
            }
        }
        if (controls) Column(
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 26.dp, end = 26.dp, bottom = 104.dp),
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
            if (!video) button()
        }
    }
}

private fun timeLabel(ms: Int) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)
