package com.comfyroid.ui.server

import com.comfyroid.data.comfy.GraphLink
import com.comfyroid.data.comfy.GraphNode
import com.comfyroid.data.comfy.WorkflowGraph

internal data class NodeRoute(
    val source: Int,
    val target: Int,
    val link: GraphLink,
    val lane: Int = 0,
)

internal class NodeFlowLayout(graph: WorkflowGraph) {
    private val byId = graph.nodes.associateBy { it.id }
    private val links = graph.links.distinct().filter {
        it.fromNodeId in byId && it.toNodeId in byId
    }
    private val inputsBySlot = links.sortedBy { it.toSlot }.groupBy { it.toNodeId }
    private val outputsBySlot = links.sortedBy { it.fromSlot }.groupBy { it.fromNodeId }
    val nodes = dependencyOrder()
    val index = nodes.withIndex().associate { it.value.id to it.index }

    // Nearest inputs first and nearest outputs last keep the paths from crossing.
    val incoming = inputsBySlot.mapValues { (_, edges) -> edges.sortedByDescending { index[it.fromNodeId] } }
    val outgoing = outputsBySlot.mapValues { (_, edges) -> edges.sortedByDescending { index[it.toNodeId] } }
    val sources = incoming.mapKeys { index.getValue(it.key) }
        .mapValues { (_, edges) -> edges.map { index.getValue(it.fromNodeId) }.distinct() }

    private fun route(link: GraphLink, lane: Int) =
        NodeRoute(index.getValue(link.fromNodeId), index.getValue(link.toNodeId), link, lane)

    val bundles = links.distinctBy { it.fromNodeId to it.toNodeId }.map { route(it, 0) }

    fun connections(id: String?): List<NodeRoute> {
        if (id == null) return emptyList()
        return buildList {
            val inputs = incoming[id].orEmpty()
            inputs.forEachIndexed { i, link -> add(route(link, inputs.size - i)) }
            outgoing[id].orEmpty().forEachIndexed { i, link ->
                if (link.toNodeId != id) add(route(link, i + 1))
            }
        }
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
        byId.keys.filter { it in inputsBySlot && it !in outputsBySlot }.forEach(::visit)
        byId.keys.forEach(::visit)
        return ordered
    }
}
