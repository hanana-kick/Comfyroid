package com.comfyroid.ui.server

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.compose.ui.window.DialogProperties
import com.comfyroid.R
import com.comfyroid.data.comfy.AssetTab
import com.comfyroid.data.comfy.AssetKind
import com.comfyroid.data.comfy.ComfyImage
import com.comfyroid.data.comfy.kind
import com.comfyroid.data.comfy.HistoryEntry
import kotlinx.coroutines.CancellationException

// The loader expects the exact option string, including Windows path separators.
internal fun workflowAssetPaths(choices: List<String>): Map<String, String> =
    choices.filterNot { it.isBlank() || it.equals("none", ignoreCase = true) }
        .associateBy { it.replace('\\', '/') }

private val ComfyImage.inputPath get() = if (subfolder.isEmpty()) filename else "$subfolder/$filename"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkflowAssetPicker(
    session: WorkflowRun,
    label: String,
    choices: List<String>,
    value: String,
    dismiss: () -> Unit,
    select: (String) -> Unit,
) {
    val options = remember(choices) { workflowAssetPaths(choices) }
    val none = choices.firstOrNull { it.isBlank() || it.equals("none", ignoreCase = true) }
    var files by remember(options) { mutableStateOf<List<HistoryEntry>?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var failure by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(options, retry) {
        failure = null
        try {
            files = session.inputFiles(options.keys)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failure = R.string.assets_failed
        }
    }
    Dialog(onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val view = LocalView.current
        val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { window ->
                val bars = WindowCompat.getInsetsController(window, view)
                bars.isAppearanceLightStatusBars = light
                bars.isAppearanceLightNavigationBars = light
            }
        }
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets(0),
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        IconButton(dismiss) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                        }
                    },
                    title = {
                        Column {
                            Text(stringResource(R.string.asset_select), style = MaterialTheme.typography.titleLarge)
                            Text(label, style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    actions = {
                        if (none != null) TextButton({ select(none) }) { Text(stringResource(R.string.asset_none)) }
                    },
                )
            },
        ) { padding ->
            Box(Modifier.padding(padding).imePadding()) {
                AssetBrowser(session.server, files, AssetTab.Imported, failure, { retry++ }, value.replace('\\', '/')) { file, _, _ ->
                    options[file.inputPath]?.let(select)
                }
            }
        }
    }
}

@Composable
internal fun SelectableAssetTile(
    file: ComfyImage,
    selectedPath: String,
    modifier: Modifier,
    tile: @Composable (Modifier) -> Unit,
) {
    val checked = file.inputPath == selectedPath
    val colors = MaterialTheme.colorScheme
    Column(modifier.semantics(mergeDescendants = true) { selected = checked }) {
        Box {
            tile(if (checked) Modifier.border(3.dp, colors.primary, MaterialTheme.shapes.large) else Modifier)
            if (checked) {
                Surface(Modifier.align(Alignment.TopEnd).padding(10.dp), shape = CircleShape, color = colors.primary) {
                    Icon(Icons.Default.Check, null, Modifier.size(30.dp).padding(5.dp))
                }
            }
        }
        val caption = when (file.kind) {
            AssetKind.Image, AssetKind.Video -> file.inputPath
            else -> file.subfolder
        }
        if (caption.isNotEmpty()) {
            Text(caption, Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (checked) colors.primary else colors.onSurfaceVariant)
        }
    }
}
