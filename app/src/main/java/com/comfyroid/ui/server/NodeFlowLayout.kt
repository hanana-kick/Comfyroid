package com.comfyroid.ui.server

import com.comfyroid.data.comfy.GraphLink
import com.comfyroid.data.comfy.GraphNode
import com.comfyroid.data.comfy.WorkflowGraph

// A branch shares one vertical line with the other destinations of the same node.
// Keep the exact socket pairs in incoming/outgoing for the expanded rows.
internal data class NodeRoute(
    val source: Int,
    val targets: List<Int>,
    val lane: Int,
    val sockets: List<GraphLink> = emptyList(),
) {
    val first = minOf(source, targets.first())
    val last = maxOf(source, targets.last())
}

internal class NodeFlowLayout(graph: WorkflowGraph) {
    private val byId = graph.nodes.associateBy { it.id }
    private val links = graph.links.distinct().filter {
        it.fromNodeId in byId && it.toNodeId in byId
    }
    private val inputsBySlot = links.sortedBy { it.toSlot }.groupBy { it.toNodeId }
    val outgoing = links.sortedBy { it.fromSlot }.groupBy { it.fromNodeId }
    val nodes = dependencyOrder()
    val index = nodes.withIndex().associate { it.value.id to it.index }
    val routes = routeBranches()
    val laneCount = routes.maxOfOrNull { it.lane + 1 } ?: 0
    val sources = routes.sortedByDescending { it.lane }
        .flatMap { route -> route.targets.map { it to route.source } }
        .groupBy({ it.first }, { it.second })
    // The line closest to the card enters first, so parallel inputs do not cross.
    val incoming = inputsBySlot.mapValues { (id, inputs) ->
        val order = sources.getValue(index.getValue(id)).withIndex().associate { it.value to it.index }
        inputs.sortedBy { order.getValue(index.getValue(it.fromNodeId)) }
    }

    // Focused inputs have individual sockets, even for a shared source.
    // Draw them last so other branches never obscure the highlighted paths.
    fun routesFor(selected: Int?): List<NodeRoute> {
        if (selected == null) return routes
        val inputs = incoming[nodes[selected].id].orEmpty().groupBy { index.getValue(it.fromNodeId) }
        val background = mutableListOf<NodeRoute>()
        val foreground = mutableListOf<NodeRoute>()
        for (route in routes) {
            val remaining = route.targets.filter { it != selected }
            if (remaining.isNotEmpty()) {
                val layer = if (route.source == selected) foreground else background
                layer += route.copy(targets = remaining)
            }
            inputs[route.source]?.let { links ->
                foreground += route.copy(targets = listOf(selected), sockets = links)
            }
        }
        return background + foreground
    }

    // Walking back from each output keeps related branches together. Mark on entry
    // so cycles terminate, and use a stack for workflows with long chains.
    private fun dependencyOrder(): List<GraphNode> {
        val ordered = mutableListOf<GraphNode>()
        val seen = mutableSetOf<String>()
        val stack = ArrayDeque<Pair<String, Boolean>>()
        fun visit(root: String) {
            stack.addLast(root to false)
            while (stack.isNotEmpty()) {
                val (id, leaving) = stack.removeLast()
                if (leaving) {
                    ordered += byId.getValue(id)
                } else if (seen.add(id)) {
                    stack.addLast(id to true)
                    for (link in inputsBySlot[id].orEmpty().asReversed()) {
                        stack.addLast(link.fromNodeId to false)
                    }
                }
            }
        }
        byId.keys.filter { it in inputsBySlot && it !in outgoing }.forEach(::visit)
        byId.keys.forEach(::visit)
        return ordered
    }

    private fun routeBranches(): List<NodeRoute> {
        val branches = outgoing.map { (id, edges) ->
            val targets = edges.map { index.getValue(it.toNodeId) }.distinct().sorted()
            NodeRoute(index.getValue(id), targets, lane = 0)
        }
        // Long-lived branches stay outside. Reuse a lane as soon as its last
        // incoming arrow has reached a card. Bound the gutter on dense graphs.
        val ends = IntArray(5) { -1 }
        return branches.sortedWith(compareBy<NodeRoute> { it.first }.thenByDescending { it.last })
            .map { branch ->
                val lane = ends.indexOfFirst { it <= branch.first }.coerceAtLeast(0)
                ends[lane] = maxOf(ends[lane], branch.last)
                branch.copy(lane = lane)
            }
    }
}
