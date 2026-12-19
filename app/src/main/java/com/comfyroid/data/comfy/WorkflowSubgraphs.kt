package com.comfyroid.data.comfy

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// Each instance owns its own namespace. Keep the two boundary maps separate so
// e.g. an instance's input 0 cannot be mistaken for the same instance's output 0.
internal fun WorkflowDocument.promptNodes(): Map<String, PromptNode> {
    val definitions = ((json["definitions"] as? JsonObject)?.get("subgraphs") as? JsonArray)
        .orEmpty().filterIsInstance<JsonObject>().groupBy { it.id() }
    val result = mutableMapOf<String, PromptNode>()

    fun add(item: PromptNode) {
        if (result.put(item.node.id, item) != null) item.fail("Duplicate node ID")
    }

    fun expand(doc: WorkflowDocument, prefix: String, path: Set<String>) {
        val records = (doc.json["nodes"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .associateBy { it.id() }
        val items = doc.graph.nodes.map { node ->
            val record = records[node.id] ?: throw WorkflowPromptException(node.id, "Missing workflow node")
            val scoped = if (prefix.isEmpty()) node else node.copy(
                id = prefix + node.id,
                inputs = node.inputs.map { input ->
                    input.linkedNodeId?.let { input.copy(linkedNodeId = prefix + it) } ?: input
                },
            )
            PromptNode(scoped, record)
        }

        // Frontend-only Set/Get pairs are wireless links scoped to the current graph.
        val setters = items.filter { it.enabled && it.node.classType == "SetNode" }.groupBy { it.key() }
        for (item in items) {
            val node = item.node
            val type = node.classType
            val id = node.id
            if (!item.enabled) {
                add(item)
            } else if (type == "GetNode" || type == "SetNode") {
                val source = if (type == "SetNode") item else item.key()?.let { setters[it]?.singleOrNull() }
                val input = source?.node?.inputs?.singleOrNull()
                add(item.bridge(id, if (input == null) emptyMap() else mapOf(0 to input)))
            } else if (type !in definitions) {
                add(item)
            } else {
                if (type in path || path.size >= 32 || result.size > 50_000) item.fail("Invalid subgraph nesting")
                val definition = definitions.getValue(type).singleOrNull() ?: item.fail("Duplicate subgraph")
                val graph = definition.toWorkflowGraph()
                val inputId = (definition["inputNode"] as? JsonObject)?.id() ?: item.fail("Missing input boundary")
                val outputId = (definition["outputNode"] as? JsonObject)?.id() ?: item.fail("Missing output boundary")
                val ports = (definition["inputs"] as? JsonArray).orEmpty()
                if (ports.size != node.inputs.size || ports.indices.any {
                        (ports[it] as? JsonObject)?.get("name") != JsonPrimitive(node.inputs[it].name)
                    }
                ) item.fail("Mismatched subgraph inputs")
                add(item.bridge("$id:$inputId", node.inputs.withIndex().associate { it.index to it.value }))

                val outputs = mutableMapOf<Int, GraphInput>()
                for (link in graph.links.filter { it.toNodeId == outputId }) {
                    if (link.toSlot in outputs) item.fail("Ambiguous subgraph output")
                    outputs[link.toSlot] = GraphInput(
                        "output", linkedNodeId = "$id:${link.fromNodeId}", linkedSlot = link.fromSlot,
                    )
                }
                add(item.bridge(id, outputs))
                expand(WorkflowDocument(graph, definition), "$id:", path + type)
            }
        }
    }

    expand(this, "", emptySet())
    return result
}

private fun JsonObject.id() = (get("id") as? JsonPrimitive)?.contentOrNull

private fun PromptNode.key() = (values.singleOrNull() as? JsonPrimitive)
    ?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
