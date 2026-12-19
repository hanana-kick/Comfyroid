package com.comfyroid.ui.server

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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import com.comfyroid.R
import com.comfyroid.data.comfy.GraphNode

@Composable
internal fun NodeInputFields(node: GraphNode, session: WorkflowRun?) {
    val fields = node.inputs.withIndex().filter { it.value.linkedNodeId == null }
    if (fields.isEmpty() && !node.hasUnmappedWidgets) return
    val scheme = MaterialTheme.colorScheme
    val caption = MaterialTheme.typography.bodySmall
    HorizontalDivider(Modifier.padding(vertical = 4.dp))
    if (session != null && session.ready(node) && (node.hasUnmappedWidgets ||
            fields.any { it.value.isEditable && !session.canEdit(node, it.value) })
    ) {
        Text(stringResource(R.string.field_unmapped), style = caption, color = scheme.onSurfaceVariant)
    }
    if (session == null && fields.any { it.value.isEditable }) {
        Text(stringResource(R.string.field_read_only), style = caption, color = scheme.onSurfaceVariant)
    }
    for ((index, input) in fields) {
        if (session == null || !session.canEdit(node, input)) {
            Column(Modifier.fillMaxWidth()) {
                Text(input.name, style = caption, color = scheme.onSurfaceVariant)
                Text(input.value ?: "—", style = MaterialTheme.typography.bodyMedium)
            }
            continue
        }
        val spec = session.spec(node, input)
        val value = session.value(node, index)
        val issue = if (value != input.value) input.issue(value, spec) else null
        val label = if (spec?.required == true) {
            input.name + " · " + stringResource(R.string.field_required)
        } else input.name
        val enabled = !session.submitting && session.ready(node)
        val change: (String) -> Unit = { session.change(node, index, it) }
        when {
            input.kind == "BOOLEAN" -> Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, style = caption, modifier = Modifier.weight(1f))
                Switch(checked = value.toBoolean(), onCheckedChange = { change(it.toString()) }, enabled = enabled)
            }
            spec != null && spec.choices.isNotEmpty() -> ChoiceField(label, value, spec.choices, enabled, change)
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
                    label = { Text(label, style = caption) },
                    singleLine = !multiline,
                    minLines = if (multiline) 3 else 1,
                    maxLines = if (multiline) 8 else 1,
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
}

@Composable
private fun ChoiceField(
    label: String,
    value: String,
    choices: List<String>,
    enabled: Boolean,
    onChange: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Surface(
        onClick = { open = !open },
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                Text(value, style = MaterialTheme.typography.bodyMedium)
            }
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
        }
    }
    if (open && enabled) {
        LazyColumn(Modifier.heightIn(max = 200.dp)) {
            items(choices) { choice ->
                Surface(
                    onClick = {
                        onChange(choice)
                        open = false
                    },
                    color = if (choice == value) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Text(
                        text = choice,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                    )
                }
            }
        }
    }
}
