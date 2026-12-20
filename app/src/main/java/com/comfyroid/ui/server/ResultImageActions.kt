package com.comfyroid.ui.server

import android.net.Uri
import androidx.core.net.toUri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.tween
import com.comfyroid.data.comfy.isImageFile
import com.comfyroid.data.comfy.kind
import com.comfyroid.data.comfy.imageUrl
import com.comfyroid.data.comfy.AssetKind
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.comfyroid.R
import com.comfyroid.data.comfy.ComfyImage
import com.comfyroid.data.comfy.HistoryEntry
import com.comfyroid.data.comfy.downloadMimeType
import com.comfyroid.data.comfy.extension
import com.comfyroid.data.comfy.downloadName
import com.comfyroid.data.comfy.isValidImageName
import java.nio.file.FileAlreadyExistsException
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class EditAction { Edit, Delete, Archive, Restore }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PreviewActions(
    visible: Boolean,
    viewModel: ServerViewModel,
    entry: HistoryEntry,
    image: ComfyImage,
    showInfo: Boolean,
    onShowInfo: (Boolean) -> Unit,
    onEdited: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val archive = image.type == "archive"
    var action by remember(image) { mutableStateOf<EditAction?>(null) }
    var note by remember(entry.promptId, image) { mutableStateOf(viewModel.imageNote(image)) }
    val app = LocalContext.current.applicationContext
    var downloading by remember { mutableStateOf(false) }

    fun download(document: Uri?) {
        if (downloading) return
        downloading = true
        viewModel.download(app, image, document) { name ->
            downloading = false
            val message = if (name != null) app.getString(R.string.image_downloaded, name)
                else app.getString(R.string.image_download_failed)
            Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
        }
    }

    val createFile = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(image.downloadMimeType()),
    ) { uri -> if (uri != null) download(uri) }

    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 2 },
        exit = fadeOut(tween(150)) + slideOutVertically(tween(170)) { it / 2 },
    ) {
        Row(
            modifier = Modifier.navigationBarsPadding().padding(horizontal = 4.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HorizontalFloatingToolbar(expanded = true) {
                IconButton(onClick = { onShowInfo(true) }) {
                    Icon(Icons.Filled.Info, stringResource(R.string.info))
                }
                IconButton(
                    enabled = !downloading,
                    onClick = { action = if (archive) EditAction.Restore else EditAction.Archive },
                ) {
                    Icon(painterResource(if (archive) R.drawable.ic_unarchive else R.drawable.ic_archive),
                        stringResource(if (archive) R.string.asset_restore else R.string.asset_archive))
                }
                IconButton(
                    enabled = !downloading && image.type in listOf("output", "input", "archive"),
                    onClick = { action = EditAction.Delete },
                ) {
                    Icon(Icons.Filled.Delete, stringResource(R.string.image_delete))
                }
            }

            val downloadLabel = stringResource(R.string.image_download)
            FloatingActionButton(
                onClick = {
                    if (!downloading) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) download(null)
                        else createFile.launch(image.downloadName())
                    }
                },
                modifier = Modifier.semantics {
                    contentDescription = downloadLabel
                    if (downloading) disabled()
                },
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ) {
                if (downloading) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                } else {
                    Icon(painterResource(R.drawable.ic_download), contentDescription = null)
                }
            }
        }
    }

    if (showInfo) {
        ModalBottomSheet(onDismissRequest = { onShowInfo(false) }) {
            var tags by remember(image) { mutableStateOf<Preview?>(null) }
            LaunchedEffect(image) {
                if (image.kind == AssetKind.Audio) {
                    try {
                        tags = AssetPreview.load(image, imageUrl(viewModel.server, image), entry.createdAt, true)
                    } catch (e: CancellationException) { throw e } catch (_: Exception) { /* File details remain available. */ }
                }
            }
            val context = LocalContext.current
            MetadataPanel(entry, image, note, tags, onExternal = {
                try {
                    context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW)
                        .setDataAndType(imageUrl(viewModel.server, image).toUri(),
                            if (image.extension == "song") "audio/flac" else image.downloadMimeType()))
                } catch (_: android.content.ActivityNotFoundException) {
                    Toast.makeText(context, R.string.asset_no_app, Toast.LENGTH_SHORT).show()
                }
            }) { action = EditAction.Edit }
        }
    }
    action?.let { edit ->
        EditImageDialog(
            action = edit,
            image = image,
            initialNote = note,
            onDismiss = { action = null },
            onSubmit = { name, newNote ->
                if (edit == EditAction.Archive || edit == EditAction.Restore) {
                    viewModel.transferAsset(image)
                    Toast.makeText(app, if (archive) R.string.asset_restored else R.string.asset_archived, Toast.LENGTH_SHORT).show()
                } else {
                    viewModel.editImage(entry, image, name, newNote)
                    note = newNote
                    if (name == null) Toast.makeText(app, R.string.image_deleted, Toast.LENGTH_LONG).show()
                }
                action = null
                if (name != image.filename) onEdited(name)
            },
        )
    }
}

@Composable
private fun EditImageDialog(
    action: EditAction,
    image: ComfyImage,
    initialNote: String,
    onDismiss: () -> Unit,
    onSubmit: suspend (String?, String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val label = when (action) {
        EditAction.Delete -> R.string.image_delete
        EditAction.Edit -> R.string.image_edit
        EditAction.Archive -> R.string.asset_archive
        EditAction.Restore -> R.string.asset_restore
    }
    var input by remember { mutableStateOf(image.filename.substringBeforeLast('.')) }
    var note by remember { mutableStateOf(initialNote) }
    val suffix = "." + image.filename.substringAfterLast('.')
    val name = if (action != EditAction.Edit) null else input.trim() + suffix
    val invalid = name != null && !isValidImageName(name)
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(label)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (action != EditAction.Edit) {
                    Text(stringResource(when {
                        action == EditAction.Restore -> R.string.restore_message
                        action == EditAction.Archive && image.type == "input" -> R.string.archive_input_message
                        action == EditAction.Archive -> R.string.archive_message
                        image.type == "input" -> R.string.preview_input_message
                        else -> R.string.image_delete_message
                    }, image.filename))
                } else {
                    OutlinedTextField(
                        value = input,
                        onValueChange = {
                            input = it
                            error = null
                        },
                        enabled = !busy,
                        singleLine = true,
                        label = { Text(stringResource(R.string.image_file_name)) },
                        suffix = { Text(suffix) },
                        isError = invalid || error != null,
                    )
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it },
                        enabled = !busy,
                        minLines = 2,
                        maxLines = 4,
                        label = { Text(stringResource(R.string.image_note)) },
                    )
                }
                val message = if (invalid) R.string.image_name_invalid else error
                if (message != null) {
                    Text(stringResource(message), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && !invalid && (name != image.filename || note.trim() != initialNote),
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            onSubmit(name, note.trim())
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: FileAlreadyExistsException) {
                            error = R.string.image_name_conflict
                        } catch (_: UnsupportedOperationException) {
                            error = if (image.type == "input") R.string.preview_input_unsupported else R.string.image_edit_unsupported
                        } catch (_: Exception) {
                            error = R.string.image_edit_failed
                        } finally {
                            busy = false
                        }
                    }
                },
            ) {
                when {
                    busy -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    action == EditAction.Delete -> Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                    else -> Text(stringResource(if (action == EditAction.Edit) R.string.save else label))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun MetadataPanel(entry: HistoryEntry, image: ComfyImage, note: String, tags: Preview?, onExternal: () -> Unit, onEdit: () -> Unit) {
    LazyColumn(
        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Text(stringResource(R.string.image_info), style = MaterialTheme.typography.headlineSmall) }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(image.filename, style = MaterialTheme.typography.titleMedium)
                    if (image.subfolder.isNotEmpty()) {
                        Text(
                            image.subfolder,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(onClick = onExternal) {
                    Icon(painterResource(R.drawable.ic_asset_open), stringResource(R.string.asset_external))
                }
                if (image.storageVersion != null && image.type in listOf("output", "archive") && image.isImageFile()) {
                    IconButton(onClick = onEdit) {
                        Icon(Icons.Filled.Edit, stringResource(R.string.image_edit))
                    }
                }
            }
            HorizontalDivider(Modifier.padding(top = 12.dp))
        }
        item { MetadataRow(stringResource(R.string.group_type), stringResource(image.kind.title())) }
        tags?.title?.let { item { MetadataRow(stringResource(R.string.preview_title_tag), it) } }
        tags?.artist?.let { item { MetadataRow(stringResource(R.string.preview_artist), it) } }
        tags?.album?.let { item { MetadataRow(stringResource(R.string.preview_album), it) } }
        if (note.isNotBlank()) {
            item { MetadataRow(stringResource(R.string.image_note), note) }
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
