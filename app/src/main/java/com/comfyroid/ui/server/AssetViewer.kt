package com.comfyroid.ui.server

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.comfyroid.R
import com.comfyroid.data.comfy.*
import kotlinx.coroutines.*
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.conflate

@Composable
internal fun AssetViewer(file: ComfyImage, url: String, stamp: Long?, close: () -> Unit) {
    val context = LocalContext.current
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        val lightBackground = MaterialTheme.colorScheme.surface.luminance() > 0.5f
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = lightBackground
            }
        }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(close) { Icon(Icons.Default.Close, stringResource(R.string.close)) }
                    Text(file.filename, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    IconButton({
                        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension) ?: "*/*"
                        try {
                            context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(url.toUri(), mime))
                        } catch (_: android.content.ActivityNotFoundException) {
                            android.widget.Toast.makeText(context, R.string.asset_no_app, android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }) { Icon(painterResource(R.drawable.ic_asset_open), stringResource(R.string.asset_external)) }
                }
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    when (file.kind) {
                        AssetKind.Video, AssetKind.Audio -> Player(file, url, stamp)
                        else -> PreviewContent(file, url, stamp, full = true) { result ->
                            result.mesh?.let { MeshView(it) }
                            result.text?.let { text ->
                                Column(Modifier.fillMaxSize().padding(12.dp)) {
                                    if (result.truncated) Text(stringResource(R.string.asset_truncated), color = MaterialTheme.colorScheme.primary)
                                    SelectionContainer {
                                        val blocks = remember(text) { text.chunked(8192) }
                                        androidx.compose.foundation.lazy.LazyColumn {
                                            items(blocks.size) { index ->
                                                Text(blocks[index], fontFamily = FontFamily.Monospace,
                                                    style = MaterialTheme.typography.bodyMedium)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MeshView(mesh: Mesh) {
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
        detectTransformGestures { _, pan, zoom, _ ->
            scale = (scale * zoom).coerceIn(0.4f, 5f)
            angles += pan * (5f / size.width)
        }
    }, contentAlignment = Alignment.Center) {
        if (failed) Text(stringResource(R.string.asset_failed)) else frame?.let {
            Image(it, null, Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale })
        } ?: CircularProgressIndicator()
        Text(stringResource(R.string.asset_mesh_hint), Modifier.align(Alignment.BottomCenter).padding(16.dp),
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Player(file: ComfyImage, url: String, stamp: Long?) {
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
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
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
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().weight(1f).clipToBounds(), contentAlignment = Alignment.Center) {
            if (video) {
                Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = {
                        scale = if (scale > 1f) 1f else 2f
                        offset = Offset.Zero
                    })
                }.pointerInput(aspect) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        scale = (scale * zoom).coerceIn(1f, 5f)
                        val w = minOf(size.width.toFloat(), size.height * aspect)
                        val x = ((w * scale - size.width) / 2).coerceAtLeast(0f)
                        val y = ((w * scale / aspect - size.height) / 2).coerceAtLeast(0f)
                        offset = Offset((offset.x + pan.x).coerceIn(-x,x), (offset.y + pan.y).coerceIn(-y,y))
                    }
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
                    }, modifier = Modifier.aspectRatio(aspect).graphicsLayer {
                        scaleX = scale; scaleY = scale
                        translationX = offset.x; translationY = offset.y
                    })
                }
            } else {
                PreviewContent(file, url, stamp, full = true) {
                    it.peaks?.let { peaks -> Waveform(peaks, Modifier.fillMaxWidth().padding(16.dp).height(160.dp)) }
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Slider(value = position.toFloat().coerceIn(0f, duration.toFloat()), enabled = ready,
                onValueChange = { seeking = true; position = it.toInt() },
                onValueChangeFinished = { player.seekTo(position); seeking = false },
                valueRange = 0f..duration.coerceAtLeast(1).toFloat())
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(timeLabel(position))
                Text(timeLabel(duration))
            }
            if (!ready) CircularProgressIndicator() else FilledIconButton({
                if (playing) player.pause() else {
                    if (position >= duration) player.seekTo(0)
                    player.start()
                }
                playing = !playing
            }, Modifier.size(68.dp)) {
                if (playing) Icon(painterResource(R.drawable.ic_asset_pause), stringResource(R.string.asset_pause))
                else Icon(Icons.Default.PlayArrow, stringResource(R.string.asset_play), Modifier.size(36.dp))
            }
        }
    }
}

private fun timeLabel(ms: Int) = "%d:%02d".format(ms / 60000, ms / 1000 % 60)
