package com.comfyroid.data.comfy

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

data class WorkflowDocument(val graph: WorkflowGraph, val json: JsonObject) {
    // Edits are addressed by graph input. Socket positions and saved widget positions differ.
    internal fun edited(edits: Map<Pair<String, Int>, String>): WorkflowDocument {
        val nodesById = graph.nodes.groupBy { it.id }
        val pending = edits.entries.groupBy { it.key.first }.toMutableMap()
        val updatedNodes = mutableMapOf<String, GraphNode>()
        val nodes = requireNotNull(json["nodes"] as? JsonArray)
        val updated = nodes.map { element ->
            val node = element as? JsonObject ?: return@map element
            val id = (node["id"] as? JsonPrimitive)?.contentOrNull ?: return@map node
            val changes = pending.remove(id) ?: return@map node
            val graphNode = requireNotNull(nodesById[id]?.singleOrNull()) { "Ambiguous node ID" }
            val inputs = graphNode.inputs.toMutableList()
            val widgets = requireNotNull(node["widgets_values"] as? JsonArray).toMutableList()
            for ((key, text) in changes) {
                val input = inputs.getOrNull(key.second)
                require(input != null && input.isEditable && input.widgetIndex != null) {
                    "Input cannot be edited"
                }
                val old = widgets.getOrNull(input.widgetIndex)
                require(old is JsonPrimitive && old.scalarKind(input.kind) == input.kind &&
                    old.content == input.value && inputs.count { it.widgetIndex == input.widgetIndex } == 1
                ) { "Ambiguous widget mapping" }
                if (text != input.value) {
                    val value = input.encodeValue(text)
                    widgets[input.widgetIndex] = value
                    inputs[key.second] = input.copy(value = value.content)
                }
            }
            updatedNodes[id] = graphNode.copy(inputs = inputs)
            JsonObject(node + ("widgets_values" to JsonArray(widgets)))
        }
        require(pending.isEmpty()) { "Unknown workflow node" }
        return WorkflowDocument(
            graph.copy(nodes = graph.nodes.map { updatedNodes[it.id] ?: it }),
            JsonObject(json + ("nodes" to JsonArray(updated))),
        )
    }
}

internal fun JsonElement?.scalarKind(type: String? = null): String? {
    if (this !is JsonPrimitive || this is JsonNull) return null
    val actual = when {
        isString -> "STRING"
        content.toBooleanStrictOrNull() != null -> "BOOLEAN"
        content.toBigIntegerOrNull() != null -> "INT"
        content.toDoubleOrNull()?.isFinite() == true -> "FLOAT"
        else -> return null
    }
    return when (type?.uppercase()) {
        null, actual -> actual
        "FLOAT" -> "FLOAT".takeIf { actual == "INT" }
        "COMBO" -> "COMBO".takeIf { actual == "STRING" }
        else -> null
    }
}

private fun GraphInput.encodeValue(text: String): JsonPrimitive {
    val value = text.trim()
    return when (kind) {
        "INT" -> JsonPrimitive(requireNotNull(value.toBigIntegerOrNull()))
        "FLOAT" -> JsonPrimitive(requireNotNull(value.toBigDecimalOrNull()?.takeIf { it.toDouble().isFinite() }))
        "BOOLEAN" -> JsonPrimitive(requireNotNull(value.toBooleanStrictOrNull()))
        "STRING", "COMBO" -> JsonPrimitive(text)
        else -> throw IllegalArgumentException("Unsupported widget type")
    }
}

// Only explicit widget sockets consume widgets_values, including connected widgets.
// A sampler can serialize a hidden control immediately after its seed.
internal fun widgetIndices(
    classType: String,
    inputs: List<JsonElement>,
    values: List<JsonElement>,
): Map<Int, Int> {
    val sockets = inputs.indices.filter { (inputs[it] as? JsonObject)?.get("widget") is JsonObject }
    if (sockets.isEmpty()) return emptyMap()
    val names = sockets.map { ((inputs[it] as JsonObject)["name"] as? JsonPrimitive)?.contentOrNull }
    val indices = valueSlots(classType, names, values) ?: return emptyMap()
    return sockets.zip(indices).toMap()
}

private fun valueSlots(classType: String, names: List<String?>, values: List<JsonElement>): List<Int>? {
    if (values.size == names.size) return names.indices.toList()
    if (values.size != names.size + 1) return null
    val seedName = when (classType) {
        "KSampler" -> "seed"
        "KSamplerAdvanced" -> "noise_seed"
        else -> return null
    }
    val seed = names.indexOf(seedName)
    if (seed < 0) return null
    val control = (values[seed + 1] as? JsonPrimitive)?.contentOrNull
    if (control !in setOf("fixed", "increment", "decrement", "randomize")) return null
    return names.indices.map { if (it > seed) it + 1 else it }
}

// Older ComfyUI files can store only the ordered values without named widget sockets.
// Bind them only when the full sequence and all scalar types match the server definition.
internal fun WorkflowDocument.resolveLegacyWidgets(
    type: String,
    specs: Map<String, NodeInputSpec>,
): WorkflowDocument {
    if (specs.isEmpty() || graph.nodes.none { it.classType == type && it.hasUnmappedWidgets }) return this
    val records = (json["nodes"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        .associateBy { (it["id"] as? JsonPrimitive)?.contentOrNull }
    val nodes = graph.nodes.map { node ->
        if (node.classType != type || !node.hasUnmappedWidgets) return@map node
        val record = records[node.id] ?: return@map node
        if ((record["inputs"] as? JsonArray).orEmpty().any { (it as? JsonObject)?.get("widget") != null }) return@map node
        val values = record["widgets_values"] as? JsonArray ?: return@map node
        val fields = specs.entries.filter { (name, _) -> node.inputs.none { it.name == name } }
        if (fields.isEmpty()) return@map node
        val slots = valueSlots(type, fields.map { it.key }, values) ?: return@map node
        val added = fields.mapIndexed { i, (name, spec) ->
            val slot = slots[i]
            val value = values[slot] as? JsonPrimitive ?: return@map node
            val kind = value.scalarKind(spec.kind) ?: return@map node
            GraphInput(name, spec.kind, value.content, widgetIndex = slot, kind = kind)
        }
        node.copy(inputs = node.inputs + added, hasUnmappedWidgets = false)
    }
    return copy(graph = graph.copy(nodes = nodes))
}
