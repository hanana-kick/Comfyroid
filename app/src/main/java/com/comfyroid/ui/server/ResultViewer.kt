package com.comfyroid.ui.server

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.ui.graphics.Brush
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.text.style.TextOverflow
import com.comfyroid.data.comfy.AssetKind
import com.comfyroid.data.comfy.ComfyImage
import com.comfyroid.data.comfy.kind
import kotlinx.coroutines.launch
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.core.view.WindowCompat
import coil3.compose.AsyncImage
import com.comfyroid.R
import com.comfyroid.data.Server
import com.comfyroid.data.comfy.HistoryEntry
import com.comfyroid.data.comfy.imageUrl
import com.comfyroid.data.comfy.withImageEdit
import kotlin.math.abs

internal class ResultThumbnail {
    var hidden by mutableStateOf(false)
    var coordinates: LayoutCoordinates? = null
    var painter: Painter? = null
}

// Freeze the filtered grid order while the library continues updating behind the viewer.
internal fun previewPages(entries: List<HistoryEntry>) = entries.flatMap { entry ->
    entry.images.map { entry.copy(images = listOf(it)) }
}

internal class ViewerSelection(val pages: List<HistoryEntry>, val initial: ComfyImage, val thumbnail: ResultThumbnail)

@Composable
internal fun ResultViewer(
    selection: ViewerSelection,
    server: Server,
    viewModel: ServerViewModel,
    onDismiss: () -> Unit,
) {
    var pages by remember(selection) { mutableStateOf(selection.pages) }
    val pager = rememberPagerState(initialPage = pages.indexOfFirst { it.images.single() == selection.initial }.coerceAtLeast(0)) { pages.size }
    val scope = rememberCoroutineScope()
    val index = pager.currentPage.coerceAtMost(pages.lastIndex)
    val entry = pages[index]
    val image = entry.images.single()
    var showInfo by remember { mutableStateOf(false) }
    var visible by remember(selection) { mutableStateOf(false) }
    val toggle = { visible = !visible }
    val info = { visible = true; showInfo = true }
    var closing by remember { mutableStateOf(false) }
    val progress = remember { Animatable(0f) }
    val transforms = remember(selection) { mutableMapOf<ComfyImage, ImageZoom>() }
    val zoom = transforms.getOrPut(image) { ImageZoom() }
    val fixed = pages.getOrNull(pager.settledPage)?.images?.single()?.kind == AssetKind.Mesh
    val source = selection.thumbnail
    val hero = image == selection.initial && zoom.scale == 1f &&
        source.painter != null && source.coordinates?.isAttached == true

    DisposableEffect(source, hero) {
        source.hidden = hero
        onDispose { source.hidden = false }
    }
    val window = LocalActivity.current?.window
    if (window != null) {
        DisposableEffect(window) {
            val bars = WindowCompat.getInsetsController(window, window.decorView)
            val wasLight = bars.isAppearanceLightStatusBars
            bars.isAppearanceLightStatusBars = false
            onDispose { bars.isAppearanceLightStatusBars = wasLight }
        }
    }
    BackHandler { closing = true }
    LaunchedEffect(closing) {
        progress.animateTo(if (closing) 0f else 1f, tween(if (closing) 250 else 310))
        if (closing) onDismiss()
    }

    Box(
        Modifier.fillMaxSize()
            .drawBehind { drawRect(Color.Black, alpha = progress.value) }
            .pointerInput(Unit) { /* Block touches to the grid underneath. */ },
    ) {
        HorizontalPager(
            state = pager,
            userScrollEnabled = !fixed && !closing,
            key = { pages[it].promptId + ":" + pages[it].images.single() },
            modifier = Modifier.fillMaxSize().graphicsLayer {
                alpha = if (hero && progress.value < 1f) 0f else progress.value
            },
        ) { page ->
            val job = pages[page]
            val item = job.images.single()
            val pageZoom = transforms.getOrPut(item) { ImageZoom() }
            if (item.kind != AssetKind.Image) {
                CompositionLocalProvider(LocalContentColor provides Color.White) {
                    AssetContent(item, imageUrl(server, item), job.createdAt,
                        active = page == pager.settledPage && !closing, zoom = pageZoom,
                        controls = visible && !closing, toggle = toggle, info = info)
                }
                return@HorizontalPager
            }
            var failed by remember(item) { mutableStateOf(false) }
            if (failed) {
                Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { toggle() } }, contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.image_unavailable), color = Color.White)
                }
            } else {
                AsyncImage(
                    model = imageUrl(server, item),
                    placeholder = if (item == selection.initial) source.painter else null,
                    contentDescription = item.filename,
                    onError = { failed = true },
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                        .imageGestures(pageZoom, toggle, info)
                        .graphicsLayer {
                            scaleX = pageZoom.scale
                            scaleY = pageZoom.scale
                            translationX = pageZoom.offset.x
                            translationY = pageZoom.offset.y
                            transformOrigin = TransformOrigin(0f, 0f)
                        },
                )
            }
        }
        if (hero) ThumbnailTransition(source) { progress.value }

        val controls = visible && !closing
        AnimatedVisibility(
            visible = controls,
            enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { -it / 2 },
            exit = fadeOut(tween(150)) + slideOutVertically(tween(170)) { -it / 2 },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)))
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(12.dp)
                    .graphicsLayer { alpha = ((progress.value - 0.65f) / 0.35f).coerceIn(0f, 1f) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(color = Color.Black.copy(alpha = 0.56f), shape = CircleShape) {
                    IconButton(onClick = { closing = true }) {
                        Icon(Icons.Filled.Close, stringResource(R.string.close), tint = Color.White)
                    }
                }
                androidx.compose.foundation.layout.Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(stringResource(R.string.preview_title), style = MaterialTheme.typography.labelSmall, color = Color.LightGray)
                    Text(
                        image.filename,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                if (pages.size > 1) {
                    Surface(color = Color.Black.copy(alpha = 0.56f), shape = CircleShape) {
                        Text(
                            text = "${index + 1} / ${pages.size}",
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            style = MaterialTheme.typography.labelLarge,
                            color = Color.White,
                        )
                    }
                }
            }
        }
        AnimatedVisibility(
            visible = controls && image.kind == AssetKind.Mesh && pages.size > 1,
            modifier = Modifier.align(Alignment.Center),
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(150)),
        ) {
            Row(Modifier.fillMaxWidth().safeDrawingPadding().padding(horizontal = 16.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween) {
                FilledTonalIconButton(enabled = index > 0, onClick = {
                    scope.launch { pager.animateScrollToPage(index - 1) }
                }) {
                    Icon(Icons.Default.KeyboardArrowLeft, stringResource(R.string.preview_previous))
                }
                FilledTonalIconButton(enabled = index < pages.lastIndex, onClick = {
                    scope.launch { pager.animateScrollToPage(index + 1) }
                }) {
                    Icon(Icons.Default.KeyboardArrowRight, stringResource(R.string.preview_next))
                }
            }
        }
        PreviewActions(
            visible = controls,
            viewModel = viewModel,
            entry = entry,
            image = image,
            showInfo = showInfo,
            onShowInfo = { showInfo = it },
            onEdited = { newName ->
                val updated = entry.withImageEdit(image, newName)
                showInfo = false
                if (updated == null && pages.size == 1) {
                    onDismiss()
                } else {
                    pages = pages.toMutableList().apply {
                        if (updated == null) removeAt(index) else set(index, updated)
                    }
                    pager.requestScrollToPage(index.coerceAtMost(pages.lastIndex))
                }
            },
            modifier = Modifier.align(Alignment.BottomCenter).graphicsLayer {
                alpha = progress.value
                translationY = 20.dp.toPx() * (1f - alpha)
            },
        )
    }
}

// Draw the same pixels as the cropped tile, gradually revealing the full aspect ratio.
// Start the clip at the visible part of a partially scrolled thumbnail.
@Composable
private fun ThumbnailTransition(source: ResultThumbnail, progress: () -> Float) {
    Canvas(Modifier.fillMaxSize()) {
        val fraction = progress()
        if (fraction >= 1f) return@Canvas
        val coords = source.coordinates?.takeIf { it.isAttached } ?: return@Canvas
        val painter = source.painter ?: return@Canvas
        val original = painter.intrinsicSize
        if (!original.isSpecified || original.isEmpty()) return@Canvas
        val tile = Rect(coords.positionInRoot(), coords.size.toSize())
        val crop = maxOf(tile.width / original.width, tile.height / original.height)
        val fit = minOf(size.width / original.width, size.height / original.height)
        val half = Offset(original.width, original.height) / 2f
        val start = Rect(tile.center - half * crop, original * crop)
        val end = Rect(center - half * fit, original * fit)
        val frame = lerp(start, end, fraction)
        val mask = lerp(coords.boundsInRoot(), end, fraction)
        val radius = CornerRadius(16.dp.toPx() * (1f - fraction))
        clipPath(Path().apply { addRoundRect(RoundRect(mask, radius)) }) {
            translate(frame.left, frame.top) {
                with(painter) { draw(frame.size) }
            }
        }
    }
}

internal class ImageZoom {
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)

    fun transform(focus: Offset, factor: Float, pan: Offset, size: IntSize) {
        val next = (scale * factor).coerceIn(1f, 5f)
        val moved = focus + (offset - focus) * (next / scale) + pan
        offset = Offset(
            moved.x.coerceIn(size.width * (1f - next), 0f),
            moved.y.coerceIn(size.height * (1f - next), 0f),
        )
        scale = next
    }
}

internal fun Modifier.imageGestures(zoom: ImageZoom, onTap: (() -> Unit)? = null, onInfo: () -> Unit): Modifier =
    pointerInput(zoom) {
        detectTapGestures(onTap = { onTap?.invoke() }, onDoubleTap = { point ->
            zoom.transform(point, if (zoom.scale > 1f) 0f else 3f, Offset.Zero, size)
        })
    }.pointerInput(zoom) {
        val distance = 48.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var canOpen = zoom.scale == 1f
            var vertical = false
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressed = event.changes.count { it.pressed }
                if (pressed >= 2 || zoom.scale > 1f) {
                    canOpen = false
                    val focus = event.calculateCentroid(useCurrent = false)
                    val pan = event.calculatePan()
                    val factor = event.calculateZoom()
                    if (focus.isSpecified && factor.isFinite() && (factor != 1f || pan != Offset.Zero)) {
                        zoom.transform(focus, factor, pan, size)
                        event.changes.forEach { it.consume() }
                    }
                } else if (canOpen && pressed == 1) {
                    val delta = event.changes.first().position - down.position
                    if (!vertical && delta.getDistance() > viewConfiguration.touchSlop) {
                        vertical = -delta.y > abs(delta.x)
                        canOpen = vertical
                    }
                    if (vertical) {
                        event.changes.forEach { it.consume() }
                        if (-delta.y >= distance) {
                            canOpen = false
                            onInfo()
                        }
                    }
                }
            } while (pressed > 0)
        }
    }
