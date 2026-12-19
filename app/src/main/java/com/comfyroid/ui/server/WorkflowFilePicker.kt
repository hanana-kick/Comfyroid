package com.comfyroid.ui.server

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.comfyroid.R
import com.comfyroid.data.Server
import com.comfyroid.data.comfy.UploadTooLarge
import com.comfyroid.data.comfy.uploadWorkflowFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun WorkflowFilePicker(
    server: Server,
    mediaType: String,
    enabled: Boolean,
    onBusy: (Boolean) -> Unit,
    onUploaded: (String) -> Unit,
): Unit = key(server.id, server.baseUrl, mediaType) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val setBusy by rememberUpdatedState(onBusy)
    val accept by rememberUpdatedState(onUploaded)
    var job by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || !enabled || job != null) return@rememberLauncherForActivityResult
        progress = null
        job = scope.launch {
            setBusy(true)
            val path = try {
                uploadWorkflowFile(resolver, uri, server, mediaType) { progress = it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: UploadTooLarge) {
                error = R.string.workflow_upload_too_large
                return@launch
            } catch (_: Exception) {
                error = R.string.workflow_upload_error
                return@launch
            } finally {
                job = null
                setBusy(false)
            }
            accept(path)
        }
    }
    if (job != null) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val percent = progress
                Text(
                    text = if (percent == null) stringResource(R.string.workflow_uploading)
                        else stringResource(R.string.workflow_upload_progress, percent),
                    style = MaterialTheme.typography.labelMedium,
                )
                if (percent == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
            }
            TextButton(onClick = { job?.cancel() }) { Text(stringResource(R.string.cancel)) }
        }
    } else {
        val label = when (mediaType) {
            "audio" -> R.string.workflow_upload_audio
            "video" -> R.string.workflow_upload_video
            else -> R.string.workflow_upload_image
        }
        FilledTonalButton(
            enabled = enabled,
            onClick = {
                error = null
                try {
                    picker.launch(arrayOf("$mediaType/*"))
                } catch (_: ActivityNotFoundException) {
                    error = R.string.workflow_upload_no_picker
                }
            },
        ) {
            Icon(painterResource(R.drawable.ic_download), null, Modifier.size(18.dp).rotate(180f))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(label))
        }
        error?.let {
            Text(
                text = stringResource(it),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
