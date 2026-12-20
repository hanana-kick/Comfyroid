package com.comfyroid.ui.server

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.comfyroid.R
import com.comfyroid.ui.navigationBarsContentPadding
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FlowEditor(draft: FlowDraft, busy: Boolean, save: () -> Unit) {
    val rows = draft.rows
    val colors = MaterialTheme.colorScheme
    val session = draft.session
    var editing by remember(draft) { mutableStateOf<Int?>(null) }
    var sheet by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val sections = rows.indices.filter { rows[it] is DraftRow.Heading }
    var section by remember { mutableIntStateOf(0) }
    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.BottomCenter) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = navigationBarsContentPadding(top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            item {
                OutlinedTextField(draft.name, { draft.name = it }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
                    label = { Text(stringResource(R.string.library_name)) },
                    supportingText = { Text(stringResource(R.string.flow_destination, draft.folder.ifEmpty { stringResource(R.string.flow_root) })) })
                Text(stringResource(R.string.flow_hint), Modifier.padding(6.dp, 10.dp),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            items(rows.size) { index ->
                val row = rows[index]
                val header = row is DraftRow.Heading
                Surface(shape = MaterialTheme.shapes.large, color = if (header) colors.secondaryContainer else colors.surfaceContainerLow) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).clickable(enabled = !busy) { editing = index }.padding(14.dp)) {
                            when (row) {
                                is DraftRow.Heading -> Text(row.title, style = MaterialTheme.typography.titleSmall)
                                is DraftRow.Input -> {
                                    val field = row.field
                                    Text(field.displayLabel(), style = MaterialTheme.typography.titleSmall)
                                    val value = session.value(field.node, field.index)
                                    Text("#${field.node.id}" + if (value.isBlank()) "" else " · $value",
                                        maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                                        color = colors.onSurfaceVariant)
                                }
                            }
                        }
                        if (header) {
                            IconButton({ editing = index }, enabled = !busy) { Icon(Icons.Default.Edit, stringResource(R.string.flow_title)) }
                            if (index > 0) IconButton({ rows.removeAt(index) }, enabled = !busy) {
                                Icon(Icons.Default.Close, stringResource(R.string.flow_merge))
                            }
                        } else {
                            IconButton({ draft.move(index, -1) }, enabled = !busy && index > 1) {
                                Icon(Icons.Default.KeyboardArrowUp, stringResource(R.string.flow_up))
                            }
                            IconButton({ draft.move(index, 1) }, enabled = !busy && index < rows.lastIndex) {
                                Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.flow_down))
                            }
                            IconButton({ draft.hide(index) }, enabled = !busy) {
                                Icon(Icons.Default.Close, stringResource(R.string.flow_hide))
                            }
                        }
                    }
                }
            }
        }
        FlowTools(save = {
            FilledIconButton(save, Modifier.size(60.dp), enabled = !busy && draft.name.isNotBlank()) {
                Icon(painterResource(R.drawable.ic_save), stringResource(R.string.save))
            }
        }) {
            IconButton({ section = draft.restoreSection.takeIf { it in sections } ?: 0; sheet = true }, enabled = !busy) {
                Icon(Icons.Default.Add, stringResource(R.string.flow_hidden, draft.hidden.size))
            }
            TextButton({ editing = rows.size }, enabled = !busy) { Text(stringResource(R.string.flow_section)) }
        }
    }
    editing?.let { index ->
        when (val row = rows.getOrNull(index)) {
            is DraftRow.Input -> FieldDialog(draft, index, row.field, sections) { editing = null }
            else -> NameDialog(if (row == null) R.string.flow_section else R.string.flow_title,
                (row as? DraftRow.Heading)?.title.orEmpty(), { editing = null }) { title ->
                editing = null
                if (row == null) {
                    rows.add(DraftRow.Heading(title))
                    scope.launch { list.animateScrollToItem(rows.size) }
                } else rows[index] = DraftRow.Heading(title)
            }
        }
    }
    if (sheet) ModalBottomSheet(onDismissRequest = { sheet = false }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text(stringResource(R.string.flow_hidden, draft.hidden.size), style = MaterialTheme.typography.titleLarge)
            if (draft.hidden.isNotEmpty() && sections.isNotEmpty()) SectionPicker(rows, sections, section) { section = it }
            LazyColumn {
                items(draft.hidden) { field ->
                    ListItem(headlineContent = { Text(field.displayLabel()) },
                        supportingContent = { Text("#${field.node.id} · ${session.groupName(field.node)}") },
                        trailingContent = { Icon(Icons.Default.Add, null) },
                        modifier = Modifier.clickable {
                            draft.restore(field, section)
                            sheet = false
                            scope.launch { list.animateScrollToItem(rows.indexOf(DraftRow.Input(field)) + 1) }
                        })
                }
            }
        }
    }
}

@Composable
private fun SectionPicker(rows: List<DraftRow>, sections: List<Int>, current: Int, choose: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton({ expanded = true }) {
            Text((rows[current] as DraftRow.Heading).title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.flow_title))
        }
        DropdownMenu(expanded, { expanded = false }) {
            sections.forEach { index ->
                DropdownMenuItem(text = { Text((rows[index] as DraftRow.Heading).title) }, onClick = {
                    expanded = false
                    choose(index)
                })
            }
        }
    }
}

@Composable
private fun FieldDialog(draft: FlowDraft, index: Int, field: FormField, sections: List<Int>, close: () -> Unit) {
    val session = draft.session
    val node = field.node
    val original = remember { session.value(node, field.index) }
    val accepted = remember { mutableStateOf(false) }
    DisposableEffect(field) {
        onDispose { if (!accepted.value) session.change(node, field.index, original) }
    }
    val previous = sections.last { it < index }
    var section by remember { mutableIntStateOf(previous) }
    val initialLabel = field.displayLabel()
    val automatic = field.input.label ?: fieldLabel(field.input.name)
    var label by remember { mutableStateOf(initialLabel) }
    val cancel = close
    val value = session.value(node, field.index)
    val valid = value == field.input.value || field.input.issue(value, session.spec(node, field.input)) == null
    AlertDialog(onDismissRequest = cancel, title = { Text("#${node.id} · ${field.input.name}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionPicker(draft.rows, sections, section) { section = it }
                OutlinedTextField(label, { label = it }, label = { Text(stringResource(R.string.flow_label)) },
                    placeholder = { Text(field.input.label ?: fieldLabel(field.input.name)) }, singleLine = true)
                WorkflowInput(node, field.index, session, stringResource(R.string.flow_default))
                TextButton({
                    label = automatic
                    session.change(node, field.index, field.input.value.orEmpty())
                }) { Text(stringResource(R.string.flow_reset)) }
            }
        },
        confirmButton = {
            TextButton({
                val updated = field.copy(label = label.trim().takeUnless { it.isEmpty() || it == automatic })
                accepted.value = true
                draft.update(index, updated, section)
                close()
            }, enabled = valid) { Text(stringResource(R.string.flow_apply)) }
        },
        dismissButton = { TextButton(cancel) { Text(stringResource(R.string.cancel)) } })
}
