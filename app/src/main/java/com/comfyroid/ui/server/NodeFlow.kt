package com.comfyroid.ui.server

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.comfyroid.R
import com.comfyroid.data.comfy.GraphLink
import com.comfyroid.data.comfy.GraphNode
import com.comfyroid.data.comfy.WorkflowGraph
import com.comfyroid.ui.navigationBarsContentPadding
import kotlinx.coroutines.launch

private val cardPadding = 12.dp
private val LightWires = listOf(
    Color(0xff08786b), Color(0xff7654be), Color(0xff215fb3),
    Color(0xffb24567), Color(0xffa45a0b), Color(0xff007393),
)
private val DarkWires = listOf(
    Color(0xff62dcca), Color(0xffc4a7ff), Color(0xff93bcff),
    Color(0xffff99b5), Color(0xffffbb73), Color(0xff78d5f4),
)

@Composable
fun NodeFlow(graph: WorkflowGraph, modifier: Modifier = Modifier) {
    val layout = remember(graph) { NodeFlowLayout(graph) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }
    val sockets = remember(layout, expandedId) { mutableStateMapOf<GraphLink, Float>() }
    val palette = if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) LightWires else DarkWires
    val colors = remember(layout, palette) {
        buildList<Color> {
            val usedByParent = mutableMapOf<Int, MutableSet<Color>>()
            for (i in layout.nodes.indices) {
                val parents = layout.sources[i].orEmpty()
                // Avoid repeating colors across one branch or its siblings.
                val options = palette.indices.map { palette[(i + it) % palette.size] }
                val distinct = options.filter { color ->
                    color != lastOrNull() && parents.none { getOrNull(it) == color }
                }
                val chosen = distinct.firstOrNull { color ->
                    parents.none { color in usedByParent[it].orEmpty() }
                } ?: distinct.firstOrNull() ?: options.first()
                for (parent in parents) {
                    usedByParent.getOrPut(parent) { mutableSetOf() }.add(chosen)
                }
                add(chosen)
            }
        }
    }
    fun expand(id: String?, jump: Boolean = false) {
        val previous = expandedId
        expandedId = id
        val index = layout.index[id] ?: return
        val info = listState.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == index }
        if (jump || item == null || item.offset < 0 || item.offset > info.viewportSize.height / 3) {
            scope.launch {
                // Near the end of a short list, the scroll range grows as the
                // card opens. Follow its measured offset through that animation.
                if (previous == null && item != null && item.offset > 0) {
                    listState.animateScrollBy(item.offset.toFloat(), tween(320))
                } else {
                    listState.animateScrollToItem(index)
                }
            }
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = 12.dp)
            .nodeConnections(
                layout, listState, layout.index[expandedId], sockets, colors, MaterialTheme.colorScheme.surface,
            ),
        contentPadding = navigationBarsContentPadding(start = layout.gutter, end = 0.dp, top = 12.dp, bottom = 100.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        itemsIndexed(layout.nodes, key = { _, node -> node.id }) { index, node ->
            val expanded = node.id == expandedId
            NodeFlowCard(
                node = node,
                layout = layout,
                color = colors[index],
                colors = colors,
                expanded = expanded,
                onToggle = { expand(if (expanded) null else node.id) },
                onJump = { expand(it, jump = true) },
                onSocketPlaced = { link, y -> sockets[link] = y },
            )
        }
    }
}

@Composable
private fun NodeFlowCard(
    node: GraphNode,
    layout: NodeFlowLayout,
    color: Color,
    colors: List<Color>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onJump: (String) -> Unit,
    onSocketPlaced: (GraphLink, Float) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val incoming = layout.incoming[node.id].orEmpty()
    val outgoing = layout.outgoing[node.id].orEmpty()
    val description = stringResource(if (expanded) R.string.node_expanded else R.string.node_collapsed)
    Surface(
        onClick = onToggle,
        modifier = Modifier.fillMaxWidth().semantics { stateDescription = description },
        shape = MaterialTheme.shapes.medium,
        border = if (expanded) BorderStroke(1.5.dp, color) else BorderStroke(1.dp, scheme.outlineVariant),
        color = scheme.surfaceContainerLowest,
    ) {
        Column(
            modifier = Modifier.animateContentSize(tween(200)).padding(horizontal = 14.dp, vertical = cardPadding),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = color.copy(alpha = 0.12f),
                    modifier = Modifier.widthIn(max = 78.dp),
                ) {
                    Text(
                        text = "#${node.id}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = color,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = node.title ?: node.classType,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = if (expanded) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = null,
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
            if (expanded) {
                if (node.title != null && node.title != node.classType) {
                    Text(node.classType, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                }
                NodeDetails(node, incoming, outgoing, layout, colors, onJump, onSocketPlaced)
            } else {
                val preview = remember(node) {
                    node.inputs.filter { !it.value.isNullOrBlank() }.take(2).joinToString("    ") {
                        val value = it.value.orEmpty().trim().replace('\n', ' ')
                        if (value.length > 12) value else "${it.name}  $value"
                    }
                }
                if (preview.isNotEmpty()) {
                    Text(
                        text = preview,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (incoming.isNotEmpty() || outgoing.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (incoming.isNotEmpty()) {
                            ConnectionIds(
                                stringResource(R.string.node_inputs), incoming.map { it.fromNodeId }.distinct(),
                                layout, colors, onJump,
                            )
                        }
                        if (outgoing.isNotEmpty()) {
                            ConnectionIds(
                                stringResource(R.string.node_outputs), outgoing.map { it.toNodeId }.distinct(),
                                layout, colors, onJump,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionIds(
    label: String,
    ids: List<String>,
    layout: NodeFlowLayout,
    colors: List<Color>,
    onJump: (String) -> Unit,
) {
    val text = buildAnnotatedString {
        append(label)
        ids.take(4).forEach { id ->
            val color = colors[layout.index.getValue(id)]
            append("  ")
            withLink(LinkAnnotation.Clickable(tag = id) { onJump(id) }) {
                withStyle(SpanStyle(color = color, fontWeight = FontWeight.SemiBold)) { append("#$id") }
            }
        }
        if (ids.size > 4) append("  +${ids.size - 4}")
    }
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun NodeDetails(
    node: GraphNode,
    incoming: List<GraphLink>,
    outgoing: List<GraphLink>,
    layout: NodeFlowLayout,
    colors: List<Color>,
    onJump: (String) -> Unit,
    onSocketPlaced: (GraphLink, Float) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val padding = with(LocalDensity.current) { cardPadding.toPx() }
    @Composable
    fun connection(link: GraphLink, isInput: Boolean) {
        val target = layout.nodes[layout.index.getValue(link.toNodeId)]
        val inputName = target.inputs.getOrNull(link.toSlot)?.name ?: "#${link.toSlot}"
        val peerIndex = layout.index.getValue(if (isInput) link.fromNodeId else link.toNodeId)
        val peer = layout.nodes[peerIndex]
        val color = colors[peerIndex]
        Surface(
            onClick = { onJump(peer.id) },
            modifier = if (isInput) Modifier.onPlaced {
                onSocketPlaced(link, padding + it.positionInParent().y + it.size.height / 2f)
            } else Modifier,
            shape = MaterialTheme.shapes.small,
            color = color.copy(alpha = 0.08f),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "#${peer.id}   ${peer.title ?: peer.classType}",
                        style = MaterialTheme.typography.labelLarge,
                        color = color,
                    )
                    Text(
                        text = stringResource(
                            R.string.node_socket, stringResource(R.string.output_slot, link.fromSlot), inputName,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Icon(
                    Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = stringResource(R.string.node_jump, peer.id),
                    modifier = Modifier.size(18.dp),
                    tint = color,
                )
            }
        }
    }

    if (incoming.isNotEmpty()) {
        Text(stringResource(R.string.node_inputs), style = MaterialTheme.typography.labelLarge)
        incoming.forEach { connection(it, true) }
    }
    val parameters = node.inputs.filter { it.linkedNodeId == null }
    if (parameters.isNotEmpty()) {
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        parameters.forEach { input ->
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    input.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 12.dp),
                )
                Text(input.value ?: "—", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            }
        }
    }
    if (outgoing.isNotEmpty()) {
        Text(stringResource(R.string.node_outputs), style = MaterialTheme.typography.labelLarge)
        outgoing.forEach { connection(it, false) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InputsSheet(graph: WorkflowGraph, onDismiss: () -> Unit) {
    val sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.inputs_title),
                style = MaterialTheme.typography.headlineSmall,
            )
            val editable = graph.editableInputs
            if (editable.isEmpty()) {
                Text(
                    text = stringResource(R.string.inputs_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    text = stringResource(R.string.inputs_count, editable.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LazyColumn(
                    modifier = Modifier.heightIn(max = 480.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    editable.groupBy({ it.first }, { it.second }).forEach { (node, inputs) ->
                        item(key = "node-${node.id}") {
                            Text(
                                text = "${node.classType}  #${node.id}",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        items(inputs, key = { "${node.id}-${it.name}" }) { input ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    text = input.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = input.value.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
