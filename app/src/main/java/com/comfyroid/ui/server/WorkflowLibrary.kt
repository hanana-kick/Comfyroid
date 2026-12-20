package com.comfyroid.ui.server

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.comfyroid.R
import com.comfyroid.ui.navigationBarsContentPadding

internal fun String.child(name: String) = if (isEmpty()) name else "$this/$name"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun WorkflowLibrary(state: WorkflowsUiState, vm: ServerViewModel, onOpen: (String, String?) -> Unit) {
    val context = LocalContext.current
    val resolver = context.applicationContext.contentResolver
    var exportId by rememberSaveable { mutableStateOf<String?>(null) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) vm.importFile(resolver, it)
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        val id = exportId
        exportId = null
        if (id != null && it != null) vm.exportFile(resolver, id, it)
    }
    state.fileNotice?.let { message ->
        LaunchedEffect(message) {
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            vm.clearFileNotice()
        }
    }
    val local = state.appTab
    val folder = vm.folder
    val selection = vm.selection
    val moving = vm.moveOrigin != null
    val busy = state.updatingCopies || (!local && state.isLoading)
    val colors = MaterialTheme.colorScheme
    if (state.libraryError) ErrorCard(stringResource(R.string.flow_failed), vm::loadWorkflows, stringResource(R.string.library_error_title))
    vm.draft?.let {
        FlowEditor(it, busy) { vm.saveDraft(it) }
        return
    }
    PrimaryTabRow(selectedTabIndex = if (local) 0 else 1) {
        Tab(selected = local, enabled = !moving && !state.updatingCopies, onClick = { vm.showAppTab(true) },
            text = { Text(stringResource(R.string.library_app, state.copies.size)) })
        Tab(selected = !local, enabled = !moving && !state.updatingCopies, onClick = { vm.showAppTab(false) },
            text = { Text(stringResource(R.string.library_server)) })
    }
    if (!local && state.error != null) ErrorCard(state.error, vm::loadWorkflows)
    val appFolder = vm.folderFor(true)
    val appFolders = (state.folders + state.copies.map { it.folder }).filter {
        it.isNotEmpty() && it.substringBeforeLast('/', "") == appFolder
    }.distinct().sorted()
    val serverFolders = state.items.filter { it.endsWith('/') }.map { it.dropLast(1) }
    val folders = if (local) appFolders else serverFolders
    val copies = state.copies.filter { it.folder == appFolder }.associateBy { it.id }
    val serverKeys = state.items.filterNot { it.endsWith('/') }
    val keys = if (local) copies.keys.toList() else serverKeys
    val single = selection?.singleOrNull()
    var dialog by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        if (folder.isNotEmpty() || moving) {
            Text(folder.ifEmpty { stringResource(R.string.flow_root) }, Modifier.fillMaxWidth().padding(20.dp, 10.dp),
                color = colors.primary, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
            AnimatedContent(
                targetState = local,
                modifier = Modifier.fillMaxSize(),
                transitionSpec = {
                    val direction = if (targetState) -1 else 1
                    (slideInHorizontally(tween(300)) { direction * it } + fadeIn(tween(220))) togetherWith
                        (slideOutHorizontally(tween(300)) { -direction * it } + fadeOut(tween(210)))
                },
                label = "Flow tabs",
            ) { appPage ->
                val pageFolder = vm.folderFor(appPage)
                val pageFolders = if (appPage) appFolders else serverFolders
                val pageKeys = if (appPage) copies.keys.toList() else serverKeys
                val added = state.addedId?.takeIf { appPage && it in pageKeys }
                val pop = remember(added) { Animatable(if (added == null) 1f else 0f) }
                key(pageFolder) {
                    val list = rememberLazyListState()
                    LaunchedEffect(added) {
                        if (added != null) {
                            list.scrollToItem(pageFolders.size + pageKeys.indexOf(added))
                            delay(225)
                            pop.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 380f))
                            vm.consumeAdded(added)
                        }
                    }
                    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = navigationBarsContentPadding(top = 10.dp, bottom = 96.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(pageFolders) { path ->
                            Surface(onClick = { vm.enterFolder(path) }, enabled = !busy && (selection == null || moving),
                                color = colors.secondaryContainer, shape = MaterialTheme.shapes.large) {
                                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(painterResource(R.drawable.ic_folder), null)
                                    Text(path.substringAfterLast('/'), Modifier.weight(1f).padding(horizontal = 12.dp))
                                    Icon(Icons.Default.KeyboardArrowRight, null)
                                }
                            }
                        }
                        if (!moving) items(pageKeys, key = { it }) { id ->
                            val copy = if (appPage) copies[id] else null
                            val selected = selection?.contains(id) == true
                            Surface(modifier = if (id != added) Modifier else Modifier.graphicsLayer {
                                scaleX = pop.value
                                scaleY = pop.value
                                alpha = pop.value.coerceIn(0f, 1f)
                            }, onClick = {
                                if (selection == null) onOpen(copy?.sourcePath ?: id, copy?.id)
                                else vm.selection = if (selected) selection - id else selection + id
                            }, enabled = !busy, shape = MaterialTheme.shapes.large,
                                color = if (selected) colors.primaryContainer else colors.surfaceContainerLow) {
                                Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(start = 16.dp, end = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Icon(painterResource(R.drawable.ic_workflow), null, tint = colors.primary)
                                    Text(copy?.name ?: id.substringAfterLast('/').removeSuffix(".json"),
                                        Modifier.weight(1f).padding(12.dp), maxLines = 3, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.titleSmall)
                                    when {
                                        selection != null -> Checkbox(selected, null, Modifier.padding(12.dp))
                                        appPage -> Icon(Icons.Default.KeyboardArrowRight, null, Modifier.padding(10.dp))
                                        else -> IconButton({ vm.importServerFlow(id) }, enabled = !busy) {
                                            Icon(Icons.Default.Add, stringResource(R.string.library_add), tint = colors.primary)
                                        }
                                    }
                                }
                            }
                        }
                        if (!busy && pageFolders.isEmpty() && (moving || pageKeys.isEmpty()) && (appPage || state.error == null)) item {
                            Column(Modifier.fillParentMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center) {
                                if (appPage && !moving) {
                                    Surface(
                                        shape = MaterialShapes.Cookie9Sided.toShape(),
                                        color = colors.primaryContainer,
                                        modifier = Modifier.size(112.dp),
                                        onClick = { vm.showAppTab(false) },
                                    ) {
                                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                            Icon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.library_import),
                                                Modifier.size(52.dp), tint = colors.onPrimaryContainer)
                                        }
                                    }
                                    Text(stringResource(R.string.library_empty), Modifier.padding(top = 16.dp),
                                        style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                                    Text(stringResource(R.string.library_help), Modifier.padding(vertical = 16.dp),
                                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                                        textAlign = TextAlign.Center)
                                    Button({ vm.showAppTab(false) }) { Text(stringResource(R.string.library_import)) }
                                } else Text(stringResource(R.string.flow_empty))
                            }
                        }
                    }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter))
            FlowTools {
                if (selection == null || moving) {
                    IconButton({ dialog = R.string.flow_folder }, enabled = !busy) {
                        Icon(painterResource(R.drawable.ic_folder_add), stringResource(R.string.flow_folder))
                    }
                }
                when {
                    moving -> {
                        TextButton(vm::cancelMove, enabled = !busy) { Text(stringResource(R.string.cancel)) }
                        Button({ vm.manageSelection() }, enabled = !busy && folder != vm.moveOrigin && (local || state.error == null)) {
                            Text(stringResource(R.string.flow_here))
                        }
                    }
                    selection == null -> {
                        if (local) TextButton({ importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }, enabled = !busy) {
                            Text(stringResource(R.string.flow_import))
                        }
                        IconButton({ vm.selection = emptySet() }, enabled = !busy && keys.isNotEmpty()) {
                            Icon(Icons.Default.Edit, stringResource(R.string.flow_edit))
                        }
                    }
                    else -> {
                        IconButton({ vm.selection = null }, enabled = !busy) { Icon(Icons.Default.Close, stringResource(R.string.close)) }
                        Text(selection.size.toString(), style = MaterialTheme.typography.labelLarge)
                        IconButton({ vm.moveOrigin = folder }, enabled = !busy && selection.isNotEmpty()) {
                            Icon(painterResource(R.drawable.ic_folder), stringResource(R.string.flow_move))
                        }
                        if (local) IconButton({
                            exportId = single
                            exporter.launch(copies.getValue(single!!).name + ".json")
                        }, enabled = !busy && single != null) {
                            Icon(painterResource(R.drawable.ic_download), stringResource(R.string.flow_export))
                        }
                        IconButton({
                            if (local) copies.getValue(single!!).let { vm.editLayout(it) }
                            else dialog = R.string.library_rename
                        }, enabled = !busy && single != null) {
                            Icon(Icons.Default.Edit, stringResource(if (local) R.string.flow_edit else R.string.library_rename))
                        }
                        IconButton({ dialog = R.string.delete }, enabled = !busy && selection.isNotEmpty()) {
                            Icon(Icons.Default.Delete, stringResource(R.string.delete))
                        }
                    }
                }
            }
        }
    }
    if (dialog == R.string.delete && selection != null) {
        AlertDialog(onDismissRequest = { dialog = 0 }, title = {
            Text(stringResource(if (local) R.string.flow_local_delete else R.string.flow_remote_delete, selection.size))
        }, text = {
            Text(selection.joinToString("\n") { copies[it]?.name ?: it }, Modifier.verticalScroll(rememberScrollState()))
        }, confirmButton = {
            TextButton({ dialog = 0; vm.manageSelection(delete = true) }) { Text(stringResource(R.string.delete), color = colors.error) }
        }, dismissButton = { TextButton({ dialog = 0 }) { Text(stringResource(R.string.cancel)) } })
    } else if (dialog != 0) {
        val create = dialog == R.string.flow_folder
        NameDialog(dialog, if (create) "" else single.orEmpty().substringAfterLast('/').removeSuffix(".json"),
            dismiss = { dialog = 0 }, valid = { name ->
                name != "." && name != ".." && name.none { it in "/\\:" || it.isISOControl() } &&
                    if (create) folder.child(name) !in folders && folder.child(name) !in keys
                    else name.removeSuffix(".json").isNotBlank() && folder.child(name.removeSuffix(".json") + ".json") !in keys
            }) {
            dialog = 0
            if (create) vm.createFolder(it) else vm.manageSelection(rename = it)
        }
    }
}

@Composable
internal fun FlowTools(save: (@Composable () -> Unit)? = null, actions: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().padding(navigationBarsContentPadding(start = 4.dp, end = 4.dp, top = 8.dp)),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 3.dp) {
            Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
        }
        save?.invoke()
    }
}

@Composable
internal fun NameDialog(title: Int, initial: String, dismiss: () -> Unit, valid: (String) -> Boolean = { true }, apply: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(title)) },
        text = { OutlinedTextField(value, { value = it }, singleLine = true) },
        confirmButton = {
            TextButton({ apply(value.trim()) }, enabled = value.isNotBlank() && valid(value.trim())) { Text(stringResource(R.string.flow_apply)) }
        }, dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.cancel)) } })
}
