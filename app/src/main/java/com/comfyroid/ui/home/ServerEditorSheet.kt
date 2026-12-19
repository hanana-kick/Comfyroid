package com.comfyroid.ui.home

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.comfyroid.R
import com.comfyroid.data.Server
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerEditorSheet(
    initial: Server?,
    onDismiss: () -> Unit,
    onSave: (name: String, url: String, avatar: String?) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var name by rememberSaveable(initial?.id) { mutableStateOf(initial?.name.orEmpty()) }
    var url by rememberSaveable(initial?.id) { mutableStateOf(initial?.baseUrl.orEmpty()) }
    var avatar by rememberSaveable(initial?.id) { mutableStateOf(initial?.avatar) }
    var photo by rememberSaveable(initial?.id) { mutableStateOf<Uri?>(null) }
    var photoError by rememberSaveable { mutableStateOf(false) }
    var confirmRemoval by rememberSaveable(initial?.id) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val canSave = !saving && name.isNotBlank() && url.isNotBlank()
    val context = LocalContext.current.applicationContext
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) {
            photo = uri
            photoError = false
        }
    }

    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val scope = rememberCoroutineScope()

    fun close(after: () -> Unit = {}) {
        after()
        scope.launch {
            sheetState.hide()
            onDismiss()
        }
    }

    fun save() {
        if (!canSave) return
        val selectedPhoto = photo ?: return close { onSave(name.trim(), url.trim(), avatar) }
        saving = true
        scope.launch {
            val selected = try {
                context.importServerPhoto(selectedPhoto)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                saving = false
                photoError = true
                return@launch
            }
            close { onSave(name.trim(), url.trim(), selected) }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        if (confirmRemoval && initial != null && onDelete != null) {
            AlertDialog(
                onDismissRequest = { confirmRemoval = false },
                title = { Text(stringResource(R.string.library_remove_server, initial.name)) },
                text = { Text(stringResource(R.string.library_remove_server_body)) },
                confirmButton = {
                    TextButton(onClick = {
                        confirmRemoval = false
                        close(onDelete)
                    }) {
                        Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmRemoval = false }) { Text(stringResource(R.string.cancel)) }
                },
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(if (initial == null) R.string.add_server else R.string.edit_server),
                style = MaterialTheme.typography.headlineSmall,
            )
            ServerAvatarChooser(
                name = name.trim(),
                avatar = avatar,
                photo = photo,
                enabled = !saving,
                onChoose = {
                    avatar = it
                    photo = null
                    photoError = false
                },
                onPickPhoto = { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
            )
            if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (photoError) {
                Text(
                    stringResource(R.string.avatar_import_error),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            OutlinedTextField(
                value = name,
                enabled = !saving,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.server_name)) },
                singleLine = true,
            )
            OutlinedTextField(
                value = url,
                enabled = !saving,
                onValueChange = { url = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.server_url)) },
                placeholder = { Text(stringResource(R.string.server_url_hint)) },
                supportingText = { Text(stringResource(R.string.server_url_example)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done,
                ),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onDelete != null) {
                    TextButton(enabled = !saving, onClick = { confirmRemoval = true }) {
                        Text(
                            text = stringResource(R.string.delete),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(enabled = !saving, onClick = { close() }) {
                    Text(stringResource(R.string.cancel))
                }
                Spacer(Modifier.padding(horizontal = 4.dp))
                Button(
                    onClick = ::save,
                    enabled = canSave,
                ) {
                    Text(stringResource(R.string.save))
                }
            }
        }
    }
}
