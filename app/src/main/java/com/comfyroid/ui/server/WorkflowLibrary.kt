package com.comfyroid.ui.server

import android.content.ContentResolver
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.comfyroid.R
import com.comfyroid.data.AppWorkflow
import com.comfyroid.ui.navigationBarsContentPadding

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkflowLibrary(
    state: WorkflowsUiState,
    onTab: (Boolean) -> Unit,
    onOpen: (String, String?) -> Unit,
    onAdd: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onRemove: (String) -> Unit,
    onRefreshCopies: () -> Unit,
    onImportFile: (ContentResolver, Uri) -> Unit,
    onExportFile: (ContentResolver, String, Uri) -> Unit,
    onFileNoticeShown: () -> Unit,
    onRetry: () -> Unit,
) {
    val context = LocalContext.current
    val resolver = context.applicationContext.contentResolver
    var exportId by rememberSaveable { mutableStateOf<String?>(null) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportFile(resolver, uri)
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val id = exportId
        exportId = null
        if (id != null && uri != null) onExportFile(resolver, id, uri)
    }
    state.fileNotice?.let { message ->
        LaunchedEffect(message) {
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            onFileNoticeShown()
        }
    }
    val local = state.appTab
    val colors = MaterialTheme.colorScheme
    PrimaryTabRow(selectedTabIndex = if (local) 0 else 1) {
        Tab(selected = local, onClick = { onTab(true) }, text = {
            Text(stringResource(R.string.library_app, state.copies.size))
        })
        Tab(selected = !local, onClick = { onTab(false) }, text = { Text(stringResource(R.string.library_server)) })
    }
    if (local && state.updatingCopies && state.copies.isNotEmpty()) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    if (state.libraryError) {
        ErrorCard(
            message = stringResource(R.string.library_error),
            title = stringResource(R.string.library_error_title),
            onRetry = onRefreshCopies,
        )
    }
    val importButton: @Composable () -> Unit = {
        TextButton(
            onClick = { importer.launch(arrayOf("application/json", "text/json", "text/plain", "application/octet-stream")) },
            enabled = !state.updatingCopies,
        ) {
            Icon(Icons.Filled.Add, null, Modifier.size(18.dp))
            Text(stringResource(R.string.flow_import), Modifier.padding(start = 4.dp))
        }
    }
    when {
        local && state.copies.isEmpty() && state.updatingCopies -> LoadingState()
        local && state.copies.isEmpty() -> Column(
            modifier = Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
        ) {
            Icon(painterResource(R.drawable.ic_workflow), null, Modifier.size(48.dp), tint = colors.primary)
            Text(stringResource(R.string.library_empty), style = MaterialTheme.typography.titleLarge)
            Text(
                stringResource(R.string.library_help),
                color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
            Button(onClick = { onTab(false) }) { Text(stringResource(R.string.library_import)) }
            importButton()
        }
        local -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = navigationBarsContentPadding(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LibraryHint(R.string.library_native, Modifier.weight(1f))
                    importButton()
                }
            }
            items(state.copies, key = { it.id }) { copy ->
                WorkflowRow(
                    title = copy.name,
                    subtitle = if (copy.fromFile) copy.sourcePath else
                        copy.sourcePath.removeSuffix(".json").takeIf { it != copy.name },
                    selected = state.selectedAppId == copy.id,
                    onOpen = { onOpen(copy.sourcePath, copy.id) },
                ) {
                    CopyMenu(copy, !state.updatingCopies, onRename, onRemove) {
                        exportId = copy.id
                        val name = copy.name.replace('/', '_').replace('\\', '_').removeSuffix(".appflow")
                        exporter.launch("$name.appflow.json")
                    }
                }
            }
        }
        !state.loaded && state.items.isEmpty() -> LoadingState()
        state.error != null && state.items.isEmpty() -> ErrorCard(message = state.error, onRetry = onRetry)
        state.items.isEmpty() -> EmptyMessage(
            title = stringResource(R.string.workflows_empty_title),
            body = stringResource(R.string.workflows_empty_body),
        )
        else -> {
            val imported = remember(state.copies) { state.copies.filterNot { it.fromFile }.associateBy { it.sourcePath } }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = navigationBarsContentPadding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LibraryHint(R.string.library_add_hint, Modifier.weight(1f))
                        IconButton(onClick = onRetry, enabled = !state.isLoading) {
                            Icon(Icons.Filled.Refresh, stringResource(R.string.refresh))
                        }
                    }
                }
                state.error?.let { item { ErrorCard(it, onRetry) } }
                items(state.items, key = { it }) { path ->
                    val existing = imported[path]
                    WorkflowRow(
                        title = path.substringAfterLast('/').removeSuffix(".json"),
                        subtitle = path.substringBeforeLast('/', "").ifBlank { null },
                        selected = state.selectedAppId == null && state.selectedPath == path,
                        onOpen = { onOpen(path, null) },
                    ) {
                        IconButton(
                            enabled = !state.updatingCopies,
                            onClick = {
                                if (existing == null) onAdd(path) else onTab(true)
                            },
                        ) {
                            when {
                                state.addingPath == path -> CircularProgressIndicator(Modifier.size(20.dp))
                                existing == null -> Icon(Icons.Filled.Add, stringResource(R.string.library_add), tint = colors.primary)
                                else -> Icon(Icons.Filled.Check, stringResource(R.string.library_already_added), tint = colors.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryHint(message: Int, modifier: Modifier = Modifier) {
    Text(
        text = stringResource(message),
        modifier = modifier.padding(horizontal = 4.dp, vertical = 6.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun WorkflowRow(
    title: String,
    subtitle: String?,
    selected: Boolean,
    onOpen: () -> Unit,
    action: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onOpen,
        color = if (selected) colors.primaryContainer else colors.surfaceContainer,
        shape = MaterialTheme.shapes.large,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(painterResource(R.drawable.ic_workflow), null, tint = colors.primary)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                subtitle?.let {
                    Text(
                        it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            action()
        }
    }
}

@Composable
private fun CopyMenu(
    copy: AppWorkflow,
    enabled: Boolean,
    onRename: (String, String) -> Unit,
    onRemove: (String) -> Unit,
    onExport: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var dialog by rememberSaveable { mutableStateOf<Int?>(null) }
    Box {
        IconButton(onClick = { menu = true }, enabled = enabled) {
            Icon(Icons.Filled.MoreVert, stringResource(R.string.library_manage))
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.flow_export)) }, onClick = {
                menu = false
                onExport()
            })
            for (action in listOf(R.string.library_rename, R.string.library_remove)) {
                DropdownMenuItem(text = { Text(stringResource(action)) }, onClick = {
                    menu = false
                    dialog = action
                })
            }
        }
    }
    val title = dialog ?: return
    val rename = title == R.string.library_rename
    var name by rememberSaveable(copy.name) { mutableStateOf(copy.name) }
    AlertDialog(
        onDismissRequest = { dialog = null },
        title = { Text(stringResource(title)) },
        text = {
            if (rename) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, singleLine = true,
                    label = { Text(stringResource(R.string.library_name)) },
                )
            } else {
                Text(stringResource(R.string.library_confirm_remove, copy.name))
            }
        },
        confirmButton = {
            TextButton(
                enabled = enabled && (!rename || name.isNotBlank()),
                onClick = {
                    if (rename) onRename(copy.id, name.trim()) else onRemove(copy.id)
                    dialog = null
                },
            ) {
                if (rename) Text(stringResource(R.string.save))
                else Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = { dialog = null }) { Text(stringResource(R.string.cancel)) }
        },
    )
}
