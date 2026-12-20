package com.comfyroid.data.comfy

import kotlinx.serialization.json.*

fun JsonObject.toWorkflowGraph(): WorkflowGraph {
    val subgraphs = ((this["definitions"] as? JsonObject)?.get("subgraphs") as? JsonArray)
        .orEmpty().filterIsInstance<JsonObject>().associateBy { it["id"].stringOrNull() }
    val linksById = mutableMapOf<String, GraphLink>()
    (this["links"] as? JsonArray).orEmpty().forEach { element ->
        fun field(index: Int, key: String): JsonElement? = when (element) {
            is JsonArray -> element.getOrNull(index)
            is JsonObject -> element[key]
            else -> null
        }
        val id = field(0, "id").stringOrNull() ?: return@forEach
        linksById[id] = GraphLink(
            fromNodeId = field(1, "origin_id").stringOrNull() ?: return@forEach,
            fromSlot = field(2, "origin_slot").intOrNull() ?: 0,
            toNodeId = field(3, "target_id").stringOrNull() ?: return@forEach,
            toSlot = field(4, "target_slot").intOrNull() ?: 0,
        )
    }

    val linksByTarget = linksById.values.associateBy { it.toNodeId to it.toSlot }
    val nodes = (this["nodes"] as? JsonArray).orEmpty().mapNotNull { element ->
        val node = element as? JsonObject ?: return@mapNotNull null
        val id = node["id"].stringOrNull() ?: return@mapNotNull null
        val classType = node["type"].stringOrNull() ?: "Unknown"
        val position = node["pos"] as? JsonArray
        val size = node["size"] as? JsonArray
        val widgetValues = (node["widgets_values"] as? JsonArray).orEmpty()
        val sockets = (node["inputs"] as? JsonArray).orEmpty()
        val indices = widgetIndices(classType, sockets, widgetValues, subgraphs[classType])
        val inputs = sockets.mapIndexedNotNull { slot, inputElement ->
            val input = inputElement as? JsonObject ?: return@mapIndexedNotNull null
            val name = input["name"].stringOrNull() ?: return@mapIndexedNotNull null
            val type = input["type"].stringOrNull()
            val link = input["link"].stringOrNull()?.let { linksById[it] } ?: linksByTarget[id to slot]
            val connected = link != null || (input["link"] ?: JsonNull) !is JsonNull
            val widgetIndex = indices[slot]
            val value = widgetIndex?.let { widgetValues[it] }
            GraphInput(
                name = name,
                type = type,
                value = if (connected) null else value?.let { it.stringOrNull() ?: it.toString() },
                linkedNodeId = link?.fromNodeId,
                linkedSlot = link?.fromSlot,
                widgetIndex = widgetIndex,
                label = input["label"].stringOrNull()?.takeIf { it.isNotBlank() },
                kind = if (connected) null else value.scalarKind(type),
            )
        }

        GraphNode(
            id = id,
            classType = classType,
            inputs = inputs,
            x = position?.getOrNull(0).floatOrNull(),
            y = position?.getOrNull(1).floatOrNull(),
            width = size?.getOrNull(0).floatOrNull(),
            height = size?.getOrNull(1).floatOrNull(),
            title = node["title"].stringOrNull()?.takeIf { it.isNotBlank() },
            hasUnmappedWidgets = widgetValues.isNotEmpty() && indices.isEmpty(),
        )
    }

    return WorkflowGraph(nodes = nodes, links = linksById.values.toList())
}

private fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

private fun JsonElement?.intOrNull(): Int? = (this as? JsonPrimitive)?.contentOrNull?.toIntOrNull()

private fun JsonElement?.floatOrNull(): Float? =
    (this as? JsonPrimitive)?.contentOrNull?.toFloatOrNull()
