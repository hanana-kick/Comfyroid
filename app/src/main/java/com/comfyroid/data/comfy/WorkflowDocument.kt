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
// Some nodes serialize a UI-only control immediately after their seed or image.
internal fun widgetIndices(
    classType: String,
    inputs: List<JsonElement>,
    values: List<JsonElement>,
    subgraph: JsonObject? = null,
): Map<Int, Int> {
    val sockets = inputs.indices.filter { (inputs[it] as? JsonObject)?.get("widget") is JsonObject }
    if (sockets.isEmpty()) return emptyMap()
    val serialized = if (sockets.size > values.size) {
        sockets.filterNot { (inputs[it] as JsonObject)["type"] == JsonPrimitive("RESOLUTION_PREVIEW") }
    } else sockets
    val names = serialized.map { ((inputs[it] as JsonObject)["name"] as? JsonPrimitive)?.contentOrNull }
    // Promoted PrimitiveInt controls retain their extra seed mode, even when
    // the enclosing workflow gives the port an arbitrary localized name.
    val primitiveInts = if (subgraph != null && values.size == names.size + 1) {
        val boundary = ((subgraph["inputNode"] as? JsonObject)?.get("id") as? JsonPrimitive)?.contentOrNull
        subgraph.toWorkflowGraph().nodes.filter { it.classType == "PrimitiveInt" }
            .flatMap { it.inputs }
            .filter { boundary != null && it.linkedNodeId == boundary && it.name == "value" }
            .mapNotNull { it.linkedSlot }.toSet()
    } else emptySet()
    val indices = valueSlots(classType, names, values, serialized.indices.filter { serialized[it] in primitiveInts }) ?: return emptyMap()
    return serialized.zip(indices).toMap()
}

private fun valueSlots(classType: String, names: List<String?>, values: List<JsonElement>,
    primitiveInts: List<Int> = emptyList(),
): List<Int>? {
    if (values.size == names.size) return names.indices.toList()
    if (values.size != names.size + 1) return null
    if (classType in setOf("LoadImage", "LoadImageMask") &&
        "image" in names && values.last() == JsonPrimitive("image")
    ) return names.indices.toList()
    if (classType == "LoadAudio" && names == listOf("audio") && values.last() == JsonPrimitive("")) {
        return listOf(0)
    }
    val seed = names.indices.singleOrNull {
        val name = names[it]?.substringAfterLast('.') ?: return@singleOrNull false
        (it in primitiveInts || name == "seed" || name.endsWith("_seed") || (name == "value" && classType == "PrimitiveInt")) &&
            values[it].scalarKind("INT") != null &&
            (values[it + 1] as? JsonPrimitive)?.contentOrNull in setOf("fixed", "increment", "decrement", "randomize")
    } ?: return null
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
        if (node.classType != type) return@map node
        node.resolveLegacyWidgets(records[node.id] ?: return@map node, specs)
    }
    return copy(graph = graph.copy(nodes = nodes))
}

internal fun GraphNode.resolveLegacyWidgets(
    record: JsonObject,
    specs: Map<String, NodeInputSpec>,
): GraphNode {
    if (!hasUnmappedWidgets) return this
    if ((record["inputs"] as? JsonArray).orEmpty().any { (it as? JsonObject)?.get("widget") != null }) return this
    val values = record["widgets_values"] as? JsonArray ?: return this
    val sockets = inputs.map { it.name }.toSet()
    // Legacy exporters differ on whether linked scalar widgets reserve a slot.
    // Accept either layout only when it yields one unambiguous set of literals.
    fun match(reserveLinked: Boolean): List<GraphInput>? {
        val fields = mutableListOf<Pair<String, NodeInputSpec>>()
        for ((name, spec) in specs) {
            if (!reserveLinked && name in sockets) continue
            val variants = spec.variants
            if (variants == null) {
                fields += name to spec
                continue
            }
            // V3 dynamic combos serialize their selector followed by the active
            // variant's inputs. Never guess the branch from the widget count.
            val names = fields.map { it.first }
            val slot = (names.size..names.size + 1).singleOrNull { i ->
                (values.getOrNull(i) as? JsonPrimitive)?.contentOrNull in variants.keys &&
                    valueSlots(classType, names, values.take(i)) != null
            } ?: return null
            val branch = variants.getValue((values[slot] as JsonPrimitive).content)
            fields += name to spec
            for ((key, field) in branch) {
                val child = "$name.$key"
                if (reserveLinked || child !in sockets) fields += child to field
            }
        }
        val slots = valueSlots(classType, fields.map { it.first }, values) ?: return null
        return fields.mapIndexedNotNull { i, (name, spec) ->
            if (name in sockets) return@mapIndexedNotNull null
            val slot = slots[i]
            val value = values[slot] as? JsonPrimitive ?: return null
            val kind = if (value in spec.typedOptions) null else value.scalarKind(spec.kind) ?: return null
            // A selector change would require a different set of child inputs.
            GraphInput(name, spec.kind, value.content, widgetIndex = slot, kind = kind.takeIf { spec.variants == null })
        }
    }
    val added = listOfNotNull(match(true), match(false))
        .distinct().singleOrNull() ?: return this
    return copy(inputs = inputs + added, hasUnmappedWidgets = false)
}
