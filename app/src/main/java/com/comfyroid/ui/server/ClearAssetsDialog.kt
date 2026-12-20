package com.comfyroid.ui.server

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.comfyroid.R
import com.comfyroid.data.comfy.AssetListing
import com.comfyroid.data.comfy.AssetTab
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun AssetTab.title() = when (this) {
    AssetTab.Generated -> R.string.assets_generated
    AssetTab.Imported -> R.string.assets_imported
    AssetTab.Archive -> R.string.assets_archive
}

@Composable
internal fun ClearAssetsDialog(
    target: AssetListing,
    server: String,
    dismiss: () -> Unit,
    clear: suspend () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val count = target.files.size
    val tab = stringResource(target.tab.title())
    var confirmation by remember(target) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val blocked = when {
        target.snapshot == null -> R.string.image_edit_unsupported
        !target.canRemove -> R.string.preview_input_unsupported
        else -> null
    }
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text(stringResource(R.string.asset_clear_title, tab)) },
        text = {
            if (blocked != null) Text(stringResource(blocked))
            else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.asset_clear_warning, server, tab, count))
                if (target.tab == AssetTab.Imported) Text(stringResource(R.string.asset_input_warning))
                OutlinedTextField(
                    value = confirmation,
                    onValueChange = { confirmation = it },
                    singleLine = true, enabled = !busy,
                    label = { Text(stringResource(R.string.asset_clear_count, count)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        },
        confirmButton = {
            if (blocked == null) TextButton(
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                enabled = !busy && confirmation == count.toString(),
                onClick = {
                    busy = true
                    scope.launch {
                        val message = try {
                            clear()
                            R.string.asset_clear_done
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            R.string.asset_clear_failed
                        }
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                        dismiss()
                    }
                },
            ) {
                if (busy) CircularProgressIndicator(Modifier.size(20.dp))
                else Text(stringResource(R.string.asset_clear_all))
            }
        },
        dismissButton = {
            TextButton(dismiss, enabled = !busy) {
                Text(stringResource(if (blocked == null) R.string.cancel else R.string.close))
            }
        },
    )
}
