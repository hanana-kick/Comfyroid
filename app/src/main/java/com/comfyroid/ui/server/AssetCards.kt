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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager

@Composable
internal fun AssetFilters(
    query: String, search: (String) -> Unit, kind: AssetKind?, select: (AssetKind?) -> Unit,
    grouping: ResultGrouping, group: (ResultGrouping) -> Unit, clear: (() -> Unit)?,
) {
    var expanded by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextField(
            value = query, onValueChange = search, singleLine = true, shape = CircleShape,
            modifier = Modifier.weight(1f),
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
            leadingIcon = { Icon(Icons.Default.Search, null) },
            placeholder = { Text(stringResource(R.string.asset_search), style = MaterialTheme.typography.bodyMedium, maxLines = 1) },
            trailingIcon = if (query.isEmpty()) null else ({
                IconButton({ search(""); focus.clearFocus() }) { Icon(Icons.Default.Close, stringResource(R.string.asset_clear)) }
            }),
        )
        Box {
            FilledTonalIconButton({ focus.clearFocus(); expanded = true }, modifier = Modifier.size(50.dp)) {
                Icon(painterResource(R.drawable.ic_asset_filter), stringResource(R.string.group_type))
            }
            DropdownMenu(expanded, { expanded = false }) {
                for (option in listOf(null) + AssetKind.entries) {
                    DropdownMenuItem(
                        text = { Text(stringResource(option?.title() ?: R.string.asset_all)) },
                        leadingIcon = { if (option != null) Icon(painterResource(option.icon()), null) },
                        trailingIcon = { if (option == kind) Icon(Icons.Default.Check, null) },
                        onClick = { select(option); expanded = false },
                    )
                }
                HorizontalDivider()
                ResultGrouping.entries.forEach { option ->
                    DropdownMenuItem(text = { Text(stringResource(option.label)) },
                        trailingIcon = { if (grouping == option) Icon(Icons.Default.Check, null) },
                        onClick = { group(option); expanded = false })
                }
            }
        }
        if (clear != null) {
            var menu by remember { mutableStateOf(false) }
            Box {
                IconButton({ focus.clearFocus(); menu = true }) {
                    Icon(Icons.Default.MoreVert, stringResource(R.string.asset_manage))
                }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.asset_clear_all), color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { menu = false; clear() },
                    )
                }
            }
        }
    }
    if (kind != null || grouping != ResultGrouping.Date) {
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (kind != null) InputChip(true, { select(null) }, { Text(stringResource(kind.title())) },
                trailingIcon = { Icon(Icons.Default.Close, null, Modifier.size(16.dp)) })
            if (grouping != ResultGrouping.Date) InputChip(true, { group(ResultGrouping.Date) }, { Text(stringResource(grouping.label)) },
                trailingIcon = { Icon(Icons.Default.Close, null, Modifier.size(16.dp)) })
        }
    }
}

internal fun AssetKind.icon() = when (this) {
    AssetKind.Audio -> R.drawable.ic_audio_asset
    AssetKind.Video -> R.drawable.ic_asset_video
    AssetKind.Mesh -> R.drawable.ic_asset_mesh
    AssetKind.Text -> R.drawable.ic_asset_text
    AssetKind.Image -> R.drawable.ic_gallery
    AssetKind.Other -> R.drawable.ic_asset_file
}

@Composable
internal fun PreviewContent(
    file: ComfyImage, url: String, stamp: Long?, full: Boolean = false,
    content: @Composable (Preview) -> Unit,
) {
    var preview by remember(url, stamp) { mutableStateOf<Preview?>(null) }
    var failed by remember(url, stamp) { mutableStateOf(false) }
    LaunchedEffect(url, stamp, full) {
        try {
            preview = AssetPreview.load(file, url, stamp, full)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    val loaded = preview
    when {
        loaded != null -> content(loaded)
        failed && full -> Text(stringResource(R.string.asset_failed))
        failed -> Text(file.extension.uppercase(), style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        else -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
    }
}

@Composable
internal fun AssetTile(file: ComfyImage, url: String, stamp: Long?, modifier: Modifier, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val video = file.kind == AssetKind.Video
    Card(onClick = open, modifier = modifier, shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainerLow)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
            PreviewContent(file, url, stamp) { preview ->
                preview.bitmap?.let {
                    Image(it.asImageBitmap(), file.filename,
                        when {
                            video -> Modifier.fillMaxSize()
                            file.kind == AssetKind.Audio -> Modifier.fillMaxSize().padding(bottom = 42.dp)
                            else -> Modifier.fillMaxSize().padding(top = 12.dp, bottom = 30.dp)
                        },
                        contentScale = if (video || file.kind == AssetKind.Audio) ContentScale.Crop else ContentScale.Fit)
                }
                preview.peaks?.let { Waveform(it, Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 14.dp)) }
                preview.text?.let {
                    Text(it, Modifier.fillMaxSize().padding(start = 14.dp, end = 14.dp, top = 43.dp, bottom = 46.dp),
                        fontSize = 11.sp, lineHeight = 14.sp, fontFamily = FontFamily.Monospace,
                        color = colors.onSurfaceVariant, overflow = TextOverflow.Ellipsis)
                }
            }
            Surface(Modifier.align(Alignment.TopStart).padding(10.dp), shape = CircleShape,
                color = if (video) Color.Black.copy(alpha = 0.6f) else colors.primaryContainer) {
                Icon(painterResource(file.kind.icon()), stringResource(file.kind.title()), Modifier.size(30.dp).padding(6.dp),
                    tint = if (video) Color.White else colors.onPrimaryContainer)
            }
            if (!video) {
                Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(file.filename.substringBeforeLast('.'), Modifier.weight(1f), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                    Text(file.extension.uppercase(), style = MaterialTheme.typography.labelSmall, color = colors.primary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
internal fun Waveform(peaks: FloatArray, modifier: Modifier) {
    val color = MaterialTheme.colorScheme.primary
    val description = stringResource(R.string.asset_preview_audio)
    Canvas(modifier.semantics { contentDescription = description }) {
        val count = minOf(peaks.size, (size.width / 3.dp.toPx()).toInt().coerceAtLeast(1))
        val step = size.width / count
        repeat(count) { i ->
            val x = step * (i + 0.5f)
            val h = (peaks[i * peaks.size / count] * size.height * 0.46f).coerceAtLeast(1f)
            drawLine(color, Offset(x, center.y-h), Offset(x, center.y+h), step * 0.6f, StrokeCap.Round)
        }
    }
}
