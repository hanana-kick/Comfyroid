package com.comfyroid.ui.server

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.core.view.WindowCompat
import coil3.compose.AsyncImage
import com.comfyroid.R
import com.comfyroid.data.Server
import com.comfyroid.data.comfy.ComfyImage
import com.comfyroid.data.comfy.HistoryEntry
import com.comfyroid.data.comfy.imageUrl
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs

internal class ResultThumbnail {
    var hidden by mutableStateOf(false)
    var coordinates: LayoutCoordinates? = null
    var painter: Painter? = null
}

internal class ViewerSelection(val entry: HistoryEntry, val thumbnail: ResultThumbnail)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ResultViewer(
    selection: ViewerSelection,
    server: Server,
    onDismiss: () -> Unit,
) {
    val entry = selection.entry
    val pager = rememberPagerState { entry.images.size }
    val image = entry.images[pager.currentPage]
    var showInfo by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    val progress = remember { Animatable(0f) }
    val zoom = remember(image) { ImageZoom() }
    val source = selection.thumbnail
    val hero = pager.currentPage == 0 && zoom.scale == 1f &&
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
            userScrollEnabled = zoom.scale == 1f && !closing,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                alpha = if (hero && progress.value < 1f) 0f else progress.value
            },
        ) { page ->
            val item = entry.images[page]
            AsyncImage(
                model = imageUrl(server, item),
                placeholder = if (page == 0) source.painter else null,
                contentDescription = item.filename,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
                    .imageGestures(zoom) { showInfo = true }
                    .graphicsLayer {
                        scaleX = zoom.scale
                        scaleY = zoom.scale
                        translationX = zoom.offset.x
                        translationY = zoom.offset.y
                        transformOrigin = TransformOrigin(0f, 0f)
                    },
            )
        }
        if (hero) ThumbnailTransition(source) { progress.value }

        Row(
            modifier = Modifier
                .fillMaxWidth()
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
            Spacer(Modifier.weight(1f))
            if (entry.images.size > 1) {
                Surface(color = Color.Black.copy(alpha = 0.56f), shape = CircleShape) {
                    Text(
                        text = "${pager.currentPage + 1} / ${entry.images.size}",
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                    )
                }
            }
        }
        HorizontalFloatingToolbar(
            expanded = true,
            modifier = Modifier.align(Alignment.BottomCenter)
                .navigationBarsPadding().padding(16.dp)
                .graphicsLayer {
                    alpha = progress.value
                    translationY = 20.dp.toPx() * (1f - alpha)
                },
        ) {
            IconButton(onClick = { showInfo = true }) {
                Icon(Icons.Filled.Info, stringResource(R.string.info))
            }
        }
    }
    if (showInfo) {
        ModalBottomSheet(onDismissRequest = { showInfo = false }) {
            MetadataPanel(entry, image)
        }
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

private class ImageZoom {
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)

    fun transform(focus: Offset, factor: Float, pan: Offset) {
        val next = (scale * factor).coerceIn(1f, 5f)
        offset = if (next == 1f) Offset.Zero else focus + (offset - focus) * (next / scale) + pan
        scale = next
    }
}

private fun Modifier.imageGestures(zoom: ImageZoom, onInfo: () -> Unit): Modifier =
    pointerInput(zoom) {
        detectTapGestures(onDoubleTap = { point ->
            zoom.transform(point, if (zoom.scale > 1f) 0f else 3f, Offset.Zero)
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
                        zoom.transform(focus, factor, pan)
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

@Composable
private fun MetadataPanel(entry: HistoryEntry, image: ComfyImage) {
    LazyColumn(
        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Text(stringResource(R.string.metadata), style = MaterialTheme.typography.headlineSmall) }
        item { MetadataRow(stringResource(R.string.image), image.filename) }
        item { MetadataRow(stringResource(R.string.prompt), entry.promptId) }
        item {
            MetadataRow(
                label = stringResource(R.string.status),
                value = entry.status ?: if (entry.completed) "completed" else "unknown",
            )
        }
        item {
            MetadataRow(
                label = stringResource(R.string.model),
                value = entry.graph.modelName ?: stringResource(R.string.unknown),
            )
        }
        item {
            MetadataRow(
                label = stringResource(R.string.node_count),
                value = entry.nodeCount.toString(),
            )
        }
        entry.createdAt?.let { timestamp ->
            item {
                MetadataRow(
                    label = stringResource(R.string.created_at),
                    value = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                        .format(Date(timestamp)),
                )
            }
        }
        val inputs = entry.graph.editableInputs
        if (inputs.isNotEmpty()) {
            item {
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                Text(
                    text = stringResource(R.string.generation_inputs),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            inputs.groupBy({ it.first }, { it.second }).forEach { (node, nodeInputs) ->
                item(key = "node-${node.id}") {
                    Text(
                        text = "${node.classType}  #${node.id}",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                items(nodeInputs, key = { "${node.id}-${it.name}" }) { input ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = input.name,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = input.value.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MetadataRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.4f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
    }
}
