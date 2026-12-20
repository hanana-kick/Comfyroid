package com.comfyroid.ui.server

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.comfyroid.R
import com.comfyroid.data.comfy.fileLoaderInputs
import com.comfyroid.data.comfy.GraphNode

@Composable
internal fun NodeInputFields(node: GraphNode, session: WorkflowRun) {
    val fields = node.inputs.withIndex().filter { it.value.linkedNodeId == null }
    if (fields.isEmpty() && !node.hasUnmappedWidgets) return
    val scheme = MaterialTheme.colorScheme
    val caption = MaterialTheme.typography.bodySmall
    HorizontalDivider(Modifier.padding(vertical = 4.dp))
    if (session.ready(node) && (node.hasUnmappedWidgets ||
            fields.any { it.value.isEditable && !session.canEdit(node, it.value) })
    ) {
        Text(stringResource(R.string.field_unmapped), style = caption, color = scheme.onSurfaceVariant)
    }
    for ((index, input) in fields) {
        if (!session.canEdit(node, input)) {
            Column(Modifier.fillMaxWidth()) {
                Text(input.name, style = caption, color = scheme.onSurfaceVariant)
                Text(input.value ?: "—", style = MaterialTheme.typography.bodyMedium)
            }
            continue
        }
        val label = if (session.spec(node, input)?.required == true) {
            input.name + " · " + stringResource(R.string.field_required)
        } else input.name
        WorkflowInput(node, index, session, label)
    }
}

@Composable
internal fun WorkflowInput(
    node: GraphNode,
    index: Int,
    session: WorkflowRun,
    label: String,
    form: Boolean = false,
) {
    val input = node.inputs[index]
    val scheme = MaterialTheme.colorScheme
    val caption = MaterialTheme.typography.bodySmall
    val spec = session.spec(node, input)
    val value = session.value(node, index)
    val issue = when {
        form && spec?.upload != null && value.isBlank() -> FieldIssue(R.string.field_choice)
        value != input.value || (form && spec?.upload != null) -> input.issue(value, spec)
        else -> null
    }
    val enabled = !session.submitting && session.ready(node) && !session.uploading
    val change: (String) -> Unit = { session.change(node, index, it) }
    when {
        input.kind == "BOOLEAN" -> Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Switch(checked = value.toBoolean(), onCheckedChange = { change(it.toString()) }, enabled = enabled)
        }
        spec != null && (spec.choices.isNotEmpty() || spec.upload != null) -> {
            val upload = spec.upload
            val fileInput = upload != null || (node.classType to input.name) in fileLoaderInputs
            ChoiceField(label, value, spec.choices, enabled, input.name == "language_override", change,
                fileSession = session.takeIf { fileInput })
            if (upload != null && form) {
                WorkflowFilePicker(
                    server = session.server,
                    mediaType = upload,
                    enabled = enabled,
                    onBusy = { session.uploading = it },
                    onUploaded = { session.useUpload(node, index, it) },
                )
            }
        }
        else -> {
            val keyboard = when (input.kind) {
                "INT" -> KeyboardType.Number
                "FLOAT" -> KeyboardType.Decimal
                else -> KeyboardType.Text
            }
            val multiline = spec?.multiline == true || (input.kind == "STRING" &&
                (input.name in setOf("prompt", "text", "positive", "negative") || '\n' in value))
            OutlinedTextField(
                value = value,
                enabled = enabled,
                onValueChange = change,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = !multiline,
                minLines = if (multiline) 3 else 1,
                maxLines = if (multiline) 6 else 1,
                textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = KeyboardOptions(keyboardType = keyboard),
                isError = issue != null,
            )
        }
    }
    if (issue != null) {
        val error = if (issue.limit == null) stringResource(issue.message)
            else stringResource(issue.message, issue.limit.stripTrailingZeros().toPlainString())
        Text(error, color = scheme.error, style = caption)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChoiceField(
    label: String,
    value: String,
    choices: List<String>,
    enabled: Boolean,
    language: Boolean,
    onChange: (String) -> Unit,
    fileSession: WorkflowRun?,
) {
    var open by remember { mutableStateOf(false) }
    Surface(
        onClick = { open = true },
        enabled = enabled && choices.isNotEmpty(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(
                    choiceText(value, language),
                    style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            if (fileSession == null) Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
            else Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_gallery), stringResource(R.string.asset_select))
        }
    }
    if (open && enabled) {
        if (fileSession != null) {
            WorkflowAssetPicker(fileSession, label, choices, value, dismiss = { open = false }) {
                onChange(it)
                open = false
            }
            return
        }
        ModalBottomSheet(onDismissRequest = { open = false }) {
            var query by remember { mutableStateOf("") }
            Text(label, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp))
            if (choices.size > 8) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                    singleLine = true, placeholder = { Text(stringResource(R.string.form_search)) },
                )
            }
            val filtered = remember(query, choices) { choices.filter { it.contains(query, ignoreCase = true) } }
            LazyColumn(Modifier.heightIn(max = 420.dp).padding(vertical = 12.dp)) {
                if (filtered.isEmpty()) item {
                    Text(stringResource(R.string.form_no_options), modifier = Modifier.padding(20.dp))
                }
                items(filtered) { choice ->
                    Surface(
                        onClick = {
                            onChange(choice)
                            open = false
                        },
                        color = if (choice == value) MaterialTheme.colorScheme.secondaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = choice == value, onClick = null)
                            Text(choiceText(choice, language), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun choiceText(value: String, language: Boolean): String {
    if (value.isBlank()) return stringResource(R.string.form_choose)
    if (!language) return value
    return when (value) {
        "use_module_default" -> stringResource(R.string.form_language_default)
        "auto" -> stringResource(R.string.form_language_auto)
        "ko" -> stringResource(R.string.form_language_ko)
        "ja" -> stringResource(R.string.form_language_ja)
        "en" -> stringResource(R.string.form_language_en)
        else -> value
    }
}
